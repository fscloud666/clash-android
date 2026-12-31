package core

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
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
	"github.com/metacubex/mihomo/component/profile/cachefile"
	"github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub"
	LC "github.com/metacubex/mihomo/listener/config"
	"github.com/metacubex/mihomo/listener/sing_tun"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mihomo/tunnel/statistic"
	"gopkg.in/yaml.v3"
)

// HTTPS test URL is officially recommended by mihomo for unified-delay reliability (prevents HTTP hijacking on Reality/XTLS)
const defaultTestURL = "https://www.gstatic.com/generate_204"

// SocketProtector is implemented by Android VpnService to protect outbound sockets from VPN loops.
type SocketProtector interface {
	Protect(fd int32) bool
}

var (
	mu           sync.Mutex
	protectorMu  sync.RWMutex
	running      bool
	coreLoaded   bool
	loadedCfgKey string
	protector    SocketProtector
	tunListener  *sing_tun.Listener
	groupOrder   map[string]int
	allowLanCfg  bool
	lanPortCfg   int = 7890
	lanUserCfg   string
	lanPassCfg   string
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

type DiagResultDTO struct {
	Domain    string `json:"domain"`
	Reachable bool   `json:"reachable"`
	DelayMs   int    `json:"delayMs"`
	Rule      string `json:"rule"`
	Policy    string `json:"policy"`
	Node      string `json:"node"`
	Error     string `json:"error"`
}

type rawProxyJSON struct {
	Name string   `json:"name"`
	Type string   `json:"type"`
	Now  string   `json:"now"`
	All  []string `json:"all"`
}

// SetSocketProtector registers the Android VpnService.protect(fd) callback on mihomo's dialer.
func SetSocketProtector(p SocketProtector) {
	protectorMu.Lock()
	protector = p
	protectorMu.Unlock()

	if p == nil {
		dialer.DefaultSocketHook = nil
		return
	}

	dialer.DefaultSocketHook = func(network, address string, conn syscall.RawConn) error {
		return conn.Control(func(fd uintptr) {
			protectorMu.RLock()
			prot := protector
			protectorMu.RUnlock()
			if prot != nil {
				prot.Protect(int32(fd))
			}
		})
	}
}

// SetAllowLan configures LAN/Hotspot mixed-port sharing.
func SetAllowLan(enabled bool) {
	mu.Lock()
	allowLanCfg = enabled
	mu.Unlock()
}

// SetLanAuth configures mixed-port number and optional username/password authentication for LAN clients.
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

// WarmUp pre-parses the active configuration in the background so tapping Connect is near-instant.
func WarmUp(homeDir string, configPath string) error {
	mu.Lock()
	defer mu.Unlock()
	return ensureConfigLoadedLocked(homeDir, configPath)
}

// Start boots or reuses the warm mihomo core and attaches sing_tun to Android's VpnService TUN fd.
func Start(homeDir string, configPath string, tunFd int32) error {
	mu.Lock()
	defer mu.Unlock()

	if tunListener != nil {
		_ = tunListener.Close()
		tunListener = nil
	}

	if err := ensureConfigLoadedLocked(homeDir, configPath); err != nil {
		return err
	}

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
			return fmt.Errorf("启动 Android TUN 失败: %w", err)
		}
		tunListener = l
	}

	running = true
	return nil
}

// Stop detaches the TUN listener while keeping the parsed mihomo core warm in memory for instant re-connect.
func Stop() error {
	mu.Lock()
	defer mu.Unlock()

	if tunListener != nil {
		_ = tunListener.Close()
		tunListener = nil
	}

	statistic.DefaultManager.ResetStatistic()
	running = false
	return nil
}

// IsRunning returns whether the VPN TUN listener is currently active.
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

func isBuiltinOrGroup(p constant.Proxy) bool {
	switch p.Type() {
	case constant.Direct, constant.Reject, constant.RejectDrop, constant.Pass, constant.Compatible,
		constant.Selector, constant.URLTest, constant.Fallback, constant.LoadBalance, constant.Relay:
		return true
	default:
		return false
	}
}

// readNodeDelay safely reads the latest valid latency from extra[defaultTestURL] or general DelayHistory(),
// resolving nested groups to their active leaf node and filtering out mihomo's 0xffff (65535) sentinel.
func readNodeDelay(proxies map[string]constant.Proxy, name string, depth int) uint16 {
	if depth > 4 {
		return 0
	}
	node, exists := proxies[name]
	if !exists {
		return 0
	}

	// If this item is itself a nested proxy group, resolve its active selection's delay
	if _, isGroup := node.Adapter().(constant.Group); isGroup {
		rawBytes, err := json.Marshal(node)
		if err == nil {
			var parsed rawProxyJSON
			if json.Unmarshal(rawBytes, &parsed) == nil && parsed.Now != "" && parsed.Now != name {
				return readNodeDelay(proxies, parsed.Now, depth+1)
			}
		}
		return 0
	}

	delay := node.LastDelayForTestUrl(defaultTestURL)
	if delay > 0 && delay < 65535 {
		return delay
	}

	// Fallback to general DelayHistory() (e.g. populated by subscription's own url-test URL)
	hist := node.DelayHistory()
	for i := len(hist) - 1; i >= 0; i-- {
		if hist[i].Delay > 0 && hist[i].Delay < 65535 {
			return hist[i].Delay
		}
	}
	return 0
}

// GetProxiesJSON returns all proxy groups in the exact order defined in the user's YAML file.
func GetProxiesJSON() string {
	proxies := tunnel.ProxiesWithProviders()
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
			delays[nodeName] = readNodeDelay(proxies, nodeName, 0)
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

// SelectProxy changes the selected node inside a Selector proxy group and persists the selection.
func SelectProxy(groupName string, proxyName string) error {
	proxies := tunnel.ProxiesWithProviders()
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

	if err := selector.Set(proxyName); err != nil {
		return err
	}
	cachefile.Cache().SetSelected(groupName, proxyName)
	return nil
}

// UrlTest concurrently tests all leaf nodes inside a single group and returns nodeName -> delay(ms).
func UrlTest(groupName string, testURL string, timeoutMs int32) (string, error) {
	if testURL == "" {
		testURL = defaultTestURL
	}
	if timeoutMs <= 0 {
		timeoutMs = 3500
	}

	proxies := tunnel.ProxiesWithProviders()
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

	targets := make([]constant.Proxy, 0, len(parsed.All))
	seen := make(map[string]bool)
	for _, nodeName := range parsed.All {
		if seen[nodeName] {
			continue
		}
		node, exists := proxies[nodeName]
		if !exists || isBuiltinOrGroup(node) {
			continue
		}
		seen[nodeName] = true
		targets = append(targets, node)
	}

	return runBatchUrlTest(targets, testURL, timeoutMs)
}

// UrlTestAll deduplicates and tests every unique leaf proxy node across all groups once,
// so all groups refresh simultaneously without redundant handshakes.
func UrlTestAll(testURL string, timeoutMs int32) (string, error) {
	if testURL == "" {
		testURL = defaultTestURL
	}
	if timeoutMs <= 0 {
		timeoutMs = 3500
	}

	proxies := tunnel.ProxiesWithProviders()
	targets := make([]constant.Proxy, 0)
	seen := make(map[string]bool)

	for name, node := range proxies {
		if seen[name] || isBuiltinOrGroup(node) {
			continue
		}
		seen[name] = true
		targets = append(targets, node)
	}

	return runBatchUrlTest(targets, testURL, timeoutMs)
}

func runBatchUrlTest(targets []constant.Proxy, testURL string, timeoutMs int32) (string, error) {
	results := make(map[string]uint16, len(targets))
	var resMu sync.Mutex
	var wg sync.WaitGroup
	// Gentle concurrency (6) prevents mobile 5G / Reality SNI handshake congestion
	sem := make(chan struct{}, 6)

	for _, node := range targets {
		wg.Add(1)
		go func(n constant.Proxy) {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()
			ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutMs)*time.Millisecond)
			defer cancel()
			delay, err := n.URLTest(ctx, testURL, nil)
			resMu.Lock()
			if err != nil || delay >= 65535 {
				results[n.Name()] = 0
			} else {
				results[n.Name()] = delay
			}
			resMu.Unlock()
		}(node)
	}
	wg.Wait()

	data, err := json.Marshal(results)
	if err != nil {
		return "{}", err
	}
	return string(data), nil
}

// DiagnoseDomainJSON matches a domain against active mihomo rules, resolves the exact outbound node,
// and tests real connectivity + latency through that node.
func DiagnoseDomainJSON(rawDomain string, timeoutMs int32) string {
	domain := strings.TrimSpace(rawDomain)
	domain = strings.TrimPrefix(domain, "https://")
	domain = strings.TrimPrefix(domain, "http://")
	domain = strings.Split(domain, "/")[0]
	domain = strings.Split(domain, ":")[0]

	res := DiagResultDTO{Domain: domain}
	if domain == "" {
		res.Error = "请输入有效的域名"
		b, _ := json.Marshal(res)
		return string(b)
	}
	if timeoutMs <= 0 {
		timeoutMs = 3500
	}

	proxies := tunnel.ProxiesWithProviders()
	mode := tunnel.Mode()

	matchedRule := "MATCH"
	policyName := "DIRECT"

	switch mode {
	case tunnel.Direct:
		matchedRule = "模式: 直连 (DIRECT)"
		policyName = "DIRECT"
	case tunnel.Global:
		matchedRule = "模式: 全局 (GLOBAL)"
		policyName = "GLOBAL"
	default:
		metadata := &constant.Metadata{
			Host:    domain,
			DstPort: 443,
			NetWork: constant.TCP,
		}
		for _, r := range tunnel.Rules() {
			if ok, adapterName := r.Match(metadata); ok {
				if r.Payload() != "" {
					matchedRule = fmt.Sprintf("%s,%s", r.RuleType().String(), r.Payload())
				} else {
					matchedRule = r.RuleType().String()
				}
				policyName = adapterName
				break
			}
		}
	}

	finalNodeName := policyName
	visited := make(map[string]bool)
	for !visited[finalNodeName] {
		visited[finalNodeName] = true
		p, ok := proxies[finalNodeName]
		if !ok {
			break
		}
		rawBytes, err := json.Marshal(p)
		if err != nil {
			break
		}
		var parsed rawProxyJSON
		if err := json.Unmarshal(rawBytes, &parsed); err != nil || parsed.Now == "" {
			break
		}
		finalNodeName = parsed.Now
	}

	res.Rule = matchedRule
	res.Policy = policyName
	res.Node = finalNodeName

	targetProxy, ok := proxies[finalNodeName]
	if !ok {
		targetProxy = proxies[policyName]
	}
	if targetProxy == nil {
		res.Error = "未找到对应出站节点"
		b, _ := json.Marshal(res)
		return string(b)
	}

	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutMs)*time.Millisecond)
	defer cancel()
	testURL := "https://" + domain
	delay, err := targetProxy.URLTest(ctx, testURL, nil)
	if err != nil || delay >= 65535 {
		ctx2, cancel2 := context.WithTimeout(context.Background(), time.Duration(timeoutMs)*time.Millisecond)
		defer cancel2()
		delay2, err2 := targetProxy.URLTest(ctx2, "http://"+domain, nil)
		if err2 != nil || delay2 >= 65535 {
			res.Reachable = false
			if err != nil {
				res.Error = err.Error()
			} else {
				res.Error = "连接超时"
			}
		} else {
			res.Reachable = true
			res.DelayMs = int(delay2)
		}
	} else {
		res.Reachable = true
		res.DelayMs = int(delay)
	}

	b, _ := json.Marshal(res)
	return string(b)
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

func ensureConfigLoadedLocked(homeDir string, configPath string) error {
	if homeDir == "" {
		return fmt.Errorf("homeDir is empty")
	}
	if err := os.MkdirAll(homeDir, 0o755); err != nil {
		return fmt.Errorf("create homeDir: %w", err)
	}

	rawCfg, err := os.ReadFile(configPath)
	if err != nil {
		return fmt.Errorf("read config: %w", err)
	}

	sum := sha256.Sum256(rawCfg)
	cfgKey := fmt.Sprintf("%s|%v|%d|%s|%s", hex.EncodeToString(sum[:8]), allowLanCfg, lanPortCfg, lanUserCfg, lanPassCfg)

	if coreLoaded && loadedCfgKey == cfgKey {
		return nil
	}

	constant.SetHomeDir(homeDir)
	constant.SetConfig(configPath)

	patchedCfg, orderMap, err := patchAndroidConfig(rawCfg)
	if err != nil {
		return fmt.Errorf("patch config: %w", err)
	}
	groupOrder = orderMap

	if err := hub.Parse(patchedCfg); err != nil {
		return fmt.Errorf("mihomo parse/start failed: %w", err)
	}

	coreLoaded = true
	loadedCfgKey = cfgKey
	return nil
}

// patchAndroidConfig extracts the original YAML proxy-groups order, disables YAML-side TUN,
// ensures fast domestic bootstrap DNS, enables unified-delay, and applies LAN sharing settings.
func patchAndroidConfig(rawYAML []byte) ([]byte, map[string]int, error) {
	cfg := make(map[string]any)
	if err := yaml.Unmarshal(rawYAML, &cfg); err != nil {
		return nil, nil, fmt.Errorf("YAML 格式无效: %w", err)
	}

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

	delete(cfg, "tun")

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
	dnsMap["proxy-server-nameserver"] = []string{"223.5.5.5", "119.29.29.29"}
	if _, ok := dnsMap["direct-nameserver"]; !ok {
		dnsMap["direct-nameserver"] = []string{"223.5.5.5", "119.29.29.29"}
	}
	if _, ok := dnsMap["nameserver"]; !ok {
		dnsMap["nameserver"] = []string{"223.5.5.5", "119.29.29.29", "https://doh.pub/dns-query"}
	}
	cfg["dns"] = dnsMap

	cfg["geo-auto-update"] = false
	cfg["geodata-loader"] = "memconservative"
	cfg["unified-delay"] = true
	delete(cfg, "external-controller")

	// Always expose local loopback mixed-port so in-app Speedtest & subscription updates can traverse the proxy
	cfg["mixed-port"] = lanPortCfg
	if allowLanCfg {
		cfg["allow-lan"] = true
		cfg["bind-address"] = "*"
		if lanUserCfg != "" {
			cfg["authentication"] = []string{fmt.Sprintf("%s:%s", lanUserCfg, lanPassCfg)}
		} else {
			delete(cfg, "authentication")
		}
	} else {
		cfg["allow-lan"] = false
		cfg["bind-address"] = "127.0.0.1"
		delete(cfg, "authentication")
	}

	out, err := yaml.Marshal(cfg)
	if err != nil {
		return nil, nil, fmt.Errorf("marshal patched YAML: %w", err)
	}
	return out, orderMap, nil
}
