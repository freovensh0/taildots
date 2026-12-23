package shell

import (
	"encoding/json"
	"errors"
	"io"
	"os"
	"os/exec"
	"sync"
	"syscall"
	"time"

	"github.com/creack/pty"

	"github.com/freovensh0/taildots/internal/protocol"
)

type Stream struct {
	session *Session
	sub     *subscriber
}

type subscriber struct {
	ch   chan outFrame
	once sync.Once
}

type outFrame struct {
	kind    byte
	payload []byte
}

func (s *Stream) Next(ctxDone <-chan struct{}) (byte, []byte, bool) {
	select {
	case f, ok := <-s.sub.ch:
		if !ok {
			return 0, nil, false
		}
		return f.kind, f.payload, true
	case <-ctxDone:
		return 0, nil, false
	}
}

func (s *Stream) Detach() {
	if s == nil || s.session == nil || s.sub == nil {
		return
	}
	s.session.detach(s.sub)
}

func (s *Stream) WriteInput(data []byte) {
	s.session.writeInput(data)
}

func (s *Stream) Resize(cols, rows int) {
	s.session.resize(cols, rows)
}

type Session struct {
	ID         string
	ApprovalID string
	NodeID     string
	Name       string
	Kind       string
	Cwd        string
	Argv       []string
	Cols       int
	Rows       int
	Status     string
	CreatedAt  time.Time
	DetachedAt time.Time
	TokenHash  string

	done chan struct{}

	mu           sync.Mutex
	ptmx         *os.File
	cmd          *exec.Cmd
	inPipe       io.WriteCloser
	subs         map[*subscriber]struct{}
	pumpWG       sync.WaitGroup
	pendingBack  []outFrame
	pendingBytes int
	attachedOnce bool
	finished     bool
	exitCode     int
	closeOne     sync.Once
}

func (s *Session) startPTY(shellPath, cwd string, cols, rows int) error {
	cmd := exec.Command(shellPath)
	cmd.Dir = cwd
	env := os.Environ()
	env = setEnv(env, "TERM", "xterm-256color")
	cmd.Env = env
	ptmx, err := pty.StartWithSize(cmd, &pty.Winsize{Cols: uint16(cols), Rows: uint16(rows)})
	if err != nil {
		return err
	}
	s.cmd = cmd
	s.ptmx = ptmx
	s.subs = map[*subscriber]struct{}{}
	go s.pumpPTY()
	return nil
}

func setEnv(env []string, key, value string) []string {
	prefix := key + "="
	for i, item := range env {
		if len(item) >= len(prefix) && item[:len(prefix)] == prefix {
			env[i] = prefix + value
			return env
		}
	}
	return append(env, prefix+value)
}

func (s *Session) pumpPTY() {
	buf := make([]byte, 32*1024)
	for {
		n, err := s.ptmx.Read(buf)
		if n > 0 {
			data := append([]byte(nil), buf[:n]...)
			s.broadcast(protocol.ShellFrameStdout, data)
		}
		if err != nil {
			return
		}
	}
}

func (s *Session) startExec(cwd string, argv []string) error {
	cmd := exec.Command(argv[0], argv[1:]...)
	cmd.Dir = cwd
	cmd.Env = os.Environ()
	stdin, err := cmd.StdinPipe()
	if err != nil {
		return err
	}
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return err
	}
	stderr, err := cmd.StderrPipe()
	if err != nil {
		return err
	}
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	if err := cmd.Start(); err != nil {
		return err
	}
	s.cmd = cmd
	s.inPipe = stdin
	s.subs = map[*subscriber]struct{}{}
	s.pumpWG.Add(2)
	go func() { defer s.pumpWG.Done(); s.pumpPipe(stdout, protocol.ShellFrameStdout) }()
	go func() { defer s.pumpWG.Done(); s.pumpPipe(stderr, protocol.ShellFrameStderr) }()
	return nil
}

func (s *Session) pumpPipe(r io.Reader, kind byte) {
	buf := make([]byte, 32*1024)
	for {
		n, err := r.Read(buf)
		if n > 0 {
			s.broadcast(kind, append([]byte(nil), buf[:n]...))
		}
		if err != nil {
			return
		}
	}
}

func (s *Session) wait() int {
	code := 0
	if s.cmd != nil {
		if s.Kind == protocol.ShellKindExec {
			s.pumpWG.Wait()
		}
		err := s.cmd.Wait()
		var exitErr *exec.ExitError
		if errors.As(err, &exitErr) {
			code = exitErr.ExitCode()
		} else if err != nil {
			code = 1
		}
	}
	s.mu.Lock()
	s.exitCode = code
	s.mu.Unlock()
	if s.ptmx != nil {
		_ = s.ptmx.Close()
	}
	return code
}

func (s *Session) finish(code int) {
	s.closeOne.Do(func() {
		payload, _ := json.Marshal(protocol.ShellExitFrame{ExitCode: code})
		s.mu.Lock()
		s.finished = true
		subs := make([]*subscriber, 0, len(s.subs))
		for sub := range s.subs {
			subs = append(subs, sub)
		}
		s.subs = map[*subscriber]struct{}{}
		s.mu.Unlock()
		for _, sub := range subs {
			sub.send(protocol.ShellFrameExit, payload)
			sub.close()
		}
		close(s.done)
	})
}

func (s *Session) terminate() {
	if s.cmd != nil && s.cmd.Process != nil {
		pgid := -s.cmd.Process.Pid
		_ = syscall.Kill(pgid, syscall.SIGHUP)
		_ = syscall.Kill(pgid, syscall.SIGTERM)
	}
	if s.ptmx != nil {
		_ = s.ptmx.Close()
	}
}

func (s *Session) attach() *Stream {
	sub := &subscriber{ch: make(chan outFrame, 256)}
	s.mu.Lock()
	if s.finished {
		backlog := s.pendingBack
		s.pendingBack = nil
		s.pendingBytes = 0
		exitCode := s.exitCode
		s.mu.Unlock()
		for _, f := range backlog {
			sub.send(f.kind, f.payload)
		}
		sub.send(protocol.ShellFrameExit, mustJSON(protocol.ShellExitFrame{ExitCode: exitCode}))
		sub.close()
		return &Stream{session: s, sub: sub}
	}
	if s.subs == nil {
		s.subs = map[*subscriber]struct{}{}
	}
	s.subs[sub] = struct{}{}
	s.DetachedAt = time.Time{}
	s.attachedOnce = true
	backlog := s.pendingBack
	s.pendingBack = nil
	s.pendingBytes = 0
	s.mu.Unlock()
	for _, f := range backlog {
		sub.send(f.kind, f.payload)
	}
	return &Stream{session: s, sub: sub}
}

func (s *Session) detach(sub *subscriber) {
	s.mu.Lock()
	if _, ok := s.subs[sub]; ok {
		delete(s.subs, sub)
		sub.close()
		if len(s.subs) == 0 && s.Kind == protocol.ShellKindSession {
			s.Status = protocol.ShellSessionDetached
			s.DetachedAt = time.Now()
		}
	}
	s.mu.Unlock()
}

func (s *Session) broadcast(kind byte, data []byte) {
	s.mu.Lock()
	if len(s.subs) == 0 && !s.attachedOnce && s.pendingBytes < 1<<20 {
		s.pendingBack = append(s.pendingBack, outFrame{kind: kind, payload: append([]byte(nil), data...)})
		s.pendingBytes += len(data)
	}
	for sub := range s.subs {
		sub.send(kind, data)
	}
	s.mu.Unlock()
}

func (sub *subscriber) send(kind byte, payload []byte) {
	select {
	case sub.ch <- outFrame{kind: kind, payload: append([]byte(nil), payload...)}:
	default:
	}
}

func (sub *subscriber) close() {
	sub.once.Do(func() { close(sub.ch) })
}

func (s *Session) writeInput(data []byte) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.ptmx != nil {
		_, _ = s.ptmx.Write(data)
		return
	}
	if s.inPipe != nil {
		_, _ = s.inPipe.Write(data)
	}
}

func (s *Session) resize(cols, rows int) {
	cols, rows = clampSize(cols, rows)
	s.mu.Lock()
	defer s.mu.Unlock()
	s.Cols = cols
	s.Rows = rows
	if s.ptmx != nil {
		_ = pty.Setsize(s.ptmx, &pty.Winsize{Cols: uint16(cols), Rows: uint16(rows)})
	}
}

func (s *Session) isDetachedIdle(now time.Time) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if len(s.subs) > 0 || s.DetachedAt.IsZero() {
		return false
	}
	return now.Sub(s.DetachedAt) > protocol.ShellIdleTimeout
}

func (s *Session) Info() protocol.ShellSessionInfo {
	s.mu.Lock()
	defer s.mu.Unlock()
	attached := len(s.subs) > 0
	return protocol.ShellSessionInfo{
		SessionID:  s.ID,
		PeerID:     s.NodeID,
		PeerName:   s.Name,
		Kind:       s.Kind,
		Cwd:        s.Cwd,
		Argv:       append([]string(nil), s.Argv...),
		Cols:       s.Cols,
		Rows:       s.Rows,
		Status:     s.Status,
		Attached:   attached,
		CreatedAt:  s.CreatedAt,
		DetachedAt: s.DetachedAt,
	}
}

func mustJSON(v any) []byte {
	raw, _ := json.Marshal(v)
	return raw
}
