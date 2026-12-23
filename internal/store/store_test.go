package store

import (
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/freovensh0/taildots/internal/protocol"
)

func openTestStore(t *testing.T) *Store {
	t.Helper()
	st, err := Open(filepath.Join(t.TempDir(), "nested", "taildots.db"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = st.Close() })
	return st
}

func TestOpenMigratesAndReopens(t *testing.T) {
	path := filepath.Join(t.TempDir(), "taildots.db")
	st, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	if err := st.SetSetting("device_name", "laptop"); err != nil {
		t.Fatal(err)
	}
	info, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if info.Mode().Perm()&0o077 != 0 {
		t.Fatalf("database permissions are too broad: %o", info.Mode().Perm())
	}
	if err := st.Close(); err != nil {
		t.Fatal(err)
	}
	st, err = Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	name, ok, err := st.GetSetting("device_name")
	if err != nil || !ok || name != "laptop" {
		t.Fatalf("setting after reopen = %q %v %v", name, ok, err)
	}
	if _, ok, _ := st.GetSetting("missing"); ok {
		t.Fatal("missing setting reported present")
	}
}

func TestOpenRefusesCorruptDatabase(t *testing.T) {
	path := filepath.Join(t.TempDir(), "taildots.db")
	if err := os.WriteFile(path, []byte("this is not a sqlite database"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := Open(path); err == nil {
		t.Fatal("expected corrupt database open to fail")
	}
	raw, err := os.ReadFile(path)
	if err != nil || string(raw) != "this is not a sqlite database" {
		t.Fatalf("corrupt database was modified: %q %v", string(raw), err)
	}
}

func TestSettingsAndBoolHelpers(t *testing.T) {
	st := openTestStore(t)
	if st.GetBoolSetting("flag", true) != true {
		t.Fatal("default bool true not used")
	}
	if st.GetBoolSetting("flag", false) != false {
		t.Fatal("default bool false not used")
	}
	if err := st.SetBoolSetting("flag", true); err != nil {
		t.Fatal(err)
	}
	if !st.GetBoolSetting("flag", false) {
		t.Fatal("stored bool true not read")
	}
	if err := st.SetSetting("flag", "true"); err != nil {
		t.Fatal(err)
	}
	if !st.GetBoolSetting("flag", false) {
		t.Fatal("string true not accepted")
	}
	if err := st.SetSetting("flag", "0"); err != nil {
		t.Fatal(err)
	}
	if st.GetBoolSetting("flag", true) {
		t.Fatal("zero string should be false")
	}
}

func TestDeviceLifecycleAndTokens(t *testing.T) {
	st := openTestStore(t)
	now := time.Now().Truncate(time.Second)
	dev := protocol.Device{NodeID: "node-1", Name: "phone", Online: true, LastSeen: now, CreatedAt: now}
	if err := st.UpsertDevice(dev); err != nil {
		t.Fatal(err)
	}
	got, err := st.GetDevice("node-1")
	if err != nil {
		t.Fatal(err)
	}
	if got.Name != "phone" || !got.Online || got.Paired || got.Grants != (protocol.Grants{}) {
		t.Fatalf("device = %+v", got)
	}
	byName, err := st.FindDeviceByName("PHONE")
	if err != nil || byName.NodeID != "node-1" {
		t.Fatalf("find by name = %+v %v", byName, err)
	}
	byID, err := st.FindDeviceByName("node-1")
	if err != nil || byID.NodeID != "node-1" {
		t.Fatalf("find by id = %+v %v", byID, err)
	}
	if _, err := st.FindDeviceByName("missing"); err != ErrNotFound {
		t.Fatalf("missing lookup error = %v", err)
	}

	grants := protocol.Grants{Send: true, Clipboard: true}
	hash := protocol.HashToken("incoming-secret")
	if err := st.SetDevicePaired("node-1", "phone", grants, hash, "outgoing-secret"); err != nil {
		t.Fatal(err)
	}
	if err := st.SetDeviceTokens("node-1", hash, "outgoing-2"); err != nil {
		t.Fatal(err)
	}
	got, err = st.GetDevice("node-1")
	if err != nil {
		t.Fatal(err)
	}
	if !got.Paired || got.Grants != grants {
		t.Fatalf("paired device = %+v", got)
	}
	incoming, outgoing, err := st.GetDeviceTokens("node-1")
	if err != nil || incoming != hash || outgoing != "outgoing-2" {
		t.Fatalf("tokens = %q %q %v", incoming, outgoing, err)
	}
	byHash, stored, err := st.GetDeviceByIncomingHash("node-1")
	if err != nil || stored != hash || byHash.NodeID != "node-1" {
		t.Fatalf("by incoming hash = %+v %q %v", byHash, stored, err)
	}

	if err := st.SetDeviceGrants("node-1", protocol.Grants{Send: true}); err != nil {
		t.Fatal(err)
	}
	got, _ = st.GetDevice("node-1")
	if got.Grants.Clipboard {
		t.Fatal("grants not updated")
	}
	if err := st.SetDeviceGrants("missing", grants); err != ErrNotFound {
		t.Fatalf("missing grants error = %v", err)
	}

	if err := st.UpsertDevice(protocol.Device{NodeID: "node-1", Name: "", Online: false, LastSeen: now}); err != nil {
		t.Fatal(err)
	}
	got, _ = st.GetDevice("node-1")
	if !got.Paired || got.Name != "phone" || got.Online || !got.Grants.Send {
		t.Fatalf("merge should keep paired/name/grants: %+v", got)
	}

	if err := st.SetDeviceUnpaired("node-1"); err != nil {
		t.Fatal(err)
	}
	got, _ = st.GetDevice("node-1")
	if got.Paired || got.Grants != (protocol.Grants{}) {
		t.Fatalf("unpaired device = %+v", got)
	}
	incoming, outgoing, _ = st.GetDeviceTokens("node-1")
	if incoming != "" || outgoing != "" {
		t.Fatalf("tokens not cleared: %q %q", incoming, outgoing)
	}
	if err := st.DeleteDevice("node-1"); err != nil {
		t.Fatal(err)
	}
	if _, err := st.GetDevice("node-1"); err != ErrNotFound {
		t.Fatalf("deleted device err = %v", err)
	}
	if _, _, err := st.GetDeviceTokens("node-1"); err != ErrNotFound {
		t.Fatalf("tokens missing err = %v", err)
	}
	if err := st.SetDeviceTokens("node-1", "a", "b"); err != ErrNotFound {
		t.Fatalf("set tokens missing err = %v", err)
	}
}

func TestListDevicesSortedAndEmpty(t *testing.T) {
	st := openTestStore(t)
	if list, err := st.ListDevices(); err != nil || len(list) != 0 {
		t.Fatalf("empty list = %+v %v", list, err)
	}
	for _, d := range []protocol.Device{{NodeID: "2", Name: "zebra"}, {NodeID: "1", Name: "Alpha"}} {
		if err := st.UpsertDevice(d); err != nil {
			t.Fatal(err)
		}
	}
	list, err := st.ListDevices()
	if err != nil || len(list) != 2 || list[0].Name != "Alpha" || list[1].Name != "zebra" {
		t.Fatalf("sorted list = %+v %v", list, err)
	}
}

func TestPairRequestsLifecycleAndExpiry(t *testing.T) {
	st := openTestStore(t)
	if _, err := st.GetPairRequest("missing"); err != ErrNotFound {
		t.Fatalf("missing pair request err = %v", err)
	}
	now := time.Now().Truncate(time.Second)
	req := protocol.PairRequestRecord{
		ID: "req-1", Direction: "incoming", NodeID: "node-1", Name: "phone",
		Grants: protocol.Grants{Send: true}, Status: protocol.StatusPending,
		CreatedAt: now, ExpiresAt: now.Add(2 * time.Minute),
	}
	if err := st.CreatePairRequest(req); err != nil {
		t.Fatal(err)
	}
	got, err := st.GetPairRequest("req-1")
	if err != nil || got.NodeID != "node-1" || got.Status != protocol.StatusPending || !got.Grants.Send {
		t.Fatalf("pair request = %+v %v", got, err)
	}
	list, err := st.ListPairRequests("incoming", protocol.StatusPending)
	if err != nil || len(list) != 1 || list[0].ID != "req-1" {
		t.Fatalf("list = %+v %v", list, err)
	}
	if err := st.SetPairRequestTokens("req-1", "peer-token", "local-token"); err != nil {
		t.Fatal(err)
	}
	peer, local, err := st.GetPairRequestTokens("req-1")
	if err != nil || peer != "peer-token" || local != "local-token" {
		t.Fatalf("request tokens = %q %q %v", peer, local, err)
	}
	if err := st.UpdatePairRequestStatus("req-1", protocol.StatusDenied); err != nil {
		t.Fatal(err)
	}
	if err := st.UpdatePairRequestStatus("missing", protocol.StatusDenied); err != ErrNotFound {
		t.Fatalf("update missing err = %v", err)
	}
	if err := st.CreatePairRequest(req); err != nil {
		t.Fatal(err)
	}
	_ = st.UpdatePairRequestStatus("req-1", protocol.StatusPending)
	if err := st.ExpirePairRequests(now.Add(3 * time.Minute)); err != nil {
		t.Fatal(err)
	}
	got, _ = st.GetPairRequest("req-1")
	if got.Status != protocol.StatusExpiredReq {
		t.Fatalf("expired request status = %q", got.Status)
	}
	if err := st.DeletePairRequest("req-1"); err != nil {
		t.Fatal(err)
	}
	if _, err := st.GetPairRequest("req-1"); err != ErrNotFound {
		t.Fatalf("deleted request err = %v", err)
	}
}

func TestInboxItemsAndExpiry(t *testing.T) {
	st := openTestStore(t)
	now := time.Now().Truncate(time.Second)
	if _, err := st.GetInboxItem("missing"); err != ErrNotFound {
		t.Fatalf("missing inbox err = %v", err)
	}
	item := protocol.InboxItem{
		ID: "in-1", Direction: "in", PeerID: "node-1", PeerName: "phone", Kind: protocol.KindText,
		Text: "hello", Size: 5, Status: protocol.StatusReceived, CreatedAt: now, ExpiresAt: now.Add(time.Hour),
	}
	if err := st.SaveInboxItem(item); err != nil {
		t.Fatal(err)
	}
	item.Text = "changed but conflict only updates status/error/path"
	item.Status = protocol.StatusFailed
	item.Error = "some error"
	if err := st.SaveInboxItem(item); err != nil {
		t.Fatal(err)
	}
	got, err := st.GetInboxItem("in-1")
	if err != nil || got.Text != "hello" || got.Status != protocol.StatusFailed || got.Error != "some error" {
		t.Fatalf("saved inbox = %+v %v", got, err)
	}
	old := protocol.InboxItem{ID: "in-old", Kind: protocol.KindText, Text: "old", Status: protocol.StatusReceived, CreatedAt: now.Add(-31 * 24 * time.Hour), ExpiresAt: now.Add(-24 * time.Hour)}
	if err := st.SaveInboxItem(old); err != nil {
		t.Fatal(err)
	}
	list, err := st.ListInboxItems()
	if err != nil || len(list) != 2 {
		t.Fatalf("inbox list len = %d err=%v", len(list), err)
	}
	deleted, err := st.ExpireInbox(now)
	if err != nil || deleted != 1 {
		t.Fatalf("expired inbox = %d %v", deleted, err)
	}
	if _, err := st.GetInboxItem("in-old"); err != ErrNotFound {
		t.Fatalf("old inbox survived expiry: %v", err)
	}
	if _, err := st.GetInboxItem("in-1"); err != nil {
		t.Fatalf("fresh inbox was removed: %v", err)
	}
	if err := st.DeleteInboxItem("in-1"); err != nil {
		t.Fatal(err)
	}
}

func TestOutboxLifecycleRetryAndExpiry(t *testing.T) {
	st := openTestStore(t)
	now := time.Now().Truncate(time.Second)
	item := protocol.OutboxItem{
		ID: "out-1", TargetID: "node-1", TargetName: "phone", Kind: protocol.KindText,
		Size: 5, SHA256: "abc", Status: protocol.StatusPending, CreatedAt: now, UpdatedAt: now, ExpiresAt: now.Add(protocol.OutboxTTL),
	}
	if err := st.UpsertOutboxItem(item, "hello", ""); err != nil {
		t.Fatal(err)
	}
	got, text, src, err := st.GetOutboxItem("out-1")
	if err != nil || text != "hello" || src != "" || got.Status != protocol.StatusPending {
		t.Fatalf("outbox = %+v %q %q %v", got, text, src, err)
	}
	byTarget, _, _, err := st.OutboxByTarget("out-1")
	if err != nil || byTarget.ID != "out-1" {
		t.Fatalf("by target = %+v %v", byTarget, err)
	}
	due, err := st.DueOutbox(now)
	if err != nil || len(due) != 1 {
		t.Fatalf("due = %+v %v", due, err)
	}
	if due, _ := st.DueOutbox(now.Add(8 * 24 * time.Hour)); len(due) != 0 {
		t.Fatalf("expired item was due: %+v", due)
	}
	if err := st.UpdateOutboxState("out-1", protocol.StatusSending, 3, 1, "", time.Time{}); err != nil {
		t.Fatal(err)
	}
	got, _, _, _ = st.GetOutboxItem("out-1")
	if got.Status != protocol.StatusSending || got.Progress != 3 || got.Attempts != 1 {
		t.Fatalf("after state update = %+v", got)
	}
	if err := st.ResetSendingOutbox(); err != nil {
		t.Fatal(err)
	}
	got, _, _, _ = st.GetOutboxItem("out-1")
	if got.Status != protocol.StatusPending {
		t.Fatalf("sending not reset: %+v", got)
	}
	if err := st.UpdateOutboxRetry("out-1", 2, "device_offline", now.Add(5*time.Second), item.ExpiresAt); err != nil {
		t.Fatal(err)
	}
	if due, _ := st.DueOutbox(now.Add(time.Second)); len(due) != 0 {
		t.Fatal("item due before next retry")
	}
	if due, _ := st.DueOutbox(now.Add(6 * time.Second)); len(due) != 1 {
		t.Fatal("item not due after retry time")
	}
	if err := st.UpdateOutboxTerminal("out-1", protocol.StatusCancelled, "cancelled", now.Add(protocol.HistoryTTL)); err != nil {
		t.Fatal(err)
	}
	got, _, _, _ = st.GetOutboxItem("out-1")
	if got.Status != protocol.StatusCancelled || got.Error != "cancelled" {
		t.Fatalf("terminal state = %+v", got)
	}
	if err := st.UpdateOutboxState("out-1", protocol.StatusSending, 5, 1, "", time.Time{}); err != nil {
		t.Fatal(err)
	}
	if err := st.UpdateOutboxRetry("out-1", 1, "device_offline", now.Add(time.Second), item.ExpiresAt); err != nil {
		t.Fatal(err)
	}
	if err := st.UpdateOutboxTerminal("out-1", protocol.StatusDelivered, "", now.Add(protocol.HistoryTTL)); err != nil {
		t.Fatal(err)
	}
	got, _, _, _ = st.GetOutboxItem("out-1")
	if got.Status != protocol.StatusCancelled || got.Error != "cancelled" {
		t.Fatalf("terminal state overwritten: %+v", got)
	}
	if err := st.RequeueOutbox("out-1", now, item.ExpiresAt); err != nil {
		t.Fatal(err)
	}
	got, _, _, _ = st.GetOutboxItem("out-1")
	if got.Status != protocol.StatusPending || got.Attempts != 0 || got.Error != "" {
		t.Fatalf("requeued state = %+v", got)
	}
	if err := st.UpdateOutboxTerminal("out-1", protocol.StatusCancelled, "cancelled", now.Add(protocol.HistoryTTL)); err != nil {
		t.Fatal(err)
	}

	pending := protocol.OutboxItem{
		ID: "out-pending", TargetID: "node-1", TargetName: "phone", Kind: protocol.KindText,
		Status: protocol.StatusPending, CreatedAt: now, UpdatedAt: now, ExpiresAt: now.Add(-time.Second),
	}
	if err := st.UpsertOutboxItem(pending, "x", ""); err != nil {
		t.Fatal(err)
	}
	n, err := st.ExpireOutbox(now)
	if err != nil || n != 1 {
		t.Fatalf("pending expiry = %d %v", n, err)
	}
	got, _, _, _ = st.GetOutboxItem("out-pending")
	if got.Status != protocol.StatusExpired {
		t.Fatalf("pending not marked expired: %+v", got)
	}
	if got.ExpiresAt.Before(now.Add(protocol.HistoryTTL - time.Minute)) {
		t.Fatalf("expired pending history TTL not extended: %v", got.ExpiresAt)
	}
	cancelled, _, _, _ := st.GetOutboxItem("out-1")
	if cancelled.Status != protocol.StatusCancelled {
		t.Fatalf("cancelled item changed: %+v", cancelled)
	}
	n, err = st.ExpireOutbox(now.Add(protocol.HistoryTTL + time.Hour))
	if err != nil || n != 2 {
		t.Fatalf("history expiry = %d %v", n, err)
	}
	list, err := st.ListOutboxItems()
	if err != nil || len(list) != 0 {
		t.Fatalf("outbox after expiry = %+v %v", list, err)
	}
	if err := st.UpsertOutboxItem(item, "hello", ""); err != nil {
		t.Fatal(err)
	}
	if err := st.SetOutboxStatus("out-1", protocol.StatusDelivered); err != nil {
		t.Fatal(err)
	}
	if err := st.DeleteOutboxItem("out-1"); err != nil {
		t.Fatal(err)
	}
	if _, _, _, err := st.GetOutboxItem("out-1"); err != ErrNotFound {
		t.Fatalf("deleted outbox err = %v", err)
	}
}

func TestCloseExpired(t *testing.T) {
	st := openTestStore(t)
	now := time.Now()
	if err := st.SaveInboxItem(protocol.InboxItem{ID: "i", Kind: protocol.KindText, Status: protocol.StatusReceived, CreatedAt: now.Add(-48 * time.Hour), ExpiresAt: now.Add(-time.Hour)}); err != nil {
		t.Fatal(err)
	}
	if err := st.CreatePairRequest(protocol.PairRequestRecord{ID: "p", Direction: "incoming", NodeID: "n", Status: protocol.StatusPending, CreatedAt: now.Add(-time.Hour), ExpiresAt: now.Add(-time.Minute)}); err != nil {
		t.Fatal(err)
	}
	if err := st.CloseExpired(now); err != nil {
		t.Fatal(err)
	}
	if _, err := st.GetInboxItem("i"); err != ErrNotFound {
		t.Fatalf("inbox not expired: %v", err)
	}
	req, _ := st.GetPairRequest("p")
	if req.Status != protocol.StatusExpiredReq {
		t.Fatalf("pair request status = %q", req.Status)
	}
}
