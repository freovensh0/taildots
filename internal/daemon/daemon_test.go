package daemon_test

import (
	"context"
	"encoding/json"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/freovensh0/taildots/internal/clipboard"
	"github.com/freovensh0/taildots/internal/config"
	"github.com/freovensh0/taildots/internal/daemon"
	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/store"
	"github.com/freovensh0/taildots/internal/tailnet"
)

type clipAdapter struct {
	mu       sync.Mutex
	written  []string
	deferAll bool
}

func (a *clipAdapter) Name() string { return "test-clip" }
func (a *clipAdapter) Read(ctx context.Context) (string, error) {
	return "", errors.New("read not available")
}
func (a *clipAdapter) Write(ctx context.Context, text string) error {
	if a.deferAll {
		return clipboard.ErrDeferred
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	a.written = append(a.written, text)
	return nil
}
func (a *clipAdapter) UnavailableError() error { return nil }

type testCore struct {
	core    *daemon.Core
	paths   config.Paths
	node    *tailnet.MockNode
	adapter *clipAdapter
}

func startCore(t *testing.T, mutate func(paths config.Paths, node *tailnet.MockNode)) *testCore {
	t.Helper()
	root := t.TempDir()
	paths := config.Paths{
		ConfigDir: filepath.Join(root, "config"),
		DataDir:   filepath.Join(root, "data"),
		DBPath:    filepath.Join(root, "data", "taildots.db"),
		TSNetDir:  filepath.Join(root, "data", "tsnet"),
		Socket:    filepath.Join(root, "run", "taildots.sock"),
	}
	node := &tailnet.MockNode{
		StatusVal: tailnet.Status{State: tailnet.StateRunning, DeviceID: "local-node", DeviceName: "laptop"},
		WhoIsMap:  map[string][2]string{},
	}
	if mutate != nil {
		mutate(paths, node)
	}
	adapter := &clipAdapter{}
	core := daemon.NewCore(daemon.Options{
		Paths:            paths,
		Version:          "0.1.0-test",
		Node:             node,
		ClipboardAdapter: adapter,
		DefaultHostname:  "My Laptop!!",
	})
	if err := core.Start(context.Background()); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = core.Stop() })
	return &testCore{core: core, paths: paths, node: node, adapter: adapter}
}

func errCode(err error) string {
	var le *daemon.LocalError
	if errors.As(err, &le) {
		return le.Code
	}
	return protocol.ErrorCode(err)
}

func localCall(t *testing.T, tc *testCore, method string, params, out any) error {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	return daemon.CallLocal(ctx, tc.paths.Socket, method, params, out)
}

func TestCoreStartStatusLocalSocketAndDuplicate(t *testing.T) {
	tc := startCore(t, nil)
	info, err := os.Stat(tc.paths.Socket)
	if err != nil {
		t.Fatal(err)
	}
	if info.Mode().Perm() != 0o600 {
		t.Fatalf("socket mode = %o", info.Mode().Perm())
	}
	var status protocol.StatusResponse
	if err := localCall(t, tc, "status", nil, &status); err != nil {
		t.Fatal(err)
	}
	if status.State != string(tailnet.StateRunning) || status.DeviceName != "my-laptop" || status.DeviceID != "local-node" || status.Version != "0.1.0-test" {
		t.Fatalf("status = %+v", status)
	}
	var version map[string]string
	if err := localCall(t, tc, "version", nil, &version); err != nil || version["version"] != "0.1.0-test" {
		t.Fatalf("version = %+v err=%v", version, err)
	}
	if err := localCall(t, tc, "rename", map[string]any{"name": "new-laptop"}, &status); err != nil || status.DeviceName != "new-laptop" {
		t.Fatalf("rename status = %+v err=%v", status, err)
	}
	if err := localCall(t, tc, "rename", map[string]any{"name": "Bad Name"}, &status); errCode(err) != protocol.CodeBadRequest {
		t.Fatalf("invalid rename error = %v", err)
	}
	if err := localCall(t, tc, "rename", "not-an-object", &status); errCode(err) != protocol.CodeBadRequest {
		t.Fatalf("bad params error = %v", err)
	}
	if err := localCall(t, tc, "unknown", nil, nil); err == nil || !strings.Contains(err.Error(), "unknown_method") {
		t.Fatalf("unknown method error = %v", err)
	}
	if err := localCall(t, tc, "version", nil, nil); err != nil {
		t.Fatalf("version with nil out: %v", err)
	}

	// Second daemon on the same socket/paths is rejected.
	second := daemon.NewCore(daemon.Options{
		Paths:            tc.paths,
		Version:          "0.1.0-test",
		Node:             tc.node,
		ClipboardAdapter: &clipAdapter{},
	})
	if err := second.Start(context.Background()); err == nil || !strings.Contains(err.Error(), "already running") {
		t.Fatalf("second start error = %v", err)
	}
	var again protocol.StatusResponse
	if err := localCall(t, tc, "status", nil, &again); err != nil {
		t.Fatalf("first daemon broken after second start: %v", err)
	}

	missingPaths := tc.paths
	missingPaths.Socket = filepath.Join(t.TempDir(), "missing.sock")
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	err = daemon.CallLocal(ctx, missingPaths.Socket, "status", nil, nil)
	if !errors.Is(err, daemon.ErrDaemonUnavailable) {
		t.Fatalf("missing socket error = %v", err)
	}
	if err := tc.core.Stop(); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(tc.paths.Socket); !os.IsNotExist(err) {
		t.Fatalf("socket not removed on stop: %v", err)
	}
}

func TestLoginWritesAuthKeyAndStatusErrors(t *testing.T) {
	tc := startCore(t, func(paths config.Paths, node *tailnet.MockNode) {
		node.StatusVal = tailnet.Status{State: tailnet.StateNeedsLogin, DeviceID: "local-node", DeviceName: "laptop", AuthURL: "https://login.example"}
	})
	var status protocol.StatusResponse
	if err := localCall(t, tc, "status", nil, &status); err != nil || status.State != string(tailnet.StateNeedsLogin) || status.AuthURL != "https://login.example" {
		t.Fatalf("needs-login status = %+v err=%v", status, err)
	}
	if err := localCall(t, tc, "login", map[string]any{"auth_key": "tskey-auth-secret"}, &status); err != nil {
		t.Fatal(err)
	}
	raw, err := os.ReadFile(filepath.Join(tc.paths.ConfigDir, "authkey"))
	if err != nil || strings.TrimSpace(string(raw)) != "tskey-auth-secret" {
		t.Fatalf("authkey = %q err=%v", string(raw), err)
	}
	info, err := os.Stat(filepath.Join(tc.paths.ConfigDir, "authkey"))
	if err != nil || info.Mode().Perm() != 0o600 {
		t.Fatalf("authkey perms = %v err=%v", info, err)
	}
	if err := localCall(t, tc, "login", nil, &status); err != nil {
		t.Fatalf("login status refresh: %v", err)
	}
}

func TestLoginAuthKeyRestartsPeerListener(t *testing.T) {
	tc := startCore(t, nil)
	if got := tc.node.ListenCount(); got != 1 {
		t.Fatalf("initial listen count = %d", got)
	}
	var status protocol.StatusResponse
	if err := localCall(t, tc, "login", map[string]any{"auth_key": "tskey-auth-new"}, &status); err != nil {
		t.Fatal(err)
	}
	if got := tc.node.ListenCount(); got != 2 {
		t.Fatalf("listen count after auth key login = %d", got)
	}
	if addr := tc.node.ListenerAddr(protocol.PeerPort); addr == "" {
		t.Fatal("peer listener missing after auth key login")
	}
}

func TestDiscoveryProbeTimeoutCacheAndRefresh(t *testing.T) {
	hello := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/v1/hello" {
			http.NotFound(w, r)
			return
		}
		_ = json.NewEncoder(w).Encode(protocol.HelloResponse{DeviceID: "node-p1", Name: "Phone One", Version: "0.1.0", Protocol: protocol.ProtocolVersion})
	}))
	defer hello.Close()
	bad := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(protocol.HelloResponse{DeviceID: "node-p1", Name: "Other", Protocol: "other/1"})
	}))
	defer bad.Close()

	tc := startCore(t, func(paths config.Paths, node *tailnet.MockNode) {
		if err := paths.Ensure(); err != nil {
			t.Fatal(err)
		}
		st, err := store.Open(paths.DBPath)
		if err != nil {
			t.Fatal(err)
		}
		_ = st.UpsertDevice(protocol.Device{NodeID: "node-p2", Name: "Paired Phone", Online: true})
		_ = st.SetDevicePaired("node-p2", "Paired Phone", protocol.Grants{Send: true}, "hash", "out")
		_ = st.UpsertDevice(protocol.Device{NodeID: "stale-node", Name: "Old", Online: true})
		_ = st.Close()
		node.PeerList = []tailnet.Peer{
			{NodeID: "node-p1", Name: "fallback", Online: true},
			{NodeID: "node-p2", Name: "rename-attempt", Online: true},
			{NodeID: "node-p3", Name: "offline", Online: false},
		}
		node.DialFunc = func(ctx context.Context, nodeID string) (net.Conn, error) {
			switch nodeID {
			case "node-p1":
				return (&net.Dialer{}).DialContext(ctx, "tcp", strings.TrimPrefix(hello.URL, "http://"))
			case "node-p2":
				<-ctx.Done()
				return nil, ctx.Err()
			default:
				return nil, tailnet.ErrOffline
			}
		}
	})
	// Calls are serialized by discoveryMu. Wait for any startup refresh to finish.
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	start := time.Now()
	tc.core.RefreshDevices(ctx)
	if elapsed := time.Since(start); elapsed < 700*time.Millisecond {
		t.Fatalf("probe did not wait for 800ms timeout: %v", elapsed)
	}
	devices, err := tc.core.ListDevices(context.Background(), false)
	if err != nil {
		t.Fatal(err)
	}
	byID := map[string]protocol.Device{}
	for _, d := range devices {
		byID[d.NodeID] = d
	}
	p1, ok := byID["node-p1"]
	if !ok || !p1.Online || p1.Name != "Phone One" || p1.Paired {
		t.Fatalf("p1 = %+v ok=%v", p1, ok)
	}
	p2 := byID["node-p2"]
	if !p2.Paired || p2.Online || p2.Name != "Paired Phone" || !p2.Grants.Send {
		t.Fatalf("p2 should preserve paired fields and be offline: %+v", p2)
	}
	stale := byID["stale-node"]
	if stale.Online {
		t.Fatalf("stale node still online: %+v", stale)
	}
	if _, exists := byID["node-p3"]; exists {
		t.Fatalf("offline peer should not be inserted: %+v", byID["node-p3"])
	}

	// A peer advertising the wrong protocol is treated as offline.
	tc.node.DialFunc = func(ctx context.Context, nodeID string) (net.Conn, error) {
		if nodeID == "node-p1" {
			return (&net.Dialer{}).DialContext(ctx, "tcp", strings.TrimPrefix(bad.URL, "http://"))
		}
		return nil, tailnet.ErrOffline
	}
	tc.node.PeerList = []tailnet.Peer{{NodeID: "node-p1", Name: "fallback", Online: true}}
	tc.core.RefreshDevices(context.Background())
	devices, _ = tc.core.ListDevices(context.Background(), false)
	for _, d := range devices {
		if d.NodeID == "node-p1" && d.Online {
			t.Fatalf("wrong protocol peer stayed online: %+v", d)
		}
	}

	// Refresh flag invokes discovery.
	tc.node.PeerList = nil
	if _, err := tc.core.ListDevices(context.Background(), true); err != nil {
		t.Fatal(err)
	}
}

func TestLocalOperationsGrantsSendInboxClipboard(t *testing.T) {
	textFile := filepath.Join(t.TempDir(), "pic.png")
	if err := os.WriteFile(textFile, []byte("pngbytes"), 0o600); err != nil {
		t.Fatal(err)
	}
	tc := startCore(t, func(paths config.Paths, node *tailnet.MockNode) {
		if err := paths.Ensure(); err != nil {
			t.Fatal(err)
		}
		st, err := store.Open(paths.DBPath)
		if err != nil {
			t.Fatal(err)
		}
		now := time.Now()
		_ = st.UpsertDevice(protocol.Device{NodeID: "peer-1", Name: "phone", Paired: true, Online: true, Grants: protocol.Grants{Send: true}})
		_ = st.SetDevicePaired("peer-1", "phone", protocol.Grants{Send: true}, protocol.HashToken("in"), "out")
		_ = st.UpsertDevice(protocol.Device{NodeID: "peer-2", Name: "phone", Paired: true})
		_ = st.UpsertDevice(protocol.Device{NodeID: "peer-3", Name: "tablet", Paired: true, Grants: protocol.Grants{Send: true}})
		_ = st.SetDevicePaired("peer-3", "tablet", protocol.Grants{Send: true}, protocol.HashToken("in3"), "out3")
		_ = st.SaveInboxItem(protocol.InboxItem{ID: "in-text", Direction: "in", PeerID: "peer-1", PeerName: "phone", Kind: protocol.KindText, Text: "copy me", Size: 7, Status: protocol.StatusReceived, CreatedAt: now, ExpiresAt: now.Add(time.Hour)})
		_ = st.SaveInboxItem(protocol.InboxItem{ID: "in-file", Direction: "in", PeerID: "peer-1", PeerName: "phone", Kind: protocol.KindFile, Name: "a.bin", Path: "/tmp/a.bin", Size: 4, Status: protocol.StatusReceived, CreatedAt: now, ExpiresAt: now.Add(time.Hour)})
		_ = st.Close()
	})
	tc.node.DialFunc = func(ctx context.Context, nodeID string) (net.Conn, error) { return nil, tailnet.ErrOffline }

	var devices []protocol.Device
	if err := localCall(t, tc, "devices", map[string]any{"refresh": false}, &devices); err != nil || len(devices) != 3 {
		t.Fatalf("devices = %+v err=%v", devices, err)
	}
	var grants protocol.Grants
	if err := localCall(t, tc, "grants", map[string]any{"target": "tablet"}, &grants); err != nil || !grants.Send || grants.Clipboard {
		t.Fatalf("grants = %+v err=%v", grants, err)
	}
	var dev protocol.Device
	if err := localCall(t, tc, "grants", map[string]any{"target": "tablet", "set": true, "send": true, "clipboard": true}, &dev); err != nil || !dev.Grants.Clipboard {
		t.Fatalf("set grants = %+v err=%v", dev, err)
	}
	if err := localCall(t, tc, "grants", map[string]any{"target": "missing"}, &grants); errCode(err) != protocol.CodeNotFound {
		t.Fatalf("missing grant error = %v", err)
	}
	if err := localCall(t, tc, "grants", map[string]any{"target": "phone"}, &grants); errCode(err) != protocol.CodeConflict {
		t.Fatalf("ambiguous target error = %v", err)
	}

	var outbox []protocol.OutboxItem
	if err := localCall(t, tc, "send", map[string]any{"targets": []string{}, "payloads": []any{map[string]any{"text": "x"}}}, &outbox); errCode(err) != protocol.CodeBadRequest {
		t.Fatalf("send no target error = %v", err)
	}
	if err := localCall(t, tc, "send", map[string]any{"targets": []string{"tablet"}, "payloads": []any{}}, &outbox); errCode(err) != protocol.CodeBadRequest {
		t.Fatalf("send no payload error = %v", err)
	}
	if err := localCall(t, tc, "send", map[string]any{"targets": []string{"missing"}, "payloads": []any{map[string]any{"text": "x"}}}, &outbox); errCode(err) != protocol.CodeNotFound {
		t.Fatalf("send unknown target error = %v", err)
	}
	if err := localCall(t, tc, "send", map[string]any{"targets": []string{"tablet"}, "payloads": []any{map[string]any{"text": "hello"}}}, &outbox); err != nil {
		t.Fatal(err)
	}
	if len(outbox) != 1 || outbox[0].TargetID != "peer-3" || outbox[0].Kind != protocol.KindText {
		t.Fatalf("text outbox = %+v", outbox)
	}
	var imageOut []protocol.OutboxItem
	if err := localCall(t, tc, "send", map[string]any{"targets": []string{"peer-3"}, "payloads": []any{map[string]any{"path": textFile}}}, &imageOut); err != nil {
		t.Fatal(err)
	}
	if len(imageOut) != 1 || imageOut[0].Kind != protocol.KindImage || imageOut[0].Name != "pic.png" {
		t.Fatalf("image outbox = %+v", imageOut)
	}

	if err := localCall(t, tc, "cancel_outbox", map[string]any{"id": outbox[0].ID}, nil); err != nil {
		t.Fatal(err)
	}
	if err := localCall(t, tc, "cancel_outbox", map[string]any{"id": "missing"}, nil); errCode(err) != protocol.CodeNotFound {
		t.Fatalf("cancel missing = %v", err)
	}
	if err := localCall(t, tc, "retry_outbox", map[string]any{"id": outbox[0].ID}, nil); err != nil {
		t.Fatal(err)
	}
	if err := localCall(t, tc, "retry_outbox", map[string]any{"id": "missing"}, nil); errCode(err) != protocol.CodeNotFound {
		t.Fatalf("retry missing = %v", err)
	}
	if err := localCall(t, tc, "cancel_outbox", map[string]any{"id": outbox[0].ID}, nil); err != nil {
		t.Fatal(err)
	}
	if err := localCall(t, tc, "outbox", nil, &outbox); err != nil || len(outbox) != 2 {
		t.Fatalf("outbox = %+v err=%v", outbox, err)
	}

	var history []protocol.InboxItem
	if err := localCall(t, tc, "inbox", nil, &history); err != nil || len(history) != 4 {
		t.Fatalf("history len=%d err=%v", len(history), err)
	}
	var item protocol.InboxItem
	if err := localCall(t, tc, "inbox_show", map[string]any{"id": "in-text"}, &item); err != nil || item.Text != "copy me" {
		t.Fatalf("show in-text = %+v err=%v", item, err)
	}
	if err := localCall(t, tc, "inbox_show", map[string]any{"id": outbox[0].ID}, &item); err != nil || item.Direction != "sent" || item.Text != "hello" {
		t.Fatalf("show outbox = %+v err=%v", item, err)
	}
	pendingID := ""
	for _, it := range outbox {
		if it.ID != outbox[0].ID {
			pendingID = it.ID
		}
	}
	if err := localCall(t, tc, "inbox_delete", map[string]any{"id": pendingID}, nil); errCode(err) != protocol.CodeConflict {
		t.Fatalf("delete pending outbox error = %v", err)
	}
	if err := localCall(t, tc, "inbox_delete", map[string]any{"id": outbox[0].ID}, nil); err != nil {
		t.Fatal(err)
	}
	if err := localCall(t, tc, "inbox_delete", map[string]any{"id": "missing"}, nil); errCode(err) != protocol.CodeNotFound {
		t.Fatalf("delete missing error = %v", err)
	}
	if err := localCall(t, tc, "inbox_copy", map[string]any{"id": "in-text"}, nil); err != nil {
		t.Fatal(err)
	}
	if len(tc.adapter.written) != 1 || tc.adapter.written[0] != "copy me" {
		t.Fatalf("clipboard written = %v", tc.adapter.written)
	}
	if err := localCall(t, tc, "inbox_copy", map[string]any{"id": "in-file"}, nil); errCode(err) != protocol.CodeBadRequest {
		t.Fatalf("copy file error = %v", err)
	}
	if err := localCall(t, tc, "inbox_copy", map[string]any{"id": "missing"}, nil); errCode(err) != protocol.CodeNotFound {
		t.Fatalf("copy missing error = %v", err)
	}

	var clipInfo daemon.ClipboardInfo
	if err := localCall(t, tc, "clipboard_status", nil, &clipInfo); err != nil {
		t.Fatal(err)
	}
	if clipInfo.Status.MasterEnabled || len(clipInfo.Devices) == 0 {
		t.Fatalf("clipboard info = %+v", clipInfo)
	}
	if err := localCall(t, tc, "clipboard_set_master", map[string]any{"enabled": true}, &clipInfo); err != nil || !clipInfo.Status.MasterEnabled {
		t.Fatalf("set master = %+v err=%v", clipInfo, err)
	}
	if err := localCall(t, tc, "clipboard_set_device", map[string]any{"device": "tablet", "enabled": true}, &clipInfo); err != nil {
		t.Fatal(err)
	}
	if err := localCall(t, tc, "clipboard_set_device", map[string]any{"device": "missing", "enabled": true}, nil); errCode(err) != protocol.CodeNotFound {
		t.Fatalf("clipboard missing device = %v", err)
	}
	if err := localCall(t, tc, "clipboard_run_once", nil, &clipInfo); err != nil {
		t.Fatal(err)
	}
	if err := tc.core.LocalClipboardChanged(context.Background(), "android clip"); err != nil {
		t.Fatal(err)
	}
	if text, _ := tc.core.PendingClipboard(); text != "" {
		t.Fatalf("unexpected pending clipboard %q", text)
	}
}

func TestShellLocalApprovalAndExecViaLocalCalls(t *testing.T) {
	tc := startCore(t, nil)
	// Directly exercise the shell manager through the local API handlers that are
	// reachable without a real peer request.
	var sessions []protocol.ShellSessionInfo
	if err := localCall(t, tc, "shell_sessions", nil, &sessions); err != nil || sessions == nil {
		t.Fatalf("shell_sessions = %+v err=%v", sessions, err)
	}
	var incoming []protocol.IncomingShellApproval
	if err := localCall(t, tc, "shell_incoming", nil, &incoming); err != nil || len(incoming) != 0 {
		t.Fatalf("shell_incoming = %+v err=%v", incoming, err)
	}
	var clientSessions []protocol.ShellClientSession
	if err := localCall(t, tc, "shell_client_sessions", nil, &clientSessions); err != nil || len(clientSessions) != 0 {
		t.Fatalf("shell_client_sessions = %+v err=%v", clientSessions, err)
	}
	if err := localCall(t, tc, "shell_close", map[string]string{"session_id": "missing"}, nil); errCode(err) != protocol.CodeNotFound {
		t.Fatalf("close missing shell session err = %v", err)
	}
	if err := localCall(t, tc, "shell_approve", map[string]any{"request_id": "missing"}, nil); errCode(err) != protocol.CodeNotFound {
		t.Fatalf("approve missing err = %v", err)
	}
	if err := localCall(t, tc, "shell_deny", map[string]string{"request_id": "missing"}, nil); errCode(err) != protocol.CodeNotFound {
		t.Fatalf("deny missing err = %v", err)
	}
	if err := localCall(t, tc, "shell_cancel", map[string]string{"local_id": "missing"}, nil); errCode(err) != protocol.CodeNotFound {
		t.Fatalf("cancel missing err = %v", err)
	}
	if err := localCall(t, tc, "shell_read", map[string]any{"local_id": "missing"}, nil); errCode(err) != protocol.CodeNotFound {
		t.Fatalf("read missing err = %v", err)
	}
	if err := localCall(t, tc, "shell_write", map[string]any{"local_id": "missing", "kind": 1, "data": "AA=="}, nil); errCode(err) != protocol.CodeNotFound {
		t.Fatalf("write missing err = %v", err)
	}
	if err := localCall(t, tc, "shell_write", map[string]any{"local_id": "x", "kind": 1, "data": "!!!"}, nil); errCode(err) != protocol.CodeBadRequest {
		t.Fatalf("write bad base64 err = %v", err)
	}
	if err := localCall(t, tc, "shell_resize", map[string]any{"local_id": "missing", "cols": 80, "rows": 24}, nil); errCode(err) != protocol.CodeNotFound {
		t.Fatalf("resize missing err = %v", err)
	}
	if err := localCall(t, tc, "shell_detach", map[string]string{"local_id": "missing"}, nil); errCode(err) != protocol.CodeNotFound {
		t.Fatalf("detach missing err = %v", err)
	}
	if err := localCall(t, tc, "shell_attach", map[string]string{"local_id": "missing"}, nil); errCode(err) != protocol.CodeNotFound {
		t.Fatalf("attach missing err = %v", err)
	}
}

func TestCoreTailscaleRouteCapabilityUsesExistingNode(t *testing.T) {
	tc := startCore(t, func(paths config.Paths, node *tailnet.MockNode) {
		node.TailnetStatusVal = tailnet.TailnetStatus{
			State:             tailnet.StateRunning,
			SignedIn:          true,
			DeviceName:        "laptop",
			MagicDNSSuffix:    "example.ts.net",
			Ranges:            []string{"100.64.0.0/10"},
			CurrentExitNodeID: "exit-1",
			Peers: []tailnet.Peer{{
				NodeID:         "exit-1",
				Name:           "exit-one",
				IPs:            []netip.Addr{netip.MustParseAddr("100.64.0.9")},
				Online:         true,
				ExitNodeOption: true,
			}},
		}
		node.TailnetDNSConfigVal = tailnet.TailnetDNSConfig{
			Available: true, ControlURL: "https://controlplane.tailscale.com", MagicDNSSuffix: "example.ts.net",
			Routes: []tailnet.DNSRoute{{Domain: "corp.example", Resolvers: []tailnet.DNSResolver{{Addr: "100.64.0.2:53"}}}},
		}
		node.LoopbackVal = tailnet.LoopbackEndpoint{
			Address:  "127.0.0.1:41000",
			Username: "tsnet",
			Password: "ephemeral-proxy-secret",
		}
	})
	ctx := context.Background()
	status, err := tc.core.TailscaleStatus(ctx)
	if err != nil || !status.SignedIn || status.MagicDNSSuffix != "example.ts.net" || len(status.Peers) != 1 {
		t.Fatalf("tailscale status = %+v err=%v", status, err)
	}
	endpoint, err := tc.core.TailscaleLoopback(ctx)
	if err != nil || endpoint.Address != "127.0.0.1:41000" || endpoint.Username != "tsnet" || endpoint.Password != "ephemeral-proxy-secret" {
		t.Fatalf("tailscale loopback = %+v err=%v", endpoint, err)
	}
	if err := tc.core.SetTailscaleExitNode(ctx, "exit-1"); err != nil {
		t.Fatal(err)
	}
	if err := tc.core.ClearTailscaleExitNode(ctx); err != nil {
		t.Fatal(err)
	}
	dnsCfg, err := tc.core.TailscaleDNSConfig(ctx)
	if err != nil || !dnsCfg.Available || len(dnsCfg.Routes) != 1 || dnsCfg.Routes[0].Domain != "corp.example" {
		t.Fatalf("tailscale dns config = %+v err=%v", dnsCfg, err)
	}
	if len(tc.node.SetExitCalls) != 1 || tc.node.SetExitCalls[0] != "exit-1" || tc.node.ClearExitCalls != 1 {
		t.Fatalf("exit calls = %v clear=%d", tc.node.SetExitCalls, tc.node.ClearExitCalls)
	}
	if tc.node.LoopbackCalls != 1 {
		t.Fatalf("loopback calls = %d, want 1", tc.node.LoopbackCalls)
	}

	tc.node.TailnetStatusVal.SignedIn = false
	tc.node.TailnetStatusVal.State = tailnet.StateNeedsLogin
	if _, err := tc.core.TailscaleLoopback(ctx); !errors.Is(err, tailnet.ErrSignedOut) {
		t.Fatalf("signed-out loopback error = %v", err)
	}
	if tc.node.LoopbackCalls != 1 {
		t.Fatalf("signed-out loopback still called node: %d", tc.node.LoopbackCalls)
	}
	tc.node.TailnetStatusErr = errors.New("status failed with ephemeral-proxy-secret")
	if _, err := tc.core.TailscaleLoopback(ctx); !errors.Is(err, tailnet.ErrLoopbackUnavailable) || strings.Contains(err.Error(), "ephemeral-proxy-secret") {
		t.Fatalf("status failure loopback error = %v", err)
	}
}
