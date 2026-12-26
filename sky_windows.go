//go:build windows

package main

import (
	"errors"
	"os"
)

func receiveTunFD(string) (*os.File, error) {
	return nil, errors.New("sky: TUN fd passing is Android-only")
}
