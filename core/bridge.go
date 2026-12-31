package core

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"strings"
	"sync"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mihomo/tunnel/statistic"
	"gopkg.in/yaml.v3"
)

const defaultTestURL = "https://www.gstatic.com/generate_204"

var (
	mu      sync.Mutex
	running bool
)

type proxyGroupAdapter interface {
	Now() string
	All() []string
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
func GetProxiesJSON() string {
	proxies := tunnel.Proxies()
	groups := make([]ProxyGroupDTO, 0)

	for name, proxy := range proxies {
		if name == "GLOBAL" {
			continue
		}
		wrapper, ok := proxy.(*adapter.Proxy)
		if !ok {
			continue
		}
		group, ok := wrapper.ProxyAdapter.(proxyGroupAdapter)
		if !ok {
			continue
		}

		allNames := group.All()
		delays := make(map[string]uint16, len(allNames))
		for _, nodeName := range allNames {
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
			Type:   proxy.Type().String(),
			Now:    group.Now(),
			All:    allNames,
			Delays: delays,
		})
	}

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

	wrapper, ok := p.(*adapter.Proxy)
	if !ok {
		return "{}", fmt.Errorf("invalid proxy wrapper: %s", groupName)
	}

	group, ok := wrapper.ProxyAdapter.(proxyGroupAdapter)
	if !ok {
		return "{}", fmt.Errorf("not a proxy group: %s", groupName)
	}

	results := make(map[string]uint16)
	var resMu sync.Mutex
	var wg sync.WaitGroup

	for _, nodeName := range group.All() {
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

// patchAndroidConfig cleanly merges Android TUN (gvisor + file-descriptor) and DNS defaults
// without causing duplicate YAML key errors.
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

	if tunFd > 0 {
		cfg["tun"] = map[string]any{
			"enable":                true,
			"stack":                 "gvisor",
			"dns-hijack":            []string{"any:53"},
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
