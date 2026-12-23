package shellclient

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/signal"
	"strings"
	"sync"
	"syscall"
	"time"
	"unicode/utf8"

	"golang.org/x/term"

	"github.com/freovensh0/taildots/internal/daemon"
	"github.com/freovensh0/taildots/internal/protocol"
)

type Backend interface {
	Open(ctx context.Context, target, kind, cwd string, cols, rows int, argv []string) (protocol.ShellClientSession, error)
	AttachExisting(ctx context.Context, target, sessionID string, cols, rows int) (protocol.ShellClientSession, error)
	WaitApproval(ctx context.Context, localID string) (protocol.ShellClientSession, error)
	Attach(ctx context.Context, localID string) (protocol.ShellClientSession, error)
	Read(ctx context.Context, localID string, wait time.Duration) (protocol.ShellFrame, error)
	Write(ctx context.Context, localID string, kind byte, data []byte) error
	Resize(ctx context.Context, localID string, cols, rows int) error
	Detach(ctx context.Context, localID string) error
	Cancel(ctx context.Context, localID string) error
}

type LocalBackend struct {
	Socket string
}

func NewLocalBackend(socket string) *LocalBackend {
	return &LocalBackend{Socket: socket}
}

func (b *LocalBackend) call(ctx context.Context, method string, params, out any) error {
	return daemon.CallLocal(ctx, b.Socket, method, params, out)
}

func (b *LocalBackend) Open(ctx context.Context, target, kind, cwd string, cols, rows int, argv []string) (protocol.ShellClientSession, error) {
	var sess protocol.ShellClientSession
	err := b.call(ctx, "shell_open", map[string]any{
		"target": target, "kind": kind, "cwd": cwd, "cols": cols, "rows": rows, "argv": argv,
	}, &sess)
	return sess, err
}

func (b *LocalBackend) AttachExisting(ctx context.Context, target, sessionID string, cols, rows int) (protocol.ShellClientSession, error) {
	var sess protocol.ShellClientSession
	err := b.call(ctx, "shell_attach_existing", map[string]any{
		"target": target, "session_id": sessionID, "cols": cols, "rows": rows,
	}, &sess)
	return sess, err
}

func (b *LocalBackend) WaitApproval(ctx context.Context, localID string) (protocol.ShellClientSession, error) {
	var sess protocol.ShellClientSession
	err := b.call(ctx, "shell_wait_approval", map[string]string{"local_id": localID}, &sess)
	return sess, err
}

func (b *LocalBackend) Attach(ctx context.Context, localID string) (protocol.ShellClientSession, error) {
	var sess protocol.ShellClientSession
	err := b.call(ctx, "shell_attach", map[string]string{"local_id": localID}, &sess)
	return sess, err
}

func (b *LocalBackend) Read(ctx context.Context, localID string, wait time.Duration) (protocol.ShellFrame, error) {
	var frame protocol.ShellFrame
	err := b.call(ctx, "shell_read", map[string]any{"local_id": localID, "wait_ms": int(wait / time.Millisecond)}, &frame)
	return frame, err
}

func (b *LocalBackend) Write(ctx context.Context, localID string, kind byte, data []byte) error {
	return b.call(ctx, "shell_write", map[string]any{"local_id": localID, "kind": int(kind), "data": Encode(data)}, nil)
}

func (b *LocalBackend) Resize(ctx context.Context, localID string, cols, rows int) error {
	return b.call(ctx, "shell_resize", map[string]any{"local_id": localID, "cols": cols, "rows": rows}, nil)
}

func (b *LocalBackend) Detach(ctx context.Context, localID string) error {
	return b.call(ctx, "shell_detach", map[string]string{"local_id": localID}, nil)
}

func (b *LocalBackend) Cancel(ctx context.Context, localID string) error {
	return b.call(ctx, "shell_cancel", map[string]string{"local_id": localID}, nil)
}

type SessionOptions struct {
	Target     string
	Cwd        string
	AttachID   string
	JSON       bool
	Stdin      io.Reader
	Stdout     io.Writer
	Stderr     io.Writer
	IsTerminal func() bool
	GetSize    func() (int, int, bool)
	SetRaw     func() (restore func(), err error)
}

type SessionResult struct {
	SessionID string `json:"session_id"`
	ExitCode  int    `json:"exit_code"`
	Detached  bool   `json:"detached"`
}

func Encode(data []byte) string {
	return base64.StdEncoding.EncodeToString(data)
}

func Decode(raw string) ([]byte, error) {
	return base64.StdEncoding.DecodeString(raw)
}

func ttySize() (int, int, bool) {
	if w, h, err := term.GetSize(int(os.Stdout.Fd())); err == nil && w > 0 && h > 0 {
		return w, h, true
	}
	if w, h, err := term.GetSize(int(os.Stdin.Fd())); err == nil && w > 0 && h > 0 {
		return w, h, true
	}
	return protocol.ShellDefaultCols, protocol.ShellDefaultRows, false
}

func RunSession(ctx context.Context, backend Backend, opts SessionOptions) (SessionResult, error) {
	result := SessionResult{}
	isTTY := opts.IsTerminal
	if isTTY == nil {
		isTTY = func() bool { return term.IsTerminal(int(os.Stdin.Fd())) && term.IsTerminal(int(os.Stdout.Fd())) }
	}
	if !isTTY() {
		return result, &UsageError{Message: "taildots shell needs an interactive terminal; use taildots exec for scripts"}
	}
	sizeFn := opts.GetSize
	if sizeFn == nil {
		sizeFn = ttySize
	}
	cols, rows, _ := sizeFn()
	var sess protocol.ShellClientSession
	var err error
	if opts.AttachID != "" {
		sess, err = backend.AttachExisting(ctx, opts.Target, opts.AttachID, cols, rows)
	} else {
		sess, err = backend.Open(ctx, opts.Target, protocol.ShellKindSession, opts.Cwd, cols, rows, nil)
	}
	if err != nil {
		return result, err
	}
	result.SessionID = sess.SessionID
	waitCtx, cancelWait := context.WithTimeout(ctx, protocol.ShellApprovalTTL+5*time.Second)
	sess, err = backend.WaitApproval(waitCtx, sess.LocalID)
	cancelWait()
	if err != nil {
		_ = backend.Cancel(context.Background(), sess.LocalID)
		return result, err
	}
	result.SessionID = sess.SessionID
	if _, err := backend.Attach(ctx, sess.LocalID); err != nil {
		_ = backend.Cancel(context.Background(), sess.LocalID)
		return result, err
	}
	raw := opts.SetRaw
	if raw == nil {
		raw = func() (func(), error) {
			state, err := term.MakeRaw(int(os.Stdin.Fd()))
			if err != nil {
				return nil, err
			}
			return func() { _ = term.Restore(int(os.Stdin.Fd()), state) }, nil
		}
	}
	restore, err := raw()
	if err != nil {
		return result, err
	}
	defer restore()
	if cols, rows, ok := sizeFn(); ok {
		_ = backend.Resize(context.Background(), sess.LocalID, cols, rows)
	}
	winch := make(chan os.Signal, 1)
	signal.Notify(winch, syscall.SIGWINCH)
	defer signal.Stop(winch)
	go func() {
		for {
			select {
			case <-ctx.Done():
				return
			case <-winch:
				if w, h, ok := sizeFn(); ok {
					_ = backend.Resize(context.Background(), sess.LocalID, w, h)
				}
			}
		}
	}()
	detachedCh := make(chan struct{})
	var detachOnce sync.Once
	go func() {
		buf := make([]byte, 4096)
		for {
			n, rerr := opts.Stdin.Read(buf)
			if n > 0 {
				chunk := buf[:n]
				for i, b := range chunk {
					if b == 0x1d {
						if i > 0 {
							_ = backend.Write(context.Background(), sess.LocalID, protocol.ShellFrameStdin, chunk[:i])
						}
						_ = backend.Detach(context.Background(), sess.LocalID)
						detachOnce.Do(func() { close(detachedCh) })
						return
					}
				}
				if err := backend.Write(context.Background(), sess.LocalID, protocol.ShellFrameStdin, chunk); err != nil {
					return
				}
			}
			if rerr != nil {
				return
			}
		}
	}()
	for {
		select {
		case <-ctx.Done():
			_ = backend.Detach(context.Background(), sess.LocalID)
			result.ExitCode = 130
			result.Detached = true
			return result, nil
		case <-detachedCh:
			result.Detached = true
			result.ExitCode = 0
			return result, nil
		default:
		}
		frame, err := backend.Read(ctx, sess.LocalID, 400*time.Millisecond)
		if err != nil {
			if ctx.Err() != nil {
				result.Detached = true
				result.ExitCode = 130
				return result, nil
			}
			_ = backend.Detach(context.Background(), sess.LocalID)
			return result, err
		}
		if frame.Type == 0 {
			continue
		}
		data, derr := Decode(frame.Data)
		if derr != nil {
			continue
		}
		switch frame.Type {
		case protocol.ShellFrameStdout:
			_, _ = opts.Stdout.Write(data)
		case protocol.ShellFrameStderr:
			_, _ = opts.Stderr.Write(data)
		case protocol.ShellFrameExit:
			var exit protocol.ShellExitFrame
			_ = json.Unmarshal(data, &exit)
			if exit.Error != "" {
				return result, errors.New(exit.Error)
			}
			result.ExitCode = exit.ExitCode
			return result, nil
		case protocol.ShellFrameError:
			var ef protocol.ShellErrorFrame
			_ = json.Unmarshal(data, &ef)
			return result, errors.New(ef.Message)
		}
	}
}

type ExecOptions struct {
	Target  string
	Cwd     string
	Timeout time.Duration
	JSON    bool
	Argv    []string
	Stdin   io.Reader
	Stdout  io.Writer
	Stderr  io.Writer
}

type ExecResult struct {
	ExitCode  int    `json:"exit_code"`
	Stdout    string `json:"stdout"`
	Stderr    string `json:"stderr"`
	SessionID string `json:"session_id"`
	Duration  int64  `json:"duration_ms"`
	TimedOut  bool   `json:"timed_out"`
	Cancelled bool   `json:"cancelled"`
	Truncated bool   `json:"truncated"`
}

type boundedBuffer struct {
	mu        sync.Mutex
	buf       []byte
	limit     int
	truncated bool
}

func (b *boundedBuffer) Write(p []byte) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if len(b.buf) >= b.limit {
		if len(p) > 0 {
			b.truncated = true
		}
		return
	}
	remain := b.limit - len(b.buf)
	if len(p) > remain {
		p = p[:remain]
		b.truncated = true
	}
	b.buf = append(b.buf, p...)
}

func (b *boundedBuffer) String() string {
	b.mu.Lock()
	defer b.mu.Unlock()
	data := b.buf
	if !utf8.Valid(data) {
		for len(data) > 0 && !utf8.Valid(data) {
			data = data[:len(data)-1]
		}
	}
	return string(bytes.Clone(data))
}

func (b *boundedBuffer) Truncated() bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.truncated
}

func RunExec(ctx context.Context, backend Backend, opts ExecOptions) (ExecResult, error) {
	start := time.Now()
	result := ExecResult{}
	if len(opts.Argv) == 0 {
		return result, &UsageError{Message: "exec requires a command after --"}
	}
	if opts.Stderr == nil {
		opts.Stderr = io.Discard
	}
	if opts.Stdout == nil {
		opts.Stdout = io.Discard
	}
	var stdoutBuf, stderrBuf boundedBuffer
	stdoutBuf.limit = protocol.MaxExecOutputBytes
	stderrBuf.limit = protocol.MaxExecOutputBytes
	sess, err := backend.Open(ctx, opts.Target, protocol.ShellKindExec, opts.Cwd, 0, 0, opts.Argv)
	if err != nil {
		return result, err
	}
	result.SessionID = sess.SessionID
	waitCtx, cancelWait := context.WithTimeout(ctx, protocol.ShellApprovalTTL+5*time.Second)
	sess, err = backend.WaitApproval(waitCtx, sess.LocalID)
	cancelWait()
	if err != nil {
		if ctx.Err() != nil {
			_ = backend.Cancel(context.Background(), sess.LocalID)
			return result, nil
		}
		_ = backend.Cancel(context.Background(), sess.LocalID)
		return result, err
	}
	result.SessionID = sess.SessionID
	if _, err := backend.Attach(ctx, sess.LocalID); err != nil {
		_ = backend.Cancel(context.Background(), sess.LocalID)
		return result, err
	}
	runCtx, cancelRun := context.WithCancel(ctx)
	defer cancelRun()
	var timedOut bool
	if opts.Timeout > 0 {
		timer := time.AfterFunc(opts.Timeout, func() {
			timedOut = true
			cancelRun()
		})
		defer timer.Stop()
	}
	var stdinDone sync.Once
	if opts.Stdin != nil {
		go func() {
			buf := make([]byte, 4096)
			for {
				n, rerr := opts.Stdin.Read(buf)
				if n > 0 {
					if werr := backend.Write(runCtx, sess.LocalID, protocol.ShellFrameStdin, buf[:n]); werr != nil {
						return
					}
				}
				if rerr != nil {
					return
				}
			}
		}()
	}
	_ = stdinDone
	cancelled := false
	var exitCode int
loop:
	for {
		frame, err := backend.Read(runCtx, sess.LocalID, 250*time.Millisecond)
		if err != nil {
			if runCtx.Err() != nil {
				break
			}
			backendCancel(context.Background(), backend, sess.LocalID)
			return result, err
		}
		if frame.Type == 0 {
			if runCtx.Err() != nil {
				break
			}
			continue
		}
		data, derr := Decode(frame.Data)
		if derr != nil {
			continue
		}
		switch frame.Type {
		case protocol.ShellFrameStdout:
			if opts.JSON {
				stdoutBuf.Write(data)
			} else {
				_, _ = opts.Stdout.Write(data)
			}
		case protocol.ShellFrameStderr:
			if opts.JSON {
				stderrBuf.Write(data)
			} else {
				_, _ = opts.Stderr.Write(data)
			}
		case protocol.ShellFrameExit:
			var exit protocol.ShellExitFrame
			_ = json.Unmarshal(data, &exit)
			exitCode = exit.ExitCode
			break loop
		case protocol.ShellFrameError:
			var ef protocol.ShellErrorFrame
			_ = json.Unmarshal(data, &ef)
			backendCancel(context.Background(), backend, sess.LocalID)
			return result, errors.New(ef.Message)
		}
	}
	if timedOut {
		backendCancel(context.Background(), backend, sess.LocalID)
		result.TimedOut = true
		exitCode = 124
	} else if ctx.Err() != nil && !timedOut {
		backendCancel(context.Background(), backend, sess.LocalID)
		result.Cancelled = true
		cancelled = true
		exitCode = 130
	} else {
		_ = backend.Cancel(context.Background(), sess.LocalID)
	}
	_ = cancelled
	result.ExitCode = exitCode
	result.Duration = time.Since(start).Milliseconds()
	if opts.JSON {
		result.Stdout = stdoutBuf.String()
		result.Stderr = stderrBuf.String()
		result.Truncated = stdoutBuf.Truncated() || stderrBuf.Truncated()
	}
	return result, nil
}

func backendCancel(ctx context.Context, backend Backend, localID string) {
	_ = backend.Cancel(ctx, localID)
}

type UsageError struct {
	Message string
}

func (e *UsageError) Error() string { return e.Message }

type ExitError struct {
	Code int
}

func (e *ExitError) Error() string {
	return fmt.Sprintf("exit status %d", e.Code)
}

func ClampExit(code int) int {
	if code == 0 {
		return 0
	}
	if code < 0 {
		return 1
	}
	if code > 255 {
		return 255
	}
	return code
}

func HumanSession(sr SessionResult) string {
	if sr.Detached {
		return fmt.Sprintf("Detached from session %s. Reattach with: taildots shell HOST --attach %s", sr.SessionID, sr.SessionID)
	}
	return ""
}

func NormalizeCwd(cwd string) (string, error) {
	cwd = strings.TrimSpace(cwd)
	if cwd == "" {
		return "", nil
	}
	if !strings.HasPrefix(cwd, "/") {
		return "", &UsageError{Message: "--cwd must be an absolute path"}
	}
	return cwd, nil
}
