package shellclient

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/freovensh0/taildots/internal/protocol"
)

type fakeBackend struct {
	mu             sync.Mutex
	opened         []string
	session        protocol.ShellClientSession
	waitErr        error
	attachErr      error
	frames         []protocol.ShellFrame
	readIndex      int
	written        []byte
	resized        [][2]int
	detached       bool
	cancelled      bool
	waitCalled     bool
	approvalStatus string
	readErr        error
	gateOnWrite    bool
}

func (f *fakeBackend) Open(ctx context.Context, target, kind, cwd string, cols, rows int, argv []string) (protocol.ShellClientSession, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.opened = append(f.opened, target+":"+kind)
	if f.session.LocalID == "" {
		f.session = protocol.ShellClientSession{LocalID: "local-1", ApprovalID: "appr-1", Status: protocol.ShellStatusPending, PeerID: target, Kind: kind}
	}
	return f.session, nil
}

func (f *fakeBackend) AttachExisting(ctx context.Context, target, sessionID string, cols, rows int) (protocol.ShellClientSession, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.opened = append(f.opened, target+":attach:"+sessionID)
	if f.session.LocalID == "" {
		f.session = protocol.ShellClientSession{LocalID: "local-1", Status: protocol.ShellStatusPending, PeerID: target, SessionID: sessionID}
	}
	return f.session, nil
}

func (f *fakeBackend) WaitApproval(ctx context.Context, localID string) (protocol.ShellClientSession, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.waitCalled = true
	if f.waitErr != nil {
		return f.session, f.waitErr
	}
	s := f.session
	s.Status = protocol.ShellStatusApproved
	s.SessionID = "sess-1"
	f.session = s
	return s, nil
}

func (f *fakeBackend) Attach(ctx context.Context, localID string) (protocol.ShellClientSession, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.attachErr != nil {
		return f.session, f.attachErr
	}
	s := f.session
	s.Status = "attached"
	f.session = s
	return s, nil
}

func (f *fakeBackend) Read(ctx context.Context, localID string, wait time.Duration) (protocol.ShellFrame, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.readErr != nil {
		return protocol.ShellFrame{}, f.readErr
	}
	if f.gateOnWrite && len(f.written) == 0 {
		return protocol.ShellFrame{}, nil
	}
	if f.readIndex >= len(f.frames) {
		select {
		case <-ctx.Done():
			return protocol.ShellFrame{}, ctx.Err()
		case <-time.After(5 * time.Millisecond):
		}
		return protocol.ShellFrame{}, nil
	}
	fr := f.frames[f.readIndex]
	f.readIndex++
	return fr, nil
}

func (f *fakeBackend) Write(ctx context.Context, localID string, kind byte, data []byte) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.written = append(f.written, data...)
	return nil
}

func (f *fakeBackend) Resize(ctx context.Context, localID string, cols, rows int) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.resized = append(f.resized, [2]int{cols, rows})
	return nil
}

func (f *fakeBackend) Detach(ctx context.Context, localID string) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.detached = true
	return nil
}

func (f *fakeBackend) Cancel(ctx context.Context, localID string) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.cancelled = true
	return nil
}

func frame(kind byte, payload string) protocol.ShellFrame {
	return protocol.ShellFrame{Type: kind, Data: Encode([]byte(payload))}
}

func TestRunSessionOutputExitResizeAndInput(t *testing.T) {
	exitRaw, _ := json.Marshal(protocol.ShellExitFrame{ExitCode: 5})
	backend := &fakeBackend{gateOnWrite: true, frames: []protocol.ShellFrame{
		frame(protocol.ShellFrameStdout, "hello"),
		frame(protocol.ShellFrameStderr, "oops"),
		{Type: protocol.ShellFrameExit, Data: Encode(exitRaw)},
	}}
	var stdout, stderr bytes.Buffer
	restored := false
	sr, err := RunSession(context.Background(), backend, SessionOptions{
		Target:     "laptop",
		Stdin:      strings.NewReader("abc"),
		Stdout:     &stdout,
		Stderr:     &stderr,
		IsTerminal: func() bool { return true },
		GetSize:    func() (int, int, bool) { return 120, 40, true },
		SetRaw:     func() (func(), error) { return func() { restored = true }, nil },
	})
	if err != nil {
		t.Fatal(err)
	}
	if sr.ExitCode != 5 || sr.Detached || !restored {
		t.Fatalf("session result = %+v restored=%v", sr, restored)
	}
	if stdout.String() != "hello" || stderr.String() != "oops" {
		t.Fatalf("stdout=%q stderr=%q", stdout.String(), stderr.String())
	}
	if !backend.waitCalled || len(backend.resized) == 0 || backend.resized[0] != [2]int{120, 40} {
		t.Fatalf("resize calls = %+v wait=%v", backend.resized, backend.waitCalled)
	}
	backend.mu.Lock()
	written := string(backend.written)
	backend.mu.Unlock()
	if written != "abc" {
		t.Fatalf("written = %q", written)
	}
}

func TestRunSessionRequiresTTYAndHandlesDenied(t *testing.T) {
	backend := &fakeBackend{}
	var out bytes.Buffer
	_, err := RunSession(context.Background(), backend, SessionOptions{
		Target:     "laptop",
		Stdin:      strings.NewReader(""),
		Stdout:     &out,
		Stderr:     &out,
		IsTerminal: func() bool { return false },
		GetSize:    func() (int, int, bool) { return 80, 24, true },
	})
	var ue *UsageError
	if !errors.As(err, &ue) {
		t.Fatalf("non-tty error = %v", err)
	}
	backend = &fakeBackend{waitErr: &protocol.APIError{Code: protocol.CodeDenied, Message: "shell request denied"}}
	_, err = RunSession(context.Background(), backend, SessionOptions{
		Target:     "laptop",
		Stdin:      strings.NewReader(""),
		Stdout:     &out,
		Stderr:     &out,
		IsTerminal: func() bool { return true },
		GetSize:    func() (int, int, bool) { return 80, 24, true },
		SetRaw:     func() (func(), error) { return func() {}, nil },
	})
	if protocol.ErrorCode(err) != protocol.CodeDenied || !backend.cancelled {
		t.Fatalf("denied error = %v cancelled=%v", err, backend.cancelled)
	}
}

func TestRunSessionDetachOnCtrlBracket(t *testing.T) {
	backend := &fakeBackend{}
	var out bytes.Buffer
	sr, err := RunSession(context.Background(), backend, SessionOptions{
		Target:     "laptop",
		Stdin:      strings.NewReader("ls\x1d"),
		Stdout:     &out,
		Stderr:     &out,
		IsTerminal: func() bool { return true },
		GetSize:    func() (int, int, bool) { return 80, 24, true },
		SetRaw:     func() (func(), error) { return func() {}, nil },
	})
	if err != nil {
		t.Fatal(err)
	}
	if !sr.Detached || !strings.Contains(HumanSession(sr), "sess-1") {
		t.Fatalf("detach result = %+v human=%q", sr, HumanSession(sr))
	}
	backend.mu.Lock()
	detached := backend.detached
	backend.mu.Unlock()
	if !detached {
		t.Fatal("backend not detached")
	}
}

func TestRunSessionAttachExistingAndAttachError(t *testing.T) {
	backend := &fakeBackend{attachErr: &protocol.APIError{Code: protocol.CodeForbidden, Message: "shell grant is off"}}
	var out bytes.Buffer
	_, err := RunSession(context.Background(), backend, SessionOptions{
		Target:     "laptop",
		AttachID:   "sess-old",
		Stdin:      strings.NewReader(""),
		Stdout:     &out,
		Stderr:     &out,
		IsTerminal: func() bool { return true },
		GetSize:    func() (int, int, bool) { return 80, 24, true },
		SetRaw:     func() (func(), error) { return func() {}, nil },
	})
	if protocol.ErrorCode(err) != protocol.CodeForbidden {
		t.Fatalf("attach error = %v", err)
	}
	if len(backend.opened) == 0 || !strings.HasSuffix(backend.opened[0], ":attach:sess-old") {
		t.Fatalf("opened = %+v", backend.opened)
	}
}

func TestRunExecJSONStreamsAndExit(t *testing.T) {
	exitRaw, _ := json.Marshal(protocol.ShellExitFrame{ExitCode: 3})
	backend := &fakeBackend{frames: []protocol.ShellFrame{
		frame(protocol.ShellFrameStdout, "out-"),
		frame(protocol.ShellFrameStdout, "more"),
		frame(protocol.ShellFrameStderr, "err"),
		{Type: protocol.ShellFrameExit, Data: Encode(exitRaw)},
	}}
	res, err := RunExec(context.Background(), backend, ExecOptions{
		Target: "laptop",
		Argv:   []string{"/bin/echo", "hi"},
		JSON:   true,
		Stdin:  strings.NewReader(""),
	})
	if err != nil {
		t.Fatal(err)
	}
	if res.ExitCode != 3 || res.Stdout != "out-more" || res.Stderr != "err" || res.TimedOut || res.Cancelled || res.Truncated {
		t.Fatalf("exec result = %+v", res)
	}
	if res.SessionID != "sess-1" || res.Duration < 0 {
		t.Fatalf("exec meta = %+v", res)
	}
	if len(backend.opened) == 0 || backend.opened[0] != "laptop:exec" {
		t.Fatalf("opened = %+v", backend.opened)
	}
}

func TestRunExecLiveStreamsNoJSON(t *testing.T) {
	exitRaw, _ := json.Marshal(protocol.ShellExitFrame{ExitCode: 0})
	backend := &fakeBackend{frames: []protocol.ShellFrame{
		frame(protocol.ShellFrameStdout, "live"),
		frame(protocol.ShellFrameStderr, "err"),
		{Type: protocol.ShellFrameExit, Data: Encode(exitRaw)},
	}}
	var stdout, stderr bytes.Buffer
	res, err := RunExec(context.Background(), backend, ExecOptions{
		Target: "laptop",
		Argv:   []string{"/bin/true"},
		Stdout: &stdout,
		Stderr: &stderr,
	})
	if err != nil {
		t.Fatal(err)
	}
	if res.ExitCode != 0 || res.Stdout != "" || res.Stderr != "" || stdout.String() != "live" || stderr.String() != "err" {
		t.Fatalf("live result = %+v stdout=%q stderr=%q", res, stdout.String(), stderr.String())
	}
}

func TestRunExecValidationAndErrors(t *testing.T) {
	backend := &fakeBackend{}
	if _, err := RunExec(context.Background(), backend, ExecOptions{Target: "laptop"}); err == nil {
		t.Fatal("missing argv should error")
	}
	backend = &fakeBackend{waitErr: &protocol.APIError{Code: protocol.CodeDenied, Message: "denied"}}
	if _, err := RunExec(context.Background(), backend, ExecOptions{Target: "laptop", Argv: []string{"x"}}); protocol.ErrorCode(err) != protocol.CodeDenied {
		t.Fatalf("denied exec error = %v", err)
	}
}

func TestRunExecTimeoutAndCancel(t *testing.T) {
	backend := &fakeBackend{}
	ctx, cancel := context.WithCancel(context.Background())
	go func() {
		time.Sleep(80 * time.Millisecond)
		cancel()
	}()
	res, err := RunExec(ctx, backend, ExecOptions{Target: "laptop", Argv: []string{"sleep"}, Timeout: 30 * time.Millisecond})
	if err != nil {
		t.Fatal(err)
	}
	if !res.TimedOut {
		t.Fatalf("timeout result = %+v", res)
	}
}

func TestBoundedBufferTruncatesAndKeepsValidUTF8(t *testing.T) {
	b := boundedBuffer{limit: 4}
	b.Write([]byte("abcdef"))
	if b.String() != "abcd" || !b.Truncated() {
		t.Fatalf("buffer = %q truncated=%v", b.String(), b.Truncated())
	}
	b2 := boundedBuffer{limit: 4}
	b2.Write([]byte("a\xc3\xa9"))
	if got := b2.String(); got != "aé" || b2.Truncated() {
		t.Fatalf("utf8 buffer = %q truncated=%v", got, b2.Truncated())
	}
}

func TestEncodeDecodeAndClamp(t *testing.T) {
	raw := Encode([]byte("abc"))
	got, err := Decode(raw)
	if err != nil || string(got) != "abc" {
		t.Fatalf("decode = %q err=%v", string(got), err)
	}
	if ClampExit(0) != 0 || ClampExit(-1) != 1 || ClampExit(300) != 255 || ClampExit(7) != 7 {
		t.Fatal("clamp mismatch")
	}
	if _, err := NormalizeCwd("relative"); err == nil {
		t.Fatal("relative cwd should fail")
	}
	if cwd, err := NormalizeCwd("/tmp"); err != nil || cwd != "/tmp" {
		t.Fatalf("cwd = %q err=%v", cwd, err)
	}
}

func TestBoundedBufferDropsIncompleteUTF8Tail(t *testing.T) {
	b := boundedBuffer{limit: 4}
	b.Write([]byte("ab\xc3"))
	if got := b.String(); got != "ab" {
		t.Fatalf("partial utf8 = %q", got)
	}
}
