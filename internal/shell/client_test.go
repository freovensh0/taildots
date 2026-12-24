package shell

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/coder/websocket"

	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/store"
)

// testServerHost routes a protocol.Dialer connection straight to a local
// httptest-style handler, bypassing the tailnet transport for unit tests.
type directDialer struct {
	addr string
}

func (d directDialer) Dial(ctx context.Context, nodeID string) (net.Conn, error) {
	return (&net.Dialer{}).DialContext(ctx, "tcp", d.addr)
}

func (d directDialer) DialAddr(ctx context.Context, addr string) (net.Conn, error) {
	return (&net.Dialer{}).DialContext(ctx, "tcp", d.addr)
}

type testPeerServer struct {
	manager *Manager
	token   string
	ln      net.Listener
}

func startPeerServer(t *testing.T, st *store.Store) (*testPeerServer, *Manager) {
	t.Helper()
	mgr := NewManager(st, nil)
	t.Cleanup(mgr.Close)
	if err := st.UpsertDevice(protocol.Device{NodeID: "peer-1", Name: "phone"}); err != nil {
		t.Fatal(err)
	}
	if err := st.SetDevicePaired("peer-1", "phone", protocol.Grants{Send: true, Shell: true}, protocol.HashToken("peer-token"), "peer-token"); err != nil {
		t.Fatal(err)
	}
	mux := http.NewServeMux()
	mux.HandleFunc("/v1/shell/requests", func(w http.ResponseWriter, r *http.Request) {
		dev, err := st.GetDevice("peer-1")
		if err != nil || r.Header.Get("Authorization") != "Bearer peer-token" {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		var payload protocol.ShellRequestPayload
		_ = json.NewDecoder(r.Body).Decode(&payload)
		resp, err := mgr.Request(dev, payload)
		if err != nil {
			writeTestError(w, err)
			return
		}
		_ = json.NewEncoder(w).Encode(resp)
	})
	mux.HandleFunc("/v1/shell/approvals/", func(w http.ResponseWriter, r *http.Request) {
		id := strings.TrimPrefix(r.URL.Path, "/v1/shell/approvals/")
		if r.Header.Get("Authorization") != "Bearer peer-token" {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		switch r.Method {
		case http.MethodGet:
			resp, err := mgr.Poll("peer-1", id)
			if err != nil {
				writeTestError(w, err)
				return
			}
			_ = json.NewEncoder(w).Encode(resp)
		case http.MethodDelete:
			if err := mgr.Cancel("peer-1", id); err != nil {
				writeTestError(w, err)
				return
			}
			_ = json.NewEncoder(w).Encode(map[string]string{"status": "ok"})
		}
	})
	mux.HandleFunc("/v1/shell/sessions/", func(w http.ResponseWriter, r *http.Request) {
		rest := strings.TrimPrefix(r.URL.Path, "/v1/shell/sessions/")
		parts := strings.Split(rest, "/")
		if len(parts) != 2 {
			http.NotFound(w, r)
			return
		}
		id, action := parts[0], parts[1]
		if r.Header.Get("Authorization") != "Bearer peer-token" {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		if action == "close" {
			if err := mgr.ClosePeerSession("peer-1", id); err != nil {
				writeTestError(w, err)
				return
			}
			_ = json.NewEncoder(w).Encode(map[string]string{"status": "ok"})
			return
		}
		if action != "attach" {
			http.NotFound(w, r)
			return
		}
		token := r.Header.Get("X-Taildots-Session-Token")
		stream, err := mgr.Attach("peer-1", id, token)
		if err != nil {
			writeTestError(w, err)
			return
		}
		attachWebSocket(w, r, stream)
	})
	srv := &http.Server{Handler: mux}
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	go func() { _ = srv.Serve(ln) }()
	t.Cleanup(func() {
		_ = srv.Close()
		_ = ln.Close()
	})
	return &testPeerServer{manager: mgr, token: "peer-token", ln: ln}, mgr
}

func TestClientApprovalAttachIOAndDetach(t *testing.T) {
	st, err := store.Open(filepath.Join(t.TempDir(), "taildots.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = st.Close() })
	_ = st.UpsertDevice(protocol.Device{NodeID: "peer-1", Name: "phone"})
	_ = st.SetDevicePaired("peer-1", "phone", protocol.Grants{Send: true, Shell: true}, protocol.HashToken("peer-token"), "peer-token")
	ps, mgr := startPeerServer(t, st)
	dialer := directDialer{addr: ps.ln.Addr().String()}
	hub := NewClientHub(st, dialer)
	t.Cleanup(hub.CloseAll)
	dev, _ := st.GetDevice("peer-1")

	sess, err := hub.OpenApproval(context.Background(), dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession, Cols: 100, Rows: 30})
	if err != nil {
		t.Fatal(err)
	}
	if sess.Status != protocol.ShellStatusPending {
		t.Fatalf("initial status = %q", sess.Status)
	}
	list, _ := mgr.ListIncoming(time.Now())
	if len(list) != 1 {
		t.Fatalf("incoming approvals = %+v", list)
	}
	if _, err := mgr.Approve(list[0].ApprovalID, false); err != nil {
		t.Fatal(err)
	}
	info, err := hub.WaitApproval(context.Background(), sess.LocalID)
	if err != nil {
		t.Fatal(err)
	}
	if info.Status != protocol.ShellStatusApproved || info.SessionID == "" {
		t.Fatalf("approved client session = %+v", info)
	}
	if err := hub.Attach(context.Background(), sess.LocalID, ""); err != nil {
		t.Fatal(err)
	}
	if err := hub.Resize(sess.LocalID, 120, 40); err != nil {
		t.Fatal(err)
	}
	if err := hub.Write(sess.LocalID, protocol.ShellFrameStdin, []byte("printf 'client-%s\\n' ok\n")); err != nil {
		t.Fatal(err)
	}
	output := readUntil(t, hub, sess.LocalID, "client-ok")
	if !strings.Contains(output, "client-ok") {
		t.Fatalf("output = %q", output)
	}
	if err := hub.Detach(sess.LocalID); err != nil {
		t.Fatal(err)
	}
	time.Sleep(100 * time.Millisecond)
	again, err := hub.Status(sess.LocalID)
	if err != nil || again.Status != "detached" {
		t.Fatalf("detached status = %+v err=%v", again, err)
	}
	if err := hub.Attach(context.Background(), sess.LocalID, ""); err != nil {
		t.Fatal(err)
	}
	if err := hub.Write(sess.LocalID, protocol.ShellFrameStdin, []byte("printf 'again-%s\\n' ok\n")); err != nil {
		t.Fatal(err)
	}
	if out := readUntil(t, hub, sess.LocalID, "again-ok"); !strings.Contains(out, "again-ok") {
		t.Fatalf("reattach output = %q", out)
	}
	if err := hub.Cancel(sess.LocalID); err != nil {
		t.Fatal(err)
	}
	raw, _ := json.Marshal(sess)
	if strings.Contains(string(raw), "peer-token") {
		t.Fatal("client session json leaked token")
	}
}

func TestClientReadTimeoutKeepsAttachAlive(t *testing.T) {
	st, err := store.Open(filepath.Join(t.TempDir(), "taildots.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = st.Close() })
	_ = st.UpsertDevice(protocol.Device{NodeID: "peer-1", Name: "phone"})
	_ = st.SetDevicePaired("peer-1", "phone", protocol.Grants{Send: true, Shell: true}, protocol.HashToken("peer-token"), "peer-token")
	ps, mgr := startPeerServer(t, st)
	hub := NewClientHub(st, directDialer{addr: ps.ln.Addr().String()})
	t.Cleanup(hub.CloseAll)
	dev, _ := st.GetDevice("peer-1")

	sess, err := hub.OpenApproval(context.Background(), dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession, Cols: 100, Rows: 30})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := mgr.Approve(sess.ApprovalID, true); err != nil {
		t.Fatal(err)
	}
	if _, err := hub.WaitApproval(context.Background(), sess.LocalID); err != nil {
		t.Fatal(err)
	}
	if err := hub.Attach(context.Background(), sess.LocalID, ""); err != nil {
		t.Fatal(err)
	}
	client, err := hub.Session(sess.LocalID)
	if err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 4; i++ {
		ctx, cancel := context.WithTimeout(context.Background(), 30*time.Millisecond)
		_, _, timedOut, err := client.ReadFrame(ctx)
		cancel()
		if err != nil {
			t.Fatalf("read timeout %d error = %v", i, err)
		}
		if !timedOut {
			time.Sleep(40 * time.Millisecond)
		}
	}
	if info, err := hub.Status(sess.LocalID); err != nil || info.Status != "attached" {
		t.Fatalf("status after read timeouts = %+v err=%v", info, err)
	}
	if err := hub.Write(sess.LocalID, protocol.ShellFrameStdin, []byte("printf 'still-%s\n' alive\n")); err != nil {
		t.Fatalf("write after read timeouts: %v", err)
	}
	if out := readUntil(t, hub, sess.LocalID, "still-alive"); !strings.Contains(out, "still-alive") {
		t.Fatalf("output after read timeouts = %q", out)
	}
	_ = hub.Cancel(sess.LocalID)
}

func TestClientReceivesLargePTYChunk(t *testing.T) {
	st, err := store.Open(filepath.Join(t.TempDir(), "taildots.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = st.Close() })
	_ = st.UpsertDevice(protocol.Device{NodeID: "peer-1", Name: "phone"})
	_ = st.SetDevicePaired("peer-1", "phone", protocol.Grants{Send: true, Shell: true}, protocol.HashToken("peer-token"), "peer-token")
	ps, mgr := startPeerServer(t, st)
	hub := NewClientHub(st, directDialer{addr: ps.ln.Addr().String()})
	t.Cleanup(hub.CloseAll)
	dev, _ := st.GetDevice("peer-1")

	sess, err := hub.OpenApproval(context.Background(), dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession, Cols: 200, Rows: 50})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := mgr.Approve(sess.ApprovalID, true); err != nil {
		t.Fatal(err)
	}
	if _, err := hub.WaitApproval(context.Background(), sess.LocalID); err != nil {
		t.Fatal(err)
	}
	if err := hub.Attach(context.Background(), sess.LocalID, ""); err != nil {
		t.Fatal(err)
	}
	cmd := "stty -echo; head -c 40000 /dev/zero | tr '\\0' x; printf '\\nbig-done\\n'\n"
	if err := hub.Write(sess.LocalID, protocol.ShellFrameStdin, []byte(cmd)); err != nil {
		t.Fatal(err)
	}
	if out := readUntil(t, hub, sess.LocalID, "big-done"); !strings.Contains(out, "big-done") {
		t.Fatalf("large output marker missing, got %d bytes", len(out))
	}
	_ = hub.Cancel(sess.LocalID)
}

func readUntil(t *testing.T, hub *ClientHub, localID, want string) string {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	var acc []byte
	for time.Now().Before(deadline) && !strings.Contains(string(acc), want) {
		frame, err := hub.ReadFrameForTest(context.Background(), localID, 200*time.Millisecond)
		if err != nil {
			continue
		}
		if frame.Type == protocol.ShellFrameStdout || frame.Type == protocol.ShellFrameStderr {
			acc = append(acc, frame.Data...)
		}
	}
	return string(acc)
}

func (h *ClientHub) ReadFrameForTest(ctx context.Context, localID string, wait time.Duration) (protocol.ShellFrame, error) {
	s, err := h.Session(localID)
	if err != nil {
		return protocol.ShellFrame{}, err
	}
	readCtx, cancel := context.WithTimeout(ctx, wait)
	defer cancel()
	kind, data, timeout, err := s.ReadFrame(readCtx)
	if err != nil {
		return protocol.ShellFrame{}, err
	}
	if timeout {
		return protocol.ShellFrame{}, io.EOF
	}
	return protocol.ShellFrame{Type: kind, Data: string(data)}, nil
}

func writeTestError(w http.ResponseWriter, err error) {
	var ae *protocol.APIError
	if errors.As(err, &ae) {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(ae.Status)
		_ = json.NewEncoder(w).Encode(protocol.ErrorResponse{Error: protocol.ErrorBody{Code: ae.Code, Message: ae.Message}})
		return
	}
	w.WriteHeader(http.StatusInternalServerError)
	_ = json.NewEncoder(w).Encode(protocol.ErrorResponse{Error: protocol.ErrorBody{Code: protocol.CodeInternal, Message: err.Error()}})
}

func attachWebSocket(w http.ResponseWriter, r *http.Request, stream *Stream) {
	conn, err := websocket.Accept(w, r, &websocket.AcceptOptions{InsecureSkipVerify: true})
	if err != nil {
		stream.Detach()
		return
	}
	defer conn.CloseNow()
	ctx, cancel := context.WithCancel(r.Context())
	defer cancel()
	defer stream.Detach()
	go func() {
		defer cancel()
		for {
			typ, data, err := conn.Read(ctx)
			if err != nil {
				return
			}
			if typ != websocket.MessageBinary || len(data) == 0 {
				continue
			}
			kind, payload := data[0], data[1:]
			switch kind {
			case protocol.ShellFrameStdin:
				stream.WriteInput(payload)
			case protocol.ShellFrameResize:
				var resize protocol.ShellResizeFrame
				if err := json.Unmarshal(payload, &resize); err == nil {
					stream.Resize(resize.Cols, resize.Rows)
				}
			}
		}
	}()
	for {
		kind, payload, ok := stream.Next(ctx.Done())
		if !ok {
			return
		}
		frame := make([]byte, 1+len(payload))
		frame[0] = kind
		copy(frame[1:], payload)
		writeCtx, cancelWrite := context.WithTimeout(ctx, 10*time.Second)
		err := conn.Write(writeCtx, websocket.MessageBinary, frame)
		cancelWrite()
		if err != nil {
			return
		}
		if kind == protocol.ShellFrameExit {
			_ = conn.Close(websocket.StatusNormalClosure, "exit")
			return
		}
	}
}

func TestClientDeniedAndExpired(t *testing.T) {
	st, err := store.Open(filepath.Join(t.TempDir(), "taildots.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = st.Close() })
	if err := st.UpsertDevice(protocol.Device{NodeID: "peer-1", Name: "phone"}); err != nil {
		t.Fatal(err)
	}
	if err := st.SetDevicePaired("peer-1", "phone", protocol.Grants{Send: true, Shell: true}, protocol.HashToken("peer-token"), "peer-token"); err != nil {
		t.Fatal(err)
	}
	ps, mgr := startPeerServer(t, st)
	hub := NewClientHub(st, directDialer{addr: ps.ln.Addr().String()})
	t.Cleanup(hub.CloseAll)
	dev, _ := st.GetDevice("peer-1")
	sess, err := hub.OpenApproval(context.Background(), dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindExec, Argv: []string{"/bin/true"}})
	if err != nil {
		t.Fatal(err)
	}
	if err := mgr.Deny(sess.ApprovalID); err != nil {
		t.Fatal(err)
	}
	if _, err := hub.WaitApproval(context.Background(), sess.LocalID); protocol.ErrorCode(err) != protocol.CodeDenied {
		t.Fatalf("denied wait error = %v", err)
	}

	sess2, err := hub.OpenApproval(context.Background(), dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession})
	if err != nil {
		t.Fatal(err)
	}
	if err := hub.Cancel(sess2.LocalID); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	if _, err := hub.WaitApproval(ctx, sess2.LocalID); err == nil {
		t.Fatal("cancelled session wait should fail")
	}
}

func TestClientGrantAndOfflineErrors(t *testing.T) {
	st, err := store.Open(filepath.Join(t.TempDir(), "taildots.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = st.Close() })
	_ = st.UpsertDevice(protocol.Device{NodeID: "peer-1", Name: "phone"})
	_ = st.SetDevicePaired("peer-1", "phone", protocol.Grants{Send: true}, protocol.HashToken("peer-token"), "peer-token")
	hub := NewClientHub(st, directDialer{addr: "127.0.0.1:1"})
	dev, _ := st.GetDevice("peer-1")
	if _, err := hub.OpenApproval(context.Background(), dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession}); protocol.ErrorCode(err) != protocol.CodeForbidden {
		t.Fatalf("grant off error = %v", err)
	}
	if err := st.SetDevicePaired("peer-1", "phone", protocol.Grants{Send: true, Shell: true}, protocol.HashToken("peer-token"), "peer-token"); err != nil {
		t.Fatal(err)
	}
	dev, _ = st.GetDevice("peer-1")
	if _, err := hub.OpenApproval(context.Background(), dev, protocol.ShellRequestPayload{Kind: protocol.ShellKindSession}); protocol.ErrorCode(err) != protocol.CodeDeviceOffline {
		t.Fatalf("offline error = %v", err)
	}
}
