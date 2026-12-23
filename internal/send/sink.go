package send

import (
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"syscall"

	"github.com/freovensh0/taildots/internal/protocol"
)

type Sink interface {
	Publish(ctx context.Context, name, srcPath string) (publishedPath, finalName string, err error)
}

type PublishFunc func(ctx context.Context, name, srcPath string) (string, string, error)

func (f PublishFunc) Publish(ctx context.Context, name, srcPath string) (string, string, error) {
	return f(ctx, name, srcPath)
}

type LinuxSink struct {
	Dir func() (string, error)
}

func (s LinuxSink) Publish(ctx context.Context, name, srcPath string) (string, string, error) {
	dirFn := s.Dir
	if dirFn == nil {
		return "", "", errors.New("download directory not configured")
	}
	dir, err := dirFn()
	if err != nil {
		return "", "", err
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return "", "", classifyPublishError(err)
	}
	safe := SanitizeFilename(name)
	var dest string
	var out *os.File
	for n := 0; n < 10000; n++ {
		candidate := filepath.Join(dir, ConflictName(safe, n))
		f, err := os.OpenFile(candidate, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o644)
		if err == nil {
			dest = candidate
			out = f
			break
		}
		if errors.Is(err, os.ErrExist) {
			continue
		}
		return "", "", classifyPublishError(err)
	}
	if out == nil {
		return "", "", fmt.Errorf("could not allocate filename for %s", safe)
	}
	in, err := os.Open(srcPath)
	if err != nil {
		_ = out.Close()
		_ = os.Remove(dest)
		return "", "", err
	}
	_, copyErr := io.Copy(out, in)
	_ = in.Close()
	syncErr := out.Sync()
	closeErr := out.Close()
	if copyErr != nil || syncErr != nil || closeErr != nil {
		_ = os.Remove(dest)
		if copyErr != nil {
			return "", "", classifyPublishError(copyErr)
		}
		if syncErr != nil {
			return "", "", classifyPublishError(syncErr)
		}
		return "", "", closeErr
	}
	_ = os.Remove(srcPath)
	return dest, filepath.Base(dest), nil
}

func classifyPublishError(err error) error {
	if err == nil {
		return nil
	}
	if errors.Is(err, syscall.ENOSPC) || errors.Is(err, syscall.EDQUOT) {
		return &protocol.APIError{Code: protocol.CodeDiskFull, Message: "disk full", Status: 507}
	}
	return err
}

func ClassifyPublishError(err error) error { return classifyPublishError(err) }
