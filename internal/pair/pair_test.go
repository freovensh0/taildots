package pair_test

import (
	"bytes"
	"context"
	"encoding/json"
	"net"
	"net/http"
	"net/http/httptest"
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

type fixture struct {
	id        string
	localName string
	node      *tailnet.MockNode
	store     *store.Store
	pair      *pair.Service
	send      *send.Service
	clip      *clipboard.Manager
	api       *api.Server
	srv       *httptest.Server
	recorded  []string
}

type recordingNotifier struct {
	events *[]string
}

func (n recordingNotifier) Notify(title, body string) error {
	if n.events != nil {
		(*n.events) = append(*n.events, title+"|"+body)
	}
	return nil
}

func newFixture(t *testing.T, id, localName string) *fixture {
	t.Helper()
	st, err := store.Open(t.TempDir() + "/taildots.db")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = st.Close() })
	if err := st.SetSetting("device_name", localName); err != nil {
		t.Fatal(err)
	}
	node := &tailnet.MockNode{
		StatusVal: tailnet.Status{State: tailnet.StateRunning, DeviceID: id, DeviceName: localName},
		WhoIsMap:  map[string][2]string{"127.0.0.1": {id, localName}},
	}
	f := &fixture{id: id, localName: localName, node: node, store: st}
	notifier := recordingNotifier{events: &f.recorded}
	f.pair = pair.NewService(st, node, "0.1.0-test", notifier)
	f.send = send.NewService(st, node, "0.1.0-test", send.PublishFunc(func(ctx context.Context, name, srcPath string) (string, string, error) {
		return "/tmp/" + name, name, nil
	}), t.TempDir(), notifier)
	f.clip = clipboard.NewManager(st, node, &clipboard.FuncAdapter{AdapterName: "test", Manual: true, Unavailable: func() error { return nil }}, notifier)
	f.api = api.NewServer(st, node, f.pair, f.send, f.clip, "0.1.0-test")
	f.srv = httptest.NewServer(f.api.Handler())
	t.Cleanup(f.srv.Close)
	return f
}

func (f *fixture) connectTo(t *testing.T, other *fixture) {
	t.Helper()
	addr := other.srv.Listener.Addr().String()
	f.node.DialFunc = func(ctx context.Context, nodeID string) (net.Conn, error) {
		if nodeID == "" {
			return nil, tailnet.ErrOffline
		}
		return (&net.Dialer{Timeout: 2 * time.Second}).DialContext(ctx, "tcp", addr)
	}
	other.node.WhoIsMap["127.0.0.1"] = [2]string{f.id, f.localName}
}

func waitIncoming(t *testing.T, f *fixture, count int) []protocol.IncomingPairPrompt {
	t.Helper()
	deadline := time.Now().Add(4 * time.Second)
	for time.Now().Before(deadline) {
		list, err := f.pair.ListIncoming(context.Background())
		if err != nil {
			t.Fatal(err)
		}
		if len(list) >= count {
			return list
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for %d incoming pair request(s)", count)
	return nil
}

type pairResult struct {
	dev protocol.Device
	err error
}

func pairBoth(t *testing.T) (*fixture, *fixture) {
	t.Helper()
	a := newFixture(t, "node-a", "laptop")
	b := newFixture(t, "node-b", "phone")
	a.connectTo(t, b)
	b.connectTo(t, a)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	ch := make(chan pairResult, 1)
	go func() {
		dev, err := a.pair.Initiate(ctx, protocol.Device{NodeID: "node-b", Name: "phone"})
		ch <- pairResult{dev: dev, err: err}
	}()
	list := waitIncoming(t, b, 1)
	if _, err := b.pair.Approve(ctx, list[0].RequestID, protocol.DefaultGrantsForPeer()); err != nil {
		t.Fatal(err)
	}
	res := <-ch
	if res.err != nil {
		t.Fatal(res.err)
	}
	if !res.dev.Paired || res.dev.NodeID != "node-b" {
		t.Fatalf("paired device = %+v", res.dev)
	}
	return a, b
}

func TestPairingHappyPathStoresTokenHashes(t *testing.T) {
	a := newFixture(t, "node-a", "laptop")
	b := newFixture(t, "node-b", "phone")
	a.connectTo(t, b)
	b.connectTo(t, a)

	var incomingPrompt protocol.IncomingPairPrompt
	b.pair.OnIncoming = func(p protocol.IncomingPairPrompt) { incomingPrompt = p }
	pairedCallback := make(chan protocol.Device, 1)
	a.pair.OnPaired = func(d protocol.Device) { pairedCallback <- d }

	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	ch := make(chan pairResult, 1)
	go func() {
		dev, err := a.pair.Initiate(ctx, protocol.Device{NodeID: "node-b", Name: "phone"})
		ch <- pairResult{dev: dev, err: err}
	}()
	list := waitIncoming(t, b, 1)
	prompt := list[0]
	if prompt.NodeID != "node-a" || prompt.Name != "laptop" || !prompt.Grants.Send || prompt.Grants.Clipboard || prompt.Grants.Shell {
		t.Fatalf("incoming prompt = %+v", prompt)
	}
	if prompt.ExpiresAt.Before(time.Now().Add(90 * time.Second)) {
		t.Fatalf("pair request ttl is shorter than expected: %v", prompt.ExpiresAt)
	}
	if incomingPrompt.RequestID != prompt.RequestID {
		t.Fatal("OnIncoming callback was not invoked")
	}

	granted := protocol.Grants{Send: true, Clipboard: true, Shell: false}
	devB, err := b.pair.Approve(ctx, prompt.RequestID, granted)
	if err != nil {
		t.Fatal(err)
	}
	if devB.NodeID != "node-a" || !devB.Paired || devB.Grants != granted {
		t.Fatalf("approved device = %+v", devB)
	}
	res := <-ch
	if res.err != nil {
		t.Fatal(res.err)
	}
	if res.dev.Name != "phone" || res.dev.Grants != granted || !res.dev.Paired {
		t.Fatalf("initiator paired device = %+v", res.dev)
	}
	select {
	case d := <-pairedCallback:
		if d.NodeID != "node-b" {
			t.Fatalf("OnPaired device = %+v", d)
		}
	default:
		t.Fatal("OnPaired callback was not invoked")
	}

	aIncoming, aOutgoing, err := a.store.GetDeviceTokens("node-b")
	if err != nil {
		t.Fatal(err)
	}
	bIncoming, bOutgoing, err := b.store.GetDeviceTokens("node-a")
	if err != nil {
		t.Fatal(err)
	}
	if aIncoming == "" || aOutgoing == "" || bIncoming == "" || bOutgoing == "" {
		t.Fatal("paired tokens were not stored")
	}
	if aIncoming != protocol.HashToken(bOutgoing) {
		t.Fatal("initiator incoming hash does not match receiver outgoing token")
	}
	if bIncoming != protocol.HashToken(aOutgoing) {
		t.Fatal("receiver incoming hash does not match initiator outgoing token")
	}
	if aIncoming == aOutgoing || bIncoming == bOutgoing || aOutgoing == bOutgoing {
		t.Fatal("tokens are not distinct")
	}
	if len(aOutgoing) != 64 || len(bOutgoing) != 64 {
		t.Fatalf("raw token lengths = %d %d", len(aOutgoing), len(bOutgoing))
	}
	if len(aIncoming) != 64 || len(bIncoming) != 64 || aIncoming == bOutgoing {
		t.Fatal("incoming token was stored in plaintext")
	}
	if len(a.recorded) == 0 || len(b.recorded) == 0 {
		t.Fatal("pairing notifications were not emitted")
	}

	if _, err := b.pair.Approve(ctx, prompt.RequestID, granted); protocol.ErrorCode(err) != protocol.CodeConflict {
		t.Fatalf("second approve error = %v", err)
	}
	err = b.pair.HandleIncoming(ctx, "node-a", "laptop", protocol.PairRequestPayload{RequestID: "req-again"})
	if protocol.ErrorCode(err) != protocol.CodeAlreadyPaired {
		t.Fatalf("incoming while paired error = %v", err)
	}
}

func TestInitiateDenied(t *testing.T) {
	a := newFixture(t, "node-a", "laptop")
	b := newFixture(t, "node-b", "phone")
	a.connectTo(t, b)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	ch := make(chan pairResult, 1)
	go func() {
		dev, err := a.pair.Initiate(ctx, protocol.Device{NodeID: "node-b", Name: "phone"})
		ch <- pairResult{dev: dev, err: err}
	}()
	list := waitIncoming(t, b, 1)
	if err := b.pair.Deny(ctx, list[0].RequestID, "not now"); err != nil {
		t.Fatal(err)
	}
	res := <-ch
	if protocol.ErrorCode(res.err) != protocol.CodeDenied {
		t.Fatalf("denied error = %v", res.err)
	}
	if res.dev.Paired {
		t.Fatal("denied pairing returned paired device")
	}
	dev, err := a.store.GetDevice("node-b")
	if err == nil && dev.Paired {
		t.Fatalf("device should not be paired after deny: %+v", dev)
	}
	if _, _, err := a.store.GetDeviceTokens("node-b"); err != store.ErrNotFound {
		t.Fatalf("tokens after deny = %v", err)
	}
	recs, _ := a.store.ListPairRequests(pair.DirectionOutgoing, protocol.StatusDenied)
	if len(recs) != 1 {
		t.Fatalf("denied outgoing requests = %+v", recs)
	}
}

func TestIncomingDuplicateReplacesPending(t *testing.T) {
	b := newFixture(t, "node-b", "phone")
	ctx := context.Background()
	if err := b.pair.HandleIncoming(ctx, "node-a", "laptop", protocol.PairRequestPayload{RequestID: "req-old"}); err != nil {
		t.Fatal(err)
	}
	if err := b.pair.HandleIncoming(ctx, "node-a", "laptop", protocol.PairRequestPayload{RequestID: "req-new"}); err != nil {
		t.Fatal(err)
	}
	list, err := b.pair.ListIncoming(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if len(list) != 1 || list[0].RequestID != "req-new" {
		t.Fatalf("pending list after duplicate = %+v", list)
	}
	if _, err := b.pair.Approve(ctx, "req-old", protocol.DefaultGrantsForPeer()); protocol.ErrorCode(err) != protocol.CodeExpired {
		t.Fatalf("approve replaced request error = %v", err)
	}
	old, err := b.store.GetPairRequest("req-old")
	if err != nil || old.Status != protocol.StatusExpiredReq {
		t.Fatalf("old request status = %+v err=%v", old, err)
	}
}

func TestPairRequestExpiryAndStatus(t *testing.T) {
	b := newFixture(t, "node-b", "phone")
	now := time.Now()
	expired := protocol.PairRequestRecord{
		ID: "req-expired", Direction: pair.DirectionIncoming, NodeID: "node-a", Name: "laptop",
		Grants: protocol.DefaultGrantsForPeer(), Status: protocol.StatusPending,
		CreatedAt: now.Add(-3 * time.Minute), ExpiresAt: now.Add(-time.Minute),
	}
	if err := b.store.CreatePairRequest(expired); err != nil {
		t.Fatal(err)
	}
	list, err := b.pair.ListIncoming(context.Background())
	if err != nil || len(list) != 0 {
		t.Fatalf("expired prompts = %+v err=%v", list, err)
	}
	if _, err := b.pair.Approve(context.Background(), "req-expired", protocol.DefaultGrantsForPeer()); protocol.ErrorCode(err) != protocol.CodeExpired {
		t.Fatalf("approve expired error = %v", err)
	}

	pendingExpired := expired
	pendingExpired.ID = "req-status-expired"
	if err := b.store.CreatePairRequest(pendingExpired); err != nil {
		t.Fatal(err)
	}
	resp, err := b.pair.HandleStatus(context.Background(), "node-a", "req-status-expired")
	if err != nil || resp.Status != protocol.StatusExpired {
		t.Fatalf("status expired = %+v err=%v", resp, err)
	}

	fresh := protocol.PairRequestRecord{
		ID: "req-fresh", Direction: pair.DirectionIncoming, NodeID: "node-a", Name: "laptop",
		Status: protocol.StatusPending, CreatedAt: now, ExpiresAt: now.Add(2 * time.Minute),
	}
	if err := b.store.CreatePairRequest(fresh); err != nil {
		t.Fatal(err)
	}
	resp, err = b.pair.HandleStatus(context.Background(), "node-a", "req-fresh")
	if err != nil || resp.Status != protocol.StatusPending {
		t.Fatalf("status pending = %+v err=%v", resp, err)
	}
	if _, err := b.pair.HandleStatus(context.Background(), "node-other", "req-fresh"); protocol.ErrorCode(err) != protocol.CodeForbidden {
		t.Fatalf("status wrong peer error = %v", err)
	}
	if _, err := b.pair.HandleStatus(context.Background(), "node-a", "missing"); protocol.ErrorCode(err) != protocol.CodeNotFound {
		t.Fatalf("status missing error = %v", err)
	}
	if err := b.pair.Deny(context.Background(), "req-fresh", "no"); err != nil {
		t.Fatal(err)
	}
	resp, err = b.pair.HandleStatus(context.Background(), "node-a", "req-fresh")
	if err != nil || resp.Status != protocol.StatusDenied {
		t.Fatalf("status denied = %+v err=%v", resp, err)
	}
	if err := b.pair.Deny(context.Background(), "req-fresh", "again"); protocol.ErrorCode(err) != protocol.CodeConflict {
		t.Fatalf("second deny error = %v", err)
	}
	if err := b.pair.Deny(context.Background(), "missing", ""); protocol.ErrorCode(err) != protocol.CodeNotFound {
		t.Fatalf("deny missing error = %v", err)
	}
}

func TestIncomingValidationAndWhoIsBinding(t *testing.T) {
	b := newFixture(t, "node-b", "phone")
	ctx := context.Background()
	if err := b.pair.HandleIncoming(ctx, "", "x", protocol.PairRequestPayload{RequestID: "r"}); protocol.ErrorCode(err) != protocol.CodeForbidden {
		t.Fatalf("empty node error = %v", err)
	}
	if err := b.pair.HandleIncoming(ctx, "node-a", "x", protocol.PairRequestPayload{}); protocol.ErrorCode(err) != protocol.CodeBadRequest {
		t.Fatalf("empty request id error = %v", err)
	}

	raw, _ := json.Marshal(protocol.PairRequestPayload{RequestID: "req-who", Name: "spoofed-name", Version: "0.1.0"})
	resp, err := http.Post(b.srv.URL+"/v1/pair/request", "application/json", bytes.NewReader(raw))
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("pair request status = %d", resp.StatusCode)
	}
	list := waitIncoming(t, b, 1)
	if list[0].NodeID != "node-b" || list[0].Name != "phone" {
		t.Fatalf("WhoIs identity not used: %+v", list[0])
	}
	rec, err := b.store.GetPairRequest("req-who")
	if err != nil || rec.NodeID != "node-b" {
		t.Fatalf("stored request identity = %+v err=%v", rec, err)
	}

	delete(b.node.WhoIsMap, "127.0.0.1")
	resp2, err := http.Post(b.srv.URL+"/v1/pair/request", "application/json", bytes.NewReader(raw))
	if err != nil {
		t.Fatal(err)
	}
	defer resp2.Body.Close()
	if resp2.StatusCode != http.StatusForbidden {
		t.Fatalf("unknown peer status = %d", resp2.StatusCode)
	}
	var errBody protocol.ErrorResponse
	_ = json.NewDecoder(resp2.Body).Decode(&errBody)
	if errBody.Error.Code != protocol.CodeForbidden {
		t.Fatalf("unknown peer body = %+v", errBody)
	}
}

func TestUnpairNotifiesPeerAndBlocksFormerPeer(t *testing.T) {
	a, b := pairBoth(t)
	_, oldOutgoing, err := a.store.GetDeviceTokens("node-b")
	if err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	if err := a.pair.Unpair(ctx, "node-b"); err != nil {
		t.Fatal(err)
	}
	devA, err := a.store.GetDevice("node-b")
	if err != nil || devA.Paired {
		t.Fatalf("local device after unpair = %+v err=%v", devA, err)
	}
	devB, err := b.store.GetDevice("node-a")
	if err != nil || devB.Paired {
		t.Fatalf("remote device after unpair = %+v err=%v", devB, err)
	}
	if incoming, outgoing, _ := a.store.GetDeviceTokens("node-b"); incoming != "" || outgoing != "" {
		t.Fatalf("local tokens not cleared: %q %q", incoming, outgoing)
	}
	if incoming, outgoing, _ := b.store.GetDeviceTokens("node-a"); incoming != "" || outgoing != "" {
		t.Fatalf("remote tokens not cleared: %q %q", incoming, outgoing)
	}
	if err := a.pair.Unpair(ctx, "node-b"); protocol.ErrorCode(err) != protocol.CodeBadRequest {
		t.Fatalf("unpair twice error = %v", err)
	}
	if err := a.pair.Unpair(ctx, "missing"); protocol.ErrorCode(err) != protocol.CodeNotFound {
		t.Fatalf("unpair missing error = %v", err)
	}

	req, _ := http.NewRequest(http.MethodPost, b.srv.URL+"/v1/send", bytes.NewReader([]byte(`{"id":"x","kind":"text","text":"hi"}`)))
	req.Header.Set("Authorization", "Bearer "+oldOutgoing)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("former peer status = %d", resp.StatusCode)
	}

	// Local unpair succeeds even when the peer is unreachable.
	a3 := newFixture(t, "node-c", "tablet")
	b3 := newFixture(t, "node-d", "desktop")
	a3.connectTo(t, b3)
	b3.connectTo(t, a3)
	ctx2, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	ch := make(chan pairResult, 1)
	go func() {
		dev, err := a3.pair.Initiate(ctx2, protocol.Device{NodeID: "node-d", Name: "desktop"})
		ch <- pairResult{dev: dev, err: err}
	}()
	list := waitIncoming(t, b3, 1)
	if _, err := b3.pair.Approve(ctx2, list[0].RequestID, protocol.DefaultGrantsForPeer()); err != nil {
		t.Fatal(err)
	}
	if res := <-ch; res.err != nil {
		t.Fatal(res.err)
	}
	a3.node.DialFunc = func(ctx context.Context, nodeID string) (net.Conn, error) { return nil, tailnet.ErrOffline }
	if err := a3.pair.Unpair(ctx2, "node-d"); err != nil {
		t.Fatalf("offline unpair failed: %v", err)
	}
	dev3, _ := a3.store.GetDevice("node-d")
	if dev3.Paired {
		t.Fatal("offline unpair did not clear local state")
	}
}

func TestInitiateOfflineAndAlreadyPaired(t *testing.T) {
	a := newFixture(t, "node-a", "laptop")
	a.node.DialFunc = func(ctx context.Context, nodeID string) (net.Conn, error) {
		return nil, tailnet.ErrOffline
	}
	_, err := a.pair.Initiate(context.Background(), protocol.Device{NodeID: "node-b"})
	if protocol.ErrorCode(err) != protocol.CodeDeviceOffline {
		t.Fatalf("offline initiate error = %v", err)
	}
	_, err = a.pair.Initiate(context.Background(), protocol.Device{NodeID: ""})
	if protocol.ErrorCode(err) != protocol.CodeBadRequest {
		t.Fatalf("empty target error = %v", err)
	}
	_, err = a.pair.Initiate(context.Background(), protocol.Device{NodeID: "node-b", Paired: true})
	if protocol.ErrorCode(err) != protocol.CodeAlreadyPaired {
		t.Fatalf("paired target error = %v", err)
	}
}

func TestGrantUpdateAndRevocation(t *testing.T) {
	a, b := pairBoth(t)
	ctx := context.Background()
	updated, err := b.pair.SetGrants(ctx, "node-a", protocol.Grants{Send: false, Clipboard: true})
	if err != nil {
		t.Fatal(err)
	}
	if updated.Grants.Send || !updated.Grants.Clipboard || updated.Grants.Shell {
		t.Fatalf("updated grants = %+v", updated.Grants)
	}
	token, _, err := b.store.GetDeviceTokens("node-a")
	if err != nil {
		t.Fatal(err)
	}
	_ = token
	_, outgoing, err := a.store.GetDeviceTokens("node-b")
	if err != nil {
		t.Fatal(err)
	}
	req, _ := http.NewRequest(http.MethodPost, b.srv.URL+"/v1/send", bytes.NewReader([]byte(`{"id":"item-1","kind":"text","text":"hi"}`)))
	req.Header.Set("Authorization", "Bearer "+outgoing)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusForbidden {
		t.Fatalf("send with revoked grant status = %d", resp.StatusCode)
	}

	clipReq, _ := http.NewRequest(http.MethodPost, b.srv.URL+"/v1/clipboard", bytes.NewReader([]byte(`{"text":"clip","origin_device_id":"node-a"}`)))
	clipReq.Header.Set("Authorization", "Bearer "+outgoing)
	clipResp, err := http.DefaultClient.Do(clipReq)
	if err != nil {
		t.Fatal(err)
	}
	defer clipResp.Body.Close()
	if clipResp.StatusCode != http.StatusForbidden {
		t.Fatalf("clipboard with master off status = %d", clipResp.StatusCode)
	}

	if _, err := b.pair.SetGrants(ctx, "missing", protocol.DefaultGrantsForPeer()); protocol.ErrorCode(err) != protocol.CodeNotFound {
		t.Fatalf("grants missing error = %v", err)
	}
	c := newFixture(t, "node-c", "tablet")
	if err := c.store.UpsertDevice(protocol.Device{NodeID: "node-x", Name: "x"}); err != nil {
		t.Fatal(err)
	}
	if _, err := c.pair.SetGrants(ctx, "node-x", protocol.DefaultGrantsForPeer()); protocol.ErrorCode(err) != protocol.CodeBadRequest {
		t.Fatalf("grants unpaired error = %v", err)
	}
}
