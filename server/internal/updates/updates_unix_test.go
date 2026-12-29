//go:build unix

package updates

import (
	"syscall"
	"testing"
)

// Opening a pipe for reading blocks until something writes to it.
func TestChecksumFileIsNotAPipe(t *testing.T) {
	t.Parallel()
	checksumFileNotRead(t, func(_, path string) error { return syscall.Mkfifo(path, 0o600) })
}
