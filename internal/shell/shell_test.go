package shell

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/store"
)

type captureNotifier struct {
	mu     sync.Mutex
	titles []string
	bodies []string
}

func (n *captureNotifier) Notify(title, body string) error {
	n.mu.Lock()
	defer n.mu.Unlock()
	n.titles = append(n.titles, title)
	n.bodies = append(n.bodies, body)
	return nil
}

func newTestManager(t *testing.T) (*Manager, *store.Store, *captureNotifier) {
	t.Helper()
	st, err := store.Open(filepath.Join(t.TempDir(), "taildots.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = st.Close() })
	n := &captureNotifier{}
	m := NewManager(st, n)
	t.Cleanup(m.Close)
	return m, st, n
}

func pairedPeer(t *testing.T, st *store.Store, grants protocol.Grants) protocol.Device {
	t.Helper()
	if err := st.UpsertDevice(protocol.Device{NodeID: "peer-1", Name: "phone"}); err != nil {
		t.Fatal(err)
	}
	if err := st.SetDevicePaired("peer-1", "phone", grants, protocol.HashToken("tok"), "out"); err != nil {
		t.Fatal(err)
	}
	dev, err := st.GetDevice("peer-1")
	if err != nil {
		t.Fatal(err)
	}
	return dev
}

func waitFrame(t *testing.T, stream *Stream, want byte, timeout time.Duration) []byte {
	t.Helper()
	deadline := time.Now().Add(timeout)
	var acc []byte
	for time.Now().Before(deadline) {
		ctx, cancel := context.WithTimeout(context.Background(), time.Until(deadline))
		kind, payload, ok := stream.Next(ctx.Done())
		cancel()
		if !ok {
			break
		}
		if kind == want {
			return payload
		}
		if kind == protocol.ShellFrameStdout || kind == protocol.ShellFrameStderr {
			acc = append(acc, payload...)
		}
	}
	t.Fatalf("frame %d not received, stdout=%q", want, string(acc))
	return nil
}

func TestRequestRequiresGrantAndValidCwd(t *testing.T) {
	m, st, _ := newTestManager(t)
	devNoShell := pairedPeer(t, st, protocol.Grants{Send: true})
	if _, err := m.Request(devNoShell, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession}); protocol.ErrorCode(err) != protocol.CodeForbidden {
		t.Fatalf("no shell grant error = %v", err)
	}
	dev := pairedPeer(t, st, protocol.Grants{Send: true, Shell: true})
	if _, err := m.Request(dev, protocol.ShellRequestPayload{Kind: "bogus"}); protocol.ErrorCode(err) != protocol.CodeBadRequest {
		t.Fatalf("bad kind error = %v", err)
	}
	if _, err := m.Request(dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindExec}); protocol.ErrorCode(err) != protocol.CodeBadRequest {
		t.Fatalf("empty argv error = %v", err)
	}
	if _, err := m.Request(dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession, Cwd: "relative"}); protocol.ErrorCode(err) != protocol.CodeBadRequest {
		t.Fatalf("relative cwd error = %v", err)
	}
	if _, err := m.Request(dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession, Cwd: filepath.Join(t.TempDir(), "missing")}); protocol.ErrorCode(err) != protocol.CodeBadRequest {
		t.Fatalf("missing cwd error = %v", err)
	}
}

func TestSessionApprovalDenyExpireAndNotifyNoContent(t *testing.T) {
	m, st, notifier := newTestManager(t)
	dev := pairedPeer(t, st, protocol.Grants{Send: true, Shell: true})
	resp, err := m.Request(dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession, Argv: []string{"secret-command"}})
	if err != nil {
		t.Fatal(err)
	}
	if resp.Status != protocol.ShellStatusPending || resp.ApprovalID == "" {
		t.Fatalf("request response = %+v", resp)
	}
	incoming, err := m.ListIncoming(time.Now())
	if err != nil || len(incoming) != 1 || incoming[0].Name != "phone" {
		t.Fatalf("incoming = %+v err=%v", incoming, err)
	}
	if len(notifier.bodies) != 1 || strings.Contains(notifier.bodies[0]+notifier.titles[0], "secret-command") {
		t.Fatalf("notification leaked content: %v %v", notifier.titles, notifier.bodies)
	}
	if err := m.Deny(resp.ApprovalID); err != nil {
		t.Fatal(err)
	}
	if _, err := m.Approve(resp.ApprovalID, false); protocol.ErrorCode(err) != protocol.CodeDenied {
		t.Fatalf("approve denied error = %v", err)
	}
	if err := m.Deny(resp.ApprovalID); protocol.ErrorCode(err) != protocol.CodeConflict {
		t.Fatalf("second deny error = %v", err)
	}

	resp2, err := m.Request(dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession})
	if err != nil {
		t.Fatal(err)
	}
	if err := m.Deny(resp2.ApprovalID); err != nil {
		t.Fatal(err)
	}
	poll, err := m.Poll("peer-1", resp2.ApprovalID)
	if err != nil || poll.Status != protocol.ShellStatusDenied {
		t.Fatalf("poll denied = %+v err=%v", poll, err)
	}
	if _, err := m.Poll("other-peer", resp2.ApprovalID); protocol.ErrorCode(err) != protocol.CodeForbidden {
		t.Fatalf("poll foreign error = %v", err)
	}
	if err := m.Cancel("peer-1", resp2.ApprovalID); protocol.ErrorCode(err) != protocol.CodeConflict {
		t.Fatalf("cancel denied error = %v", err)
	}

	resp3, err := m.Request(dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession})
	if err != nil {
		t.Fatal(err)
	}
	if err := st.SetShellApprovalStatus(resp3.ApprovalID, protocol.ShellStatusPending); err != nil {
		t.Fatal(err)
	}
	if _, err := st.GetShellApproval(resp3.ApprovalID); err != nil {
		t.Fatal(err)
	}
	if err := m.Cancel("peer-1", resp3.ApprovalID); err != nil {
		t.Fatal(err)
	}

	if err := st.CreateShellApproval(protocol.ShellApprovalRecord{ID: "exp-1", NodeID: "peer-1", Name: "phone", Kind: protocol.ShellKindSession, Status: protocol.ShellStatusPending, CreatedAt: time.Now().Add(-3 * time.Minute), ExpiresAt: time.Now().Add(-time.Minute)}, "/tmp", nil, 80, 24); err != nil {
		t.Fatal(err)
	}
	if _, err := m.Approve("exp-1", false); protocol.ErrorCode(err) != protocol.CodeExpired {
		t.Fatalf("expired approve error = %v", err)
	}
	if err := st.SetShellApprovalStatus("exp-1", protocol.ShellStatusPending); err != nil {
		t.Fatal(err)
	}
	if err := m.Cancel("peer-1", "exp-1"); protocol.ErrorCode(err) != protocol.CodeExpired {
		t.Fatalf("expired cancel error = %v", err)
	}
	list, err := m.ListIncoming(time.Now())
	if err != nil || len(list) != 0 {
		t.Fatalf("incoming after expiry = %+v err=%v", list, err)
	}
}

func TestSessionApprovePTYAttachInputResizeExit(t *testing.T) {
	m, st, _ := newTestManager(t)
	dev := pairedPeer(t, st, protocol.Grants{Send: true, Shell: true})
	resp, err := m.Request(dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession, Cols: 90, Rows: 30})
	if err != nil {
		t.Fatal(err)
	}
	approved, err := m.Approve(resp.ApprovalID, false)
	if err != nil {
		t.Fatal(err)
	}
	if approved.Status != protocol.ShellStatusApproved || approved.SessionID == "" || approved.SessionToken == "" {
		t.Fatalf("approved = %+v", approved)
	}
	poll, err := m.Poll("peer-1", resp.ApprovalID)
	if err != nil || poll.SessionID != approved.SessionID || poll.SessionToken != approved.SessionToken {
		t.Fatalf("poll = %+v err=%v", poll, err)
	}
	if _, err := m.Attach("peer-1", approved.SessionID, "wrong"); protocol.ErrorCode(err) != protocol.CodeUnauthorized {
		t.Fatalf("wrong token error = %v", err)
	}
	if _, err := m.Attach("other", approved.SessionID, approved.SessionToken); protocol.ErrorCode(err) != protocol.CodeForbidden {
		t.Fatalf("foreign attach error = %v", err)
	}
	stream, err := m.Attach("peer-1", approved.SessionID, approved.SessionToken)
	if err != nil {
		t.Fatal(err)
	}
	info, ok := m.SessionInfo(approved.SessionID)
	if !ok || !info.Attached || info.Status != protocol.ShellSessionAttached {
		t.Fatalf("session info = %+v ok=%v", info, ok)
	}
	stream.Resize(100, 40)
	stream.WriteInput([]byte("printf 'hello-%s\\n' \"$((40+2))\"\n"))
	out := string(waitFrame(t, stream, protocol.ShellFrameStdout, 5*time.Second))
	deadline := time.Now().Add(5 * time.Second)
	var buf []byte
	buf = append(buf, out...)
	for !strings.Contains(string(buf), "hello-42") && time.Now().Before(deadline) {
		chunk := waitFrame(t, stream, protocol.ShellFrameStdout, time.Second)
		buf = append(buf, chunk...)
	}
	if !strings.Contains(string(buf), "hello-42") {
		t.Fatalf("pty output = %q", string(buf))
	}
	stream.WriteInput([]byte("exit 7\n"))
	exitRaw := waitFrame(t, stream, protocol.ShellFrameExit, 5*time.Second)
	var exit protocol.ShellExitFrame
	if err := json.Unmarshal(exitRaw, &exit); err != nil || exit.ExitCode != 7 {
		t.Fatalf("exit frame = %s err=%v", exitRaw, err)
	}
	stream.Detach()
	if _, ok := m.SessionInfo(approved.SessionID); ok {
		t.Fatal("session still present after exit")
	}
}

func TestSessionDetachReattachAndClose(t *testing.T) {
	m, st, _ := newTestManager(t)
	dev := pairedPeer(t, st, protocol.Grants{Send: true, Shell: true})
	resp, err := m.Request(dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession})
	if err != nil {
		t.Fatal(err)
	}
	approved, err := m.Approve(resp.ApprovalID, false)
	if err != nil {
		t.Fatal(err)
	}
	stream, err := m.Attach("peer-1", approved.SessionID, approved.SessionToken)
	if err != nil {
		t.Fatal(err)
	}
	stream.WriteInput([]byte("echo alive\n"))
	_ = waitFrame(t, stream, protocol.ShellFrameStdout, 5*time.Second)
	stream.Detach()
	info, ok := m.SessionInfo(approved.SessionID)
	if !ok || info.Attached || info.Status != protocol.ShellSessionDetached {
		t.Fatalf("detached info = %+v ok=%v", info, ok)
	}
	reattached, err := m.Attach("peer-1", approved.SessionID, approved.SessionToken)
	if err != nil {
		t.Fatal(err)
	}
	reattached.WriteInput([]byte("echo again\n"))
	out := string(waitFrame(t, reattached, protocol.ShellFrameStdout, 5*time.Second))
	deadline := time.Now().Add(5 * time.Second)
	for !strings.Contains(out, "again") && time.Now().Before(deadline) {
		out += string(waitFrame(t, reattached, protocol.ShellFrameStdout, time.Second))
	}
	if !strings.Contains(out, "again") {
		t.Fatalf("reattach output = %q", out)
	}
	if err := m.CloseSession(approved.SessionID); err != nil {
		t.Fatal(err)
	}
	if _, ok := m.SessionInfo(approved.SessionID); ok {
		t.Fatal("session still present after close")
	}
	if err := m.CloseSession(approved.SessionID); protocol.ErrorCode(err) != protocol.CodeNotFound {
		t.Fatalf("close missing error = %v", err)
	}
}

func TestExecStreamsExitCodeAndInput(t *testing.T) {
	m, st, _ := newTestManager(t)
	dev := pairedPeer(t, st, protocol.Grants{Send: true, Shell: true})
	resp, err := m.Request(dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindExec, Argv: []string{"/bin/sh", "-c", "printf out; printf err >&2; exit 3"}})
	if err != nil {
		t.Fatal(err)
	}
	approved, err := m.Approve(resp.ApprovalID, false)
	if err != nil {
		t.Fatal(err)
	}
	stream, err := m.Attach("peer-1", approved.SessionID, approved.SessionToken)
	if err != nil {
		t.Fatal(err)
	}
	var stdout, stderr []byte
	var exit protocol.ShellExitFrame
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		ctx, cancel := context.WithTimeout(context.Background(), time.Until(deadline))
		kind, payload, ok := stream.Next(ctx.Done())
		cancel()
		if !ok {
			break
		}
		switch kind {
		case protocol.ShellFrameStdout:
			stdout = append(stdout, payload...)
		case protocol.ShellFrameStderr:
			stderr = append(stderr, payload...)
		case protocol.ShellFrameExit:
			_ = json.Unmarshal(payload, &exit)
			goto done
		}
	}
done:
	if string(stdout) != "out" || string(stderr) != "err" || exit.ExitCode != 3 {
		t.Fatalf("exec stdout=%q stderr=%q exit=%+v", string(stdout), string(stderr), exit)
	}
}

func TestExecStdinAndStderrSeparation(t *testing.T) {
	m, st, _ := newTestManager(t)
	dev := pairedPeer(t, st, protocol.Grants{Send: true, Shell: true})
	resp, err := m.Request(dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindExec, Argv: []string{"/bin/sh", "-c", "read line; echo got:$line; echo note >&2"}})
	if err != nil {
		t.Fatal(err)
	}
	approved, err := m.Approve(resp.ApprovalID, false)
	if err != nil {
		t.Fatal(err)
	}
	stream, err := m.Attach("peer-1", approved.SessionID, approved.SessionToken)
	if err != nil {
		t.Fatal(err)
	}
	stream.WriteInput([]byte("hello\n"))
	var stdout, stderr []byte
	var exit protocol.ShellExitFrame
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		ctx, cancel := context.WithTimeout(context.Background(), time.Until(deadline))
		kind, payload, ok := stream.Next(ctx.Done())
		cancel()
		if !ok {
			break
		}
		switch kind {
		case protocol.ShellFrameStdout:
			stdout = append(stdout, payload...)
		case protocol.ShellFrameStderr:
			stderr = append(stderr, payload...)
		case protocol.ShellFrameExit:
			_ = json.Unmarshal(payload, &exit)
			deadline = time.Time{}
		}
	}
	if strings.TrimSpace(string(stdout)) != "got:hello" || strings.TrimSpace(string(stderr)) != "note" || exit.ExitCode != 0 {
		t.Fatalf("stdout=%q stderr=%q exit=%+v", string(stdout), string(stderr), exit)
	}
}

func TestTrustAutoApprovesAndRevokeClears(t *testing.T) {
	m, st, _ := newTestManager(t)
	dev := pairedPeer(t, st, protocol.Grants{Send: true, Shell: true})
	resp, err := m.Request(dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession})
	if err != nil {
		t.Fatal(err)
	}
	first, err := m.Approve(resp.ApprovalID, true)
	if err != nil {
		t.Fatal(err)
	}
	if first.Status != protocol.ShellStatusApproved {
		t.Fatalf("first = %+v", first)
	}
	until, trusted, err := st.GetShellTrust("peer-1", time.Now())
	if err != nil || !trusted || until.Before(time.Now().Add(14*time.Minute)) {
		t.Fatalf("trust = %v %v %v", until, trusted, err)
	}
	second, err := m.Request(dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession})
	if err != nil {
		t.Fatal(err)
	}
	if second.Status != protocol.ShellStatusApproved || second.SessionID == "" || second.SessionToken == "" {
		t.Fatalf("trusted request = %+v", second)
	}
	m.ClosePeer("peer-1")
	if _, trusted, _ := st.GetShellTrust("peer-1", time.Now()); trusted {
		t.Fatal("trust survived ClosePeer")
	}
	if _, ok := m.SessionInfo(second.SessionID); ok {
		t.Fatal("session survived ClosePeer")
	}
}

func TestLimitsCwdAndShutdown(t *testing.T) {
	m, st, _ := newTestManager(t)
	dev := pairedPeer(t, st, protocol.Grants{Send: true, Shell: true})
	for i := 0; i < protocol.MaxShellApprovals; i++ {
		if _, err := m.Request(dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession}); err != nil {
			t.Fatalf("request %d: %v", i, err)
		}
	}
	if _, err := m.Request(dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession}); protocol.ErrorCode(err) != protocol.CodeBusy {
		t.Fatalf("pending limit error = %v", err)
	}
	list, _ := m.ListIncoming(time.Now())
	approvedCount := 0
	for _, a := range list {
		if _, err := m.Approve(a.ApprovalID, false); err != nil {
			t.Fatalf("approve: %v", err)
		}
		approvedCount++
		if approvedCount == protocol.MaxShellSessions {
			break
		}
	}
	if _, err := m.Request(dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession}); protocol.ErrorCode(err) != protocol.CodeBusy {
		t.Fatalf("session limit error = %v", err)
	}
	m.Close()
	if len(m.Sessions()) != 0 {
		t.Fatalf("sessions after close = %+v", m.Sessions())
	}
	dir := t.TempDir()
	dev2 := pairedPeer(t, st, protocol.Grants{Send: true, Shell: true})
	m2, _, _ := newTestManager(t)
	resp, err := m2.Request(dev2, protocol.ShellRequestPayload{Kind: protocol.ShellKindExec, Cwd: dir, Argv: []string{"/bin/sh", "-c", "pwd"}})
	if err != nil {
		t.Fatal(err)
	}
	approved, err := m2.Approve(resp.ApprovalID, false)
	if err != nil {
		t.Fatal(err)
	}
	stream, err := m2.Attach("peer-1", approved.SessionID, approved.SessionToken)
	if err != nil {
		t.Fatal(err)
	}
	var out []byte
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		ctx, cancel := context.WithTimeout(context.Background(), time.Until(deadline))
		kind, payload, ok := stream.Next(ctx.Done())
		cancel()
		if !ok {
			break
		}
		if kind == protocol.ShellFrameStdout {
			out = append(out, payload...)
		}
		if kind == protocol.ShellFrameExit {
			break
		}
	}
	if strings.TrimSpace(string(out)) != dir {
		t.Fatalf("exec cwd output = %q want %q", string(out), dir)
	}
}

func TestExecMissingBinaryMarksFailed(t *testing.T) {
	m, st, _ := newTestManager(t)
	dev := pairedPeer(t, st, protocol.Grants{Send: true, Shell: true})
	resp, err := m.Request(dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindExec, Argv: []string{filepath.Join(t.TempDir(), "missing-bin")}})
	if err != nil {
		t.Fatal(err)
	}
	approved, err := m.Approve(resp.ApprovalID, false)
	if err != nil {
		t.Fatal(err)
	}
	if approved.Status != protocol.ShellStatusFailed || approved.Error == "" {
		t.Fatalf("missing binary approval = %+v", approved)
	}
	poll, err := m.Poll("peer-1", resp.ApprovalID)
	if err != nil || poll.Status != protocol.ShellStatusFailed {
		t.Fatalf("poll failed = %+v err=%v", poll, err)
	}
}

func TestReapDetachedIdleSessions(t *testing.T) {
	m, st, _ := newTestManager(t)
	dev := pairedPeer(t, st, protocol.Grants{Send: true, Shell: true})
	resp, err := m.Request(dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession})
	if err != nil {
		t.Fatal(err)
	}
	approved, err := m.Approve(resp.ApprovalID, false)
	if err != nil {
		t.Fatal(err)
	}
	stream, err := m.Attach("peer-1", approved.SessionID, approved.SessionToken)
	if err != nil {
		t.Fatal(err)
	}
	stream.Detach()
	m.mu.Lock()
	s := m.sessions[approved.SessionID]
	s.mu.Lock()
	s.DetachedAt = time.Now().Add(-protocol.ShellIdleTimeout - time.Minute)
	s.mu.Unlock()
	m.mu.Unlock()
	m.Reap(time.Now())
	if _, ok := m.SessionInfo(approved.SessionID); ok {
		t.Fatal("idle detached session not reaped")
	}
	_ = os.Remove("/nonexistent")
}
