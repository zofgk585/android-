//go:build !linux

package main

import "os/exec"

func skyPrepareCore(cmd *exec.Cmd)                   {}
func skyKillStaleCores(corePath, workDir string) int { return 0 }

func skyStartCore(cmd *exec.Cmd) error { return cmd.Start() }
