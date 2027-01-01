package main

// Sky bridge: the command surface the Android app ("Sky") drives.
//
// Every subcommand writes JSON lines to stdout, one object per line, always
// with an "event" key. Human-readable progress goes to stderr. The app owns all
// UI and policy; this side owns WARP, subscriptions and the mihomo core.
//
// Design rule (user requirement, strict): Sky NEVER switches node or endpoint
// on its own. A session runs on exactly the node/endpoint the user picked. If
// it stops working, the bridge reports it (event "unavailable") and, when the
// app asked for it, tears the session down (event "disconnected"). There is no
// repair, no rotation, no fallback candidate, no url-test group.

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"github.com/xhwarp/warp-client/internal/cache"
	skycore "github.com/xhwarp/warp-client/internal/core"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
)

// subscriptionUA is what subscription fetches identify as. Many providers
// decide the response format from it; a Clash-family UA gets Clash YAML.
var subscriptionUA = "warp-client/1.0 (+subscription)"

var skyOutMu sync.Mutex

// skyEndpointMeta is the scanned record of the endpoint a WARP session runs on,
// used to fill country/colo when the exit probe cannot.
var skyEndpointMeta cachedEndpoint

func skyEmit(event string, kv map[string]any) {
	if kv == nil {
		kv = map[string]any{}
	}
	kv["event"] = event
	kv["ts"] = time.Now().Unix()
	data, err := json.Marshal(kv)
	if err != nil {
		return
	}
	skyOutMu.Lock()
	os.Stdout.Write(append(data, '\n'))
	skyOutMu.Unlock()
}

func skyLog(s string) { skyEmit("log", map[string]any{"msg": s}) }

func skyFail(err error) int {
	skyEmit("error", map[string]any{"msg": err.Error()})
	return 1
}

// skySpec is the session the app asks for. It is written by the app to a file
// and passed with -spec, so node fields never travel on a command line.
type skySpec struct {
	Mode      string     `json:"mode"`          // "warp" | "sub"
	Proto     string     `json:"proto"`         // warp: awg | wg | masque | masque-h2
	Endpoint  string     `json:"endpoint"`      // warp: the endpoint the user picked
	Node      ProxySpec  `json:"node"`          // sub: the node the user picked
	Via       *ProxySpec `json:"via,omitempty"` // sub: optional front node the picked node dials through
	ProxyMode string     `json:"proxy_mode"`
	DNS       string     `json:"dns"`
	MTU       int        `json:"mtu"`
	MixedPort int        `json:"mixed_port"`
	APIPort   int        `json:"api_port"`
	// FailAction: "notify" keeps the session up and only reports; "disconnect"
	// tears it down after FailLimit consecutive failed checks.
	FailAction    string `json:"fail_action"`
	FailLimit     int    `json:"fail_limit"`
	CheckInterval int    `json:"check_interval"` // seconds between data-plane checks
	IPInterval    int    `json:"ip_interval"`    // seconds between exit-IP checks
	// IPChangeAction: "notify" or "disconnect" when the exit IP moves.
	IPChangeAction string `json:"ip_change_action"`
	CorePath       string `json:"core_path"`
	FDSocket       string `json:"fd_socket"` // abstract unix socket the app serves the TUN fd on
	NoTun          bool   `json:"no_tun"`    // test mode: mixed port only
	// WarpV6 carries IPv6 through WARP (dual-stack). Off: IPv6 destinations are
	// refused at once so apps fall back to IPv4 instead of leaking or hanging.
	WarpV6 bool `json:"warp_v6"`
	// VPNGate, when set in WARP mode, is the one relay the user pinned as the
	// final exit (WARP -> VPN Gate). Never replaced automatically.
	VPNGate *vpnGateNode `json:"vpngate,omitempty"`
}

func runSky(args []string) int {
	connectStage = func(s string) { skyLog(s) }
	// The app closes our stdout when it stops a session; a write after that
	// must not kill the process before it has stopped the core.
	signal.Ignore(syscall.SIGPIPE)
	if len(args) == 0 {
		return skyFail(errors.New("sky: missing subcommand"))
	}
	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()
	sub, rest := args[0], args[1:]
	switch sub {
	case "version":
		skyEmit("version", map[string]any{"version": resolveVersion()})
		return 0
	case "register":
		return skyRegister(ctx, rest)
	case "scan":
		return skyScan(ctx, rest)
	case "endpoints":
		return skyEndpoints(rest)
	case "sub-fetch":
		return skySubFetch(ctx, rest)
	case "ping":
		return skyPing(ctx, rest)
	case "vpngate":
		return skyVPNGate(ctx, rest)
	case "vpngate-test":
		return skyVPNGateTest(ctx, rest)
	case "run":
		return skyRun(ctx, rest)
	case "clear-cache":
		return skyClearCache(rest)
	case "delay":
		return skyDelay(ctx, rest)
	case "node-check":
		return skyNodeCheck(ctx, rest)
	case "node-export":
		return skyNodeExport(rest)
	case "wg-key":
		return skyWGKey(rest)
	}
	return skyFail(fmt.Errorf("sky: unknown subcommand %q", sub))
}

// skyOptions builds connect options exactly the way the CLI does (flag
// defaults, then settings), so the WARP engine sees what it expects.
func skyOptions(proto string) (options, error) {
	cmd := lookupCommand("connect")
	if cmd == nil {
		return options{}, errors.New("connect command missing")
	}
	var o options
	fs := flag.NewFlagSet("sky", flag.ContinueOnError)
	fs.SetOutput(io.Discard)
	cmd.setup(fs, &o)
	if proto == "" {
		proto = protoAWG
	}
	if err := fs.Parse([]string{"-p", proto}); err != nil {
		return o, err
	}
	applyCommonFlags(fs, &o)
	s := defaultSettings()
	s.Proto = proto
	s.AutoRepair = false
	s.apply(&o)
	o.proto = proto
	o.noGuard = true
	o.noProxy = true
	if p, err := accountPath(); err == nil {
		o.accountPath = p
	}
	return o, nil
}

func skyRegister(ctx context.Context, args []string) int {
	fs := flag.NewFlagSet("register", flag.ContinueOnError)
	fresh := fs.Bool("fresh", false, "")
	viaNode := fs.String("via-node", "", "")
	corePath := fs.String("core", "", "")
	if err := fs.Parse(args); err != nil {
		return skyFail(err)
	}
	o, err := skyOptions(protoAWG)
	if err != nil {
		return skyFail(err)
	}
	o.freshAccount = *fresh
	if *viaNode != "" {
		// Register through one of the user's own subscription nodes: on a
		// network where the Cloudflare API and the relay are both blocked this
		// is the only way to get a first account.
		stop, proxyURL, err := skyStartCarrier(ctx, *viaNode, *corePath)
		if err != nil {
			return skyFail(err)
		}
		defer stop()
		o.proxy = proxyURL
		o.relay = relayOff
		skyLog("通过订阅节点注册 WARP 账号…")
	}
	if err := ensureAccount(ctx, o); err != nil {
		return skyFail(err)
	}
	skyEmit("registered", nil)
	return 0
}

// skyStartCarrier starts a throwaway mihomo that routes everything through one
// node, and returns its local HTTP proxy URL.
func skyStartCarrier(ctx context.Context, nodeFile, corePath string) (func(), string, error) {
	data, err := os.ReadFile(nodeFile)
	if err != nil {
		return nil, "", err
	}
	var node ProxySpec
	if err := json.Unmarshal(data, &node); err != nil {
		return nil, "", err
	}
	if node.Name == "" || corePath == "" {
		return nil, "", errors.New("缺少节点或核心路径")
	}
	mixed, err := freeTCPPort()
	if err != nil {
		return nil, "", err
	}
	api, err := freeTCPPort()
	if err != nil {
		return nil, "", err
	}
	var b strings.Builder
	fmt.Fprintf(&b, "mixed-port: %d\nallow-lan: false\nbind-address: 127.0.0.1\n", mixed)
	fmt.Fprintf(&b, "external-controller: 127.0.0.1:%d\n", api)
	b.WriteString("mode: rule\nlog-level: warning\nipv6: false\n")
	b.WriteString("dns:\n  enable: true\n  ipv6: false\n  nameserver:\n    - 223.5.5.5\n    - 119.29.29.29\n    - 1.1.1.1\n")
	b.WriteString("  proxy-server-nameserver:\n    - 223.5.5.5\n    - 119.29.29.29\n    - 1.1.1.1\n    - 8.8.8.8\n")
	b.WriteString("proxies:\n")
	writeProxySpecs(&b, []ProxySpec{node})
	// Rule targets are bare names: a quoted name becomes part of the target and
	// matches nothing, which makes the core refuse the whole config.
	fmt.Fprintf(&b, "rules:\n  - MATCH,%s\n", node.Name)
	home, err := appDir()
	if err != nil {
		return nil, "", err
	}
	work := filepath.Join(home, "sky-carrier")
	if err := os.MkdirAll(work, 0o755); err != nil {
		return nil, "", err
	}
	cfgPath := filepath.Join(work, "config.yaml")
	if err := os.WriteFile(cfgPath, []byte(b.String()), 0o600); err != nil {
		return nil, "", err
	}
	cctx, cancel := context.WithCancel(context.Background())
	cmd := exec.CommandContext(cctx, corePath, "-d", work, "-f", cfgPath)
	var coreOut strings.Builder
	cmd.Stdout = &skyTail{b: &coreOut}
	cmd.Stderr = cmd.Stdout
	if err := cmd.Start(); err != nil {
		cancel()
		return nil, "", fmt.Errorf("启动核心失败: %w", err)
	}
	done := make(chan error, 1)
	go func() { done <- cmd.Wait() }()
	stop := func() {
		_ = cmd.Process.Signal(syscall.SIGTERM)
		select {
		case <-done:
		case <-time.After(2 * time.Second):
			cancel()
		}
	}
	if err := skyWaitPort(ctx, mixed, 15*time.Second, done); err != nil {
		stop()
		return nil, "", fmt.Errorf("%v；核心输出：%s", err, skyLastLines(coreOut.String(), 3))
	}
	if !skyQuickCheck(mixed) {
		stop()
		return nil, "", fmt.Errorf("节点 %s 无法连通，换一个节点再试", node.Name)
	}
	return stop, fmt.Sprintf("http://127.0.0.1:%d", mixed), nil
}

func skyEndpointJSON(list []cachedEndpoint) []map[string]any {
	out := []map[string]any{}
	for _, ce := range list {
		if !ce.Working || ce.Endpoint == "" {
			continue
		}
		out = append(out, map[string]any{
			"endpoint": ce.Endpoint,
			"country":  ce.Country,
			"colo":     ce.Colo,
			"city":     ce.NodeCity,
			"iso":      ce.NodeISO,
			"ping_ms":  ce.EpPingMS,
			"tun_ms":   ce.TunPingMS,
			"loss":     ce.Loss,
			"speed":    ce.Speed,
		})
	}
	return out
}

func skyScan(ctx context.Context, args []string) int {
	fs := flag.NewFlagSet("scan", flag.ContinueOnError)
	proto := fs.String("p", protoAWG, "")
	if err := fs.Parse(args); err != nil {
		return skyFail(err)
	}
	if err := skyCheckProto(*proto); err != nil {
		return skyFail(err)
	}
	o, err := skyOptions(*proto)
	if err != nil {
		return skyFail(err)
	}
	o.scanNow = true
	results, _, err := runCachedScan(ctx, o)
	if err != nil {
		return skyFail(err)
	}
	skyEmit("endpoints", map[string]any{"proto": *proto, "endpoints": skyEndpointJSON(results)})
	return 0
}

// skyEndpoints prints the cached scan for a protocol without scanning.
func skyEndpoints(args []string) int {
	fs := flag.NewFlagSet("endpoints", flag.ContinueOnError)
	proto := fs.String("p", protoAWG, "")
	if err := fs.Parse(args); err != nil {
		return skyFail(err)
	}
	o, err := skyOptions(*proto)
	if err != nil {
		return skyFail(err)
	}
	cs, ok := cachedScanFor(scanKeyFor(o), scanFamilyV6())
	if !ok {
		skyEmit("endpoints", map[string]any{"proto": *proto, "endpoints": []any{}})
		return 0
	}
	skyEmit("endpoints", map[string]any{"proto": *proto, "endpoints": skyEndpointJSON(cs.Results), "at": cs.At.Unix()})
	return 0
}

func skyCheckProto(p string) error {
	switch p {
	case protoAWG, protoWG, protoMASQUE, "masque-h2":
		return nil
	}
	return fmt.Errorf("Sky 暂不支持协议 %q（支持 awg / wg / masque / masque-h2）", p)
}

func skySubFetch(ctx context.Context, args []string) int {
	fs := flag.NewFlagSet("sub-fetch", flag.ContinueOnError)
	u := fs.String("url", "", "")
	ua := fs.String("ua", "clash.meta", "")
	file := fs.String("file", "", "")
	proxy := fs.String("proxy", "", "")
	viaNode := fs.String("via-node", "", "")
	corePath := fs.String("core", "", "")
	name := fs.String("name", "", "")
	oUser := fs.String("ovpn-user", "", "")
	oPass := fs.String("ovpn-pass", "", "")
	if err := fs.Parse(args); err != nil {
		return skyFail(err)
	}
	subNodeName, ovpnUser, ovpnPass = strings.TrimSpace(*name), *oUser, *oPass
	isURL := strings.HasPrefix(strings.ToLower(*u), "http://") || strings.HasPrefix(strings.ToLower(*u), "https://")
	if isURL && *viaNode != "" {
		skyLog("经节点获取订阅…")
		stop, px, err := skyStartCarrier(ctx, *viaNode, *corePath)
		if err != nil {
			return skyFail(err)
		}
		defer stop()
		subFetchProxy = px
	} else if isURL && *proxy != "" {
		subFetchProxy = *proxy
	}
	var raw []byte
	var err error
	switch {
	case *file != "":
		raw, err = os.ReadFile(*file)
	case isURL:
		if strings.TrimSpace(*ua) != "" {
			subscriptionUA = *ua
		}
		raw, err = FetchSubscription(ctx, *u, defaultFetchTimeout)
	case *u != "":
		// A single node URI or a pasted block of them.
		raw = []byte(*u)
	default:
		err = errors.New("没有提供订阅链接或文件")
	}
	if err != nil {
		return skyFail(err)
	}
	parsed, err := ParseSubscription(raw)
	if err != nil {
		return skyFail(err)
	}
	nodes := []ProxySpec{}
	used := map[string]bool{}
	for _, p := range parsed.Proxies {
		if used[p.Name] {
			continue
		}
		used[p.Name] = true
		if p.CC == "" {
			p.CC = countryFromName(p.Name)
		}
		nodes = append(nodes, p)
	}
	if len(nodes) == 0 {
		return skyFail(errors.New("没有可用的节点（类型不受支持或内容为空）"))
	}
	skyEmit("nodes", map[string]any{"nodes": nodes, "count": len(nodes), "skipped": parsed.Skipped})
	return 0
}

// skyPing measures TCP connect time to each node's server:port. It never
// touches a core and never picks anything: it only reports numbers.
func skyPing(ctx context.Context, args []string) int {
	fs := flag.NewFlagSet("ping", flag.ContinueOnError)
	file := fs.String("nodes", "", "")
	if err := fs.Parse(args); err != nil {
		return skyFail(err)
	}
	data, err := os.ReadFile(*file)
	if err != nil {
		return skyFail(err)
	}
	var nodes []ProxySpec
	if err := json.Unmarshal(data, &nodes); err != nil {
		return skyFail(err)
	}
	sem := make(chan struct{}, 16)
	var wg sync.WaitGroup
	var mu sync.Mutex
	out := map[string]int64{}
	for _, n := range nodes {
		host := toStr(n.Fields["server"])
		port := toStr(n.Fields["port"])
		name := n.Name
		if host == "" || port == "" {
			out[name] = -1
			continue
		}
		wg.Add(1)
		go func() {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()
			start := time.Now()
			d := net.Dialer{Timeout: 4 * time.Second}
			c, err := d.DialContext(ctx, "tcp", net.JoinHostPort(host, port))
			ms := int64(-1)
			if err == nil {
				ms = time.Since(start).Milliseconds()
				if ms == 0 {
					ms = 1
				}
				c.Close()
			}
			mu.Lock()
			out[name] = ms
			mu.Unlock()
		}()
	}
	wg.Wait()
	skyEmit("ping", map[string]any{"result": out})
	return 0
}

func skyRenderConfig(ctx context.Context, sp skySpec) ([]byte, options, error) {
	proto := sp.Proto
	if sp.Mode == "sub" {
		proto = protoAWG
	}
	o, err := skyOptions(proto)
	if err != nil {
		return nil, o, err
	}
	if sp.ProxyMode != "" {
		o.proxyMode = sp.ProxyMode
	}
	if sp.DNS != "" {
		o.dns = sp.DNS
	}
	if sp.MTU > 0 {
		o.mtu = sp.MTU
	}
	if sp.WarpV6 && sp.VPNGate == nil {
		o.family = famBoth
	} else {
		o.family = famV4
	}
	o.mixedPort = sp.MixedPort
	o.apiPort = sp.APIPort
	if o.mixedPort == 0 {
		o.mixedPort = 17890
	}
	if o.apiPort == 0 {
		o.apiPort = 17891
	}
	o.allowLan = false
	o.tunMode = !sp.NoTun
	if !sp.NoTun {
		o.androidTunFD = 3 // first ExtraFiles entry in the core process
	}
	switch sp.Mode {
	case "sub":
		if sp.Node.Name == "" || sp.Node.Type == "" {
			return nil, o, errors.New("没有选择节点")
		}
		o.connMode = "subscription"
		if isV6OnlyWG(sp.Node) || (sp.Via != nil && isV6OnlyWG(*sp.Via)) {
			o.coreIPv6 = true
		}
		if sp.Node.Front != "" && (sp.Via == nil || sp.Via.Name == "") {
			return nil, o, fmt.Errorf("该节点在订阅里需要经「%s」中转，请先在首页选择前置节点", sp.Node.Front)
		}
		if sp.Node.Type == "openvpn" {
			// Same keepalive/handshake budget the VPN Gate exit gets: without a
			// handshake-timeout the handshake shares the 5s dial deadline and a
			// slow server never links.
			n := sp.Node
			n.Fields = map[string]any{}
			for k, v := range sp.Node.Fields {
				n.Fields[k] = v
			}
			for k, v := range map[string]any{"handshake-timeout": openvpnHandshakeTimeout, "ping": openvpnPingInterval, "ping-restart": openvpnPingRestart} {
				if _, ok := n.Fields[k]; !ok {
					n.Fields[k] = v
				}
			}
			sp.Node = n
		}
		if sp.Node.Type == "wireguard" {
			if _, ok := sp.Node.Fields["mtu"]; !ok {
				// Phone links often cannot carry the 1408-byte default; an
				// oversize datagram shows up as "read: message too long".
				n := sp.Node
				n.Fields = map[string]any{}
				for k, v := range sp.Node.Fields {
					n.Fields[k] = v
				}
				n.Fields["mtu"] = 1280
				sp.Node = n
			}
		}
		if sp.VPNGate != nil && isV6OnlyWG(sp.Node) {
			return nil, o, errors.New("纯 IPv6 节点无法接 VPN Gate 出口（VPN Gate 只有 IPv4 地址），请把出口改回「节点直出」")
		}
		o.customProxies = []ProxySpec{sp.Node}
		o.activeProxy = sp.Node.Name
		if sp.Via != nil && sp.Via.Name != "" && sp.Via.Name != sp.Node.Name {
			// Chain: the picked node is dialed through the front node the user
			// chose (e.g. OpenVPN nodes that a direct mainland link resets).
			n := sp.Node
			n.Fields = map[string]any{}
			for k, v := range sp.Node.Fields {
				n.Fields[k] = v
			}
			n.Fields["dialer-proxy"] = sp.Via.Name
			o.customProxies = []ProxySpec{n, *sp.Via}
		}
		if sp.VPNGate != nil {
			if sp.VPNGate.Profile == "" {
				return nil, o, errors.New("VPN Gate 节点缺少配置，请刷新列表后重新选择")
			}
			o.openvpnMode = true
			o.openvpnNode = sp.VPNGate
		}
		cfg, err := renderSubscriptionConfig(o)
		return cfg, o, err
	case "warp", "":
		if err := skyCheckProto(proto); err != nil {
			return nil, o, err
		}
		if sp.Endpoint == "" {
			return nil, o, errors.New("没有选择端点：请先扫描并选择一个端点")
		}
		if err := ensureAccount(ctx, o); err != nil {
			return nil, o, fmt.Errorf("account: %w", err)
		}
		cs, ok := cachedScanFor(scanKeyFor(o), scanFamilyV6())
		if !ok {
			return nil, o, errors.New("端点缓存已过期，请重新扫描后再选择")
		}
		ce, ok := pickForced(cs.Results, sp.Endpoint)
		if !ok {
			return nil, o, fmt.Errorf("端点 %s 不在扫描结果中，请重新扫描", sp.Endpoint)
		}
		skyEndpointMeta = ce
		if sp.VPNGate != nil {
			if sp.VPNGate.Profile == "" {
				return nil, o, errors.New("VPN Gate 节点缺少配置，请刷新列表后重新选择")
			}
			o.openvpnMode = true
			o.openvpnNode = sp.VPNGate
			o.openvpnNodePin = sp.VPNGate.id()
		}
		cfg, err := renderClientConfig(o, ce, mustParseProto(proto))
		return cfg, o, err
	}
	return nil, o, fmt.Errorf("未知模式 %q", sp.Mode)
}

func skyRun(ctx context.Context, args []string) int {
	fs := flag.NewFlagSet("run", flag.ContinueOnError)
	specPath := fs.String("spec", "", "")
	if err := fs.Parse(args); err != nil {
		return skyFail(err)
	}
	data, err := os.ReadFile(*specPath)
	if err != nil {
		return skyFail(err)
	}
	var sp skySpec
	if err := json.Unmarshal(data, &sp); err != nil {
		return skyFail(err)
	}
	if sp.FailLimit <= 0 {
		sp.FailLimit = 3
	}
	if sp.CheckInterval <= 0 {
		sp.CheckInterval = 10
	}
	if sp.IPInterval <= 0 {
		sp.IPInterval = 30
	}
	if sp.CorePath == "" {
		return skyFail(errors.New("缺少 mihomo 核心路径"))
	}

	skyEmit("state", map[string]any{"state": "preparing"})
	cfg, o, err := skyRenderConfig(ctx, sp)
	if err != nil {
		return skyFail(err)
	}
	if o.family != famBoth {
		// The VpnService captures IPv6 too (so it cannot leak around the
		// tunnel); refuse it immediately so apps fall back to IPv4.
		cfg = []byte(strings.Replace(string(cfg), "\nrules:\n", "\nrules:\n  - IP-CIDR6,::/0,REJECT,no-resolve\n", 1))
	}
	// Fake-IP addresses (198.18.0.0/15) cached by apps from another proxy app
	// (FlClash etc.) can never be mapped back to a name here; refuse them at once
	// so the app re-resolves instead of hanging on a dead dial.
	cfg = []byte(strings.Replace(string(cfg), "\nrules:\n", "\nrules:\n  - IP-CIDR,198.18.0.0/15,REJECT,no-resolve\n  - IP-CIDR6,fdfe:dcba:9876::/48,REJECT,no-resolve\n", 1))
	// A core from the previous session can still hold the resolver port for a
	// moment after it was told to quit; take a free one instead of colliding.
	if port := skyFreeLocalPort(); port > 0 {
		cfg = []byte(strings.ReplaceAll(string(cfg), "127.0.0.1:1053", "127.0.0.1:"+strconv.Itoa(port)))
	}
	home, err := appDir()
	if err != nil {
		return skyFail(err)
	}
	work := filepath.Join(home, "sky-core")
	if err := os.MkdirAll(work, 0o755); err != nil {
		return skyFail(err)
	}
	if err := os.WriteFile(filepath.Join(work, "config.yaml"), cfg, 0o600); err != nil {
		return skyFail(err)
	}

	var extra []*os.File
	if !sp.NoTun {
		skyEmit("state", map[string]any{"state": "waiting_tun"})
		f, err := receiveTunFD(sp.FDSocket)
		if err != nil {
			return skyFail(err)
		}
		extra = append(extra, f)
	}

	if n := skyKillStaleCores(sp.CorePath, work); n > 0 {
		skyEmit("log", map[string]any{"msg": fmt.Sprintf("清理了 %d 个残留核心进程", n)})
	}
	coreCtx, coreCancel := context.WithCancel(context.Background())
	defer coreCancel()
	cmd := exec.CommandContext(coreCtx, sp.CorePath, "-d", work, "-f", filepath.Join(work, "config.yaml"))
	skyPrepareCore(cmd)
	cmd.ExtraFiles = extra
	stdout, _ := cmd.StdoutPipe()
	cmd.Stderr = cmd.Stdout
	skyEmit("state", map[string]any{"state": "starting_core"})
	if err := skyStartCore(cmd); err != nil {
		return skyFail(fmt.Errorf("启动核心失败: %w", err))
	}
	for _, f := range extra {
		f.Close() // the core holds its own copy now
	}
	coreDone := make(chan error, 1)
	tunFailed := make(chan string, 1)
	authFailed := make(chan string, 1)
	go func() {
		sc := bufio.NewScanner(stdout)
		sc.Buffer(make([]byte, 64*1024), 1024*1024)
		lim := &skyLogLimiter{}
		for sc.Scan() {
			line := sc.Text()
			if vpnAuthFailure(line) != "" {
				select {
				case authFailed <- line:
				default:
				}
			}
			if strings.Contains(line, "Start TUN listening error") {
				select {
				case tunFailed <- line:
				default:
				}
			}
			if strings.Contains(line, "level=error") || strings.Contains(line, "level=fatal") || strings.Contains(line, "level=warn") {
				if lim.allow(line) {
					skyEmit("core_log", map[string]any{"msg": line})
				}
			}
		}
		coreDone <- cmd.Wait()
	}()
	stopCore := func() {
		if cmd.Process != nil {
			_ = cmd.Process.Signal(syscall.SIGTERM)
			select {
			case <-coreDone:
			case <-time.After(3 * time.Second):
				coreCancel()
			}
		}
	}

	if err := skyWaitPort(ctx, o.mixedPort, 15*time.Second, coreDone); err != nil {
		stopCore()
		return skyFail(err)
	}
	skyEmit("state", map[string]any{"state": "verifying"})
	if !sp.NoTun {
		select {
		case line := <-tunFailed:
			stopCore()
			return skyFail(fmt.Errorf("核心无法接管 VPN 接口（TUN 启动失败）：%s", line))
		case <-time.After(1500 * time.Millisecond):
		}
	}
	if sp.VPNGate == nil && sp.Mode == "sub" && sp.Node.Type == "openvpn" {
		skyEmit("log", map[string]any{"msg": "等待 OpenVPN 节点握手（最长 60 秒，被拒会自动重试同一节点）…"})
		if err := skyWaitOpenVPN(ctx, o.apiPort, sp.Node.Name, 60*time.Second, authFailed, coreDone); err != nil {
			stopCore()
			skyEmit("unavailable", map[string]any{"reason": err.Error(), "first": true})
			skyEmit("disconnected", map[string]any{"reason": "首次验证失败，未连接"})
			return 3
		}
	}
	if sp.VPNGate != nil {
		// An OpenVPN relay through WARP needs 5-30s to link. Wait for the real
		// handshake before the first data-plane check, and stop at once on a
		// definitive AUTH_FAILED. The relay is never swapped for another one.
		skyEmit("log", map[string]any{"msg": "等待 VPN Gate 中继握手（最长 60 秒，被拒会自动重试同一中继）…"})
		if err := skyWaitOpenVPN(ctx, o.apiPort, mihomoOpenVPNName, 60*time.Second, authFailed, coreDone); err != nil {
			stopCore()
			skyEmit("unavailable", map[string]any{"reason": err.Error(), "first": true})
			skyEmit("disconnected", map[string]any{"reason": "首次验证失败，未连接"})
			return 3
		}
	}
	st, err := skyTrace(o.mixedPort)
	if err != nil && sp.VPNGate != nil {
		time.Sleep(time.Second)
		st, err = skyTrace(o.mixedPort)
	}
	if err != nil {
		st, err = fetchSessionProbe(o.mixedPort, o.ipFamily())
	}
	// UDP-handshake nodes (WireGuard, Hysteria, TUIC…) can need a few seconds
	// for their first handshake; keep checking the SAME node for a while
	// before calling the connect failed. Nothing is ever swapped.
	for deadline := time.Now().Add(20 * time.Second); err != nil && sp.Mode == "sub" && time.Now().Before(deadline); {
		select {
		case <-coreDone:
			deadline = time.Now()
			continue
		case <-time.After(2 * time.Second):
		}
		if st, err = skyTrace(o.mixedPort); err != nil {
			st, err = fetchSessionProbe(o.mixedPort, o.ipFamily())
		}
	}
	if err != nil {
		stopCore()
		skyEmit("unavailable", map[string]any{"reason": "节点无法连通：" + err.Error(), "fails": 1})
		skyEmit("disconnected", map[string]any{"reason": "首次验证失败，未连接"})
		return 3
	}
	label := sp.Endpoint
	if sp.Mode == "sub" {
		label = sp.Node.Name
		if sp.VPNGate != nil {
			label += " → VPN Gate " + sp.VPNGate.CountryShort + " " + sp.VPNGate.IP
		}
	} else if sp.VPNGate != nil {
		label = sp.Endpoint + " → VPN Gate " + sp.VPNGate.CountryShort + " " + sp.VPNGate.IP
		st.Country = sp.VPNGate.CountryShort
	}
	baseIP := st.ExitIP
	if st.Country == "" {
		st.Country = skyEndpointMeta.Country
	}
	if st.Colo == "" {
		st.Colo = skyEndpointMeta.Colo
	}
	if sp.Mode != "sub" && sp.VPNGate == nil && skyEndpointMeta.NodeISO != "" {
		st.Country = skyEndpointMeta.NodeISO
	}
	if sp.Mode == "sub" && st.Country == "" {
		st.Country = sp.Node.CC
	}
	skyEmit("connected", map[string]any{
		"node": label, "mode": sp.Mode, "proto": sp.Proto,
		"ip": st.ExitIP, "ipv6": st.ExitIPv6, "country": st.Country, "colo": st.Colo,
		"latency_ms": st.LatencyMS,
	})

	checkT := time.NewTicker(time.Duration(sp.CheckInterval) * time.Second)
	ipT := time.NewTicker(time.Duration(sp.IPInterval) * time.Second)
	trafT := time.NewTicker(2 * time.Second)
	defer checkT.Stop()
	defer ipT.Stop()
	defer trafT.Stop()
	fails := 0
	alerted := false
	for {
		select {
		case <-ctx.Done():
			stopCore()
			skyEmit("disconnected", map[string]any{"reason": "用户断开"})
			return 0
		case err := <-coreDone:
			msg := "核心已退出"
			if err != nil {
				msg += "：" + err.Error()
			}
			skyEmit("unavailable", map[string]any{"reason": msg, "fails": fails})
			skyEmit("disconnected", map[string]any{"reason": msg})
			return 4
		case <-trafT.C:
			if up, down, ok := skyTraffic(o.apiPort); ok {
				skyEmit("traffic", map[string]any{"up": up, "down": down})
			}
		case <-checkT.C:
			start := time.Now()
			ok := skyQuickCheck(o.mixedPort)
			if ok {
				if alerted {
					skyEmit("recovered", map[string]any{"node": label})
				}
				fails, alerted = 0, false
				skyEmit("health", map[string]any{"ok": true, "rtt_ms": time.Since(start).Milliseconds()})
				continue
			}
			fails++
			skyEmit("health", map[string]any{"ok": false, "fails": fails})
			if fails >= sp.FailLimit && !alerted {
				alerted = true
				skyEmit("unavailable", map[string]any{"reason": fmt.Sprintf("节点 %s 连续 %d 次检测失败", label, fails), "fails": fails})
				if sp.FailAction == "disconnect" {
					stopCore()
					skyEmit("disconnected", map[string]any{"reason": "节点不可用，已按设置自动断开"})
					return 3
				}
			}
		case <-ipT.C:
			if fails > 0 {
				continue
			}
			cur, err := skyTrace(o.mixedPort)
			if err != nil || cur.ExitIP == "" || baseIP == "" || cur.ExitIP == baseIP {
				if baseIP == "" && err == nil {
					baseIP = cur.ExitIP
				}
				continue
			}
			// Confirm with a second read before alerting: one odd answer is
			// not a moved exit.
			time.Sleep(2 * time.Second)
			again, err := skyTrace(o.mixedPort)
			if err != nil || again.ExitIP != cur.ExitIP {
				continue
			}
			skyEmit("ip_changed", map[string]any{"old": baseIP, "new": cur.ExitIP, "country": cur.Country, "colo": cur.Colo})
			if sp.IPChangeAction == "disconnect" {
				stopCore()
				skyEmit("disconnected", map[string]any{"reason": "出口 IP 发生变化，已按设置自动断开"})
				return 5
			}
			baseIP = cur.ExitIP
		}
	}
}

func skyWaitPort(ctx context.Context, port int, timeout time.Duration, done <-chan error) error {
	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		select {
		case err := <-done:
			return fmt.Errorf("核心启动后立即退出: %v", err)
		case <-ctx.Done():
			return ctx.Err()
		default:
		}
		c, err := net.DialTimeout("tcp", "127.0.0.1:"+strconv.Itoa(port), 300*time.Millisecond)
		if err == nil {
			c.Close()
			return nil
		}
		time.Sleep(200 * time.Millisecond)
	}
	return errors.New("核心启动超时")
}

// skyQuickCheck is one HTTP round trip through the session.
func skyQuickCheck(mixedPort int) bool {
	client := newProxyHTTPClient(mixedPort, 8*time.Second)
	for _, u := range []string{"https://www.gstatic.com/generate_204", "https://cp.cloudflare.com/generate_204"} {
		resp, err := client.Get(u)
		if err == nil {
			io.Copy(io.Discard, io.LimitReader(resp.Body, 4096))
			resp.Body.Close()
			if resp.StatusCode < 500 {
				return true
			}
		}
	}
	return false
}

func skyTraffic(apiPort int) (int64, int64, bool) {
	c := http.Client{Timeout: 1500 * time.Millisecond}
	resp, err := c.Get(fmt.Sprintf("http://127.0.0.1:%d/connections", apiPort))
	if err != nil {
		return 0, 0, false
	}
	defer resp.Body.Close()
	var v struct {
		UploadTotal   int64 `json:"uploadTotal"`
		DownloadTotal int64 `json:"downloadTotal"`
	}
	if json.NewDecoder(resp.Body).Decode(&v) != nil {
		return 0, 0, false
	}
	return v.UploadTotal, v.DownloadTotal, true
}

// skyTrace reads the exit through ONE fixed source (Cloudflare's trace), so the
// exit-IP watch compares like with like: mixing IP-echo services made a WARP
// session look like it moved when two services simply saw different egress.
func skyTrace(mixedPort int) (clientState, error) {
	client := newProxyHTTPClient(mixedPort, 8*time.Second)
	resp, err := client.Get("https://www.cloudflare.com/cdn-cgi/trace")
	if err != nil {
		return clientState{}, err
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(io.LimitReader(resp.Body, 8192))
	if err != nil {
		return clientState{}, err
	}
	st := clientState{ExitIP: traceField(string(body), "ip"), Country: traceField(string(body), "loc"), Colo: traceField(string(body), "colo")}
	if st.ExitIP == "" {
		return st, errors.New("trace 无 ip 字段")
	}
	return st, nil
}

// skyTail keeps the last few KB a child process printed.
type skyTail struct {
	mu sync.Mutex
	b  *strings.Builder
}

func (t *skyTail) Write(p []byte) (int, error) {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.b.Write(p)
	if t.b.Len() > 8192 {
		s := t.b.String()
		t.b.Reset()
		t.b.WriteString(s[len(s)-4096:])
	}
	return len(p), nil
}

func skyLastLines(s string, n int) string {
	lines := strings.Split(strings.TrimSpace(s), "\n")
	if len(lines) > n {
		lines = lines[len(lines)-n:]
	}
	return strings.Join(lines, " | ")
}

// skyLogLimiter keeps a flood of near-identical core warnings (one per retried
// connection) from drowning the log: at most 6 lines per 10 s, and a summary of
// how many were dropped.
type skyLogLimiter struct {
	windowStart time.Time
	n, dropped  int
}

func (l *skyLogLimiter) allow(string) bool {
	now := time.Now()
	if now.Sub(l.windowStart) > 10*time.Second {
		if l.dropped > 0 {
			skyEmit("core_log", map[string]any{"msg": fmt.Sprintf("（省略了 %d 条相似的核心日志）", l.dropped)})
		}
		l.windowStart, l.n, l.dropped = now, 0, 0
	}
	if l.n < 6 {
		l.n++
		return true
	}
	l.dropped++
	return false
}

// skyVPNGate lists VPN Gate relays. It only lists: choosing one is the user's.
func skyVPNGate(ctx context.Context, args []string) int {
	fs := flag.NewFlagSet("vpngate", flag.ContinueOnError)
	proto := fs.String("p", protoAWG, "")
	refresh := fs.Bool("refresh", false, "")
	if err := fs.Parse(args); err != nil {
		return skyFail(err)
	}
	o, err := skyOptions(*proto)
	if err != nil {
		return skyFail(err)
	}
	var results []cachedEndpoint
	if cs, ok := cachedScanFor(scanKeyFor(o), scanFamilyV6()); ok {
		results = cs.Results
		// The WARP fallback fetch needs the device identity loaded.
		if err := ensureAccount(ctx, o); err != nil {
			results = nil
		}
	}
	nodes, err := vpnGateNodesFor(ctx, results, mustParseProto(*proto), *refresh)
	if err != nil {
		return skyFail(fmt.Errorf("获取 VPN Gate 列表失败：%w", err))
	}
	mctx, cancel := context.WithTimeout(ctx, 12*time.Second)
	measureVPNGateLatency(mctx, nodes)
	cancel()
	type row struct {
		vpnGateNode
		ID        string `json:"id"`
		Transport string `json:"transport"`
		Latency   int64  `json:"latency_ms"`
	}
	out := make([]row, 0, len(nodes))
	for _, n := range nodes {
		if n.Profile == "" {
			continue
		}
		out = append(out, row{vpnGateNode: n, ID: n.id(), Transport: n.transport(), Latency: n.LatencyMS})
	}
	skyEmit("vpngate", map[string]any{"nodes": out, "count": len(out)})
	return 0
}

func skyWaitOpenVPN(ctx context.Context, apiPort int, proxyName string, window time.Duration, auth <-chan string, coreDone <-chan error) error {
	// Volunteer OpenVPN servers often refuse the first handshake (AUTH_FAILED
	// or a reset) and accept the next one; measured on the user's subscription,
	// most residential relays failed round 1 and passed round 2 or 3. So a
	// refusal is not final: keep re-dialing the SAME server until the window
	// closes. Nothing here ever tries another server.
	deadline := time.Now().Add(window)
	start := time.Now()
	authSeen := 0
	type res struct {
		ms  int
		err error
	}
	drain := func() {
		for {
			select {
			case <-auth:
				authSeen++
			default:
				return
			}
		}
	}
	for time.Now().Before(deadline) {
		remain := time.Until(deadline)
		if remain > 20*time.Second {
			remain = 20 * time.Second
		}
		ch := make(chan res, 1)
		go func(t time.Duration) {
			ms, err := proxyDelayMS(ctx, apiPort, proxyName, t)
			ch <- res{ms, err}
		}(remain)
		select {
		case <-ctx.Done():
			return ctx.Err()
		case err := <-coreDone:
			return fmt.Errorf("核心意外退出: %v", err)
		case r := <-ch:
			drain()
			if r.err == nil && r.ms > 0 {
				skyEmit("log", map[string]any{"msg": fmt.Sprintf("握手完成（%ds，延迟 %dms）", int(time.Since(start).Seconds()), r.ms)})
				return nil
			}
		}
		time.Sleep(1500 * time.Millisecond)
		drain()
	}
	if authSeen > 0 {
		return fmt.Errorf("服务器 %s 内一直拒绝认证（AUTH_FAILED），请手动换一个节点", window)
	}
	return fmt.Errorf("%s 内未完成握手（节点可能已下线或被干扰）", window)
}

// skyVPNGateTest measures relays with a real OpenVPN handshake + download
// through the chosen WARP endpoint. It only reports; it never picks one.
func skyVPNGateTest(ctx context.Context, args []string) int {
	fs := flag.NewFlagSet("vpngate-test", flag.ContinueOnError)
	proto := fs.String("p", protoAWG, "")
	endpoint := fs.String("endpoint", "", "")
	core := fs.String("core", "", "")
	ids := fs.String("ids", "", "comma separated relay ids")
	conc := fs.Int("c", 5, "")
	nodeFile := fs.String("node", "", "subscription node (ProxySpec JSON) used as the carrier")
	if err := fs.Parse(args); err != nil {
		return skyFail(err)
	}
	if *core == "" || (*endpoint == "" && *nodeFile == "") {
		return skyFail(errors.New("请先选择 WARP 入口端点或订阅节点"))
	}
	o, err := skyOptions(*proto)
	if err != nil {
		return skyFail(err)
	}
	var subNode *ProxySpec
	ce := cachedEndpoint{Endpoint: *endpoint}
	if *nodeFile != "" {
		data, err := os.ReadFile(*nodeFile)
		if err != nil {
			return skyFail(err)
		}
		var n ProxySpec
		if err := json.Unmarshal(data, &n); err != nil || n.Name == "" {
			return skyFail(errors.New("订阅节点无效"))
		}
		subNode = &n
		o.customProxies = []ProxySpec{n}
		o.activeProxy = n.Name
	} else {
		if err := ensureAccount(ctx, o); err != nil {
			return skyFail(err)
		}
		if cs, ok := cachedScanFor(scanKeyFor(o), scanFamilyV6()); ok {
			if f, ok := pickForced(cs.Results, *endpoint); ok {
				ce = f
			}
		}
	}
	nodes, _ := loadVPNGateCache()
	want := map[string]bool{}
	for _, id := range strings.Split(*ids, ",") {
		if id = strings.TrimSpace(id); id != "" {
			want[id] = true
		}
	}
	byID := map[string]vpnGateNode{}
	var pn []ProbeNode
	for _, n := range nodes {
		if n.Profile == "" || (len(want) > 0 && !want[n.id()]) {
			continue
		}
		byID[n.id()] = n
		pn = append(pn, ProbeNode{ID: n.id(), Region: n.CountryShort, Server: n.IP, Port: n.Port, Proto: n.Proto, Profile: n.Profile})
	}
	if len(pn) == 0 {
		return skyFail(errors.New("没有可测的中继，请先刷新列表"))
	}
	home, _ := appDir()
	cfg := DefaultProbeConfig()
	cfg.CoreBin = *core
	cfg.WorkDir = filepath.Join(home, "sky-probe")
	_ = os.RemoveAll(cfg.WorkDir)
	cfg.Concurrency = *conc
	cfg.SkipReachCheck = true
	cfg.BytesPerNode = 256 << 10
	run := mustParseProto(*proto)
	cfg.Render = func(id string) ([]byte, error) {
		n, ok := byID[id]
		if !ok {
			return nil, fmt.Errorf("找不到中继 %s", id)
		}
		prof, err := parseOVPNProfile(n.Profile)
		if err != nil {
			return nil, err
		}
		if subNode != nil {
			return probeSubscriptionExitConfig(o, prof, cfg.MixedPort, cfg.APIPort)
		}
		return probeCarrierExitConfig(o, ce, run, prof, cfg.MixedPort, cfg.APIPort)
	}
	// Batch mode (upstream 1.1.80): one core carries every relay through the
	// same front, instead of one core per relay. Much lighter on a phone.
	// Falls back to the per-relay path when the front cannot be rendered.
	if os.Getenv("SKY_PROBE_SINGLE") == "" {
		var frontYAML, frontName string
		if subNode != nil {
			var fb strings.Builder
			writeProxySpecs(&fb, []ProxySpec{*subNode})
			frontYAML, frontName = fb.String(), subNode.Name
		} else if ce.Endpoint != "" {
			if base, err := mihomoProxy(o, "WARP", ce.Endpoint, run, o.mtu, nil); err == nil {
				var wb strings.Builder
				writeYAML(&wb, base, "  ", "- ")
				frontYAML, frontName = wb.String(), "WARP"
			}
		}
		if frontYAML != "" {
			cfg.BuildBatchYAML = func(batch []ProbeNode, mixedPort, apiPort int) ([]byte, string, map[string]int, error) {
				raw, nameMap, err := buildOpenVPNBatchYAML(frontYAML, frontName, batch, mixedPort, apiPort)
				return raw, frontName, nameMap, err
			}
		}
	}
	cfg.Progress = func(done, total int, cur string) {
		skyEmit("progress", map[string]any{"done": done, "total": total, "current": cur})
	}
	out := RunOpenVPNProbe(ctx, cfg, pn)
	if cfg.BuildBatchYAML != nil && ctx.Err() == nil {
		// VPN Gate relays often refuse a first handshake and accept the next;
		// the batch pass is one shot, so retry its failures one core each.
		var again []ProbeNode
		pos := map[string]int{}
		for i, r := range out {
			if r.Err != nil || r.HandshakeMS <= 0 {
				pos[r.NodeID] = i
			}
		}
		for _, n := range pn {
			if _, ok := pos[n.ID]; ok {
				again = append(again, n)
			}
		}
		if len(again) > 0 {
			skyLog(fmt.Sprintf("批量测试 %d 个可用，重试其余 %d 个…", len(out)-len(again), len(again)))
			cfg.BuildBatchYAML = nil
			for _, r := range RunOpenVPNProbe(ctx, cfg, again) {
				if i, ok := pos[r.NodeID]; ok && r.Err == nil && r.HandshakeMS > 0 {
					out[i] = r
				}
			}
		}
	}
	_ = os.RemoveAll(cfg.WorkDir)
	rows := make([]map[string]any, 0, len(out))
	ok := 0
	for _, r := range out {
		m := map[string]any{"id": r.NodeID, "ms": r.HandshakeMS, "bps": r.Bps, "stage": r.Stage}
		if r.Err != nil && !r.HandshakeOnly {
			e := r.Err.Error()
			if vpnAuthFailure(e) != "" {
				e = "AUTH_FAILED"
			}
			m["err"] = e
		} else if r.HandshakeMS > 0 {
			ok++
		}
		rows = append(rows, m)
	}
	skyEmit("vpngate_test", map[string]any{"results": rows, "ok": ok, "total": len(rows)})
	return 0
}

// skyFreeLocalPort returns a loopback port free for both TCP and UDP, or 0.
func skyFreeLocalPort() int {
	for i := 0; i < 20; i++ {
		l, err := net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			return 0
		}
		port := l.Addr().(*net.TCPAddr).Port
		u, err := net.ListenPacket("udp", "127.0.0.1:"+strconv.Itoa(port))
		l.Close()
		if err == nil {
			u.Close()
			return port
		}
	}
	return 0
}

// skyClearCache drops stale node caches so the next update fetches fresh data.
// It never touches the WARP account or the user's choices.
//
//	-what warp     scan results (all protocols, or -p one)
//	-what vpngate  the cached VPN Gate relay list
//	-what core     mihomo cache.db files (stale fake-ip / selection state)
func skyClearCache(args []string) int {
	fs := flag.NewFlagSet("clear-cache", flag.ContinueOnError)
	what := fs.String("what", "", "")
	proto := fs.String("p", "", "")
	if err := fs.Parse(args); err != nil {
		return skyFail(err)
	}
	removed := 0
	switch *what {
	case "warp":
		protos := []string{protoAWG, "wg", "masque", "masque-h2"}
		if *proto != "" {
			protos = []string{*proto}
		}
		store, err := cache.Open(cache.Options{TTL: scanTTL})
		if err != nil {
			return skyFail(err)
		}
		for _, p := range protos {
			o, err := skyOptions(p)
			if err != nil {
				continue
			}
			for _, v6 := range []bool{false, true} {
				if err := store.Delete(scanCacheKey(scanKeyFor(o), v6)); err == nil {
					removed++
				}
			}
		}
	case "vpngate":
		p, err := vpnGateCachePath()
		if err != nil {
			return skyFail(err)
		}
		if os.Remove(p) == nil {
			removed++
		}
	case "core":
		home, err := appDir()
		if err != nil {
			return skyFail(err)
		}
		ents, _ := os.ReadDir(home)
		for _, e := range ents {
			if !e.IsDir() || !strings.HasPrefix(e.Name(), "sky") {
				continue
			}
			if os.Remove(filepath.Join(home, e.Name(), "cache.db")) == nil {
				removed++
			}
		}
	default:
		return skyFail(fmt.Errorf("clear-cache: unknown -what %q", *what))
	}
	skyEmit("cleared", map[string]any{"what": *what, "removed": removed})
	return 0
}

// skyDelay measures every node with a real handshake through a throwaway core
// (mihomo's group delay API), so UDP protocols (Hysteria, TUIC, WireGuard,
// MASQUE…) get a real number instead of a TCP connect that can never succeed.
// Nodes the subscription chains (front) go through -via when given. It only
// reports numbers; nothing is selected.
func skyDelay(ctx context.Context, args []string) int {
	fs := flag.NewFlagSet("delay", flag.ContinueOnError)
	file := fs.String("nodes", "", "")
	corePath := fs.String("core", "", "")
	viaFile := fs.String("via", "", "")
	timeout := fs.Int("timeout", 5000, "")
	testURL := fs.String("url", "http://www.gstatic.com/generate_204", "")
	conc := fs.Int("c", 8, "")
	if err := fs.Parse(args); err != nil {
		return skyFail(err)
	}
	data, err := os.ReadFile(*file)
	if err != nil {
		return skyFail(err)
	}
	var nodes []ProxySpec
	if err := json.Unmarshal(data, &nodes); err != nil {
		return skyFail(err)
	}
	var via *ProxySpec
	if *viaFile != "" {
		if b, err := os.ReadFile(*viaFile); err == nil {
			var v ProxySpec
			if json.Unmarshal(b, &v) == nil && v.Name != "" {
				via = &v
			}
		}
	}
	out := map[string]int64{}
	var list []ProxySpec
	names := map[string]bool{}
	for _, n := range nodes {
		if n.Name == "" || names[n.Name] {
			continue
		}
		names[n.Name] = true
		out[n.Name] = -1
		if n.Front != "" {
			if via == nil {
				continue // needs a front node the user has not chosen
			}
			c := n
			c.Fields = map[string]any{}
			for k, v := range n.Fields {
				c.Fields[k] = v
			}
			c.Fields["dialer-proxy"] = via.Name
			n = c
		}
		list = append(list, n)
	}
	if via != nil && !names[via.Name] {
		v := *via
		v.Front = ""
		list = append([]ProxySpec{v}, list...)
	}
	if len(list) == 0 {
		skyEmit("ping", map[string]any{"result": out})
		return 0
	}
	var api int
	var stop func()
	for attempt := 0; ; attempt++ {
		var coreOut string
		var bad int
		api, stop, coreOut, err = skyDelayCore(ctx, *corePath, list)
		if err == nil {
			break
		}
		// One malformed node makes mihomo refuse the whole file ("proxy N: …").
		// Drop it, mark it failed, and start again without it.
		if m := skyProxyIdxRe.FindStringSubmatch(coreOut); m != nil && attempt < 20 {
			bad, _ = strconv.Atoi(m[1])
			if bad >= 0 && bad < len(list) {
				skyLog(fmt.Sprintf("节点「%s」配置无效，已跳过：%s", list[bad].Name, skyLastLines(coreOut, 1)))
				list = append(list[:bad:bad], list[bad+1:]...)
				if len(list) == 0 {
					skyEmit("ping", map[string]any{"result": out})
					return 0
				}
				continue
			}
		}
		return skyFail(err)
	}
	defer stop()
	skyLog(fmt.Sprintf("真实握手测试 %d 个节点…", len(list)))
	// A handful at a time: dozens of WireGuard/WARP handshakes fired at once
	// from one address get dropped, which made healthy nodes look dead.
	res := skyDelayAll(ctx, api, list, *testURL, time.Duration(*timeout)*time.Millisecond, *conc)
	for name, ms := range res {
		if _, ok := out[name]; ok && ms > 0 {
			out[name] = ms
		}
	}
	skyEmit("ping", map[string]any{"result": out})
	return 0
}

var skyProxyIdxRe = regexp.MustCompile(`proxy (\d+): `)

// skyDelayCore starts a core holding list in one select group and returns its
// API port. On failure the core's output is returned for diagnosis.
func skyDelayCore(ctx context.Context, corePath string, list []ProxySpec) (int, func(), string, error) {
	mixed, err := freeTCPPort()
	if err != nil {
		return 0, nil, "", err
	}
	api, err := freeTCPPort()
	if err != nil {
		return 0, nil, "", err
	}
	var b strings.Builder
	fmt.Fprintf(&b, "mixed-port: %d\nallow-lan: false\nbind-address: 127.0.0.1\n", mixed)
	fmt.Fprintf(&b, "external-controller: 127.0.0.1:%d\n", api)
	v6 := false
	for _, n := range list {
		v6 = v6 || isV6OnlyWG(n)
	}
	fmt.Fprintf(&b, "mode: rule\nlog-level: warning\nipv6: %t\n", v6)
	b.WriteString("dns:\n  enable: true\n  ipv6: false\n  nameserver:\n    - 223.5.5.5\n    - 119.29.29.29\n    - 1.1.1.1\n")
	b.WriteString("  proxy-server-nameserver:\n    - 223.5.5.5\n    - 119.29.29.29\n    - 1.1.1.1\n    - 8.8.8.8\n")
	b.WriteString("proxies:\n")
	writeProxySpecs(&b, list)
	b.WriteString("proxy-groups:\n  - name: SKY-DELAY\n    type: select\n    proxies:\n")
	for _, n := range list {
		fmt.Fprintf(&b, "      - %q\n", n.Name)
	}
	b.WriteString("rules:\n  - MATCH,DIRECT\n")
	home, err := appDir()
	if err != nil {
		return 0, nil, "", err
	}
	work := filepath.Join(home, "sky-delay")
	if err := os.MkdirAll(work, 0o755); err != nil {
		return 0, nil, "", err
	}
	cfgPath := filepath.Join(work, "config.yaml")
	if err := os.WriteFile(cfgPath, []byte(b.String()), 0o600); err != nil {
		return 0, nil, "", err
	}
	cctx, cancel := context.WithCancel(context.Background())
	cmd := exec.CommandContext(cctx, corePath, "-d", work, "-f", cfgPath)
	var coreOut strings.Builder
	cmd.Stdout = &skyTail{b: &coreOut}
	cmd.Stderr = cmd.Stdout
	if err := cmd.Start(); err != nil {
		cancel()
		return 0, nil, "", fmt.Errorf("启动核心失败: %w", err)
	}
	done := make(chan error, 1)
	go func() { done <- cmd.Wait() }()
	stop := func() {
		_ = cmd.Process.Signal(syscall.SIGTERM)
		select {
		case <-done:
		case <-time.After(2 * time.Second):
			cancel()
		}
	}
	if err := skyWaitPort(ctx, api, 20*time.Second, done); err != nil {
		stop()
		return 0, nil, coreOut.String(), fmt.Errorf("%v；核心输出：%s", err, skyLastLines(coreOut.String(), 2))
	}
	return api, stop, "", nil
}

// skyDelayAll runs /proxies/{name}/delay for every node, conc at a time, and
// retries a failed node once (first handshakes are often dropped).
func skyDelayAll(ctx context.Context, api int, list []ProxySpec, testURL string, timeout time.Duration, conc int) map[string]int64 {
	if conc <= 0 {
		conc = 8
	}
	out := map[string]int64{}
	var mu sync.Mutex
	sem := make(chan struct{}, conc)
	var wg sync.WaitGroup
	total, done := len(list), 0
	for _, n := range list {
		name := n.Name
		wg.Add(1)
		go func() {
			defer wg.Done()
			sem <- struct{}{}
			defer func() { <-sem }()
			ms := int64(-1)
			for try := 0; try < 2 && ms < 0; try++ {
				if v, err := skycore.ProxyDelayDur(api, name, testURL, timeout); err == nil && v > 0 {
					ms = v
				}
			}
			mu.Lock()
			out[name] = ms
			done++
			skyEmit("progress", map[string]any{"done": done, "total": total})
			mu.Unlock()
		}()
	}
	wg.Wait()
	return out
}

// isV6OnlyWG reports a WireGuard node whose tunnel only has an IPv6 address
// (IPv6 tunnel brokers, NAT64/DNS64 services). Its targets must resolve to
// AAAA inside the tunnel, which the core refuses while its ipv6 switch is off.
func isV6OnlyWG(n ProxySpec) bool {
	return n.Type == "wireguard" && toStr(n.Fields["ip"]) == "" && toStr(n.Fields["ipv6"]) != ""
}
