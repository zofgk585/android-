package main

// Sky node tools: check / normalize an edited node, export it (share link,
// Clash YAML, WireGuard .conf), and WireGuard key helpers.

import (
	"context"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"net"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"time"

	"golang.org/x/crypto/curve25519"
	"gopkg.in/yaml.v3"
)

// skyNodeCheck reads a node (JSON from -node, or Clash YAML from -yaml),
// passes it through the import whitelist, and has the core parse it.
// It prints {"event":"node","node":{...}} with the cleaned node.
func skyNodeCheck(ctx context.Context, args []string) int {
	fs := flag.NewFlagSet("node-check", flag.ContinueOnError)
	nodeFile := fs.String("node", "", "")
	yamlFile := fs.String("yaml", "", "")
	corePath := fs.String("core", "", "")
	if err := fs.Parse(args); err != nil {
		return skyFail(err)
	}
	var m map[string]any
	switch {
	case *yamlFile != "":
		b, err := os.ReadFile(*yamlFile)
		if err != nil {
			return skyFail(err)
		}
		var any1 any
		if err := yaml.Unmarshal(b, &any1); err != nil {
			return skyFail(fmt.Errorf("YAML 格式错误：%v", err))
		}
		if l, ok := any1.([]any); ok && len(l) > 0 {
			any1 = l[0]
		}
		if top, ok := toMap(any1); ok {
			if px, ok := top["proxies"].([]any); ok && len(px) > 0 {
				any1 = px[0]
			}
		}
		mm, ok := toMap(any1)
		if !ok {
			return skyFail(errors.New("YAML 里没有节点"))
		}
		m = mm
	case *nodeFile != "":
		b, err := os.ReadFile(*nodeFile)
		if err != nil {
			return skyFail(err)
		}
		var sp ProxySpec
		if err := json.Unmarshal(b, &sp); err != nil {
			return skyFail(err)
		}
		m = map[string]any{"name": sp.Name, "type": sp.Type}
		for k, v := range sp.Fields {
			m[k] = v
		}
	default:
		return skyFail(errors.New("没有节点"))
	}
	sp := specFromMap(m)
	sp.Front = "" // the editor never changes the chain; the app keeps it
	if !supportedTypes[sp.Type] {
		return skyFail(fmt.Errorf("不支持的节点类型「%s」", sp.Type))
	}
	if toStr(sp.Fields["server"]) == "" && sp.Type != "wireguard" {
		return skyFail(errors.New("缺少服务器地址"))
	}
	if sp.Name == "" {
		sp.Name = toStr(sp.Fields["server"])
	}
	if *corePath != "" {
		if err := skyCoreTest(ctx, *corePath, sp); err != nil {
			return skyFail(err)
		}
	}
	skyEmit("node", map[string]any{"node": sp})
	return 0
}

// skyCoreTest has the core parse a one-node config (mihomo -t).
func skyCoreTest(ctx context.Context, corePath string, sp ProxySpec) error {
	home, err := appDir()
	if err != nil {
		return err
	}
	work := filepath.Join(home, "sky-check")
	if err := os.MkdirAll(work, 0o755); err != nil {
		return err
	}
	var b strings.Builder
	b.WriteString("mode: rule\nlog-level: error\nproxies:\n")
	sp2 := sp
	sp2.Name = "check"
	writeProxySpecs(&b, []ProxySpec{sp2})
	b.WriteString("rules:\n  - MATCH,check\n")
	cfg := filepath.Join(work, "config.yaml")
	if err := os.WriteFile(cfg, []byte(b.String()), 0o600); err != nil {
		return err
	}
	cctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	out, err := exec.CommandContext(cctx, corePath, "-t", "-d", work, "-f", cfg).CombinedOutput()
	if err != nil {
		msg := skyLastLines(string(out), 1)
		for _, l := range strings.Split(string(out), "\n") {
			if strings.Contains(l, "level=error") || strings.Contains(l, "level=fatal") {
				msg = l
			}
		}
		if i := strings.Index(msg, "msg=\""); i >= 0 {
			msg = strings.TrimSuffix(msg[i+5:], "\"")
		}
		msg = strings.TrimPrefix(msg, "Parse config error: ")
		msg = strings.TrimPrefix(msg, "proxy 0: ")
		return fmt.Errorf("配置无效：%s", msg)
	}
	return nil
}

// skyNodeExport prints {"event":"export","text":..,"format":..}.
// -format link | yaml | wgconf (auto picks link, then wgconf, then yaml).
func skyNodeExport(args []string) int {
	fs := flag.NewFlagSet("node-export", flag.ContinueOnError)
	nodeFile := fs.String("node", "", "")
	format := fs.String("format", "auto", "")
	if err := fs.Parse(args); err != nil {
		return skyFail(err)
	}
	b, err := os.ReadFile(*nodeFile)
	if err != nil {
		return skyFail(err)
	}
	var sp ProxySpec
	if err := json.Unmarshal(b, &sp); err != nil {
		return skyFail(err)
	}
	f := *format
	var text string
	switch f {
	case "yaml":
		text = nodeYAML(sp)
	case "wgconf":
		text, err = nodeWGConf(sp)
	case "link":
		text, err = nodeLink(sp)
	default:
		if text, err = nodeLink(sp); err == nil {
			f = "link"
		} else if text, err = nodeWGConf(sp); err == nil {
			f = "wgconf"
		} else {
			text, err, f = nodeYAML(sp), nil, "yaml"
		}
	}
	if err != nil {
		return skyFail(err)
	}
	skyEmit("export", map[string]any{"format": f, "text": text})
	return 0
}

func nodeYAML(sp ProxySpec) string {
	var b strings.Builder
	b.WriteString("proxies:\n")
	writeProxySpecs(&b, []ProxySpec{sp})
	return b.String()
}

func fs2(f map[string]any, k string) string { return toStr(f[k]) }

func hostPort(f map[string]any) string {
	return net.JoinHostPort(fs2(f, "server"), fs2(f, "port"))
}

func setIf(q url.Values, k, v string) {
	if v != "" {
		q.Set(k, v)
	}
}

func boolField(f map[string]any, k string) bool {
	switch v := f[k].(type) {
	case bool:
		return v
	case string:
		return v == "true" || v == "1"
	}
	return false
}

// nodeLink builds a share link for the common types.
func nodeLink(sp ProxySpec) (string, error) {
	f := sp.Fields
	frag := "#" + url.PathEscape(sp.Name)
	q := url.Values{}
	sni := fs2(f, "sni")
	if sni == "" {
		sni = fs2(f, "servername")
	}
	transport := func() {
		netw := fs2(f, "network")
		if netw == "" {
			netw = "tcp"
		}
		q.Set("type", netw)
		pick := func(opt string) map[string]any { m, _ := toMap(f[opt]); return m }
		switch netw {
		case "ws":
			if o := pick("ws-opts"); o != nil {
				setIf(q, "path", toStr(o["path"]))
				if h, ok := toMap(o["headers"]); ok {
					setIf(q, "host", toStr(h["Host"]))
				}
				if boolField(o, "v2ray-http-upgrade") {
					q.Set("type", "httpupgrade")
				}
			}
		case "grpc":
			if o := pick("grpc-opts"); o != nil {
				setIf(q, "serviceName", toStr(o["grpc-service-name"]))
			}
		case "xhttp":
			if o := pick("xhttp-opts"); o != nil {
				setIf(q, "path", toStr(o["path"]))
				setIf(q, "host", toStr(o["host"]))
				setIf(q, "mode", toStr(o["mode"]))
			}
		case "h2", "http":
			if o := pick("h2-opts"); o != nil {
				setIf(q, "path", toStr(o["path"]))
			}
		}
		if ro, ok := toMap(f["reality-opts"]); ok {
			q.Set("security", "reality")
			setIf(q, "pbk", toStr(ro["public-key"]))
			setIf(q, "sid", toStr(ro["short-id"]))
		} else if boolField(f, "tls") {
			q.Set("security", "tls")
		}
		setIf(q, "sni", sni)
		setIf(q, "fp", fs2(f, "client-fingerprint"))
		if boolField(f, "skip-cert-verify") {
			q.Set("allowInsecure", "1")
		}
		if a, ok := f["alpn"].([]any); ok && len(a) > 0 {
			var ss []string
			for _, x := range a {
				ss = append(ss, toStr(x))
			}
			q.Set("alpn", strings.Join(ss, ","))
		}
	}
	switch sp.Type {
	case "ss":
		ui := base64.RawURLEncoding.EncodeToString([]byte(fs2(f, "cipher") + ":" + fs2(f, "password")))
		return "ss://" + ui + "@" + hostPort(f) + frag, nil
	case "vmess":
		m := map[string]any{"v": "2", "ps": sp.Name, "add": fs2(f, "server"), "port": fs2(f, "port"),
			"id": fs2(f, "uuid"), "aid": fs2(f, "alterId"), "scy": fs2(f, "cipher"), "net": fs2(f, "network"), "sni": sni}
		if m["net"] == "" {
			m["net"] = "tcp"
		}
		if boolField(f, "tls") {
			m["tls"] = "tls"
		}
		if o, ok := toMap(f["ws-opts"]); ok {
			m["path"] = toStr(o["path"])
			if h, ok := toMap(o["headers"]); ok {
				m["host"] = toStr(h["Host"])
			}
		}
		js, _ := json.Marshal(m)
		return "vmess://" + base64.StdEncoding.EncodeToString(js), nil
	case "vless":
		transport()
		setIf(q, "flow", fs2(f, "flow"))
		q.Set("encryption", "none")
		if e := fs2(f, "encryption"); e != "" {
			q.Set("encryption", e)
		}
		return "vless://" + fs2(f, "uuid") + "@" + hostPort(f) + "?" + q.Encode() + frag, nil
	case "trojan":
		transport()
		return "trojan://" + url.PathEscape(fs2(f, "password")) + "@" + hostPort(f) + "?" + q.Encode() + frag, nil
	case "anytls":
		setIf(q, "sni", sni)
		if boolField(f, "skip-cert-verify") {
			q.Set("insecure", "1")
		}
		return "anytls://" + url.PathEscape(fs2(f, "password")) + "@" + hostPort(f) + "?" + q.Encode() + frag, nil
	case "hysteria2":
		setIf(q, "sni", sni)
		setIf(q, "obfs", fs2(f, "obfs"))
		setIf(q, "obfs-password", fs2(f, "obfs-password"))
		setIf(q, "mport", fs2(f, "ports"))
		if boolField(f, "skip-cert-verify") {
			q.Set("insecure", "1")
		}
		return "hysteria2://" + url.PathEscape(fs2(f, "password")) + "@" + hostPort(f) + "?" + q.Encode() + frag, nil
	case "hysteria":
		setIf(q, "auth", fs2(f, "auth-str"))
		setIf(q, "peer", sni)
		setIf(q, "upmbps", fs2(f, "up"))
		setIf(q, "downmbps", fs2(f, "down"))
		setIf(q, "protocol", fs2(f, "protocol"))
		setIf(q, "obfsParam", fs2(f, "obfs"))
		return "hysteria://" + hostPort(f) + "?" + q.Encode() + frag, nil
	case "tuic":
		setIf(q, "sni", sni)
		setIf(q, "congestion_control", fs2(f, "congestion-controller"))
		setIf(q, "udp_relay_mode", fs2(f, "udp-relay-mode"))
		if a, ok := f["alpn"].([]any); ok && len(a) > 0 {
			var ss []string
			for _, x := range a {
				ss = append(ss, toStr(x))
			}
			q.Set("alpn", strings.Join(ss, ","))
		}
		return "tuic://" + fs2(f, "uuid") + ":" + url.PathEscape(fs2(f, "password")) + "@" + hostPort(f) + "?" + q.Encode() + frag, nil
	case "naive":
		p := fs2(f, "protocol")
		if p == "" {
			p = "https"
		}
		return "naive+" + p + "://" + url.UserPassword(fs2(f, "username"), fs2(f, "password")).String() + "@" + hostPort(f) + frag, nil
	case "socks5", "http":
		scheme := "socks5"
		if sp.Type == "http" {
			scheme = "http"
			if boolField(f, "tls") {
				scheme = "https"
			}
		}
		ui := ""
		if u := fs2(f, "username"); u != "" {
			ui = url.UserPassword(u, fs2(f, "password")).String() + "@"
		}
		return scheme + "://" + ui + hostPort(f) + frag, nil
	case "ssh":
		return "ssh://" + url.UserPassword(fs2(f, "username"), fs2(f, "password")).String() + "@" + hostPort(f) + frag, nil
	case "wireguard":
		if _, ok := f["amnezia-wg-option"]; ok {
			return "", errors.New("AmneziaWG 没有通用链接格式")
		}
		setIf(q, "publickey", fs2(f, "public-key"))
		var addrs []string
		if v := fs2(f, "ip"); v != "" {
			addrs = append(addrs, v+"/32")
		}
		if v := fs2(f, "ipv6"); v != "" {
			addrs = append(addrs, v+"/128")
		}
		setIf(q, "address", strings.Join(addrs, ","))
		setIf(q, "mtu", fs2(f, "mtu"))
		setIf(q, "presharedkey", fs2(f, "pre-shared-key"))
		return "wireguard://" + url.PathEscape(fs2(f, "private-key")) + "@" + hostPort(f) + "?" + q.Encode() + frag, nil
	}
	return "", fmt.Errorf("%s 没有通用分享链接", sp.Type)
}

// nodeWGConf renders a WireGuard/AmneziaWG node as a standard .conf.
func nodeWGConf(sp ProxySpec) (string, error) {
	if sp.Type != "wireguard" {
		return "", errors.New("不是 WireGuard 节点")
	}
	f := sp.Fields
	var b strings.Builder
	b.WriteString("[Interface]\n")
	fmt.Fprintf(&b, "PrivateKey = %s\n", fs2(f, "private-key"))
	var addrs []string
	if v := fs2(f, "ip"); v != "" {
		if !strings.Contains(v, "/") {
			v += "/32"
		}
		addrs = append(addrs, v)
	}
	if v := fs2(f, "ipv6"); v != "" {
		if !strings.Contains(v, "/") {
			v += "/128"
		}
		addrs = append(addrs, v)
	}
	fmt.Fprintf(&b, "Address = %s\n", strings.Join(addrs, ", "))
	if d, ok := f["dns"].([]any); ok && len(d) > 0 {
		var ss []string
		for _, x := range d {
			ss = append(ss, toStr(x))
		}
		fmt.Fprintf(&b, "DNS = %s\n", strings.Join(ss, ", "))
	}
	if v := fs2(f, "mtu"); v != "" {
		fmt.Fprintf(&b, "MTU = %s\n", v)
	}
	if awg, ok := toMap(f["amnezia-wg-option"]); ok {
		keys := make([]string, 0, len(awg))
		for k := range awg {
			keys = append(keys, k)
		}
		sort.Strings(keys)
		for _, k := range keys {
			name := strings.ToUpper(k[:1]) + k[1:]
			fmt.Fprintf(&b, "%s = %s\n", name, toStr(awg[k]))
		}
	}
	b.WriteString("\n[Peer]\n")
	fmt.Fprintf(&b, "PublicKey = %s\n", fs2(f, "public-key"))
	if v := fs2(f, "pre-shared-key"); v != "" {
		fmt.Fprintf(&b, "PresharedKey = %s\n", v)
	}
	allowed := "0.0.0.0/0, ::/0"
	if a, ok := f["allowed-ips"].([]any); ok && len(a) > 0 {
		var ss []string
		for _, x := range a {
			ss = append(ss, toStr(x))
		}
		allowed = strings.Join(ss, ", ")
	}
	fmt.Fprintf(&b, "AllowedIPs = %s\n", allowed)
	fmt.Fprintf(&b, "Endpoint = %s\n", hostPort(f))
	if v := fs2(f, "persistent-keepalive"); v != "" && v != "0" {
		fmt.Fprintf(&b, "PersistentKeepalive = %s\n", v)
	}
	return b.String(), nil
}

// skyWGKey generates a key pair, or derives the public key of -private.
func skyWGKey(args []string) int {
	fs := flag.NewFlagSet("wg-key", flag.ContinueOnError)
	priv := fs.String("private", "", "")
	if err := fs.Parse(args); err != nil {
		return skyFail(err)
	}
	var k [32]byte
	if *priv != "" {
		b, err := base64.StdEncoding.DecodeString(strings.TrimSpace(*priv))
		if err != nil || len(b) != 32 {
			return skyFail(errors.New("私钥格式不对（应为 44 位 Base64）"))
		}
		copy(k[:], b)
	} else {
		if _, err := rand.Read(k[:]); err != nil {
			return skyFail(err)
		}
		k[0] &= 248
		k[31] = (k[31] & 127) | 64
	}
	pub, err := curve25519.X25519(k[:], curve25519.Basepoint)
	if err != nil {
		return skyFail(err)
	}
	skyEmit("wg_key", map[string]any{
		"private": base64.StdEncoding.EncodeToString(k[:]),
		"public":  base64.StdEncoding.EncodeToString(pub),
	})
	return 0
}
