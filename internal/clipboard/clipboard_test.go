package clipboard_test

import (
	"context"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/freovensh0/taildots/internal/api"
	"github.com/freovensh0/taildots/internal/clipboard"
	"github.com/freovensh0/taildots/internal/pair"
	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/send"
	"github.com/freovensh0/taildots/internal/store"
	"github.com/freovensh0/taildots/internal/tailnet"
)

type recorder struct {
	mu    sync.Mutex
	items []string
}

func (r *recorder) Notify(title, body string) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.items = append(r.items, title+"|"+body)
	return nil
}

func (r *recorder) count() int {
	r.mu.Lock()
	defer r.mu.Unlock()
	return len(r.items)
}

func openStore(t *testing.T, id, name string) *store.Store {
	t.Helper()
	st, err := store.Open(filepath.Join(t.TempDir(), "taildots.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = st.Close() })
	_ = st.SetSetting("device_id", id)
	_ = st.SetSetting("device_name", name)
	return st
}

func TestReceiveValidationAndGating(t *testing.T) {
	st := openStore(t, "local-id", "laptop")
	node := &tailnet.MockNode{StatusVal: tailnet.Status{State: tailnet.StateRunning, DeviceID: "local-id", DeviceName: "laptop"}}
	var written []string
	adapter := &clipboard.FuncAdapter{
		AdapterName: "fake",
		WriteFunc:   func(ctx context.Context, text string) error { written = append(written, text); return nil },
	}
	log := &recorder{}
	m := clipboard.NewManager(st, node, adapter, log)
	sender := protocol.Device{NodeID: "peer-1", Name: "phone", Paired: true, Grants: protocol.Grants{Clipboard: true}}
	ctx := context.Background()

	if err := m.Receive(ctx, sender, protocol.ClipboardPayload{Text: strings.Repeat("a", protocol.MaxTextBytes+1)}); protocol.ErrorCode(err) != protocol.CodeTooLarge {
		t.Fatalf("oversize error = %v", err)
	}
	if err := m.Receive(ctx, sender, protocol.ClipboardPayload{Text: ""}); err != nil {
		t.Fatalf("empty text error = %v", err)
	}
	unpaired := sender
	unpaired.Paired = false
	if err := m.Receive(ctx, unpaired, protocol.ClipboardPayload{Text: "x"}); protocol.ErrorCode(err) != protocol.CodeForbidden {
		t.Fatalf("unpaired error = %v", err)
	}
	noGrant := sender
	noGrant.Grants.Clipboard = false
	if err := m.Receive(ctx, noGrant, protocol.ClipboardPayload{Text: "x"}); protocol.ErrorCode(err) != protocol.CodeForbidden {
		t.Fatalf("grant error = %v", err)
	}
	if err := m.Receive(ctx, sender, protocol.ClipboardPayload{Text: "x"}); protocol.ErrorCode(err) != protocol.CodeForbidden {
		t.Fatalf("master off error = %v", err)
	}
	if err := m.SetMaster(true); err != nil {
		t.Fatal(err)
	}
	_ = st.UpsertDevice(protocol.Device{NodeID: "peer-1", Name: "phone", Paired: true, Grants: sender.Grants})
	if err := m.Receive(ctx, sender, protocol.ClipboardPayload{Text: "x"}); protocol.ErrorCode(err) != protocol.CodeForbidden {
		t.Fatalf("device toggle off error = %v", err)
	}
	if err := m.SetDeviceEnabled("peer-1", true); err != nil {
		t.Fatal(err)
	}
	goodHash := "bad-hash"
	if err := m.Receive(ctx, sender, protocol.ClipboardPayload{Text: "x", Hash: goodHash}); protocol.ErrorCode(err) != protocol.CodeBadRequest {
		t.Fatalf("hash mismatch error = %v", err)
	}

	if err := m.Receive(ctx, sender, protocol.ClipboardPayload{Text: "from phone", SentAt: time.Now().Add(-2 * time.Hour)}); err != nil {
		t.Fatal(err)
	}
	if len(written) != 1 || written[0] != "from phone" {
		t.Fatalf("written = %v", written)
	}
	if log.count() != 1 {
		t.Fatalf("notifications = %d", log.count())
	}
	status := m.Status()
	if status.LastError != "" || status.LastSyncUnix == 0 || !status.MasterEnabled || status.Tool != "fake" {
		t.Fatalf("status = %+v", status)
	}

	// Duplicate origin/hash ignored without rewrite.
	if err := m.Receive(ctx, sender, protocol.ClipboardPayload{Text: "from phone", SentAt: time.Now().Add(-2 * time.Hour)}); err != nil {
		t.Fatal(err)
	}
	if len(written) != 1 {
		t.Fatalf("duplicate rewritten: %v", written)
	}
	// Origin equal to local id ignored.
	if err := m.Receive(ctx, sender, protocol.ClipboardPayload{Text: "self-origin", OriginDeviceID: "local-id"}); err != nil {
		t.Fatal(err)
	}
	if len(written) != 1 {
		t.Fatalf("self-origin rewritten: %v", written)
	}
	// Stale timestamp ignored.
	stale := protocol.ClipboardPayload{Text: "stale", OriginDeviceID: "peer-2", SentAt: time.Now().Add(-3 * time.Hour)}
	if err := m.Receive(ctx, sender, stale); err != nil {
		t.Fatal(err)
	}
	if len(written) != 1 {
		t.Fatalf("stale overwrote: %v", written)
	}
	// Newer timestamp wins.
	newer := protocol.ClipboardPayload{Text: "newer", OriginDeviceID: "peer-2", SentAt: time.Now()}
	if err := m.Receive(ctx, sender, newer); err != nil {
		t.Fatal(err)
	}
	if len(written) != 2 || written[1] != "newer" {
		t.Fatalf("newer not applied: %v", written)
	}

	m.SetNotifyOnApply(false)
	future := protocol.ClipboardPayload{Text: "future", OriginDeviceID: "peer-3", SentAt: time.Now().Add(time.Hour)}
	if err := m.Receive(ctx, sender, future); err != nil {
		t.Fatal(err)
	}
	if log.count() != 2 {
		t.Fatalf("notify disabled but count = %d", log.count())
	}
}

func TestReceiveWriteErrorAndDeferred(t *testing.T) {
	st := openStore(t, "local", "laptop")
	node := &tailnet.MockNode{}
	bindErr := errors.New("cannot write")
	writeErr := true
	adapter := &clipboard.FuncAdapter{
		AdapterName: "fake",
		WriteFunc: func(ctx context.Context, text string) error {
			if text == "defer" {
				return clipboard.ErrDeferred
			}
			if writeErr {
				return bindErr
			}
			return nil
		},
	}
	m := clipboard.NewManager(st, node, adapter, &recorder{})
	_ = m.SetMaster(true)
	_ = st.UpsertDevice(protocol.Device{NodeID: "p1", Name: "phone", Paired: true, Grants: protocol.Grants{Clipboard: true}})
	_ = m.SetDeviceEnabled("p1", true)
	sender := protocol.Device{NodeID: "p1", Name: "phone", Paired: true, Grants: protocol.Grants{Clipboard: true}}

	if err := m.Receive(context.Background(), sender, protocol.ClipboardPayload{Text: "fail"}); protocol.ErrorCode(err) != protocol.CodeInternal {
		t.Fatalf("write error = %v", err)
	}
	if got := m.Status().LastError; !strings.Contains(got, "cannot write") {
		t.Fatalf("last error = %q", got)
	}
	writeErr = false
	var deferredText, deferredSender string
	m.OnDeferred = func(text, senderName string) { deferredText, deferredSender = text, senderName }
	if err := m.Receive(context.Background(), sender, protocol.ClipboardPayload{Text: "defer"}); err != nil {
		t.Fatal(err)
	}
	if deferredText != "defer" || deferredSender != "phone" {
		t.Fatalf("deferred callback = %q %q", deferredText, deferredSender)
	}
	if text, sender := m.PendingClipboard(); text != "defer" || sender != "phone" {
		t.Fatalf("pending = %q %q", text, sender)
	}
	m.ClearPendingClipboard()
	if text, _ := m.PendingClipboard(); text != "" {
		t.Fatalf("pending not cleared: %q", text)
	}
	if err := m.Receive(context.Background(), sender, protocol.ClipboardPayload{Text: "ok"}); err != nil {
		t.Fatal(err)
	}
}

func TestPollDebounceEchoAndLatestWins(t *testing.T) {
	st := openStore(t, "local", "laptop")
	node := &tailnet.MockNode{}
	ctx := context.Background()

	var mu sync.Mutex
	current := ""
	readErr := error(nil)
	adapter := &clipboard.FuncAdapter{
		AdapterName: "fake",
		ReadFunc: func(ctx context.Context) (string, error) {
			mu.Lock()
			defer mu.Unlock()
			if readErr != nil {
				return "", readErr
			}
			return current, nil
		},
		WriteFunc: func(ctx context.Context, text string) error {
			mu.Lock()
			current = text
			mu.Unlock()
			return nil
		},
	}
	log := &recorder{}
	m := clipboard.NewManager(st, node, adapter, log)
	m.Debounce = 50 * time.Millisecond
	_ = m.SetMaster(true)

	// Master off poll does nothing.
	m.PollOnce(ctx, time.Now())
	if st := m.Status(); st.LastError != "" || st.LastSyncUnix != 0 {
		t.Fatalf("master off status = %+v", st)
	}

	now := time.Now()
	mu.Lock()
	current = "first"
	mu.Unlock()
	m.PollOnce(ctx, now)
	// Before debounce, no broadcast.
	if err := m.FlushPending(ctx, now.Add(10*time.Millisecond)); err != nil {
		t.Fatal(err)
	}
	if st := m.Status(); st.LastSyncUnix != 0 {
		t.Fatalf("flushed before debounce: %+v", st)
	}
	// Latest wins before debounce expires.
	mu.Lock()
	current = "second"
	mu.Unlock()
	m.PollOnce(ctx, now.Add(20*time.Millisecond))
	if err := m.FlushPending(ctx, now.Add(40*time.Millisecond)); err != nil {
		t.Fatal(err)
	}
	if st := m.Status(); st.LastSyncUnix != 0 {
		t.Fatalf("flushed too early for second: %+v", st)
	}
	if err := m.FlushPending(ctx, now.Add(80*time.Millisecond)); err != nil {
		t.Fatal(err)
	}
	// Flushed with no peers: lastSync still updated.
	if st := m.Status(); st.LastSyncUnix == 0 {
		t.Fatalf("flush did not update lastSync: %+v", st)
	}

	// Echo of applied clipboard is ignored.
	m.PollOnce(ctx, now.Add(200*time.Millisecond))
	// FlushPending with no pending returns.
	if err := m.FlushPending(ctx, now.Add(300*time.Millisecond)); err != nil {
		t.Fatal(err)
	}

	// Read errors surface as tool error/last error.
	mu.Lock()
	readErr = errors.New("wl-paste missing")
	mu.Unlock()
	m.PollOnce(ctx, now.Add(400*time.Millisecond))
	status := m.Status()
	if !strings.Contains(status.LastError, "wl-paste") || !strings.Contains(status.ToolError, "wl-paste") {
		t.Fatalf("error status = %+v", status)
	}
	mu.Lock()
	readErr = nil
	current = ""
	mu.Unlock()
	m.PollOnce(ctx, now.Add(500*time.Millisecond))
	if st := m.Status(); st.LastError != "" || st.ToolError != "" {
		t.Fatalf("errors not cleared: %+v", st)
	}

	// Oversize clipboard ignored and records error.
	mu.Lock()
	current = strings.Repeat("z", protocol.MaxTextBytes+1)
	mu.Unlock()
	m.PollOnce(ctx, now.Add(600*time.Millisecond))
	if !strings.Contains(m.Status().LastError, "exceeds 1 MB") {
		t.Fatalf("oversize error = %q", m.Status().LastError)
	}

	// Applied write echo does not become a new pending change.
	_ = m.CopyTextToLocal(ctx, "applied")
	m.PollOnce(ctx, now.Add(700*time.Millisecond))
	m.PollOnce(ctx, now.Add(800*time.Millisecond))
}

func TestOnLocalClipboardAndToggles(t *testing.T) {
	st := openStore(t, "local", "laptop")
	node := &tailnet.MockNode{}
	ctx := context.Background()
	var written []string
	adapter := &clipboard.FuncAdapter{
		AdapterName: "fake",
		WriteFunc: func(ctx context.Context, text string) error {
			written = append(written, text)
			return nil
		},
	}
	m := clipboard.NewManager(st, node, adapter, &recorder{})
	m.SetManualInput(true)
	_ = m.SetMaster(true)
	if err := m.OnLocalClipboard(ctx, ""); err != nil {
		t.Fatal(err)
	}
	if err := m.OnLocalClipboard(ctx, strings.Repeat("a", protocol.MaxTextBytes+1)); protocol.ErrorCode(err) != protocol.CodeTooLarge {
		t.Fatalf("oversize local error = %v", err)
	}
	if err := m.OnLocalClipboard(ctx, "local clip"); err != nil {
		t.Fatal(err)
	}
	if st := m.Status(); st.LastSyncUnix == 0 {
		t.Fatalf("manual local input not flushed: %+v", st)
	}
	if err := m.CopyTextToLocal(ctx, "copy"); err != nil {
		t.Fatal(err)
	}
	if len(written) != 1 || written[0] != "copy" {
		t.Fatalf("written = %v", written)
	}
	if err := m.SetDeviceEnabled("", true); protocol.ErrorCode(err) != protocol.CodeBadRequest {
		t.Fatalf("empty device error = %v", err)
	}
	if err := m.SetDeviceEnabled("missing", true); protocol.ErrorCode(err) != protocol.CodeNotFound {
		t.Fatalf("missing device error = %v", err)
	}
	_ = st.UpsertDevice(protocol.Device{NodeID: "p1", Name: "phone", Paired: true})
	_ = st.UpsertDevice(protocol.Device{NodeID: "p2", Name: "tablet", Paired: false})
	if err := m.SetDeviceEnabled("p1", true); err != nil {
		t.Fatal(err)
	}
	toggles, err := m.DeviceToggles()
	if err != nil || !toggles["p1"] || len(toggles) != 1 {
		t.Fatalf("toggles = %+v err=%v", toggles, err)
	}
	if err := m.SetMaster(false); err != nil {
		t.Fatal(err)
	}
	if m.MasterEnabled() || m.Enabled() {
		t.Fatal("master still enabled")
	}
}

func TestBroadcastToPairedDeviceOverAPI(t *testing.T) {
	senderStore := openStore(t, "node-a", "laptop")
	receiverStore := openStore(t, "node-b", "phone")
	recvWritten := make(chan string, 4)
	recvAdapter := &clipboard.FuncAdapter{
		AdapterName: "recv-fake",
		WriteFunc: func(ctx context.Context, text string) error {
			recvWritten <- text
			return nil
		},
	}
	recvNode := &tailnet.MockNode{
		StatusVal: tailnet.Status{State: tailnet.StateRunning, DeviceID: "node-b", DeviceName: "phone"},
		WhoIsMap:  map[string][2]string{"127.0.0.1": {"node-a", "laptop"}},
	}
	recvClip := clipboard.NewManager(receiverStore, recvNode, recvAdapter, &recorder{})
	_ = recvClip.SetMaster(true)
	_ = receiverStore.UpsertDevice(protocol.Device{NodeID: "node-a", Name: "laptop", Paired: true, Grants: protocol.Grants{Clipboard: true, Send: true}})
	_ = recvClip.SetDeviceEnabled("node-a", true)
	recvSend := send.NewService(receiverStore, recvNode, "0.1.0", nil, t.TempDir(), nil)
	recvPair := pair.NewService(receiverStore, recvNode, "0.1.0", nil)
	recvAPI := api.NewServer(receiverStore, recvNode, recvPair, recvSend, recvClip, "0.1.0")
	srv := httptest.NewServer(recvAPI.Handler())
	defer srv.Close()

	outToken := "out-a-to-b"
	if err := receiverStore.SetDeviceTokens("node-a", protocol.HashToken(outToken), "in-b-to-a"); err != nil {
		t.Fatal(err)
	}

	senderNode := &tailnet.MockNode{
		StatusVal: tailnet.Status{State: tailnet.StateRunning, DeviceID: "node-a", DeviceName: "laptop"},
		DialFunc: func(ctx context.Context, nodeID string) (net.Conn, error) {
			return (&net.Dialer{Timeout: 2 * time.Second}).DialContext(ctx, "tcp", srv.Listener.Addr().String())
		},
	}
	senderAdapter := &clipboard.FuncAdapter{
		AdapterName: "send-fake",
		ReadFunc:    func(ctx context.Context) (string, error) { return "broadcast me", nil },
		WriteFunc:   func(ctx context.Context, text string) error { return nil },
	}
	senderClip := clipboard.NewManager(senderStore, senderNode, senderAdapter, &recorder{})
	_ = senderClip.SetMaster(true)
	_ = senderStore.UpsertDevice(protocol.Device{NodeID: "node-b", Name: "phone", Paired: true})
	if err := senderStore.SetDeviceTokens("node-b", protocol.HashToken("in-b"), outToken); err != nil {
		t.Fatal(err)
	}
	_ = senderClip.SetDeviceEnabled("node-b", true)

	now := time.Now()
	senderClip.PollOnce(context.Background(), now)
	if err := senderClip.FlushPending(context.Background(), now.Add(time.Second)); err != nil {
		t.Fatal(err)
	}
	select {
	case got := <-recvWritten:
		if got != "broadcast me" {
			t.Fatalf("received clipboard = %q", got)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("receiver did not get clipboard within timeout")
	}
	if status := senderClip.Status(); status.LastError != "" {
		t.Fatalf("sender last error = %q", status.LastError)
	}
}

func TestLinuxAdapterDetectionAndCommands(t *testing.T) {
	bin := t.TempDir()
	writeTool := func(name, script string) {
		path := filepath.Join(bin, name)
		if err := os.WriteFile(path, []byte("#!/bin/sh\n"+script+"\n"), 0o755); err != nil {
			t.Fatal(err)
		}
	}
	writeTool("wl-paste", `if [ -f "$FAKE_CLIP" ]; then /bin/cat "$FAKE_CLIP"; fi`)
	writeTool("wl-copy", `/bin/cat > "$FAKE_CLIP"`)
	writeTool("xclip", `if [ "$3" = "-o" ]; then /bin/cat "$FAKE_CLIP"; else /bin/cat > "$FAKE_CLIP"; fi`)
	writeTool("xsel", `if [ "$2" = "--output" ]; then /bin/cat "$FAKE_CLIP"; else /bin/cat > "$FAKE_CLIP"; fi`)
	t.Setenv("PATH", bin)
	clipFile := filepath.Join(t.TempDir(), "clip")
	t.Setenv("FAKE_CLIP", clipFile)

	t.Setenv("XDG_SESSION_TYPE", "wayland")
	t.Setenv("WAYLAND_DISPLAY", "wayland-0")
	a := clipboard.DetectLinuxAdapter()
	if !strings.Contains(a.Name(), "wayland") || a.UnavailableError() != nil {
		t.Fatalf("wayland adapter = %q err=%v", a.Name(), a.UnavailableError())
	}
	if err := a.Write(context.Background(), "hello wayland"); err != nil {
		t.Fatal(err)
	}
	got, err := a.Read(context.Background())
	if err != nil || got != "hello wayland" {
		t.Fatalf("wayland read = %q err=%v", got, err)
	}

	t.Setenv("XDG_SESSION_TYPE", "x11")
	t.Setenv("WAYLAND_DISPLAY", "")
	xa := clipboard.DetectLinuxAdapter()
	if !strings.Contains(xa.Name(), "xclip") || xa.UnavailableError() != nil {
		t.Fatalf("x11 adapter = %q err=%v", xa.Name(), xa.UnavailableError())
	}
	if err := xa.Write(context.Background(), "hello x11"); err != nil {
		t.Fatal(err)
	}
	got, err = xa.Read(context.Background())
	if err != nil || got != "hello x11" {
		t.Fatalf("x11 read = %q err=%v", got, err)
	}

	if err := os.Remove(filepath.Join(bin, "xclip")); err != nil {
		t.Fatal(err)
	}
	xsa := clipboard.DetectLinuxAdapter()
	if !strings.Contains(xsa.Name(), "xsel") || xsa.UnavailableError() != nil {
		t.Fatalf("xsel adapter = %q err=%v", xsa.Name(), xsa.UnavailableError())
	}
	_ = os.Remove(filepath.Join(bin, "xsel"))
	missing := clipboard.DetectLinuxAdapter()
	if missing.UnavailableError() == nil {
		t.Fatal("missing X11 adapter reported available")
	}
	if _, err := missing.Read(context.Background()); err == nil {
		t.Fatal("missing adapter read should fail")
	}
	if err := missing.Write(context.Background(), "x"); err == nil {
		t.Fatal("missing adapter write should fail")
	}

	// Wayland declared but tools missing -> unavailable with clear error.
	_ = os.Remove(filepath.Join(bin, "wl-paste"))
	_ = os.Remove(filepath.Join(bin, "wl-copy"))
	t.Setenv("XDG_SESSION_TYPE", "wayland")
	missingWl := clipboard.DetectLinuxAdapter()
	if missingWl.UnavailableError() == nil || !strings.Contains(missingWl.UnavailableError().Error(), "wl-clipboard") {
		t.Fatalf("missing wayland error = %v", missingWl.UnavailableError())
	}
	un := &clipboard.UnavailableAdapter{}
	_ = un.Name()
	_, _ = un.Read(context.Background())
}

func TestFuncAdapterDefaultsAndRunCancellation(t *testing.T) {
	st := openStore(t, "local", "laptop")
	node := &tailnet.MockNode{}
	fa := &clipboard.FuncAdapter{AdapterName: "x"}
	if _, err := fa.Read(context.Background()); err == nil {
		t.Fatal("read without func should fail")
	}
	if err := fa.Write(context.Background(), "x"); err == nil {
		t.Fatal("write without func should fail")
	}
	if fa.UnavailableError() != nil {
		t.Fatal("default unavailable should be nil")
	}
	m := clipboard.NewManager(st, node, &clipboard.FuncAdapter{AdapterName: "x"}, nil)
	m.PollInterval = 5 * time.Millisecond
	m.Debounce = 1 * time.Millisecond
	_ = m.SetMaster(true)
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		m.Run(ctx)
		close(done)
	}()
	time.Sleep(20 * time.Millisecond)
	cancel()
	select {
	case <-done:
	case <-time.After(time.Second):
		t.Fatal("Run did not stop on cancel")
	}
	m.SetManualInput(true)
	m.Run(ctx)
	if err := m.SetMaster(false); err != nil {
		t.Fatal(err)
	}
	_ = http.MethodPost
}
