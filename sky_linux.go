//go:build linux

package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"
)

// skyPrepareCore makes the core die with the engine: when Android kills the
// engine process, an orphaned core would keep the node's session (and the
// resolver port) open, and providers that allow one login per account then
// answer the next session with AUTH_FAILED.
func skyPrepareCore(cmd *exec.Cmd) {
	cmd.SysProcAttr = &syscall.SysProcAttr{Pdeathsig: syscall.SIGKILL}
}

// skyKillStaleCores kills a leftover session core: started from corePath with
// workDir as its -d (probe cores use other directories and are left alone).
func skyKillStaleCores(corePath, workDir string) int {
	if corePath == "" {
		return 0
	}
	want := filepath.Clean(corePath)
	self := os.Getpid()
	ents, _ := os.ReadDir("/proc")
	n := 0
	for _, e := range ents {
		pid, err := strconv.Atoi(e.Name())
		if err != nil || pid == self {
			continue
		}
		b, err := os.ReadFile("/proc/" + e.Name() + "/cmdline")
		if err != nil || len(b) == 0 {
			continue
		}
		args := strings.Split(string(b), "\x00")
		if filepath.Clean(args[0]) != want {
			continue
		}
		session := false
		for i := 0; i+1 < len(args); i++ {
			if args[i] == "-d" && filepath.Clean(args[i+1]) == filepath.Clean(workDir) {
				session = true
			}
		}
		if !session {
			continue
		}
		if syscall.Kill(pid, syscall.SIGKILL) == nil {
			n++
		}
	}
	if n > 0 {
		time.Sleep(300 * time.Millisecond)
	}
	return n
}
