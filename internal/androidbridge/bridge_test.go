package androidbridge

import (
	"bytes"
	"context"
	"encoding/json"
	"net"
	"net/http"
	"net/netip"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/store"
	"github.com/freovensh0/taildots/internal/tailnet"
	"github.com/sagernet/tailscale/logpolicy"
)

type fakeSink struct {
	raw  string
	name string
	path string
}

func (f *fakeSink) PublishFile(name, srcPath string) string {
	f.name = name
	f.path = srcPath
	return f.raw
}

func TestSinkAdapterResponses(t *testing.T) {
	ctx := context.Background()
	sink := &fakeSink{raw: `{"path":"content://downloads/1","name":"report.txt"}`}
	path, name, err := (sinkAdapter{sink: sink}).Publish(ctx, "report.txt", "/tmp/part")
	if err != nil || path != "content://downloads/1" || name != "report.txt" {
		t.Fatalf("publish = %q %q %v", path, name, err)
	}
	if sink.name != "report.txt" || sink.path != "/tmp/part" {
		t.Fatalf("sink args = %q %q", sink.name, sink.path)
	}
	sink.raw = `{"error":"disk_full"}`
	_, _, err = (sinkAdapter{sink: sink}).Publish(ctx, "x", "/tmp")
	if protocol.ErrorCode(err) != protocol.CodeDiskFull {
		t.Fatalf("disk full error = %v", err)
	}
	sink.raw = `{"error":"permission denied"}`
	if _, _, err := (sinkAdapter{sink: sink}).Publish(ctx, "x", "/tmp"); err == nil || !strings.Contains(err.Error(), "permission denied") {
		t.Fatalf("generic error = %v", err)
	}
	sink.raw = `{"name":"x"}`
	if _, _, err := (sinkAdapter{sink: sink}).Publish(ctx, "x", "/tmp"); err == nil || !strings.Contains(err.Error(), "empty path") {
		t.Fatalf("empty path error = %v", err)
	}
	sink.raw = `not json`
	if _, _, err := (sinkAdapter{sink: sink}).Publish(ctx, "x", "/tmp"); err == nil || !strings.Contains(err.Error(), "invalid response") {
		t.Fatalf("invalid json error = %v", err)
	}
	// LinuxSink fallback when no FileSink is configured is exercised by Bridge.Start tests.
}

func TestBridgeBeforeStart(t *testing.T) {
	b := NewBridge(t.TempDir(), t.TempDir(), "0.1.0", "android", nil)
	if _, err := b.StatusJSON(); err == nil || !strings.Contains(err.Error(), "not running") {
		t.Fatalf("status before start = %v", err)
	}
	if _, err := b.DevicesJSON(false); err == nil {
		t.Fatal("devices before start should fail")
	}
	if _, err := b.SendTextJSON(`["x"]`, "hi"); err == nil {
		t.Fatal("send before start should fail")
	}
	if err := b.Stop(); err != nil {
		t.Fatalf("stop before start = %v", err)
	}
	if err := b.LocalClipboardChanged("x"); err == nil {
		t.Fatal("local clipboard before start should fail")
	}
	b.ClearPendingClipboard()
}

func TestBridgeStartCreatesLogsDirAndSetsEnv(t *testing.T) {
	root := t.TempDir()
	dataDir := filepath.Join(root, "data")
	t.Setenv("TS_LOGS_DIR", "")
	node := &tailnet.MockNode{
		StatusVal: tailnet.Status{State: tailnet.StateRunning, DeviceID: "android-id", DeviceName: "Android Phone"},
	}
	b := NewBridge(filepath.Join(root, "config"), dataDir, "0.1.0-test", "Android Phone", nil)
	b.node = node
	if err := b.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = b.Stop() })
	want := filepath.Join(dataDir, "logs")
	if got := os.Getenv("TS_LOGS_DIR"); got != want {
		t.Fatalf("TS_LOGS_DIR = %q, want %q", got, want)
	}
	if got := logpolicy.LogsDir(t.Logf); got != want {
		t.Fatalf("logpolicy.LogsDir = %q, want %q", got, want)
	}
	fi, err := os.Stat(want)
	if err != nil {
		t.Fatal(err)
	}
	if !fi.IsDir() || fi.Mode().Perm() != 0o700 {
		t.Fatalf("logs dir mode = %v, isDir=%v", fi.Mode().Perm(), fi.IsDir())
	}
}

func TestBridgeStartFailsWhenLogsDirCannotBeCreated(t *testing.T) {
	root := t.TempDir()
	dataDir := filepath.Join(root, "data")
	if err := os.MkdirAll(dataDir, 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dataDir, "logs"), []byte("x"), 0o600); err != nil {
		t.Fatal(err)
	}
	t.Setenv("TS_LOGS_DIR", "")
	b := NewBridge(filepath.Join(root, "config"), dataDir, "0.1.0-test", "Android Phone", nil)
	if err := b.Start(); err == nil || !strings.Contains(err.Error(), "create logs dir") {
		t.Fatalf("start error = %v", err)
	}
	if os.Getenv("TS_LOGS_DIR") != "" {
		t.Fatalf("TS_LOGS_DIR set on failed start: %q", os.Getenv("TS_LOGS_DIR"))
	}
}

func newStartedBridge(t *testing.T, node *tailnet.MockNode, sink FileSink) *Bridge {
	t.Helper()
	root := t.TempDir()
	b := NewBridge(filepath.Join(root, "config"), filepath.Join(root, "data"), "0.1.0-test", "Android Phone", sink)
	b.node = node
	if err := b.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = b.Stop() })
	return b
}

func TestBridgeMethodsWithMockNode(t *testing.T) {
	node := &tailnet.MockNode{
		StatusVal: tailnet.Status{State: tailnet.StateRunning, DeviceID: "android-id", DeviceName: "Android Phone"},
		WhoIsMap:  map[string][2]string{"127.0.0.1": {"peer-1", "laptop"}},
	}
	b := newStartedBridge(t, node, &fakeSink{raw: `{"path":"content://x","name":"x"}`})
	if err := b.Start(); err != nil {
		t.Fatalf("second Start should be idempotent: %v", err)
	}
	// Healthy status JSON.
	raw, err := b.StatusJSON()
	if err != nil {
		t.Fatal(err)
	}
	var st protocol.StatusResponse
	if err := json.Unmarshal([]byte(raw), &st); err != nil {
		t.Fatal(err)
	}
	if st.State != "running" || st.DeviceName != "android-phone" || st.DeviceID != "android-id" || st.Version != "0.1.0-test" {
		t.Fatalf("status = %+v", st)
	}
	// Login and rename.
	if raw, err := b.LoginJSON("tskey-android"); err != nil || !strings.Contains(raw, "android-id") {
		t.Fatalf("login = %q err=%v", raw, err)
	}
	if _, err := b.RenameJSON("Bad Name"); err == nil {
		t.Fatal("invalid rename should fail")
	}
	if raw, err := b.RenameJSON("phone"); err != nil || !strings.Contains(raw, `"device_name":"phone"`) {
		t.Fatalf("rename = %q err=%v", raw, err)
	}
	// Devices/grants/pairs initially empty.
	if raw, err := b.DevicesJSON(false); err != nil || strings.TrimSpace(raw) != "[]" {
		t.Fatalf("devices = %q err=%v", raw, err)
	}
	if raw, err := b.IncomingPairsJSON(); err != nil || strings.TrimSpace(raw) != "[]" {
		t.Fatalf("incoming = %q err=%v", raw, err)
	}
	if _, err := b.GrantsJSON("missing"); err == nil {
		t.Fatal("grants missing should fail")
	}
	if _, err := b.PairJSON("missing"); err == nil {
		t.Fatal("pair missing should fail")
	}
	if err := b.Unpair("missing"); err == nil {
		t.Fatal("unpair missing should fail")
	}
	if err := b.DenyPair("missing"); err == nil {
		t.Fatal("deny missing should fail")
	}
	if _, err := b.ApprovePairJSON("missing", true, false, false); err == nil {
		t.Fatal("approve missing should fail")
	}
	if _, err := b.SendTextJSON("not json", "hi"); err == nil || !strings.Contains(err.Error(), "invalid targets") {
		t.Fatalf("bad targets error = %v", err)
	}
	if _, err := b.SendTextJSON(`["laptop"]`, "hi"); err == nil {
		t.Fatal("send to missing should fail")
	}
	if _, err := b.SendFileJSON(`["laptop"]`, "/nope", "n", "text/plain"); err == nil {
		t.Fatal("send missing file should fail")
	}
	if _, err := b.OutboxJSON(); err != nil {
		t.Fatal(err)
	}
	if err := b.CancelOutbox("missing"); err == nil {
		t.Fatal("cancel missing outbox should fail")
	}
	if err := b.RetryOutbox("missing"); err == nil {
		t.Fatal("retry missing outbox should fail")
	}
	if _, err := b.InboxShowJSON("missing"); err == nil {
		t.Fatal("show missing inbox should fail")
	}
	if err := b.InboxCopy("missing"); err == nil {
		t.Fatal("copy missing inbox should fail")
	}
	if err := b.InboxDelete("missing"); err == nil {
		t.Fatal("delete missing inbox should fail")
	}

	// Seed a paired device in the same DB used by the bridge.
	seedDeviceInData(t, b.dataDir, protocol.Device{
		NodeID: "peer-1", Name: "laptop", Paired: true, Grants: protocol.Grants{Send: true, Clipboard: true},
	}, "in-secret", "out-secret")

	if raw, err := b.GrantsJSON("laptop"); err != nil || !strings.Contains(raw, `"send":true`) {
		t.Fatalf("grants = %q err=%v", raw, err)
	}
	if raw, err := b.SetGrantsJSON("laptop", true, true, false); err != nil || !strings.Contains(raw, `"clipboard":true`) {
		t.Fatalf("set grants = %q err=%v", raw, err)
	}
	if raw, err := b.DevicesJSON(false); err != nil || !strings.Contains(raw, `"node_id":"peer-1"`) {
		t.Fatalf("devices seeded = %q err=%v", raw, err)
	}
	// Create files and enqueue text/file sends. Offline dial leads to pending/backoff, but items exist.
	textSrc := filepath.Join(t.TempDir(), "note.txt")
	if err := os.WriteFile(textSrc, []byte("hello file"), 0o600); err != nil {
		t.Fatal(err)
	}
	if raw, err := b.SendTextJSON(`["peer-1"]`, "hello android"); err != nil || !strings.Contains(raw, `"kind":"text"`) {
		t.Fatalf("send text = %q err=%v", raw, err)
	}
	if raw, err := b.SendFileJSON(`["laptop"]`, textSrc, "note.txt", "text/plain"); err != nil || !strings.Contains(raw, `"name":"note.txt"`) {
		t.Fatalf("send file = %q err=%v", raw, err)
	}
	rawOutbox, err := b.OutboxJSON()
	if err != nil {
		t.Fatal(err)
	}
	var outbox []protocol.OutboxItem
	if err := json.Unmarshal([]byte(rawOutbox), &outbox); err != nil || len(outbox) != 2 {
		t.Fatalf("outbox = %q err=%v", rawOutbox, err)
	}
	// Cancel and retry one outbox item.
	if err := b.CancelOutbox(outbox[0].ID); err != nil {
		t.Fatal(err)
	}
	if err := b.RetryOutbox(outbox[0].ID); err != nil {
		t.Fatal(err)
	}
	rawInbox, err := b.InboxJSON()
	if err != nil || !strings.Contains(rawInbox, outbox[0].ID) {
		t.Fatalf("inbox = %q err=%v", rawInbox, err)
	}
	if raw, err := b.InboxShowJSON(outbox[0].ID); err != nil || !strings.Contains(raw, `"direction":"sent"`) {
		t.Fatalf("inbox show = %q err=%v", raw, err)
	}
	if err := b.InboxDelete(outbox[0].ID); err == nil {
		// item was retried so it is pending again and cannot be deleted
		t.Fatal("deleting pending outbox should fail")
	}
	if err := b.InboxDelete("missing"); err == nil {
		t.Fatal("delete missing should fail")
	}
	if err := b.InboxCopy("missing"); err == nil {
		t.Fatal("copy missing should fail")
	}

	// Clipboard status/toggles via bridge.
	if raw, err := b.ClipboardJSON(); err != nil || !strings.Contains(raw, `"master_enabled":false`) {
		t.Fatalf("clipboard json = %q err=%v", raw, err)
	}
	if raw, err := b.SetClipboardMaster(true); err != nil || !strings.Contains(raw, `"master_enabled":true`) {
		t.Fatalf("clipboard master = %q err=%v", raw, err)
	}
	if raw, err := b.SetClipboardDevice("laptop", true); err != nil || !strings.Contains(raw, `"enabled":true`) {
		t.Fatalf("clipboard device = %q err=%v", raw, err)
	}
	if _, err := b.SetClipboardDevice("missing", true); err == nil {
		t.Fatal("clipboard missing device should fail")
	}
}

func seedDeviceInData(t *testing.T, dataDir string, dev protocol.Device, incoming, outgoing string) {
	t.Helper()
	st, err := store.Open(filepath.Join(dataDir, "taildots.db"))
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	if err := st.UpsertDevice(dev); err != nil {
		t.Fatal(err)
	}
	if err := st.SetDevicePaired(dev.NodeID, dev.Name, dev.Grants, protocol.HashToken(incoming), outgoing); err != nil {
		t.Fatal(err)
	}
}

func TestBridgeClipboardForegroundAndPendingFlow(t *testing.T) {
	node := &tailnet.MockNode{
		StatusVal: tailnet.Status{State: tailnet.StateRunning, DeviceID: "android-id", DeviceName: "Android Phone"},
		WhoIsMap:  map[string][2]string{"127.0.0.1": {"peer-1", "laptop"}},
	}
	b := newStartedBridge(t, node, nil)
	seedDeviceInData(t, b.dataDir, protocol.Device{
		NodeID: "peer-1", Name: "laptop", Paired: true, Grants: protocol.Grants{Clipboard: true},
	}, "in-secret", "out-secret")
	if _, err := b.SetClipboardMaster(true); err != nil {
		t.Fatal(err)
	}
	if _, err := b.SetClipboardDevice("peer-1", true); err != nil {
		t.Fatal(err)
	}

	// Wait for the peer listener to be available.
	var addr string
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		addr = node.ListenerAddr(protocol.PeerPort)
		if addr != "" {
			break
		}
		time.Sleep(20 * time.Millisecond)
	}
	if addr == "" {
		t.Fatal("peer listener did not start")
	}
	postClipboard := func(text string, sentAt time.Time) int {
		payload := protocol.ClipboardPayload{Text: text, OriginDeviceID: "peer-1", SentAt: sentAt}
		raw, _ := json.Marshal(payload)
		req, err := http.NewRequest(http.MethodPost, "http://"+addr+"/v1/clipboard", bytes.NewReader(raw))
		if err != nil {
			t.Fatal(err)
		}
		req.Header.Set("Authorization", "Bearer in-secret")
		client := &http.Client{Transport: &http.Transport{
			DialContext: func(ctx context.Context, network, address string) (net.Conn, error) {
				return (&net.Dialer{}).DialContext(ctx, "tcp", addr)
			},
		}}
		resp, err := client.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		return resp.StatusCode
	}

	// Background: write deferred, pending clipboard surfaced.
	b.SetClipboardForeground(false)
	if code := postClipboard("deferred text", time.Now()); code != http.StatusOK {
		t.Fatalf("deferred clipboard status = %d", code)
	}
	rawPending, err := b.PendingClipboardJSON()
	if err != nil {
		t.Fatal(err)
	}
	var pending struct{ Text, Sender string }
	if err := json.Unmarshal([]byte(rawPending), &pending); err != nil {
		t.Fatal(err)
	}
	if pending.Text != "deferred text" || pending.Sender != "laptop" {
		t.Fatalf("pending = %+v raw=%s", pending, rawPending)
	}
	if got := b.TakeClipboardWrite(); got != "" {
		t.Fatalf("background write queued: %q", got)
	}
	b.ClearPendingClipboard()
	rawPending, _ = b.PendingClipboardJSON()
	if !strings.Contains(rawPending, `"text":""`) {
		t.Fatalf("pending not cleared: %s", rawPending)
	}

	// Foreground: write queued for Android to consume.
	b.SetClipboardForeground(true)
	if code := postClipboard("foreground text", time.Now().Add(time.Second)); code != http.StatusOK {
		t.Fatalf("foreground clipboard status = %d", code)
	}
	if got := b.TakeClipboardWrite(); got != "foreground text" {
		t.Fatalf("foreground write = %q", got)
	}
	if got := b.TakeClipboardWrite(); got != "" {
		t.Fatalf("queue not drained: %q", got)
	}

	// Local clipboard change while foreground fills the queue on the sender side only when peers allow it. With no paired target token it just flushes.
	if err := b.LocalClipboardChanged("local android clip"); err != nil {
		t.Fatal(err)
	}
	if err := b.LocalClipboardChanged(strings.Repeat("z", protocol.MaxTextBytes+1)); protocol.ErrorCode(err) != protocol.CodeTooLarge {
		t.Fatalf("oversize local clipboard error = %v", err)
	}
}

func TestBridgeDeferredErrorFromWriteFunc(t *testing.T) {
	root := t.TempDir()
	b := NewBridge(filepath.Join(root, "config"), filepath.Join(root, "data"), "v", "android", nil)
	b.SetClipboardForeground(false)
	if err := b.androidClipboardWrite(context.Background(), "x"); !strings.Contains(err.Error(), "deferred") {
		t.Fatalf("expected deferred error, got %v", err)
	}
	// Started bridge with nil FileSink falls back to LinuxSink staging dir.
	node := &tailnet.MockNode{StatusVal: tailnet.Status{State: tailnet.StateRunning, DeviceID: "id", DeviceName: "phone"}}
	started := newStartedBridge(t, node, nil)
	stage := filepath.Join(started.dataDir, "downloads")
	if err := os.MkdirAll(stage, 0o755); err != nil {
		t.Fatal(err)
	}
	src := filepath.Join(t.TempDir(), "src.txt")
	if err := os.WriteFile(src, []byte("data"), 0o600); err != nil {
		t.Fatal(err)
	}
	core, err := started.getCore()
	if err != nil {
		t.Fatal(err)
	}
	_ = core
}

func TestBridgeShellMethods(t *testing.T) {
	node := &tailnet.MockNode{
		StatusVal: tailnet.Status{State: tailnet.StateRunning, DeviceID: "android-id", DeviceName: "Android Phone"},
		WhoIsMap:  map[string][2]string{"127.0.0.1": {"peer-1", "laptop"}},
	}
	b := newStartedBridge(t, node, &fakeSink{raw: `{"path":"content://x","name":"x"}`})
	raw, err := b.IncomingShellApprovalsJSON()
	if err != nil || strings.TrimSpace(raw) != "[]" {
		t.Fatalf("incoming shell = %q err=%v", raw, err)
	}
	raw, err = b.ShellSessionsJSON()
	if err != nil || strings.TrimSpace(raw) != "[]" {
		t.Fatalf("shell sessions = %q err=%v", raw, err)
	}
	raw, err = b.ShellClientSessionsJSON()
	if err != nil || strings.TrimSpace(raw) != "[]" {
		t.Fatalf("shell client sessions = %q err=%v", raw, err)
	}
	if _, err := b.ApproveShellJSON("missing", false); err == nil || !strings.Contains(err.Error(), "not_found") {
		t.Fatalf("approve missing err = %v", err)
	}
	if err := b.DenyShell("missing"); err == nil || !strings.Contains(err.Error(), "not_found") {
		t.Fatalf("deny missing err = %v", err)
	}
	if err := b.CloseShellSession("missing"); err == nil || !strings.Contains(err.Error(), "not_found") {
		t.Fatalf("close missing err = %v", err)
	}
	if _, err := b.OpenShellJSON("missing-node", "session", "", 80, 24, ""); err == nil {
		t.Fatal("open shell missing target should fail")
	}
	if _, err := b.OpenShellJSON("peer-1", "session", "", 80, 24, "{bad"); err == nil || !strings.Contains(err.Error(), "invalid argv") {
		t.Fatalf("open shell bad argv err = %v", err)
	}
	for name, err := range map[string]error{
		"status": func() error { _, err := b.ShellClientStatusJSON("missing"); return err }(),
		"wait":   func() error { _, err := b.WaitShellApprovalJSON("missing"); return err }(),
		"attach": func() error { _, err := b.AttachShellJSON("missing"); return err }(),
		"read":   func() error { _, err := b.ReadShellFrameJSON("missing", 10); return err }(),
		"write":  b.WriteShell("missing", 1, "AA=="),
		"resize": b.ResizeShell("missing", 80, 24),
		"detach": b.DetachShell("missing"),
		"cancel": b.CancelShell("missing"),
	} {
		if err == nil || !strings.Contains(err.Error(), "not_found") {
			t.Fatalf("%s missing err = %v", name, err)
		}
	}
}

func TestBridgeTailscaleRouteMethodsAndSecretRedaction(t *testing.T) {
	node := &tailnet.MockNode{
		StatusVal: tailnet.Status{State: tailnet.StateRunning, DeviceID: "android-id", DeviceName: "Android Phone"},
		TailnetStatusVal: tailnet.TailnetStatus{
			State:             tailnet.StateRunning,
			SignedIn:          true,
			DeviceName:        "Android Phone",
			MagicDNSSuffix:    "example.ts.net",
			Ranges:            []string{"100.64.0.0/10", "192.168.1.0/24"},
			CurrentExitNodeID: "exit-1",
			Peers: []tailnet.Peer{{
				NodeID:         "exit-1",
				Name:           "Exit One",
				IPs:            []netip.Addr{netip.MustParseAddr("100.64.0.9")},
				Online:         true,
				ExitNodeOption: true,
				ExitNode:       true,
			}},
		},
		TailnetDNSConfigVal: tailnet.TailnetDNSConfig{
			Available: true, ControlURL: "https://controlplane.tailscale.com", MagicDNSSuffix: "example.ts.net",
			Routes: []tailnet.DNSRoute{{Domain: "corp.example", Resolvers: []tailnet.DNSResolver{{Addr: "100.64.0.2:53"}}}},
		},
		LoopbackVal: tailnet.LoopbackEndpoint{
			Address:  "127.0.0.1:41000",
			Username: "tsnet",
			Password: "ephemeral-proxy-secret",
		},
	}
	b := newStartedBridge(t, node, nil)

	rawStatus, err := b.TailscaleStatusJSON()
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(rawStatus, `"magic_dns_suffix":"example.ts.net"`) ||
		!strings.Contains(rawStatus, `"node_id":"exit-1"`) ||
		!strings.Contains(rawStatus, `"exit_node_option":true`) ||
		!strings.Contains(rawStatus, `"current_exit_node_id":"exit-1"`) {
		t.Fatalf("tailscale status json = %s", rawStatus)
	}
	if strings.Contains(rawStatus, "ephemeral-proxy-secret") ||
		strings.Contains(rawStatus, "password") ||
		strings.Contains(rawStatus, "tskey-auth") {
		t.Fatalf("tailscale status json leaked persistent secret: %s", rawStatus)
	}

	rawDNS, err := b.TailscaleDNSConfigJSON()
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(rawDNS, `"controlURL":"https://controlplane.tailscale.com"`) ||
		!strings.Contains(rawDNS, `"domain":"corp.example"`) ||
		strings.Contains(rawDNS, "ephemeral-proxy-secret") {
		t.Fatalf("tailscale dns json = %s", rawDNS)
	}

	rawLoopback, err := b.TailscaleLoopbackJSON()
	if err != nil {
		t.Fatal(err)
	}
	var endpoint tailnet.LoopbackEndpoint
	if err := json.Unmarshal([]byte(rawLoopback), &endpoint); err != nil {
		t.Fatal(err)
	}
	if endpoint.Address != "127.0.0.1:41000" || endpoint.Username != "tsnet" || endpoint.Password != "ephemeral-proxy-secret" {
		t.Fatalf("loopback json = %+v", endpoint)
	}
	if strings.Contains(rawLoopback, "tskey-auth") {
		t.Fatalf("loopback json leaked auth key: %s", rawLoopback)
	}
	if node.LoopbackCalls != 1 {
		t.Fatalf("loopback calls = %d", node.LoopbackCalls)
	}

	if err := b.SetTailscaleExitNode("exit-1"); err != nil {
		t.Fatal(err)
	}
	if err := b.ClearTailscaleExitNode(); err != nil {
		t.Fatal(err)
	}
	if len(node.SetExitCalls) != 1 || node.SetExitCalls[0] != "exit-1" || node.ClearExitCalls != 1 {
		t.Fatalf("exit calls = %v clear=%d", node.SetExitCalls, node.ClearExitCalls)
	}

	node.TailnetStatusVal.SignedIn = false
	node.TailnetStatusVal.State = tailnet.StateNeedsLogin
	if _, err := b.TailscaleLoopbackJSON(); err == nil || strings.Contains(err.Error(), "ephemeral-proxy-secret") {
		t.Fatalf("signed-out loopback error = %v", err)
	}
	if node.LoopbackCalls != 1 {
		t.Fatalf("signed-out loopback still called node: %d", node.LoopbackCalls)
	}
}
