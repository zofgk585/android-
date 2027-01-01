//go:build !windows

package core

import (
	"errors"
	"os/exec"
)

func hideConsole(*exec.Cmd) {}

func spawnWatchdog(corePID int) {}

// WaitClientOrCore is only implemented on Windows: nowhere else is a
// watchdog ever spawned (spawnWatchdog is a no-op), so the answer never
// matters.
func WaitClientOrCore(clientPID, corePID int) (bool, error) {
	return false, errors.New("core: watchdog is not supported on this platform")
}

// KillByPID is only implemented on Windows (the only platform the client
// manages a system proxy and a long-lived core on).
func KillByPID(pid int, expectExe string) error {
	return errors.New("core: kill by pid is not supported on this platform")
}

// KillStaleCores is Windows-only; elsewhere the core is tied to the client's
// own lifetime by the shell, so there is nothing to reap.
func KillStaleCores(exe string) int { return 0 }

// KillStalePortableCores is Windows-only; elsewhere no portable core outlives
// its client.
func KillStalePortableCores() int { return 0 }

// StartHiddenNoFeedback starts a detached helper; only Windows needs the
// hidden-window flags, elsewhere it is a plain background start.
func StartHiddenNoFeedback(exe string, args ...string) (int, error) {
	if exe == "" {
		return 0, errors.New("core: empty executable path")
	}
	cmd := exec.Command(exe, args...)
	if err := cmd.Start(); err != nil {
		return 0, err
	}
	pid := cmd.Process.Pid
	go func() { _ = cmd.Wait() }()
	return pid, nil
}
