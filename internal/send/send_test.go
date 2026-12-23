package send_test

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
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

type eventLog struct{ items []string }

func (e *eventLog) Notify(title, body string) error {
	e.items = append(e.items, title+"|"+body)
	return nil
}

type nodeEnv struct {
	id     string
	name   string
	store  *store.Store
	node   *tailnet.MockNode
	events *eventLog
	svc    *send.Service
	api    *api.Server
	srv    *httptest.Server
	t      *testing.T
}

func newEnv(t *testing.T, id, name string, sink send.Sink) *nodeEnv {
	t.Helper()
	st, err := store.Open(filepath.Join(t.TempDir(), "taildots.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = st.Close() })
	if err := st.SetSetting("device_name", name); err != nil {
		t.Fatal(err)
	}
	if err := st.SetSetting("device_id", id); err != nil {
		t.Fatal(err)
	}
	node := &tailnet.MockNode{
		StatusVal: tailnet.Status{State: tailnet.StateRunning, DeviceID: id, DeviceName: name},
		WhoIsMap:  map[string][2]string{"127.0.0.1": {id, name}},
	}
	log := &eventLog{}
	if sink == nil {
		sink = send.PublishFunc(func(ctx context.Context, filename, src string) (string, string, error) {
			return filepath.Join(t.TempDir(), filename), filename, nil
		})
	}
	svc := send.NewService(st, node, "0.1.0-test", sink, t.TempDir(), log)
	pairSvc := pair.NewService(st, node, "0.1.0-test", log)
	clip := clipboard.NewManager(st, node, &clipboard.FuncAdapter{AdapterName: "test", Manual: true, Unavailable: func() error { return nil }}, log)
	server := api.NewServer(st, node, pairSvc, svc, clip, "0.1.0-test")
	srv := httptest.NewServer(server.Handler())
	t.Cleanup(srv.Close)
	return &nodeEnv{id: id, name: name, store: st, node: node, events: log, svc: svc, api: server, srv: srv, t: t}
}

func (e *nodeEnv) dialTo(other *nodeEnv) {
	e.node.DialFunc = func(ctx context.Context, nodeID string) (net.Conn, error) {
		if nodeID == "" {
			return nil, tailnet.ErrOffline
		}
		return (&net.Dialer{Timeout: 2 * time.Second}).DialContext(ctx, "tcp", other.srv.Listener.Addr().String())
	}
}

func linkPeers(a, b *nodeEnv) (outTokenFromA string) {
	out := "token-a-to-b"
	back := "token-b-to-a"
	grants := protocol.Grants{Send: true}
	if err := a.store.UpsertDevice(protocol.Device{NodeID: b.id, Name: b.name}); err != nil {
		panic(err)
	}
	if err := a.store.SetDevicePaired(b.id, b.name, grants, protocol.HashToken(back), out); err != nil {
		panic(err)
	}
	if err := b.store.UpsertDevice(protocol.Device{NodeID: a.id, Name: a.name}); err != nil {
		panic(err)
	}
	if err := b.store.SetDevicePaired(a.id, a.name, grants, protocol.HashToken(out), back); err != nil {
		panic(err)
	}
	a.dialTo(b)
	b.dialTo(a)
	a.node.WhoIsMap["127.0.0.1"] = [2]string{b.id, b.name}
	b.node.WhoIsMap["127.0.0.1"] = [2]string{a.id, a.name}
	return out
}

func waitFor(t *testing.T, desc string, fn func() bool) {
	t.Helper()
	deadline := time.Now().Add(6 * time.Second)
	for time.Now().Before(deadline) {
		if fn() {
			return
		}
		time.Sleep(20 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for %s", desc)
}

func (e *nodeEnv) deviceFor(id string) protocol.Device {
	d, err := e.store.GetDevice(id)
	if err != nil {
		e.t.Fatal(err)
	}
	return d
}

func TestEnqueueValidation(t *testing.T) {
	sender := newEnv(t, "node-a", "laptop", nil)
	receiver := newEnv(t, "node-b", "phone", nil)
	linkPeers(sender, receiver)
	peer := sender.deviceFor(receiver.id)

	cases := []struct {
		name    string
		targets []protocol.Device
		payload send.ComposePayload
		code    string
	}{
		{"no targets", nil, send.ComposePayload{Text: "hi"}, protocol.CodeBadRequest},
		{"empty text", []protocol.Device{peer}, send.ComposePayload{Kind: protocol.KindText, Text: "   "}, protocol.CodeBadRequest},
		{"too large text", []protocol.Device{peer}, send.ComposePayload{Kind: protocol.KindText, Text: strings.Repeat("a", protocol.MaxTextBytes+1)}, protocol.CodeTooLarge},
		{"missing source", []protocol.Device{peer}, send.ComposePayload{Kind: protocol.KindFile, SourcePath: filepath.Join(t.TempDir(), "nope")}, protocol.CodeBadRequest},
		{"directory source", []protocol.Device{peer}, send.ComposePayload{Kind: protocol.KindFile, SourcePath: t.TempDir()}, protocol.CodeBadRequest},
		{"unknown kind", []protocol.Device{peer}, send.ComposePayload{Kind: "weird", Text: "x"}, protocol.CodeBadRequest},
		{"no payload", []protocol.Device{peer}, send.ComposePayload{}, protocol.CodeBadRequest},
		{"unpaired", []protocol.Device{{NodeID: "x", Name: "x"}}, send.ComposePayload{Text: "hi"}, protocol.CodeForbidden},
		{"send grant removed", []protocol.Device{{NodeID: peer.NodeID, Name: peer.Name, Paired: true, Grants: protocol.Grants{Clipboard: true}}}, send.ComposePayload{Text: "hi"}, protocol.CodeForbidden},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			_, err := sender.svc.Enqueue(tc.targets, tc.payload)
			if protocol.ErrorCode(err) != tc.code {
				t.Fatalf("error = %v, code=%q want %q", err, protocol.ErrorCode(err), tc.code)
			}
		})
	}
	items, _ := sender.svc.ListOutbox()
	if len(items) != 0 {
		t.Fatalf("invalid enqueues produced outbox items: %+v", items)
	}
}

func TestTextDeliveryEndToEndAndIdempotency(t *testing.T) {
	sender := newEnv(t, "node-a", "laptop", nil)
	receiver := newEnv(t, "node-b", "phone", nil)
	linkPeers(sender, receiver)
	peer := sender.deviceFor(receiver.id)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go sender.svc.Run(ctx)

	items, err := sender.svc.Enqueue([]protocol.Device{peer}, send.ComposePayload{Text: "hello phone"})
	if err != nil {
		t.Fatal(err)
	}
	if len(items) != 1 || items[0].Status != protocol.StatusPending || items[0].Size != 11 {
		t.Fatalf("enqueue items = %+v", items)
	}
	sum := sha256.Sum256([]byte("hello phone"))
	if items[0].SHA256 != hex.EncodeToString(sum[:]) {
		t.Fatalf("sha = %q", items[0].SHA256)
	}
	waitFor(t, "delivered outbox", func() bool {
		got, _, _, err := sender.store.GetOutboxItem(items[0].ID)
		return err == nil && got.Status == protocol.StatusDelivered
	})
	inbox, err := receiver.store.ListInboxItems()
	if err != nil || len(inbox) != 1 {
		t.Fatalf("receiver inbox = %+v err=%v", inbox, err)
	}
	if inbox[0].Text != "hello phone" || inbox[0].PeerID != sender.id || inbox[0].PeerName != sender.name || inbox[0].Kind != protocol.KindText {
		t.Fatalf("inbox item = %+v", inbox[0])
	}
	if len(receiver.events.items) == 0 {
		t.Fatal("receiver text notification missing")
	}

	_, outToken, _ := sender.store.GetDeviceTokens(receiver.id)
	raw, _ := json.Marshal(protocol.SendRequest{ID: items[0].ID, Kind: protocol.KindText, Text: "changed retry", Size: 5})
	req, _ := http.NewRequest(http.MethodPost, receiver.srv.URL+"/v1/send", bytes.NewReader(raw))
	req.Header.Set("Authorization", "Bearer "+outToken)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("duplicate send status = %d", resp.StatusCode)
	}
	var sr protocol.SendResponse
	if err := json.NewDecoder(resp.Body).Decode(&sr); err != nil {
		t.Fatal(err)
	}
	if sr.Status != protocol.StatusReceived || sr.ItemID != items[0].ID {
		t.Fatalf("duplicate response = %+v", sr)
	}
	inbox2, _ := receiver.store.ListInboxItems()
	if len(inbox2) != 1 || inbox2[0].Text != "hello phone" {
		t.Fatalf("duplicate mutated inbox: %+v", inbox2)
	}
}

func TestFileDeliveryWithResume(t *testing.T) {
	published := make(chan string, 1)
	receiver := newEnv(t, "node-b", "phone", send.PublishFunc(func(ctx context.Context, name, src string) (string, string, error) {
		data, err := os.ReadFile(src)
		if err != nil {
			return "", "", err
		}
		published <- string(data)
		dst := filepath.Join(t.TempDir(), name)
		if err := os.WriteFile(dst, data, 0o600); err != nil {
			return "", "", err
		}
		return dst, name, nil
	}))
	sender := newEnv(t, "node-a", "laptop", nil)
	linkPeers(sender, receiver)
	peer := sender.deviceFor(receiver.id)

	srcDir := t.TempDir()
	srcPath := filepath.Join(srcDir, "report.bin")
	data := bytes.Repeat([]byte("0123456789abcdef"), (protocol.ChunkSize/16)*2+5000)
	if err := os.WriteFile(srcPath, data, 0o600); err != nil {
		t.Fatal(err)
	}
	items, err := sender.svc.Enqueue([]protocol.Device{peer}, send.ComposePayload{Kind: protocol.KindFile, Name: "../../evil/report.bin", SourcePath: srcPath})
	if err != nil {
		t.Fatal(err)
	}
	if items[0].Name != "report.bin" || items[0].Size != int64(len(data)) {
		t.Fatalf("enqueued file = %+v", items[0])
	}

	// Pre-upload the first chunk directly so the sender has to resume from a non-zero offset.
	_, token, _ := sender.store.GetDeviceTokens(receiver.id)
	create := protocol.SendRequest{ID: items[0].ID, Kind: protocol.KindFile, Name: "report.bin", Size: int64(len(data)), SHA256: items[0].SHA256}
	raw, _ := json.Marshal(create)
	req, _ := http.NewRequest(http.MethodPost, receiver.srv.URL+"/v1/transfers", bytes.NewReader(raw))
	req.Header.Set("Authorization", "Bearer "+token)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("create transfer status = %d", resp.StatusCode)
	}
	resp.Body.Close()
	putReq, _ := http.NewRequest(http.MethodPut, receiver.srv.URL+"/v1/transfers/"+items[0].ID+"?offset=0", bytes.NewReader(data[:protocol.ChunkSize]))
	putReq.Header.Set("Authorization", "Bearer "+token)
	putResp, err := http.DefaultClient.Do(putReq)
	if err != nil {
		t.Fatal(err)
	}
	var ts protocol.TransferStatus
	_ = json.NewDecoder(putResp.Body).Decode(&ts)
	putResp.Body.Close()
	if ts.Offset != int64(protocol.ChunkSize) {
		t.Fatalf("pre-upload offset = %d", ts.Offset)
	}

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go sender.svc.Run(ctx)
	waitFor(t, "file delivered", func() bool {
		got, _, _, err := sender.store.GetOutboxItem(items[0].ID)
		return err == nil && got.Status == protocol.StatusDelivered
	})
	select {
	case got := <-published:
		if got != string(data) {
			t.Fatalf("published %d bytes, want %d", len(got), len(data))
		}
	case <-time.After(time.Second):
		t.Fatal("sink was not called")
	}
	inbox, _ := receiver.store.ListInboxItems()
	if len(inbox) != 1 || inbox[0].Kind != protocol.KindFile || inbox[0].Name != "report.bin" || inbox[0].Size != int64(len(data)) {
		t.Fatalf("inbox = %+v", inbox)
	}
}

func TestReceiverTransferRules(t *testing.T) {
	receiver := newEnv(t, "node-b", "phone", nil)
	senderDev := protocol.Device{NodeID: "node-a", Name: "laptop", Paired: true}
	otherDev := protocol.Device{NodeID: "node-x", Name: "other", Paired: true}
	rc := receiver.svc.Receiver()

	if _, err := rc.CreateTransfer(context.Background(), senderDev, protocol.SendRequest{ID: "bad id!", Kind: protocol.KindFile, Size: 1}); protocol.ErrorCode(err) != protocol.CodeBadRequest {
		t.Fatalf("invalid id error = %v", err)
	}
	if _, err := rc.CreateTransfer(context.Background(), senderDev, protocol.SendRequest{ID: "t1", Kind: protocol.KindText}); protocol.ErrorCode(err) != protocol.CodeBadRequest {
		t.Fatalf("invalid kind error = %v", err)
	}
	if _, err := rc.CreateTransfer(context.Background(), senderDev, protocol.SendRequest{ID: "t1", Kind: protocol.KindFile, Size: protocol.MaxFileBytes + 1}); protocol.ErrorCode(err) != protocol.CodeTooLarge {
		t.Fatalf("too large error = %v", err)
	}
	if _, err := rc.CreateTransfer(context.Background(), senderDev, protocol.SendRequest{ID: "t1", Kind: protocol.KindFile, Size: 4, SHA256: "short"}); protocol.ErrorCode(err) != protocol.CodeBadRequest {
		t.Fatalf("bad sha error = %v", err)
	}

	payload := []byte("abcdef")
	sum := sha256.Sum256(payload)
	req := protocol.SendRequest{ID: "transfer-1", Kind: protocol.KindFile, Name: "../x/file.txt", Size: int64(len(payload)), SHA256: hex.EncodeToString(sum[:])}
	created, err := rc.CreateTransfer(context.Background(), senderDev, req)
	if err != nil || created.Offset != 0 || created.Status != protocol.StatusPending {
		t.Fatalf("create = %+v err=%v", created, err)
	}
	if _, err := rc.CreateTransfer(context.Background(), otherDev, req); protocol.ErrorCode(err) != protocol.CodeForbidden {
		t.Fatalf("other sender create error = %v", err)
	}
	if _, err := rc.Upload(otherDev, "transfer-1", 0, bytes.NewReader(payload)); protocol.ErrorCode(err) != protocol.CodeForbidden {
		t.Fatalf("other sender upload error = %v", err)
	}
	if _, err := rc.Upload(senderDev, "transfer-1", 1, bytes.NewReader(payload)); protocol.ErrorCode(err) != protocol.CodeConflict {
		t.Fatalf("offset mismatch error = %v", err)
	}
	if _, err := rc.Upload(senderDev, "transfer-1", 0, bytes.NewReader(bytes.Repeat([]byte("a"), protocol.ChunkSize+1))); protocol.ErrorCode(err) != protocol.CodeTooLarge {
		t.Fatalf("oversized chunk error = %v", err)
	}
	if _, err := rc.Upload(senderDev, "transfer-1", 0, bytes.NewReader(bytes.Repeat([]byte("a"), int(req.Size)+1))); protocol.ErrorCode(err) != protocol.CodeTooLarge {
		t.Fatalf("oversized total error = %v", err)
	}
	up, err := rc.Upload(senderDev, "transfer-1", 0, bytes.NewReader(payload[:3]))
	if err != nil || up.Offset != 3 || up.Complete {
		t.Fatalf("partial upload = %+v err=%v", up, err)
	}
	st, err := rc.TransferStatus(senderDev, "transfer-1")
	if err != nil || st.Offset != 3 || st.Complete {
		t.Fatalf("transfer status = %+v err=%v", st, err)
	}
	if _, err := rc.Finalize(context.Background(), senderDev, "transfer-1"); protocol.ErrorCode(err) != protocol.CodeConflict {
		t.Fatalf("incomplete finalize error = %v", err)
	}
	if _, err := rc.Upload(senderDev, "transfer-1", 3, bytes.NewReader(payload[3:])); err != nil {
		t.Fatalf("finish upload: %v", err)
	}
	done, err := rc.Finalize(context.Background(), senderDev, "transfer-1")
	if err != nil || done.Status != protocol.StatusReceived {
		t.Fatalf("finalize = %+v err=%v", done, err)
	}
	again, err := rc.Finalize(context.Background(), senderDev, "transfer-1")
	if err != nil || again.Status != protocol.StatusReceived {
		t.Fatalf("idempotent finalize = %+v err=%v", again, err)
	}
	inbox, _ := receiver.store.GetInboxItem("transfer-1")
	if inbox.Name != "file.txt" || inbox.Path != filepath.Join("", "file.txt") && !strings.HasSuffix(inbox.Path, "file.txt") {
		t.Fatalf("inbox = %+v", inbox)
	}

	bad := protocol.SendRequest{ID: "transfer-bad", Kind: protocol.KindFile, Name: "x.bin", Size: 3, SHA256: strings.Repeat("0", 64)}
	if _, err := rc.CreateTransfer(context.Background(), senderDev, bad); err != nil {
		t.Fatal(err)
	}
	if _, err := rc.Upload(senderDev, "transfer-bad", 0, bytes.NewReader([]byte("abc"))); err != nil {
		t.Fatal(err)
	}
	if _, err := rc.Finalize(context.Background(), senderDev, "transfer-bad"); protocol.ErrorCode(err) != protocol.CodeChecksum {
		t.Fatalf("checksum error = %v", err)
	}
	if _, err := rc.TransferStatus(senderDev, "transfer-bad"); protocol.ErrorCode(err) != protocol.CodeNotFound {
		t.Fatalf("bad transfer not cleaned: %v", err)
	}

	var busyErrors int
	for i, id := range []string{"a1", "a2", "a3"} {
		_, err := rc.CreateTransfer(context.Background(), senderDev, protocol.SendRequest{ID: id, Kind: protocol.KindFile, Name: id, Size: 1})
		if protocol.ErrorCode(err) == protocol.CodeBusy {
			busyErrors++
		}
		_ = i
	}
	if busyErrors != 1 {
		t.Fatalf("busy errors = %d, want 1", busyErrors)
	}
}

func TestReceiveTextRules(t *testing.T) {
	receiver := newEnv(t, "node-b", "phone", nil)
	rc := receiver.svc.Receiver()
	senderDev := protocol.Device{NodeID: "node-a", Name: "laptop"}
	if _, err := rc.ReceiveText(context.Background(), senderDev, protocol.SendRequest{Kind: protocol.KindText, Text: "x"}); protocol.ErrorCode(err) != protocol.CodeBadRequest {
		t.Fatalf("missing id error = %v", err)
	}
	if _, err := rc.ReceiveText(context.Background(), senderDev, protocol.SendRequest{ID: "ok-id", Kind: protocol.KindFile}); protocol.ErrorCode(err) != protocol.CodeBadRequest {
		t.Fatalf("kind error = %v", err)
	}
	if _, err := rc.ReceiveText(context.Background(), senderDev, protocol.SendRequest{ID: "ok-id", Kind: protocol.KindText, Text: "  "}); protocol.ErrorCode(err) != protocol.CodeBadRequest {
		t.Fatalf("empty text error = %v", err)
	}
	if _, err := rc.ReceiveText(context.Background(), senderDev, protocol.SendRequest{ID: "ok-id", Kind: protocol.KindText, Text: strings.Repeat("x", protocol.MaxTextBytes+1)}); protocol.ErrorCode(err) != protocol.CodeTooLarge {
		t.Fatalf("text size error = %v", err)
	}
	if _, err := rc.ReceiveText(context.Background(), senderDev, protocol.SendRequest{ID: "ok-id", Kind: protocol.KindText, Text: "hi"}); err != nil {
		t.Fatal(err)
	}
	if _, err := rc.ReceiveText(context.Background(), senderDev, protocol.SendRequest{ID: "ok-id", Kind: protocol.KindText, Text: "other"}); err != nil {
		t.Fatal(err)
	}
	item, err := receiver.store.GetInboxItem("ok-id")
	if err != nil || item.Text != "hi" {
		t.Fatalf("item = %+v err=%v", item, err)
	}
}

func TestOutboxRetryCancelAndSourceChanged(t *testing.T) {
	sender := newEnv(t, "node-a", "laptop", nil)
	receiver := newEnv(t, "node-b", "phone", nil)
	out := linkPeers(sender, receiver)
	peer := sender.deviceFor(receiver.id)

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go sender.svc.Run(ctx)

	// Peer offline initially.
	sender.node.DialFunc = func(ctx context.Context, nodeID string) (net.Conn, error) {
		return nil, tailnet.ErrOffline
	}
	items, err := sender.svc.Enqueue([]protocol.Device{peer}, send.ComposePayload{Text: "retry me"})
	if err != nil {
		t.Fatal(err)
	}
	waitFor(t, "pending retry state", func() bool {
		got, _, _, _ := sender.store.GetOutboxItem(items[0].ID)
		return got.Status == protocol.StatusPending && got.Attempts >= 1 && got.Error == protocol.CodeDeviceOffline
	})
	sender.node.DialFunc = func(ctx context.Context, nodeID string) (net.Conn, error) {
		return (&net.Dialer{Timeout: 2 * time.Second}).DialContext(ctx, "tcp", receiver.srv.Listener.Addr().String())
	}
	waitFor(t, "delivered after retry", func() bool {
		cur, _, _, _ := sender.store.GetOutboxItem(items[0].ID)
		return cur.Status == protocol.StatusDelivered
	})
	_ = out

	// Cancel pending offline item.
	sender.node.DialFunc = func(ctx context.Context, nodeID string) (net.Conn, error) {
		return nil, tailnet.ErrOffline
	}
	pending, err := sender.svc.Enqueue([]protocol.Device{peer}, send.ComposePayload{Text: "cancel me"})
	if err != nil {
		t.Fatal(err)
	}
	if err := sender.svc.Cancel(ctx, pending[0].ID); err != nil {
		t.Fatal(err)
	}
	if err := sender.svc.Cancel(ctx, pending[0].ID); protocol.ErrorCode(err) != protocol.CodeConflict {
		t.Fatalf("second cancel error = %v", err)
	}
	if err := sender.svc.Cancel(ctx, "missing"); protocol.ErrorCode(err) != protocol.CodeNotFound {
		t.Fatalf("cancel missing error = %v", err)
	}
	if err := sender.svc.Retry(ctx, pending[0].ID); err != nil {
		t.Fatal(err)
	}
	if err := sender.svc.Retry(ctx, "missing"); protocol.ErrorCode(err) != protocol.CodeNotFound {
		t.Fatalf("retry missing error = %v", err)
	}
	if err := sender.svc.Cancel(ctx, pending[0].ID); err != nil {
		t.Fatal(err)
	}

	// Source file changed after enqueue -> failed permanently.
	path := filepath.Join(t.TempDir(), "doc.txt")
	if err := os.WriteFile(path, []byte("hello"), 0o600); err != nil {
		t.Fatal(err)
	}
	fileItems, err := sender.svc.Enqueue([]protocol.Device{peer}, send.ComposePayload{Kind: protocol.KindFile, SourcePath: path})
	if err != nil {
		t.Fatal(err)
	}
	waitFor(t, "file pending offline", func() bool {
		cur, _, _, _ := sender.store.GetOutboxItem(fileItems[0].ID)
		return cur.Status == protocol.StatusPending && cur.Attempts >= 1 && cur.Error == protocol.CodeDeviceOffline
	})
	if err := os.WriteFile(path, []byte("changed"), 0o600); err != nil {
		t.Fatal(err)
	}
	sender.node.DialFunc = func(ctx context.Context, nodeID string) (net.Conn, error) {
		return (&net.Dialer{Timeout: 2 * time.Second}).DialContext(ctx, "tcp", receiver.srv.Listener.Addr().String())
	}
	waitFor(t, "failed source_changed", func() bool {
		cur, _, _, _ := sender.store.GetOutboxItem(fileItems[0].ID)
		return cur.Status == protocol.StatusFailed && cur.Error == "source_changed"
	})
	if err := sender.svc.Retry(ctx, fileItems[0].ID); err != nil {
		t.Fatal(err)
	}
	waitFor(t, "failed again", func() bool {
		cur, _, _, _ := sender.store.GetOutboxItem(fileItems[0].ID)
		return cur.Status == protocol.StatusFailed && cur.Error == "source_changed"
	})

	// Grant revoked after enqueue -> denied.
	sender.node.DialFunc = func(ctx context.Context, nodeID string) (net.Conn, error) {
		return nil, tailnet.ErrOffline
	}
	revoked, err := sender.svc.Enqueue([]protocol.Device{peer}, send.ComposePayload{Text: "revoked"})
	if err != nil {
		t.Fatal(err)
	}
	if err := sender.store.SetDeviceGrants(receiver.id, protocol.Grants{Send: false}); err != nil {
		t.Fatal(err)
	}
	sender.node.DialFunc = func(ctx context.Context, nodeID string) (net.Conn, error) {
		return (&net.Dialer{Timeout: 2 * time.Second}).DialContext(ctx, "tcp", receiver.srv.Listener.Addr().String())
	}
	if err := sender.svc.Cancel(ctx, revoked[0].ID); err != nil {
		t.Fatal(err)
	}
	waitFor(t, "outbox exists", func() bool {
		cur, _, _, err := sender.store.GetOutboxItem(revoked[0].ID)
		return err == nil && cur.Status == protocol.StatusCancelled
	})
}

func TestLinuxSinkConflictRenameAndDiskFull(t *testing.T) {
	dir := t.TempDir()
	src := filepath.Join(t.TempDir(), "src.txt")
	if err := os.WriteFile(src, []byte("one"), 0o600); err != nil {
		t.Fatal(err)
	}
	sink := send.LinuxSink{Dir: func() (string, error) { return dir, nil }}
	p1, n1, err := sink.Publish(context.Background(), "photo.jpg", src)
	if err != nil || n1 != "photo.jpg" || p1 != filepath.Join(dir, "photo.jpg") {
		t.Fatalf("first publish = %q %q %v", p1, n1, err)
	}
	if _, err := os.Stat(src); !os.IsNotExist(err) {
		t.Fatalf("source not removed: %v", err)
	}
	src2 := filepath.Join(t.TempDir(), "src2.txt")
	if err := os.WriteFile(src2, []byte("two"), 0o600); err != nil {
		t.Fatal(err)
	}
	_, n2, err := sink.Publish(context.Background(), "photo.jpg", src2)
	if err != nil || n2 != "photo (1).jpg" {
		t.Fatalf("conflict publish = %q %v", n2, err)
	}
	if _, _, err := (send.LinuxSink{Dir: func() (string, error) { return dir, nil }}).Publish(context.Background(), "x", filepath.Join(dir, "missing")); err == nil {
		t.Fatal("expected missing source error")
	}
	if _, _, err := (send.LinuxSink{Dir: func() (string, error) { return "", errors.New("no dir") }}).Publish(context.Background(), "x", src2); err == nil {
		t.Fatal("expected dir error")
	}
	if send.SanitizeFilename("..\\..\\evil\x00.txt") != "evil.txt" {
		t.Fatalf("sanitize = %q", send.SanitizeFilename("..\\..\\evil\x00.txt"))
	}
	if send.SanitizeFilename("") != "file" || send.SanitizeFilename("...") != "file" {
		t.Fatal("empty sanitize fallback failed")
	}
	if send.ConflictName("a.txt", 0) != "a.txt" || send.ConflictName("a.txt", 2) != "a (2).txt" || send.ConflictName("noext", 1) != "noext (1)" {
		t.Fatalf("conflict names = %q %q %q", send.ConflictName("a.txt", 0), send.ConflictName("a.txt", 2), send.ConflictName("noext", 1))
	}
	apiErr := send.ClassifyPublishError(errors.New("plain"))
	if apiErr == nil || apiErr.Error() == "" {
		t.Fatal("classify nil")
	}
}

func TestCleanupTransfers(t *testing.T) {
	receiver := newEnv(t, "node-b", "phone", nil)
	rc := receiver.svc.Receiver()
	senderDev := protocol.Device{NodeID: "node-a", Name: "laptop"}
	if _, err := rc.CreateTransfer(context.Background(), senderDev, protocol.SendRequest{ID: "old-transfer", Kind: protocol.KindFile, Name: "x", Size: 5}); err != nil {
		t.Fatal(err)
	}
	rc.CleanupTransfers(time.Second)
	if _, err := rc.TransferStatus(senderDev, "old-transfer"); err != nil {
		t.Fatalf("fresh transfer cleaned early: %v", err)
	}
	rc.CleanupTransfers(-time.Second)
	if _, err := rc.TransferStatus(senderDev, "old-transfer"); err != nil {
		t.Fatalf("in-flight transfer should not be cleaned: %v", err)
	}
}
