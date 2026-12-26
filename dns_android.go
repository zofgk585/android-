//go:build android

package main

import (
	"context"
	"net"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"time"
)

// Android ships no /etc/resolv.conf, so Go's own resolver falls back to
// 127.0.0.1:53 and every lookup fails. The resolver list is, in order:
//   - SKY_DNS: the system resolvers of the active (non-VPN) network, which the
//     Sky app passes in - on a censored network they are the only ones that
//     reliably answer;
//   - Termux's $PREFIX/etc/resolv.conf when run from Termux;
//   - public fallbacks reachable both inside and outside mainland China.
//
// Lookups rotate through the list, so a server that times out is skipped on
// Go's retry instead of being asked again.
var androidDNSFallbacks = []string{"223.5.5.5", "119.29.29.29", "1.1.1.1", "8.8.8.8"}

var androidDNSIdx atomic.Uint32

func init() {
	servers := androidNameservers()
	net.DefaultResolver.PreferGo = true
	net.DefaultResolver.Dial = func(ctx context.Context, network, _ string) (net.Conn, error) {
		i := int(androidDNSIdx.Add(1)-1) % len(servers)
		d := net.Dialer{Timeout: 3 * time.Second}
		return d.DialContext(ctx, network, servers[i])
	}
}

func androidNameservers() []string {
	var out []string
	seen := map[string]bool{}
	add := func(s string) {
		s = strings.TrimSpace(s)
		if s == "" {
			return
		}
		if i := strings.IndexByte(s, '%'); i >= 0 { // scoped v6 (fe80::1%wlan0)
			return
		}
		hp := net.JoinHostPort(s, "53")
		if host, port, err := net.SplitHostPort(s); err == nil && port != "" {
			hp = net.JoinHostPort(host, port)
		}
		if !seen[hp] {
			seen[hp] = true
			out = append(out, hp)
		}
	}
	for _, s := range strings.Split(os.Getenv("SKY_DNS"), ",") {
		add(s)
	}
	if prefix := os.Getenv("PREFIX"); prefix != "" {
		if data, err := os.ReadFile(filepath.Join(prefix, "etc", "resolv.conf")); err == nil {
			for _, line := range strings.Split(string(data), "\n") {
				f := strings.Fields(line)
				if len(f) >= 2 && f[0] == "nameserver" {
					add(f[1])
				}
			}
		}
	}
	for _, s := range androidDNSFallbacks {
		add(s)
	}
	return out
}
