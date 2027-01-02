package core

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/netip"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/component/profile/cachefile"
	"github.com/metacubex/mihomo/component/resolver"
	"github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/constant/provider"
	"github.com/metacubex/mihomo/hub"
	LC "github.com/metacubex/mihomo/listener/config"
	"github.com/metacubex/mihomo/listener/sing_tun"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mihomo/tunnel/statistic"
	"gopkg.in/yaml.v3"
)

// Fast Anycast HTTP 204 test URL (same as sshclash) with independent HTTPS Google fallback
// so HY2 / VLESS nodes never fail if one CDN or plain HTTP port 80 is restricted.
const (
	defaultTestURL  = "http://cp.cloudflare.com/generate_204"
	fallbackTestURL = "https://www.gstatic.com/generate_204"
)

// SocketProtector is implemented by Android VpnService to protect outbound sockets from VPN loops.
type SocketProtector interface {
	Protect(fd int32) bool
}

var (
	mu                    sync.Mutex
	protectorMu           sync.RWMutex
	running               bool
	coreLoaded            bool
	usedOffline           bool
	loadedCfgKey          string
	lastPatchedCfg        []byte
	protector             SocketProtector
	tunListener           *sing_tun.Listener
	groupOrder            map[string]int
	proxyOrder            map[string]int
	allowLanCfg           bool
	lanPortCfg            int = 7890
	lanUserCfg            string
	lanPassCfg            string
	adBlockModeCfg        string = "off"
	lastHomeDir           string
	lastConfigPath        string
	updatingRuleProviders atomic.Bool
)

type LeafNodeDTO struct {
	Name     string `json:"name"`
	Type     string `json:"type"`
	Delay    uint16 `json:"delay"`
	Selected bool   `json:"selected"`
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

// SetAdBlockMode configures built-in ad-blocking ("off", "light", "strong") and hot-reloads
// the active mihomo ruleset immediately if VPN is currently running (without dropping TUN).
func SetAdBlockMode(mode string) error {
	normalized := strings.ToLower(strings.TrimSpace(mode))
	switch normalized {
	case "light", "strong":
	default:
		normalized = "off"
	}

	mu.Lock()
	defer mu.Unlock()
	if adBlockModeCfg == normalized {
		return nil
	}
	adBlockModeCfg = normalized

	if running && lastHomeDir != "" && lastConfigPath != "" {
		prevMode := tunnel.Mode()
		if err := ensureConfigLoadedLocked(lastHomeDir, lastConfigPath); err != nil {
			return err
		}
		tunnel.SetMode(prevMode)
		go refreshEmptyRuleProviders()
	}
	return nil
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

	// If offline latency testing ran before VPN started (without VpnService.protect),
	// force a clean re-parse so persistent QUIC/UDP transports (Hysteria2 / TUIC) recreate
	// their UDP sockets under the active socket protector instead of looping into TUN.
	if usedOffline {
		coreLoaded = false
		usedOffline = false
	}

	if err := ensureConfigLoadedLocked(homeDir, configPath); err != nil {
		return err
	}

	// Close any pre-VPN connections & reset DNS sockets opened during WarmUp or offline testing
	resetStaleConnectionsAndDNS()

	if tunFd > 0 {
		tunOpts := LC.Tun{
			Enable:              true,
			Stack:               constant.TunGvisor,
			DNSHijack:           []string{"any:53", "tcp://any:53"},
			AutoRoute:           false,
			AutoDetectInterface: false,
			MTU:                 1500,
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
	go refreshEmptyRuleProviders()
	return nil
}

// refreshEmptyRuleProviders fetches any remote HTTP rule-providers that failed to download
// during offline/China-5G WarmUp (Count() == 0), now that the VPN tunnel is active.
func refreshEmptyRuleProviders() {
	if !updatingRuleProviders.CompareAndSwap(false, true) {
		return
	}
	defer updatingRuleProviders.Store(false)

	time.Sleep(1200 * time.Millisecond)
	rps := tunnel.RuleProviders()
	var wg sync.WaitGroup
	sem := make(chan struct{}, 4)
	for _, rp := range rps {
		if rp.VehicleType() == provider.HTTP && rp.Count() == 0 {
			wg.Add(1)
			go func(p provider.RuleProvider) {
				defer wg.Done()
				sem <- struct{}{}
				defer func() { <-sem }()
				_ = p.Update()
			}(rp)
		}
	}
	wg.Wait()
}

func resetStaleConnectionsAndDNS() {
	statistic.DefaultManager.Range(func(c statistic.Tracker) bool {
		_ = c.Close()
		return true
	})
	if resolver.DefaultResolver != nil {
		resolver.DefaultResolver.ClearCache()
		resolver.DefaultResolver.ResetConnection()
	}
	if resolver.ProxyServerHostResolver != nil {
		resolver.ProxyServerHostResolver.ClearCache()
		resolver.ProxyServerHostResolver.ResetConnection()
	}
	if resolver.DirectHostResolver != nil {
		resolver.DirectHostResolver.ClearCache()
		resolver.DirectHostResolver.ResetConnection()
	}
}

// NotifyNetworkChanged closes stale connections, resets DNS resolvers, and re-binds persistent
// QUIC/UDP outbounds (Hysteria2 / TUIC) when Android switches WiFi <-> 5G.
func NotifyNetworkChanged() {
	resetStaleConnectionsAndDNS()

	// Re-apply cached patched config when running so Hysteria2 / TUIC QUIC clients
	// drop dead WiFi UDP sockets and re-dial cleanly over 5G (preserving current routing mode).
	mu.Lock()
	shouldReload := running && len(lastPatchedCfg) > 0
	cfgCopy := lastPatchedCfg
	mu.Unlock()
	if shouldReload {
		prevMode := tunnel.Mode()
		if err := hub.Parse(cfgCopy); err == nil {
			tunnel.SetMode(prevMode)
		}
	}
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

	for _, url := range []string{defaultTestURL, fallbackTestURL} {
		delay := node.LastDelayForTestUrl(url)
		if delay > 0 && delay < 65535 {
			return delay
		}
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

// resolveActiveLeaf follows nested group selections down to the actual physical leaf node.
func resolveActiveLeaf(proxies map[string]constant.Proxy, startName string) string {
	curr := startName
	visited := make(map[string]bool)
	for curr != "" && !visited[curr] {
		visited[curr] = true
		p, ok := proxies[curr]
		if !ok {
			break
		}
		if !isBuiltinOrGroup(p) {
			return curr
		}
		rawBytes, err := json.Marshal(p)
		if err != nil {
			break
		}
		var parsed rawProxyJSON
		if err := json.Unmarshal(rawBytes, &parsed); err != nil || parsed.Now == "" {
			break
		}
		curr = parsed.Now
	}
	return curr
}

// isPrimarySelectorName checks if a Selector group name looks like the main proxy selector
// (e.g. "🚀 节点选择", "✋ 手动选择", "Proxy") rather than a direct/domestic rule group.
func isPrimarySelectorName(name string) bool {
	lower := strings.ToLower(name)
	keywords := []string{"节点选择", "手动选择", "手动切换", "选择节点", "主节点", "proxy", "select"}
	for _, kw := range keywords {
		if strings.Contains(lower, kw) {
			return true
		}
	}
	return false
}

// GetAllNodesJSON returns a flat list of all physical leaf proxy nodes in YAML order,
// marking the currently active primary outbound node as selected.
func GetAllNodesJSON() string {
	proxies := tunnel.ProxiesWithProviders()

	mu.Lock()
	gOrder := groupOrder
	pOrder := proxyOrder
	mu.Unlock()

	// Determine the primary active leaf node (never falsely picking DIRECT/REJECT rule groups)
	activeLeaf := ""
	if tunnel.Mode() == tunnel.Global {
		activeLeaf = resolveActiveLeaf(proxies, "GLOBAL")
	} else {
		type orderedGroup struct {
			name string
			idx  int
			leaf string
		}
		ordered := make([]orderedGroup, 0)
		for name, p := range proxies {
			if name == "GLOBAL" || p.Type() != constant.Selector {
				continue
			}
			leaf := resolveActiveLeaf(proxies, name)
			// Skip rule groups currently pointing to DIRECT/REJECT/PASS
			if leafNode, ok := proxies[leaf]; !ok || isBuiltinOrGroup(leafNode) {
				continue
			}
			idx, ok := gOrder[name]
			if !ok {
				idx = 100000
			}
			ordered = append(ordered, orderedGroup{name: name, idx: idx, leaf: leaf})
		}
		sort.Slice(ordered, func(i, j int) bool {
			priI := isPrimarySelectorName(ordered[i].name)
			priJ := isPrimarySelectorName(ordered[j].name)
			if priI != priJ {
				return priI
			}
			if ordered[i].idx != ordered[j].idx {
				return ordered[i].idx < ordered[j].idx
			}
			return ordered[i].name < ordered[j].name
		})
		if len(ordered) > 0 {
			activeLeaf = ordered[0].leaf
		}
	}

	nodes := make([]LeafNodeDTO, 0)
	for name, p := range proxies {
		if isBuiltinOrGroup(p) {
			continue
		}
		nodes = append(nodes, LeafNodeDTO{
			Name:     name,
			Type:     p.Type().String(),
			Delay:    readNodeDelay(proxies, name, 0),
			Selected: name == activeLeaf,
		})
	}

	sort.Slice(nodes, func(i, j int) bool {
		idxI, okI := pOrder[nodes[i].Name]
		idxJ, okJ := pOrder[nodes[j].Name]
		if okI && okJ {
			return idxI < idxJ
		}
		if okI != okJ {
			return okI
		}
		return nodes[i].Name < nodes[j].Name
	})

	data, err := json.Marshal(nodes)
	if err != nil {
		return "[]"
	}
	return string(data)
}

// SelectMainNode selects a physical leaf node from the flat "All Nodes" page,
// automatically updating the primary Selector chain (and GLOBAL) so traffic routes through it immediately.
func SelectMainNode(nodeName string) error {
	proxies := tunnel.ProxiesWithProviders()
	if _, ok := proxies[nodeName]; !ok {
		return fmt.Errorf("未找到节点: %s", nodeName)
	}

	mu.Lock()
	gOrder := groupOrder
	mu.Unlock()

	type selInfo struct {
		name      string
		idx       int
		all       []string
		leafCount int
		sel       *outboundgroup.Selector
	}
	selectors := make([]selInfo, 0)
	for name, p := range proxies {
		if name == "GLOBAL" {
			continue
		}
		wrapper, ok := p.(*adapter.Proxy)
		if !ok {
			continue
		}
		sel, ok := wrapper.ProxyAdapter.(*outboundgroup.Selector)
		if !ok {
			continue
		}
		rawBytes, err := json.Marshal(p)
		if err != nil {
			continue
		}
		var parsed rawProxyJSON
		if err := json.Unmarshal(rawBytes, &parsed); err != nil {
			continue
		}
		leafCnt := 0
		for _, item := range parsed.All {
			if n, exists := proxies[item]; exists && !isBuiltinOrGroup(n) {
				leafCnt++
			}
		}
		idx, ok := gOrder[name]
		if !ok {
			idx = 100000
		}
		selectors = append(selectors, selInfo{
			name:      name,
			idx:       idx,
			all:       parsed.All,
			leafCount: leafCnt,
			sel:       sel,
		})
	}

	containsStr := func(list []string, target string) bool {
		for _, item := range list {
			if item == target {
				return true
			}
		}
		return false
	}

	// 1. Find the best Selector group directly containing nodeName:
	//    prefer primary selector names (e.g. "✋ 手动选择", "🚀 节点选择") and groups with the most physical nodes.
	candidates := make([]selInfo, 0)
	for _, s := range selectors {
		if containsStr(s.all, nodeName) {
			candidates = append(candidates, s)
		}
	}
	sort.Slice(candidates, func(i, j int) bool {
		priI := isPrimarySelectorName(candidates[i].name)
		priJ := isPrimarySelectorName(candidates[j].name)
		if priI != priJ {
			return priI
		}
		if candidates[i].leafCount != candidates[j].leafCount {
			return candidates[i].leafCount > candidates[j].leafCount
		}
		return candidates[i].idx < candidates[j].idx
	})

	updated := false
	if len(candidates) > 0 {
		matchedGroup := candidates[0]
		if err := matchedGroup.sel.Set(nodeName); err == nil {
			cachefile.Cache().SetSelected(matchedGroup.name, nodeName)
			updated = true
		}
		// Point any parent primary selector (e.g. "🚀 节点选择") that contains matchedGroup to matchedGroup
		for _, parent := range selectors {
			if parent.name == matchedGroup.name {
				continue
			}
			if isPrimarySelectorName(parent.name) && containsStr(parent.all, matchedGroup.name) {
				if err := parent.sel.Set(matchedGroup.name); err == nil {
					cachefile.Cache().SetSelected(parent.name, matchedGroup.name)
				}
			}
		}
	}

	// 2. Also update GLOBAL so Global mode uses the selected node too
	if gProxy, ok := proxies["GLOBAL"]; ok {
		if wrapper, ok := gProxy.(*adapter.Proxy); ok {
			if sel, ok := wrapper.ProxyAdapter.(*outboundgroup.Selector); ok {
				if err := sel.Set(nodeName); err == nil {
					cachefile.Cache().SetSelected("GLOBAL", nodeName)
					updated = true
				}
			}
		}
	}

	if !updated {
		return fmt.Errorf("当前配置没有可手动切换的策略组包含节点: %s", nodeName)
	}
	return nil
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

// collectLeafNodes recursively gathers unique physical leaf nodes from a list of node/group names.
func collectLeafNodes(
	proxies map[string]constant.Proxy,
	names []string,
	seenNodes map[string]bool,
	seenGroups map[string]bool,
	out *[]constant.Proxy,
	depth int,
) {
	if depth > 4 {
		return
	}
	for _, name := range names {
		node, exists := proxies[name]
		if !exists {
			continue
		}
		if !isBuiltinOrGroup(node) {
			if !seenNodes[name] {
				seenNodes[name] = true
				*out = append(*out, node)
			}
			continue
		}
		if seenGroups[name] {
			continue
		}
		seenGroups[name] = true
		rawBytes, err := json.Marshal(node)
		if err != nil {
			continue
		}
		var parsed rawProxyJSON
		if err := json.Unmarshal(rawBytes, &parsed); err == nil && len(parsed.All) > 0 {
			collectLeafNodes(proxies, parsed.All, seenNodes, seenGroups, out, depth+1)
		}
	}
}

// UrlTest concurrently tests all leaf nodes (including through nested groups) inside a single group.
func UrlTest(groupName string, testURL string, timeoutMs int32) (string, error) {
	if testURL == "" {
		testURL = defaultTestURL
	}
	if timeoutMs <= 0 {
		timeoutMs = 5000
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
	seenNodes := make(map[string]bool)
	seenGroups := map[string]bool{groupName: true}
	collectLeafNodes(proxies, parsed.All, seenNodes, seenGroups, &targets, 0)

	return runBatchUrlTest(targets, testURL, timeoutMs)
}

// UrlTestAll deduplicates and tests every unique leaf proxy node across all groups once,
// so all groups refresh simultaneously without redundant handshakes.
func UrlTestAll(testURL string, timeoutMs int32) (string, error) {
	if testURL == "" {
		testURL = defaultTestURL
	}
	if timeoutMs <= 0 {
		timeoutMs = 5000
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

func testSingleNode(n constant.Proxy, testURL string, timeoutMs int32) uint16 {
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutMs)*time.Millisecond)
	delay, err := n.URLTest(ctx, testURL, nil)
	cancel()
	if err == nil && delay > 0 && delay < 65535 {
		return delay
	}

	// Automatic single retry with fallback URL to eliminate cold-DNS / keep-alive EOF / gstatic rate-limit timeouts
	retryURL := fallbackTestURL
	if testURL == fallbackTestURL {
		retryURL = defaultTestURL
	}
	ctx2, cancel2 := context.WithTimeout(context.Background(), time.Duration(timeoutMs)*time.Millisecond)
	delay2, err2 := n.URLTest(ctx2, retryURL, nil)
	cancel2()
	if err2 == nil && delay2 > 0 && delay2 < 65535 {
		return delay2
	}
	return 0
}

func runBatchUrlTest(targets []constant.Proxy, testURL string, timeoutMs int32) (string, error) {
	mu.Lock()
	if !running {
		usedOffline = true
	}
	mu.Unlock()

	results := make(map[string]uint16, len(targets))
	var resMu sync.Mutex
	var wg sync.WaitGroup
	// Gentle concurrency (4) prevents mobile 5G / Reality / QUIC handshake congestion
	sem := make(chan struct{}, 4)

	for _, node := range targets {
		wg.Add(1)
		go func(n constant.Proxy) {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()
			delay := testSingleNode(n, testURL, timeoutMs)
			resMu.Lock()
			results[n.Name()] = delay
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
			if r.ShouldResolveIP() && !metadata.DstIP.IsValid() {
				resolveCtx, resolveCancel := context.WithTimeout(context.Background(), 2*time.Second)
				if ip, err := resolver.ResolveIP(resolveCtx, domain); err == nil && ip.IsValid() {
					metadata.DstIP = ip
				}
				resolveCancel()
			}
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
	cfgKey := fmt.Sprintf("%s|%v|%d|%s|%s|%s", hex.EncodeToString(sum[:8]), allowLanCfg, lanPortCfg, lanUserCfg, lanPassCfg, adBlockModeCfg)

	if coreLoaded && loadedCfgKey == cfgKey {
		return nil
	}

	constant.SetHomeDir(homeDir)
	constant.SetConfig(configPath)

	patchedCfg, gOrderMap, pOrderMap, err := patchAndroidConfig(rawCfg, homeDir)
	if err != nil {
		return fmt.Errorf("patch config: %w", err)
	}
	groupOrder = gOrderMap
	proxyOrder = pOrderMap

	if err := hub.Parse(patchedCfg); err != nil {
		return fmt.Errorf("mihomo parse/start failed: %w", err)
	}

	coreLoaded = true
	loadedCfgKey = cfgKey
	lastPatchedCfg = patchedCfg
	lastHomeDir = homeDir
	lastConfigPath = configPath
	return nil
}

// patchAndroidConfig extracts the original YAML proxy-groups & proxies order, disables YAML-side TUN,
// ensures fast domestic bootstrap DNS, injects optional ad-blocking rules, enables unified-delay, and applies LAN sharing settings.
func patchAndroidConfig(rawYAML []byte, homeDir string) ([]byte, map[string]int, map[string]int, error) {
	cfg := make(map[string]any)
	if err := yaml.Unmarshal(rawYAML, &cfg); err != nil {
		return nil, nil, nil, fmt.Errorf("YAML 格式无效: %w", err)
	}

	gOrderMap := make(map[string]int)
	if rawGroups, ok := cfg["proxy-groups"].([]any); ok {
		for idx, item := range rawGroups {
			if m, ok := item.(map[string]any); ok {
				if name, ok := m["name"].(string); ok && name != "" {
					gOrderMap[name] = idx
				}
				// Switch subscription url-test groups from gstatic to fast Cloudflare HTTP 204 (same as sshclash)
				if u, ok := m["url"].(string); ok && strings.Contains(u, "gstatic.com/generate_204") {
					m["url"] = defaultTestURL
				}
			}
		}
	}

	pOrderMap := make(map[string]int)
	if rawProxies, ok := cfg["proxies"].([]any); ok {
		for idx, item := range rawProxies {
			if m, ok := item.(map[string]any); ok {
				if name, ok := m["name"].(string); ok && name != "" {
					pOrderMap[name] = idx
				}
			}
		}
	}

	delete(cfg, "tun")

	// Replace DNS block completely (matching sshclash best practices) so subscription YAML's
	// foreign fallback/nameservers can never bypass rules and stall on China 5G.
	cfg["dns"] = map[string]any{
		"enable":        true,
		"ipv6":          false,
		"enhanced-mode": "fake-ip",
		"fake-ip-range": "198.18.0.1/16",
		"fake-ip-filter": []string{
			"*.lan",
			"*.local",
			"+.msftconnecttest.com",
			"+.msftncsi.com",
			"localhost.ptlogin2.qq.com",
			"time.*.com",
			"ntp.*.com",
			"+.stun.*.*",
			"+.stun.*.*.*",
		},
		"respect-rules":           true,
		"default-nameserver":      []string{"223.5.5.5", "119.29.29.29"},
		"proxy-server-nameserver": []string{"223.5.5.5", "119.29.29.29"},
		"direct-nameserver":       []string{"223.5.5.5", "119.29.29.29"},
		"nameserver":              []string{"https://1.1.1.1/dns-query", "https://8.8.8.8/dns-query"},
		"nameserver-policy": map[string]any{
			"geosite:cn,private": []string{"223.5.5.5", "119.29.29.29"},
		},
	}

	cfg["sniffer"] = map[string]any{
		"enable":        true,
		"parse-pure-ip": true,
		"sniff": map[string]any{
			"HTTP": map[string]any{"ports": []any{80, "8080-8880"}},
			"TLS":  map[string]any{"ports": []any{443, 8443}},
			"QUIC": map[string]any{"ports": []any{443, 8443}},
		},
	}

	cfg["geo-auto-update"] = false
	cfg["geodata-loader"] = "memconservative"
	cfg["unified-delay"] = true
	cfg["tcp-concurrent"] = false
	cfg["find-process-mode"] = "off"
	delete(cfg, "external-controller")

	// Inject optional built-in offline+auto-updating MRS ad-blocking rules using instant REJECT
	if adBlockModeCfg == "light" || adBlockModeCfg == "strong" {
		ruleProviders, _ := cfg["rule-providers"].(map[string]any)
		if ruleProviders == nil {
			ruleProviders = make(map[string]any)
		}
		prependRules := make([]any, 0, 2)

		if _, err := os.Stat(filepath.Join(homeDir, "ad_awavenue.mrs")); err == nil {
			ruleProviders["clash_ad_awavenue"] = map[string]any{
				"type":     "http",
				"behavior": "domain",
				"format":   "mrs",
				"url":      "https://raw.githubusercontent.com/TG-Twilight/AWAvenue-Ads-Rule/main/Filters/AWAvenue-Ads-Rule-Clash.mrs",
				"path":     "./ad_awavenue.mrs",
				"interval": 86400,
			}
			prependRules = append(prependRules, "RULE-SET,clash_ad_awavenue,REJECT")
		}

		if adBlockModeCfg == "strong" {
			if _, err := os.Stat(filepath.Join(homeDir, "ad_meta.mrs")); err == nil {
				ruleProviders["clash_ad_meta"] = map[string]any{
					"type":     "http",
					"behavior": "domain",
					"format":   "mrs",
					"url":      "https://raw.githubusercontent.com/MetaCubeX/meta-rules-dat/meta/geo/geosite/category-ads-all.mrs",
					"path":     "./ad_meta.mrs",
					"interval": 86400,
				}
				prependRules = append(prependRules, "RULE-SET,clash_ad_meta,REJECT")
			}
		}

		if len(prependRules) > 0 {
			cfg["rule-providers"] = ruleProviders
			existingRules, _ := cfg["rules"].([]any)
			merged := make([]any, 0, len(prependRules)+len(existingRules))
			merged = append(merged, prependRules...)
			merged = append(merged, existingRules...)
			cfg["rules"] = merged
		}
	}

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
		return nil, nil, nil, fmt.Errorf("marshal patched YAML: %w", err)
	}
	return out, gOrderMap, pOrderMap, nil
}
