//go:build !windows

package main

import (
	"errors"
	"fmt"
	"net"
	"os"
	"syscall"
	"time"
)

// receiveTunFD dials the app's abstract unix socket and receives the TUN fd
// over SCM_RIGHTS.
func receiveTunFD(name string) (*os.File, error) {
	addr := &net.UnixAddr{Name: "@" + name, Net: "unix"}
	var conn *net.UnixConn
	var err error
	for i := 0; i < 50; i++ {
		conn, err = net.DialUnix("unix", nil, addr)
		if err == nil {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	if err != nil {
		return nil, fmt.Errorf("连接 TUN 套接字失败: %w", err)
	}
	defer conn.Close()
	_ = conn.SetReadDeadline(time.Now().Add(10 * time.Second))
	buf := make([]byte, 16)
	oob := make([]byte, syscall.CmsgSpace(4*4))
	_, oobn, _, _, err := conn.ReadMsgUnix(buf, oob)
	if err != nil {
		return nil, fmt.Errorf("读取 TUN fd 失败: %w", err)
	}
	msgs, err := syscall.ParseSocketControlMessage(oob[:oobn])
	if err != nil {
		return nil, err
	}
	for _, m := range msgs {
		fds, err := syscall.ParseUnixRights(&m)
		if err == nil && len(fds) > 0 {
			return os.NewFile(uintptr(fds[0]), "tun"), nil
		}
	}
	return nil, errors.New("没有收到 TUN fd")
}
