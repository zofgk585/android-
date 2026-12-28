package main

// Sky：更多协议的分享链接、WireGuard .conf、OpenVPN .ovpn 与零散 YAML 节点的解析。

import (
	"fmt"
	"net"
	"net/url"
	"strconv"
	"strings"

	"gopkg.in/yaml.v3"
)

// postLink 把分享链接 query 里的扁平键整理成 mihomo 真正读取的结构。
func postLink(sp *ProxySpec, u *url.URL) {
	q := u.Query()
	f := sp.Fields
	sec := strings.ToLower(q.Get("security"))

	// VLESS / VMess / Trojan Reality：pbk/sid/spx 必须放进 reality-opts。
	if sec == "reality" {
		ro, _ := f["reality-opts"].(map[string]any)
		if ro == nil {
			ro = map[string]any{}
		}
		for _, k := range []string{"public-key", "short-id", "spider-x"} {
			if v, ok := f[k]; ok {
				if k != "spider-x" {
					ro[k] = v
				}
				delete(f, k)
			}
		}
		f["reality-opts"] = ro
		f["tls"] = true
	}
	if sp.Type == "vless" {
		if enc := strings.TrimSpace(q.Get("encryption")); enc != "" && !strings.EqualFold(enc, "none") {
			f["encryption"] = enc
		}
	}

	// 传输层：xhttp / httpupgrade。
	switch strings.ToLower(fieldString(f["network"])) {
	case "xhttp", "splithttp":
		f["network"] = "xhttp"
		opts, _ := f["xhttp-opts"].(map[string]any)
		if opts == nil {
			opts = map[string]any{}
		}
		if v := fieldString(f["path"]); v != "" {
			opts["path"] = v
		}
		if v := fieldString(f["host"]); v != "" {
			opts["host"] = v
		}
		if v := fieldString(f["mode"]); v != "" {
			opts["mode"] = v
		}
		delete(f, "path")
		delete(f, "host")
		delete(f, "mode")
		f["xhttp-opts"] = opts
	case "httpupgrade":
		f["network"] = "ws"
		opts, _ := f["ws-opts"].(map[string]any)
		if opts == nil {
			opts = map[string]any{}
		}
		if v := fieldString(f["path"]); v != "" {
			opts["path"] = v
		}
		if v := fieldString(f["host"]); v != "" {
			opts["headers"] = map[string]any{"Host": v}
		}
		opts["v2ray-http-upgrade"] = true
		delete(f, "path")
		delete(f, "host")
		f["ws-opts"] = opts
	}

	switch sp.Type {
	case "hysteria":
		if v, ok := f["auth"]; ok {
			f["auth-str"] = v
			delete(f, "auth")
		}
		if v := q.Get("obfsParam"); v != "" {
			f["obfs"] = v
		}
		if v := q.Get("mport"); v != "" {
			f["ports"] = v
		}
	case "hysteria2":
		if v := q.Get("mport"); v != "" {
			f["ports"] = v
		}
		if v := q.Get("pinSHA256"); v != "" {
			f["fingerprint"] = v
		}
		delete(f, "pinsha256")
	case "wireguard":
		for k, to := range map[string]string{"publickey": "public-key", "privatekey": "private-key", "presharedkey": "pre-shared-key"} {
			if v, ok := f[k]; ok {
				f[to] = v
				delete(f, k)
			}
		}
		addr := ""
		for _, k := range []string{"address", "ip"} {
			if v := fieldString(f[k]); v != "" {
				addr = v
			}
			delete(f, k)
		}
		if addr != "" {
			setWGAddresses(f, addr)
		}
	case "naive":
		proto := strings.TrimPrefix(strings.ToLower(u.Scheme), "naive+")
		if proto != "" && proto != "https" {
			f["protocol"] = proto
		}
	}
}

// setWGAddresses 把 "10.0.0.2/32, fd00::2/128" 拆进 ip / ipv6。
func setWGAddresses(f map[string]any, addr string) {
	for _, a := range strings.Split(addr, ",") {
		a = strings.TrimSpace(a)
		if a == "" {
			continue
		}
		host := a
		if i := strings.Index(a, "/"); i > 0 {
			host = a[:i]
		}
		ip := net.ParseIP(host)
		if ip == nil {
			continue
		}
		if ip.To4() != nil {
			if _, ok := f["ip"]; !ok {
				f["ip"] = host
			}
		} else if _, ok := f["ipv6"]; !ok {
			f["ipv6"] = host
		}
	}
}

// decodeUserinfoB64 处理 v2rayN 风格 socks://base64(user:pass)@host:port。
func decodeUserinfoB64(user string) (string, string, bool) {
	if user == "" || strings.Contains(user, ":") {
		return "", "", false
	}
	b, err := decodeB64(user)
	if err != nil {
		return "", "", false
	}
	s := string(b)
	i := strings.Index(s, ":")
	if i <= 0 {
		return "", "", false
	}
	return s[:i], s[i+1:], true
}

// parseMieru 解析 mierus://user:pass@host?port=..&protocol=TCP&profile=..
func parseMieru(sp *ProxySpec, raw string, u *url.URL) error {
	if strings.EqualFold(u.Scheme, "mieru") {
		return fmt.Errorf("mieru:// 是二进制配置，请改用 mierus:// 链接或 Clash YAML")
	}
	q := u.Query()
	sp.Name = fragmentName(u)
	if sp.Name == "" {
		sp.Name = q.Get("profile")
	}
	if h := u.Hostname(); h != "" {
		sp.Fields["server"] = h
	}
	if u.User != nil {
		sp.Fields["username"] = u.User.Username()
		if p, ok := u.User.Password(); ok {
			sp.Fields["password"] = p
		}
	}
	port := ""
	if ps := q["port"]; len(ps) > 0 {
		port = ps[0]
	} else if p := u.Port(); p != "" {
		port = p
	}
	if strings.Contains(port, "-") {
		sp.Fields["port-range"] = port
	} else if n, err := strconv.Atoi(port); err == nil {
		sp.Fields["port"] = n
	}
	if pr := q["protocol"]; len(pr) > 0 {
		sp.Fields["transport"] = strings.ToUpper(pr[0])
	} else {
		sp.Fields["transport"] = "TCP"
	}
	for _, k := range []string{"multiplexing", "handshake-mode", "traffic-pattern"} {
		if v := q.Get(k); v != "" {
			sp.Fields[k] = v
		}
	}
	if _, ok := sp.Fields["port"]; !ok {
		if _, ok2 := sp.Fields["port-range"]; !ok2 {
			return fmt.Errorf("mieru 链接缺少端口")
		}
		sp.Fields["port"] = 0
	}
	return nil
}

// ---------------------------------------------------------------------------
// WireGuard / AmneziaWG .conf
// ---------------------------------------------------------------------------

func looksLikeWGConf(text string) bool {
	lo := strings.ToLower(text)
	return strings.Contains(lo, "[interface]") && strings.Contains(lo, "[peer]")
}

func parseWGConf(text, name string) (ProxySpec, error) {
	sp := ProxySpec{Name: name, Type: "wireguard", Fields: map[string]any{}}
	f := sp.Fields
	awg := map[string]any{}
	section := ""
	peers := 0
	for _, line := range strings.Split(text, "\n") {
		line = strings.TrimSpace(strings.TrimSuffix(line, "\r"))
		if line == "" || strings.HasPrefix(line, "#") || strings.HasPrefix(line, ";") {
			if strings.HasPrefix(line, "#") && sp.Name == "" {
				// "# Name = xxx"（部分客户端导出时写在注释里）
				c := strings.TrimSpace(strings.TrimPrefix(line, "#"))
				if k, v, ok := strings.Cut(c, "="); ok && strings.EqualFold(strings.TrimSpace(k), "name") {
					sp.Name = strings.TrimSpace(v)
				}
			}
			continue
		}
		if strings.HasPrefix(line, "[") {
			section = strings.ToLower(strings.Trim(line, "[] "))
			if section == "peer" {
				peers++
			}
			continue
		}
		k, v, ok := strings.Cut(line, "=")
		if !ok {
			continue
		}
		k = strings.ToLower(strings.TrimSpace(k))
		v = strings.TrimSpace(v)
		if section == "peer" && peers > 1 {
			continue // 只用第一个 Peer
		}
		switch section {
		case "interface":
			switch k {
			case "privatekey":
				f["private-key"] = v
			case "address":
				setWGAddresses(f, v)
			case "dns":
				var ds []any
				for _, d := range strings.Split(v, ",") {
					if d = strings.TrimSpace(d); net.ParseIP(d) != nil {
						ds = append(ds, d)
					}
				}
				if len(ds) > 0 {
					f["dns"] = ds
				}
			case "mtu":
				if n, err := strconv.Atoi(v); err == nil {
					f["mtu"] = n
				}
			case "jc", "jmin", "jmax", "s1", "s2", "s3", "s4":
				if n, err := strconv.Atoi(v); err == nil {
					awg[k] = n
				}
			case "h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5":
				if n, err := strconv.ParseUint(v, 10, 32); err == nil && k[0] == 'h' {
					awg[k] = n
				} else {
					awg[k] = v
				}
			}
		case "peer":
			switch k {
			case "publickey":
				f["public-key"] = v
			case "presharedkey":
				f["pre-shared-key"] = v
			case "endpoint":
				host, port, err := net.SplitHostPort(v)
				if err != nil {
					return sp, fmt.Errorf("Endpoint 格式不对：%s", v)
				}
				f["server"] = host
				if n, err := strconv.Atoi(port); err == nil {
					f["port"] = n
				}
			case "allowedips":
				var as []any
				for _, a := range strings.Split(v, ",") {
					if a = strings.TrimSpace(a); a != "" {
						as = append(as, a)
					}
				}
				f["allowed-ips"] = as
			case "persistentkeepalive":
				if n, err := strconv.Atoi(v); err == nil {
					f["persistent-keepalive"] = n
				}
			}
		}
	}
	if len(awg) > 0 {
		f["amnezia-wg-option"] = awg
	}
	if fieldString(f["private-key"]) == "" || fieldString(f["public-key"]) == "" || fieldString(f["server"]) == "" {
		return sp, fmt.Errorf("WireGuard 配置缺少 PrivateKey / PublicKey / Endpoint")
	}
	if _, ok := f["ip"]; !ok {
		if _, ok6 := f["ipv6"]; !ok6 {
			return sp, fmt.Errorf("WireGuard 配置缺少 Address")
		}
	}
	f["udp"] = true
	f["remote-dns-resolve"] = true
	if sp.Name == "" {
		sp.Name = fieldString(f["server"])
	}
	return sp, nil
}

// ---------------------------------------------------------------------------
// OpenVPN .ovpn
// ---------------------------------------------------------------------------

// ovpnUser / ovpnPass 由 sky sub-fetch -ovpn-user/-ovpn-pass 传入，用于需要账号的 .ovpn。
var ovpnUser, ovpnPass string

func looksLikeOVPN(text string) bool {
	lo := "\n" + strings.ToLower(text)
	return strings.Contains(lo, "\nremote ") && (strings.Contains(lo, "<ca>") || strings.Contains(lo, "\nclient"))
}

func parseOVPNNode(text, name string) (ProxySpec, error) {
	sp := ProxySpec{Name: name, Type: "openvpn", Fields: map[string]any{}}
	f := sp.Fields
	blocks := map[string]string{}
	var cur string
	var body strings.Builder
	needAuth := false
	for _, line := range strings.Split(text, "\n") {
		line = strings.TrimSpace(strings.TrimSuffix(line, "\r"))
		if line == "" || strings.HasPrefix(line, "#") || strings.HasPrefix(line, ";") {
			continue
		}
		if strings.HasPrefix(line, "</") {
			if cur != "" {
				blocks[cur] = body.String()
			}
			cur = ""
			continue
		}
		if strings.HasPrefix(line, "<") && strings.HasSuffix(line, ">") {
			cur = strings.ToLower(strings.Trim(line, "<>"))
			body.Reset()
			continue
		}
		if cur != "" {
			body.WriteString(line + "\n")
			continue
		}
		fs := strings.Fields(line)
		arg := func(i int) string {
			if len(fs) > i {
				return fs[i]
			}
			return ""
		}
		switch strings.ToLower(fs[0]) {
		case "remote":
			if _, ok := f["server"]; !ok && arg(1) != "" {
				f["server"] = arg(1)
				if n, err := strconv.Atoi(arg(2)); err == nil {
					f["port"] = n
				} else {
					f["port"] = 1194
				}
				if p := arg(3); p != "" {
					f["proto"] = normalizeOVPNProto(p)
				}
			}
		case "port":
			if n, err := strconv.Atoi(arg(1)); err == nil {
				f["port"] = n
			}
		case "proto":
			f["proto"] = normalizeOVPNProto(arg(1))
		case "dev":
			if strings.HasPrefix(arg(1), "tap") {
				return sp, fmt.Errorf("不支持 TAP 模式（dev tap）的 OpenVPN 配置")
			}
			f["dev"] = "tun"
		case "cipher":
			f["cipher"] = arg(1)
		case "data-ciphers", "ncp-ciphers":
			var cs []any
			for _, c := range strings.Split(arg(1), ":") {
				if c != "" {
					cs = append(cs, c)
				}
			}
			f["data-ciphers"] = cs
		case "data-ciphers-fallback":
			f["data-ciphers-fallback"] = arg(1)
		case "auth":
			f["auth"] = arg(1)
		case "key-direction":
			f["key-direction"] = arg(1)
		case "comp-lzo":
			if a := arg(1); a != "no" {
				f["comp-lzo"] = "yes"
			}
		case "tun-mtu":
			if n, err := strconv.Atoi(arg(1)); err == nil {
				f["mtu"] = n
			}
		case "ping":
			if n, err := strconv.Atoi(arg(1)); err == nil {
				f["ping"] = n
			}
		case "ping-restart":
			if n, err := strconv.Atoi(arg(1)); err == nil {
				f["ping-restart"] = n
			}
		case "auth-user-pass":
			needAuth = true
		}
	}
	for _, k := range []string{"ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2"} {
		if v := blocks[k]; v != "" {
			f[k] = v
		}
	}
	if up := blocks["auth-user-pass"]; up != "" {
		ls := splitLines(up)
		if len(ls) >= 2 {
			f["username"], f["password"] = ls[0], ls[1]
		}
	}
	if needAuth && fieldString(f["username"]) == "" {
		if ovpnUser == "" {
			return sp, fmt.Errorf("这个 OpenVPN 配置需要账号密码，请在导入时填写")
		}
		f["username"], f["password"] = ovpnUser, ovpnPass
	}
	if fieldString(f["server"]) == "" {
		return sp, fmt.Errorf("OpenVPN 配置里没有 remote")
	}
	if fieldString(f["ca"]) == "" {
		return sp, fmt.Errorf("OpenVPN 配置缺少内联 <ca>（引用外部证书文件的配置需先把证书内联进去）")
	}
	if _, ok := f["proto"]; !ok {
		f["proto"] = "udp"
	}
	if _, ok := f["dev"]; !ok {
		f["dev"] = "tun"
	}
	f["udp"] = true
	if sp.Name == "" {
		sp.Name = fieldString(f["server"])
	}
	return sp, nil
}

// ---------------------------------------------------------------------------
// 零散 YAML：直接粘贴的节点列表或单个节点
// ---------------------------------------------------------------------------

func parseLooseYAML(raw []byte) ([]ProxySpec, bool) {
	var list []any
	if err := yaml.Unmarshal(raw, &list); err == nil && len(list) > 0 {
		var out []ProxySpec
		for _, it := range list {
			if m, ok := toMap(it); ok {
				if _, has := m["type"]; has {
					out = append(out, specFromMap(m))
				}
			}
		}
		return out, len(out) > 0
	}
	var one map[string]any
	if err := yaml.Unmarshal(raw, &one); err == nil && one != nil {
		if _, has := one["type"]; has {
			if _, srv := one["server"]; srv {
				return []ProxySpec{specFromMap(one)}, true
			}
		}
	}
	return nil, false
}

// filterSupported 去掉 Sky 不接受的节点类型，返回被跳过的数量。
func filterSupported(in []ProxySpec) ([]ProxySpec, int) {
	out := in[:0]
	skipped := 0
	for _, p := range in {
		if supportedTypes[p.Type] {
			out = append(out, p)
		} else {
			skipped++
		}
	}
	return out, skipped
}
