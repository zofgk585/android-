//go:build !windows

package main

import (
	"path/filepath"
	"strconv"
)

// Symbols the shared (non-GUI) code still calls but whose real bodies live in
// Windows-only files. Off Windows they are either cosmetic or have nothing to
// guard, so a neutral body keeps the engine buildable for Android / Linux.

func itoa(v int64) string          { return strconv.FormatInt(v, 10) }
func tr(s string) string           { return s }
func shortVersion() string         { return "v" + resolveVersion() }
func guardHostDNS(string)          {}
func restoreHostDNS()              {}
func dnsGuardSummary() string      { return "" }
func isLoaderArg(_, _ string) bool { return false }

func dnsGuardPath() string {
	d, err := appDir()
	if err != nil {
		return ""
	}
	return filepath.Join(d, "dns-guard.json")
}
