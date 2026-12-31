package core

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"sort"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mihomo/tunnel/statistic"
	"gopkg.in/yaml.v3"
)

const defaultTestURL = "https://www.gstatic.com/generate_204"

// SocketProtector is implemented by Android VpnService to protect outbound sockets from VPN loops.
type SocketProtector interface {
	Protect(fd int32) bool
}

var (
	mu        sync.Mutex
	running   bool
	protector SocketProtector
)

type ProxyGroupDTO struct {
	Name   string            `json:"name"`
	Type   string            `json:"type"`
	Now    string            `json:"now"`
	All    []string          `json:"all"`
	Delays map[string]uint16 `json:"delays"`
}

type TrafficDTO struct {
	Up        int64 `json:"up"`
	Down      int64 `json:"down"`
	UpTotal   int64 `json:"upTotal"`
	DownTotal int64 `json:"downTotal"`
}

type rawProxyJSON struct {
	Name string   `json:"name"`
	Type string   `json:"type"`
	Now  string   `json:"now"`
	All  []string `json:"all"`
}

// SetSocketProtector registers the Android VpnService.protect(fd) callback on mihomo's dialer.
func SetSocketProtector(p SocketProtector) {
	mu.Lock()
	protector = p
	mu.Unlock()

	if p == nil {
		dialer.DefaultSocketHook = nil
		return
	}

	dialer.DefaultSocketHook = func(network, address string, conn syscall.RawConn) error {
		var controlErr error
		err := conn.Control(func(fd uintptr) {
			mu.Lock()
			prot := protector
			mu.Unlock()
			if prot != nil {
				prot.Protect(int32(fd))
			}
		})
		if err != nil {
			return err
		}
		return controlErr
	}
}

// Start boots the mihomo core with the given home directory, YAML config path, and Android TUN fd.
func Start(homeDir string, configPath string, tunFd int32) error {
	mu.Lock()
	defer mu.Unlock()

	if homeDir == "" {
		return fmt.Errorf("homeDir is empty")
	}
	if err := os.MkdirAll(homeDir, 0o755); err != nil {
		return fmt.Errorf("create homeDir: %w", err)
	}

	constant.SetHomeDir(homeDir)
	constant.SetConfig(configPath)

	rawCfg, err := os.ReadFile(configPath)
	if err != nil {
		return fmt.Errorf("read config: %w", err)
	}

	patchedCfg, err := patchAndroidConfig(rawCfg, tunFd)
	if err != nil {
		return fmt.Errorf("patch config: %w", err)
	}

	if err := hub.Parse(patchedCfg); err != nil {
		return fmt.Errorf("mihomo parse/start failed: %w", err)
	}

	running = true
	return nil
}

// Stop shuts down active connections and releases mihomo listeners.
func Stop() error {
	mu.Lock()
	defer mu.Unlock()

	if !running {
		return nil
	}

	executor.Shutdown()
	statistic.DefaultManager.ResetStatistic()
	running = false
	return nil
}

// IsRunning returns whether the mihomo core is currently active.
func IsRunning() bool {
	mu.Lock()
	defer mu.Unlock()
	return running
}

// SetMode switches mihomo routing mode: "rule", "global", or "direct".
func SetMode(mode string) error {
	m, ok := tunnel.ModeMapping[strings.ToLower(mode)]
	if !ok {
		return fmt.Errorf("invalid mode: %s", mode)
	}
	tunnel.SetMode(m)
	return nil
}

// GetMode returns the current routing mode string.
func GetMode() string {
	return tunnel.Mode().String()
}

// GetProxiesJSON returns all proxy groups and their latest node latencies as JSON.
// Uses mihomo's own MarshalJSON to avoid fragile concrete type assertions.
func GetProxiesJSON() string {
	proxies := tunnel.Proxies()
	groups := make([]ProxyGroupDTO, 0)

	for name, proxy := range proxies {
		if name == "GLOBAL" {
			continue
		}
		rawBytes, err := json.Marshal(proxy)
		if err != nil {
			continue
		}
		var parsed rawProxyJSON
		if err := json.Unmarshal(rawBytes, &parsed); err != nil {
			continue
		}
		if len(parsed.All) == 0 {
			continue
		}

		delays := make(map[string]uint16, len(parsed.All))
		for _, nodeName := range parsed.All {
			if node, exists := proxies[nodeName]; exists {
				delay := node.LastDelayForTestUrl(defaultTestURL)
				if delay == 0 {
					delay = node.LastDelayForTestUrl("")
				}
				delays[nodeName] = delay
			}
		}

		groups = append(groups, ProxyGroupDTO{
			Name:   name,
			Type:   parsed.Type,
			Now:    parsed.Now,
			All:    parsed.All,
			Delays: delays,
		})
	}

	sort.Slice(groups, func(i, j int) bool {
		// Put Selector groups first for convenience
		iSel := strings.EqualFold(groups[i].Type, "Selector")
		jSel := strings.EqualFold(groups[j].Type, "Selector")
		if iSel != jSel {
			return iSel
		}
		return groups[i].Name < groups[j].Name
	})

	data, err := json.Marshal(groups)
	if err != nil {
		return "[]"
	}
	return string(data)
}

// SelectProxy changes the selected node inside a Selector proxy group.
func SelectProxy(groupName string, proxyName string) error {
	proxies := tunnel.Proxies()
	p, ok := proxies[groupName]
	if !ok {
		return fmt.Errorf("proxy group not found: %s", groupName)
	}

	wrapper, ok := p.(*adapter.Proxy)
	if !ok {
		return fmt.Errorf("invalid proxy wrapper for group: %s", groupName)
	}

	selector, ok := wrapper.ProxyAdapter.(*outboundgroup.Selector)
	if !ok {
		return fmt.Errorf("group %s is not manually selectable", groupName)
	}

	return selector.Set(proxyName)
}

// UrlTest concurrently tests all nodes inside a group and returns a JSON map of nodeName -> delay(ms).
func UrlTest(groupName string, testURL string, timeoutMs int32) (string, error) {
	if testURL == "" {
		testURL = defaultTestURL
	}
	if timeoutMs <= 0 {
		timeoutMs = 5000
	}

	proxies := tunnel.Proxies()
	p, ok := proxies[groupName]
	if !ok {
		return "{}", fmt.Errorf("proxy group not found: %s", groupName)
	}

	rawBytes, err := json.Marshal(p)
	if err != nil {
		return "{}", err
	}
	var parsed rawProxyJSON
	if err := json.Unmarshal(rawBytes, &parsed); err != nil || len(parsed.All) == 0 {
		return "{}", fmt.Errorf("not a proxy group: %s", groupName)
	}

	results := make(map[string]uint16)
	var resMu sync.Mutex
	var wg sync.WaitGroup

	for _, nodeName := range parsed.All {
		node, exists := proxies[nodeName]
		if !exists {
			continue
		}
		wg.Add(1)
		go func(name string, n constant.Proxy) {
			defer wg.Done()
			ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutMs)*time.Millisecond)
			defer cancel()
			delay, err := n.URLTest(ctx, testURL, nil)
			resMu.Lock()
			if err != nil {
				results[name] = 0
			} else {
				results[name] = delay
			}
			resMu.Unlock()
		}(nodeName, node)
	}
	wg.Wait()

	data, err := json.Marshal(results)
	if err != nil {
		return "{}", err
	}
	return string(data), nil
}

// GetTrafficJSON returns current upload/download speed (bytes/s) and session totals.
func GetTrafficJSON() string {
	up, down := statistic.DefaultManager.Now()
	snap := statistic.DefaultManager.Snapshot()
	dto := TrafficDTO{
		Up:        up,
		Down:      down,
		UpTotal:   snap.UploadTotal,
		DownTotal: snap.DownloadTotal,
	}
	data, err := json.Marshal(dto)
	if err != nil {
		return `{"up":0,"down":0,"upTotal":0,"downTotal":0}`
	}
	return string(data)
}

// CoreVersion returns the embedded mihomo kernel version.
func CoreVersion() string {
	return "mihomo " + constant.Version
}

// patchAndroidConfig cleanly merges Android TUN (gvisor + matching 172.19.0.1/30 + file-descriptor)
// and DNS defaults without causing duplicate YAML key errors.
func patchAndroidConfig(rawYAML []byte, tunFd int32) ([]byte, error) {
	cfg := make(map[string]any)
	if err := yaml.Unmarshal(rawYAML, &cfg); err != nil {
		return nil, fmt.Errorf("YAML 格式无效: %w", err)
	}

	// Ensure DNS is enabled so dns-hijack on Android TUN can resolve domains properly
	dnsMap, _ := cfg["dns"].(map[string]any)
	if dnsMap == nil {
		dnsMap = make(map[string]any)
	}
	dnsMap["enable"] = true
	dnsMap["listen"] = "0.0.0.0:1053"
	if _, ok := dnsMap["enhanced-mode"]; !ok {
		dnsMap["enhanced-mode"] = "fake-ip"
	}
	if _, ok := dnsMap["fake-ip-range"]; !ok {
		dnsMap["fake-ip-range"] = "198.18.0.1/16"
	}
	if _, ok := dnsMap["nameserver"]; !ok {
		dnsMap["nameserver"] = []string{"223.5.5.5", "119.29.29.29", "8.8.8.8"}
	}
	if _, ok := dnsMap["default-nameserver"]; !ok {
		dnsMap["default-nameserver"] = []string{"223.5.5.5", "119.29.29.29", "8.8.8.8"}
	}
	cfg["dns"] = dnsMap

	// Avoid blocking startup on external geo database downloads
	cfg["geo-auto-update"] = false

	// Enable local-only external controller (127.0.0.1:9090) for Web Rule/Policy Panel (MetaCubeXD / Yacd)
	cfg["external-controller"] = "127.0.0.1:9090"
	cfg["secret"] = ""

	if tunFd > 0 {
		cfg["tun"] = map[string]any{
			"enable":                true,
			"device":                "tun0",
			"stack":                 "gvisor",
			"mtu":                   9000,
			"inet4-address":         []string{"172.19.0.1/30"},
			"dns-hijack":            []string{"any:53", "tcp://any:53"},
			"auto-route":            false,
			"auto-detect-interface": false,
			"file-descriptor":       int(tunFd),
		}
	}

	out, err := yaml.Marshal(cfg)
	if err != nil {
		return nil, fmt.Errorf("marshal patched YAML: %w", err)
	}
	return out, nil
}
