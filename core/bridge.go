package core

import (
	"context"
	"encoding/json"
	"fmt"
	"net/netip"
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
	LC "github.com/metacubex/mihomo/listener/config"
	"github.com/metacubex/mihomo/listener/sing_tun"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mihomo/tunnel/statistic"
	"gopkg.in/yaml.v3"
)

const defaultTestURL = "http://www.gstatic.com/generate_204"

// SocketProtector is implemented by Android VpnService to protect outbound sockets from VPN loops.
type SocketProtector interface {
	Protect(fd int32) bool
}

var (
	mu          sync.Mutex
	running     bool
	protector   SocketProtector
	tunListener *sing_tun.Listener
	groupOrder  map[string]int
	allowLanCfg bool
	lanPortCfg  int = 7890
	lanUserCfg  string
	lanPassCfg  string
)

// SetAllowLan configures LAN/Hotspot mixed-port sharing and optional username/password auth.
func SetAllowLan(enabled bool) {
	mu.Lock()
	allowLanCfg = enabled
	mu.Unlock()
}

// SetLanAuth configures optional mixed-port number and username/password authentication for LAN clients.
func SetLanAuth(port int32, username string, password string) {
	mu.Lock()
	if port > 0 && port <= 65535 {
		lanPortCfg = int(port)
	} else {
		lanPortCfg = 7890
	}
	lanUserCfg = strings.TrimSpace(username)
	lanPassCfg = password
	mu.Unlock()
}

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
		return conn.Control(func(fd uintptr) {
			mu.Lock()
			prot := protector
			mu.Unlock()
			if prot != nil {
				prot.Protect(int32(fd))
			}
		})
	}
}

// Start boots the mihomo core and explicitly binds sing_tun to the Android VpnService TUN fd.
func Start(homeDir string, configPath string, tunFd int32) error {
	mu.Lock()
	defer mu.Unlock()

	if homeDir == "" {
		return fmt.Errorf("homeDir is empty")
	}
	if err := os.MkdirAll(homeDir, 0o755); err != nil {
		return fmt.Errorf("create homeDir: %w", err)
	}

	// Clean up any previous TUN listener before restarting
	if tunListener != nil {
		_ = tunListener.Close()
		tunListener = nil
	}

	constant.SetHomeDir(homeDir)
	constant.SetConfig(configPath)

	rawCfg, err := os.ReadFile(configPath)
	if err != nil {
		return fmt.Errorf("read config: %w", err)
	}

	patchedCfg, orderMap, err := patchAndroidConfig(rawCfg)
	if err != nil {
		return fmt.Errorf("patch config: %w", err)
	}
	groupOrder = orderMap

	if err := hub.Parse(patchedCfg); err != nil {
		return fmt.Errorf("mihomo parse/start failed: %w", err)
	}

	// Explicitly attach sing_tun to Android's VpnService file descriptor so any error is surfaced immediately
	if tunFd > 0 {
		tunOpts := LC.Tun{
			Enable:              true,
			Stack:               constant.TunGvisor,
			DNSHijack:           []string{"any:53", "tcp://any:53"},
			AutoRoute:           false,
			AutoDetectInterface: false,
			MTU:                 9000,
			Inet4Address:        []netip.Prefix{netip.MustParsePrefix("172.19.0.1/30")},
			FileDescriptor:      int(tunFd),
		}
		l, err := sing_tun.New(tunOpts, tunnel.Tunnel)
		if err != nil {
			executor.Shutdown()
			return fmt.Errorf("启动 Android TUN 失败: %w", err)
		}
		tunListener = l
	}

	running = true
	return nil
}

// Stop shuts down active TUN listener, connections, and mihomo listeners.
func Stop() error {
	mu.Lock()
	defer mu.Unlock()

	if tunListener != nil {
		_ = tunListener.Close()
		tunListener = nil
	}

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

// GetProxiesJSON returns all proxy groups in the exact order defined in the user's YAML file.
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

	mu.Lock()
	order := groupOrder
	mu.Unlock()

	sort.Slice(groups, func(i, j int) bool {
		idxI, okI := order[groups[i].Name]
		idxJ, okJ := order[groups[j].Name]
		if okI && okJ {
			return idxI < idxJ
		}
		if okI != okJ {
			return okI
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
	// Concurrency semaphore (max 16) prevents UDP/QUIC socket exhaustion when testing many HY2 nodes
	sem := make(chan struct{}, 16)

	for _, nodeName := range parsed.All {
		node, exists := proxies[nodeName]
		if !exists {
			continue
		}
		wg.Add(1)
		go func(name string, n constant.Proxy) {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()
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

// patchAndroidConfig extracts the original YAML proxy-groups order, disables YAML-side TUN
// (since we bind sing_tun explicitly to the Android fd), and ensures fast domestic bootstrap DNS.
func patchAndroidConfig(rawYAML []byte) ([]byte, map[string]int, error) {
	cfg := make(map[string]any)
	if err := yaml.Unmarshal(rawYAML, &cfg); err != nil {
		return nil, nil, fmt.Errorf("YAML 格式无效: %w", err)
	}

	// Preserve exact YAML proxy-groups order
	orderMap := make(map[string]int)
	if rawGroups, ok := cfg["proxy-groups"].([]any); ok {
		for idx, item := range rawGroups {
			if m, ok := item.(map[string]any); ok {
				if name, ok := m["name"].(string); ok && name != "" {
					orderMap[name] = idx
				}
			}
		}
	}

	// Disable YAML-level tun so hub.Parse doesn't conflict with our explicit sing_tun listener
	delete(cfg, "tun")

	// Ensure DNS works reliably on Android (including China 5G/Wi-Fi where 8.8.8.8 may be unreachable directly)
	dnsMap, _ := cfg["dns"].(map[string]any)
	if dnsMap == nil {
		dnsMap = make(map[string]any)
	}
	dnsMap["enable"] = true
	dnsMap["ipv6"] = false
	dnsMap["enhanced-mode"] = "fake-ip"
	if _, ok := dnsMap["fake-ip-range"]; !ok {
		dnsMap["fake-ip-range"] = "198.18.0.1/16"
	}
	dnsMap["default-nameserver"] = []string{"223.5.5.5", "119.29.29.29", "8.8.8.8"}
	if _, ok := dnsMap["direct-nameserver"]; !ok {
		dnsMap["direct-nameserver"] = []string{"223.5.5.5", "119.29.29.29"}
	}
	if _, ok := dnsMap["nameserver"]; !ok {
		dnsMap["nameserver"] = []string{"223.5.5.5", "119.29.29.29", "https://doh.pub/dns-query"}
	}
	cfg["dns"] = dnsMap

	// Avoid blocking startup on external geo database downloads
	cfg["geo-auto-update"] = false

	// Keep minimal: no external controller needed
	delete(cfg, "external-controller")

	// Apply Karing-style LAN / Hotspot proxy sharing (HTTP + SOCKS5 mixed-port + optional auth)
	if allowLanCfg {
		cfg["allow-lan"] = true
		cfg["bind-address"] = "*"
		cfg["mixed-port"] = lanPortCfg
		if lanUserCfg != "" {
			cfg["authentication"] = []string{fmt.Sprintf("%s:%s", lanUserCfg, lanPassCfg)}
		} else {
			delete(cfg, "authentication")
		}
	} else {
		cfg["allow-lan"] = false
		delete(cfg, "authentication")
	}

	out, err := yaml.Marshal(cfg)
	if err != nil {
		return nil, nil, fmt.Errorf("marshal patched YAML: %w", err)
	}
	return out, orderMap, nil
}
