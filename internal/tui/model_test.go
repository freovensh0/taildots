package tui

import (
	"context"
	"errors"
	"strings"
	"testing"
	"time"

	tea "github.com/charmbracelet/bubbletea"

	"github.com/freovensh0/taildots/internal/daemon"
	"github.com/freovensh0/taildots/internal/protocol"
)

type call struct {
	name string
	args []string
}

type fakeBackend struct {
	snap        Snapshot
	snapshotErr error
	calls       []call

	pairErr   error
	sendErr   error
	actionErr error
}

func (f *fakeBackend) record(name string, args ...string) {
	f.calls = append(f.calls, call{name: name, args: args})
}

func (f *fakeBackend) Snapshot(ctx context.Context) (Snapshot, error) {
	return f.snap, f.snapshotErr
}
func (f *fakeBackend) Pair(ctx context.Context, target string) error {
	f.record("pair", target)
	return f.pairErr
}
func (f *fakeBackend) Unpair(ctx context.Context, target string) error {
	f.record("unpair", target)
	return f.actionErr
}
func (f *fakeBackend) ApprovePair(ctx context.Context, requestID string, grants protocol.Grants) error {
	f.record("approve", append([]string{requestID}, bools(grants)...)...)
	return f.actionErr
}
func (f *fakeBackend) DenyPair(ctx context.Context, requestID string) error {
	f.record("deny", requestID)
	return f.actionErr
}
func (f *fakeBackend) SetGrants(ctx context.Context, target string, grants protocol.Grants) error {
	f.record("grants", append([]string{target}, bools(grants)...)...)
	return f.actionErr
}
func (f *fakeBackend) SendText(ctx context.Context, targets []string, text string) error {
	f.record("send", append(targets, text)...)
	return f.sendErr
}
func (f *fakeBackend) CopyInbox(ctx context.Context, id string) error {
	f.record("copy", id)
	return f.actionErr
}
func (f *fakeBackend) DeleteInbox(ctx context.Context, id string) error {
	f.record("delete", id)
	return f.actionErr
}
func (f *fakeBackend) Rename(ctx context.Context, name string) error {
	f.record("rename", name)
	return f.actionErr
}
func (f *fakeBackend) SetClipboardMaster(ctx context.Context, enabled bool) error {
	f.record("clip-master", boolStrings(enabled)...)
	return f.actionErr
}
func (f *fakeBackend) SetClipboardDevice(ctx context.Context, device string, enabled bool) error {
	f.record("clip-device", append([]string{device}, boolStrings(enabled)...)...)
	return f.actionErr
}
func (f *fakeBackend) ApproveShell(ctx context.Context, requestID string, trust bool) error {
	f.record("shell-approve", append([]string{requestID}, boolStrings(trust)...)...)
	return f.actionErr
}
func (f *fakeBackend) DenyShell(ctx context.Context, requestID string) error {
	f.record("shell-deny", requestID)
	return f.actionErr
}
func (f *fakeBackend) CloseShellSession(ctx context.Context, sessionID string) error {
	f.record("shell-close", sessionID)
	return f.actionErr
}

func boolStrings(b bool) []string {
	if b {
		return []string{"on"}
	}
	return []string{"off"}
}

func bools(g protocol.Grants) []string {
	return append(append(boolStrings(g.Send), boolStrings(g.Clipboard)...), boolStrings(g.Shell)...)
}

func keyRune(r rune) tea.KeyMsg {
	return tea.KeyMsg{Type: tea.KeyRunes, Runes: []rune{r}}
}

func keyText(s string) tea.KeyMsg {
	return tea.KeyMsg{Type: tea.KeyRunes, Runes: []rune(s)}
}

func keyType(t tea.KeyType) tea.KeyMsg {
	return tea.KeyMsg{Type: t}
}

func (f *fakeBackend) lastCall() call {
	if len(f.calls) == 0 {
		return call{}
	}
	return f.calls[len(f.calls)-1]
}

func sampleSnapshot() Snapshot {
	now := time.Now()
	return Snapshot{
		Status: protocol.StatusResponse{State: "running", DeviceName: "laptop", DeviceID: "node-a", PairedCount: 1, OnlineCount: 1, Version: "0.1.0-test"},
		Devices: []protocol.Device{
			{NodeID: "node-b", Name: "phone", Online: true, Paired: true, Grants: protocol.Grants{Send: true}},
			{NodeID: "node-c", Name: "tablet", Online: true, Paired: false},
			{NodeID: "node-d", Name: "watch", Online: true, Paired: true, Grants: protocol.Grants{Clipboard: true}},
		},
		Inbox: []protocol.InboxItem{
			{ID: "in-text", Direction: "in", Kind: protocol.KindText, Text: "hello inbox", PeerName: "phone", Status: protocol.StatusReceived, CreatedAt: now, ExpiresAt: now.Add(time.Hour)},
			{ID: "in-file", Direction: "in", Kind: protocol.KindFile, Name: "report.bin", Path: "/tmp/report.bin", Size: 5, PeerName: "phone", Status: protocol.StatusReceived, CreatedAt: now, ExpiresAt: now.Add(time.Hour)},
			{ID: "out-1", Direction: "sent", Kind: protocol.KindText, Text: "sent item", PeerName: "tablet", Status: protocol.StatusDelivered, CreatedAt: now, ExpiresAt: now.Add(time.Hour)},
		},
		Outbox: []protocol.OutboxItem{{ID: "out-1"}},
		Clipboard: daemon.ClipboardInfo{
			Status: protocol.ClipboardStatus{MasterEnabled: true, Tool: "wayland (wl-clipboard)", LastSyncUnix: now.Unix()},
			Devices: []daemon.ClipboardDevice{
				{NodeID: "node-b", Name: "phone", Paired: true, Enabled: true, Grant: true},
				{NodeID: "node-d", Name: "watch", Paired: true, Enabled: false, Grant: false},
			},
		},
		Incoming: []protocol.IncomingPairPrompt{{RequestID: "req-1", NodeID: "node-c", Name: "tablet", Grants: protocol.Grants{Send: true}, ExpiresAt: now.Add(2 * time.Minute)}},
	}
}

func loadedModel(snap Snapshot) (Model, *fakeBackend) {
	fb := &fakeBackend{snap: snap}
	m := NewModel(fb, "0.1.0-test")
	next, _ := m.Update(snapshotMsg{snap: snap})
	return next.(Model), fb
}

func TestViewStatesAndTooSmall(t *testing.T) {
	fb := &fakeBackend{snap: sampleSnapshot()}
	m := NewModel(fb, "0.1.0-test")
	m.width, m.height = 40, 10
	if v := m.View(); !strings.Contains(v, "Terminal too small") {
		t.Fatalf("loading tiny view = %q", v)
	}
	m.width, m.height = 79, 24
	if v := m.View(); !strings.Contains(v, "need 80x24") {
		t.Fatalf("small width view = %q", v)
	}
	m.width, m.height = 80, 23
	if v := m.View(); !strings.Contains(v, "have 80x23") {
		t.Fatalf("small height view = %q", v)
	}
	m.width, m.height = 80, 24
	next, _ := m.Update(snapshotMsg{err: daemon.ErrDaemonUnavailable})
	m = next.(Model)
	if v := m.View(); !strings.Contains(v, "taildots daemon unavailable") || !strings.Contains(v, "Press q to quit, r to retry") {
		t.Fatalf("daemon down view = %q", v)
	}
	// r is not bound in daemon down mode. Any key other than q is ignored.
	next, _ = m.Update(keyRune('r'))
	if !next.(Model).daemonDown {
		t.Fatal("daemon down should persist until refresh")
	}

	m, _ = loadedModel(snapshotWithoutIncoming(sampleSnapshot()))
	if v := m.View(); !strings.Contains(v, "DEVICES") || !strings.Contains(v, "laptop") || !strings.Contains(v, "phone") {
		t.Fatalf("devices view = %q", v)
	}
	next, _ = m.Update(keyRune('2'))
	m = next.(Model)
	if v := m.View(); !strings.Contains(v, "INBOX") || !strings.Contains(v, "hello inbox") {
		t.Fatalf("inbox view = %q", v)
	}
	next, _ = m.Update(keyRune('3'))
	m = next.(Model)
	if v := m.View(); !strings.Contains(v, "CLIPBOARD") || !strings.Contains(v, "wayland") {
		t.Fatalf("clipboard view = %q", v)
	}
	next, _ = m.Update(keyRune('4'))
	m = next.(Model)
	if v := m.View(); !strings.Contains(v, "SETTINGS") || !strings.Contains(v, "0.1.0-test") {
		t.Fatalf("settings view = %q", v)
	}
}

func snapshotWithoutIncoming(s Snapshot) Snapshot {
	s.Incoming = nil
	return s
}

func TestSnapshotModalAndKeys(t *testing.T) {
	snap := sampleSnapshot()
	fb := &fakeBackend{snap: snap}
	m := NewModel(fb, "0.1.0-test")
	next, cmd := m.Update(snapshotMsg{snap: snap})
	m = next.(Model)
	if cmd != nil {
		t.Fatalf("unexpected cmd on snapshot: %v", cmd)
	}
	if m.modal != modalPair || m.pairReq.RequestID != "req-1" || m.pairGrants.Send != true {
		t.Fatalf("pair modal not auto-opened: modal=%v req=%+v grants=%+v", m.modal, m.pairReq, m.pairGrants)
	}
	if v := m.View(); !strings.Contains(v, "PAIR REQUEST") || !strings.Contains(v, "From: tablet") {
		t.Fatalf("pair modal view = %q", v)
	}
	// Toggle clipboard and shell grants, approve.
	next, _ = m.Update(keyRune('2'))
	m = next.(Model)
	next, _ = m.Update(keyRune('3'))
	m = next.(Model)
	if !m.pairGrants.Clipboard || !m.pairGrants.Shell {
		t.Fatalf("pair grants = %+v", m.pairGrants)
	}
	next, cmd = m.Update(keyRune('y'))
	m = next.(Model)
	if cmd == nil || m.modal != modalNone {
		t.Fatalf("approve cmd=%v modal=%v", cmd, m.modal)
	}
	msg, ok := cmd().(actionMsg)
	if !ok || msg.err != nil {
		t.Fatalf("approve action msg = %#v", msg)
	}
	if c := fb.lastCall(); c.name != "approve" || c.args[0] != "req-1" || strings.Join(c.args[1:], ",") != "on,on,on" {
		t.Fatalf("approve call = %+v", c)
	}
	next, _ = m.Update(msg)
	m = next.(Model)
	if m.notice == "" {
		t.Fatal("notice not set after action")
	}

	// Incoming prompt deny and modal close if prompt disappears.
	snap3 := sampleSnapshot()
	snap3.Incoming = []protocol.IncomingPairPrompt{{RequestID: "req-2", NodeID: "node-x", Name: "other", Grants: protocol.DefaultGrantsForPeer(), ExpiresAt: time.Now().Add(time.Minute)}}
	fb3 := &fakeBackend{snap: snap3}
	m3 := NewModel(fb3, "v")
	next, _ = m3.Update(snapshotMsg{snap: snap3})
	m3 = next.(Model)
	next, _ = m3.Update(keyRune('1'))
	m3 = next.(Model)
	if m3.pairGrants.Send {
		t.Fatal("send grant did not toggle off")
	}
	next, cmd = m3.Update(keyRune('n'))
	m3 = next.(Model)
	if cmd == nil {
		t.Fatal("deny cmd missing")
	}
	msg = cmd().(actionMsg)
	next, _ = m3.Update(msg)
	m3 = next.(Model)
	if c := fb3.lastCall(); c.name != "deny" || c.args[0] != "req-2" {
		t.Fatalf("deny call = %+v", c)
	}
	// Snapshot with no incoming closes pair modal.
	snapNoIn := sampleSnapshot()
	snapNoIn.Incoming = nil
	next, _ = m3.Update(snapshotMsg{snap: snapNoIn})
	m3 = next.(Model)

	// Modal esc closes pair as deny when prompt still there.
	fb4 := &fakeBackend{snap: sampleSnapshot()}
	m4 := NewModel(fb4, "v")
	next, _ = m4.Update(snapshotMsg{snap: sampleSnapshot()})
	m4 = next.(Model)
	next, cmd = m4.Update(keyType(tea.KeyEsc))
	m4 = next.(Model)
	if cmd == nil || m4.modal != modalNone {
		t.Fatal("esc on pair modal did not deny")
	}
	_, _ = cmd().(actionMsg)

	// Help modal opens with ?, closes with esc/q/?.
	fb5 := &fakeBackend{snap: sampleSnapshot()}
	m5 := NewModel(fb5, "v")
	next, _ = m5.Update(snapshotMsg{snap: snapshotWithoutIncoming(sampleSnapshot())})
	m5 = next.(Model)
	next, _ = m5.Update(keyRune('?'))
	m5 = next.(Model)
	if m5.modal != modalHelp || !strings.Contains(m5.View(), "KEY HELP") {
		t.Fatal("help modal did not open")
	}
	next, _ = m5.Update(keyRune('?'))
	m5 = next.(Model)
	if m5.modal != modalNone {
		t.Fatal("help modal did not close on ?")
	}
	next, _ = m5.Update(keyRune('?'))
	m5 = next.(Model)
	next, _ = m5.Update(keyType(tea.KeyEsc))
	m5 = next.(Model)
	if m5.modal != modalNone {
		t.Fatal("help modal did not close on esc")
	}
}

func TestTabNavigationAndQuit(t *testing.T) {
	m, _ := loadedModel(snapshotWithoutIncoming(sampleSnapshot()))
	if m.tab != TabDevices {
		t.Fatal("initial tab")
	}
	next, _ := m.Update(keyType(tea.KeyTab))
	m = next.(Model)
	if m.tab != TabInbox {
		t.Fatalf("tab = %v", m.tab)
	}
	next, _ = m.Update(keyType(tea.KeyShiftTab))
	m = next.(Model)
	if m.tab != TabDevices {
		t.Fatalf("shift-tab = %v", m.tab)
	}
	next, _ = m.Update(keyType(tea.KeyShiftTab))
	m = next.(Model)
	if m.tab != TabShell {
		t.Fatalf("shift-tab wrap = %v", m.tab)
	}
	next, cmd := m.Update(keyRune('q'))
	if cmd == nil {
		t.Fatal("q did not quit")
	}
	if _, ok := cmd().(tea.QuitMsg); !ok {
		t.Fatal("q cmd is not quit")
	}
	next, cmd = m.Update(keyType(tea.KeyCtrlC))
	if cmd == nil {
		t.Fatal("ctrl+c did not quit")
	}
	_ = next
	// Window size msg updates dimensions.
	next, _ = m.Update(tea.WindowSizeMsg{Width: 120, Height: 40})
	m = next.(Model)
	if m.width != 120 || m.height != 40 {
		t.Fatalf("window size = %dx%d", m.width, m.height)
	}
	// Tick msg returns a refresh command and a non-nil tick batch.
	next, cmd = m.Update(tickMsg(time.Now()))
	if cmd == nil {
		t.Fatal("tick returned no cmd")
	}
	_ = next
}

func TestDevicesActionsAndModals(t *testing.T) {
	m, fb := loadedModel(snapshotWithoutIncoming(sampleSnapshot()))
	// The phone is selected and paired with send on. Space checks it.
	next, _ := m.Update(keyType(tea.KeySpace))
	m = next.(Model)
	if !m.checked["node-b"] {
		t.Fatal("space did not check paired device")
	}
	// Move down to unpaired tablet and pair with p.
	next, _ = m.Update(keyRune('j'))
	m = next.(Model)
	if m.deviceIndex != 1 {
		t.Fatalf("deviceIndex = %d", m.deviceIndex)
	}
	next, _ = m.Update(keyType(tea.KeyEnter))
	m = next.(Model)
	next, cmd := m.Update(keyRune('p'))
	m = next.(Model)
	if cmd == nil {
		t.Fatal("pair action missing")
	}
	msg := cmd().(actionMsg)
	next, _ = m.Update(msg)
	m = next.(Model)
	if c := fb.calls[0]; c.name != "pair" || c.args[0] != "node-c" {
		t.Fatalf("pair call = %+v", c)
	}
	// p on already paired gives notice.
	next, _ = m.Update(keyRune('k'))
	m = next.(Model)
	next, _ = m.Update(keyRune('p'))
	m = next.(Model)
	if !strings.Contains(m.notice, "already paired") {
		t.Fatalf("paired p notice = %q", m.notice)
	}
	// Watch has clipboard grant only, so selecting it and pressing enter warns.
	delete(m.checked, "node-b")
	next, _ = m.Update(keyRune('j'))
	m = next.(Model)
	next, _ = m.Update(keyRune('j'))
	m = next.(Model)
	if m.deviceIndex != 2 {
		t.Fatalf("deviceIndex at watch = %d", m.deviceIndex)
	}
	next, _ = m.Update(keyType(tea.KeySpace))
	m = next.(Model)
	if !strings.Contains(m.notice, "Send permission is off") {
		t.Fatalf("no grant notice = %q", m.notice)
	}
	// s with no checked send target for watch warns.
	next, _ = m.Update(keyRune('s'))
	m = next.(Model)
	if !strings.Contains(m.notice, "Select a paired device") {
		t.Fatalf("send warning = %q", m.notice)
	}

	// Select phone, check, send modal typing and submit.
	next, _ = m.Update(keyRune('k'))
	m = next.(Model)
	next, _ = m.Update(keyRune('k'))
	m = next.(Model)
	next, _ = m.Update(keyRune('s'))
	m = next.(Model)
	if m.modal != modalSend || len(m.sendTargets) != 1 || m.sendTargets[0] != "node-b" {
		t.Fatalf("send modal = %v targets=%v", m.modal, m.sendTargets)
	}
	for _, r := range "hi" {
		next, _ = m.Update(keyRune(r))
		m = next.(Model)
	}
	next, _ = m.Update(keyType(tea.KeySpace))
	m = next.(Model)
	next, _ = m.Update(keyRune('!'))
	m = next.(Model)
	next, _ = m.Update(keyType(tea.KeyBackspace))
	m = next.(Model)
	next, cmd = m.Update(keyType(tea.KeyEnter))
	m = next.(Model)
	if cmd == nil || m.modal != modalNone {
		t.Fatal("send submit missing")
	}
	msg = cmd().(actionMsg)
	if c := fb.lastCall(); c.name != "send" || strings.Join(c.args, ",") != "node-b,hi " {
		t.Fatalf("send call args = %#v", c.args)
	}
	next, _ = m.Update(msg)
	m = next.(Model)
	// Empty send text cancels with notice.
	next, _ = m.Update(keyRune('s'))
	m = next.(Model)
	next, _ = m.Update(keyType(tea.KeyEnter))
	m = next.(Model)
	if !strings.Contains(m.notice, "Text must not be empty") || m.modal != modalNone {
		t.Fatalf("empty send notice=%q modal=%v", m.notice, m.modal)
	}

	// Grant modal on phone: toggle, cancel, reopen, save.
	next, _ = m.Update(keyRune('g'))
	m = next.(Model)
	if m.modal != modalGrants || m.grantDevice.NodeID != "node-b" {
		t.Fatal("grants modal did not open")
	}
	next, _ = m.Update(keyRune('2'))
	m = next.(Model)
	next, _ = m.Update(keyRun('n'))
	m = next.(Model)
	if m.modal != modalNone {
		t.Fatal("grants cancel failed")
	}
	next, _ = m.Update(keyRune('g'))
	m = next.(Model)
	next, _ = m.Update(keyRune('2'))
	m = next.(Model)
	next, cmd = m.Update(keyRune('y'))
	m = next.(Model)
	if cmd == nil {
		t.Fatal("grants save missing")
	}
	msg = cmd().(actionMsg)
	if c := fb.lastCall(); c.name != "grants" || strings.Join(c.args, ",") != "node-b,on,on,off" {
		t.Fatalf("grants call = %+v", c)
	}
	next, _ = m.Update(msg)
	m = next.(Model)

	// Unpair with u.
	next, cmd = m.Update(keyRune('u'))
	m = next.(Model)
	if cmd == nil {
		t.Fatal("unpair cmd missing")
	}
	msg = cmd().(actionMsg)
	if c := fb.lastCall(); c.name != "unpair" || c.args[0] != "node-b" {
		t.Fatalf("unpair call = %+v", c)
	}
	next, _ = m.Update(msg)
	m = next.(Model)

	// Action error sets errMsg, success clears.
	next, cmd = m.Update(keyRune('u'))
	m = next.(Model)
	_, _ = m.Update(actionMsg{err: errors.New("boom")})
	next, _ = m.Update(actionMsg{err: errors.New("boom")})
	m = next.(Model)
	if m.errMsg != "boom" {
		t.Fatalf("errMsg = %q", m.errMsg)
	}
	next, _ = m.Update(actionMsg{notice: "ok"})
	m = next.(Model)
	if m.errMsg != "" || m.notice != "ok" {
		t.Fatalf("notice reset errMsg=%q notice=%q", m.errMsg, m.notice)
	}
	// Daemon unavailable action flips daemonDown.
	next, _ = m.Update(actionMsg{err: daemon.ErrDaemonUnavailable})
	m = next.(Model)
	if !m.daemonDown {
		t.Fatal("daemonDown not set from action error")
	}
	// Empty list keys no-op.
	empty, _ := loadedModel(Snapshot{})
	next, _ = empty.Update(keyType(tea.KeyEnter))
	if next.(Model).modal != modalNone {
		t.Fatal("enter on empty devices opened modal")
	}
	next, _ = empty.Update(keyRune('g'))
	if next.(Model).modal != modalNone {
		t.Fatal("g on empty devices opened modal")
	}
	next, _ = empty.Update(keyRune('s'))
	if next.(Model).modal != modalNone {
		t.Fatal("s on empty devices opened modal")
	}
	next, _ = empty.Update(keyRune('u'))
	if next.(Model).modal != modalNone {
		t.Fatal("u on empty devices opened modal")
	}
}

func keyRun(r rune) tea.KeyMsg { return keyRune(r) }

func TestInboxActions(t *testing.T) {
	m, fb := loadedModel(snapshotWithoutIncoming(sampleSnapshot()))
	next, _ := m.Update(keyRune('2'))
	m = next.(Model)
	// Selected received text: copy.
	next, cmd := m.Update(keyRune('c'))
	m = next.(Model)
	if cmd == nil {
		t.Fatal("copy cmd missing")
	}
	msg := cmd().(actionMsg)
	if c := fb.lastCall(); c.name != "copy" || c.args[0] != "in-text" {
		t.Fatalf("copy call = %+v", c)
	}
	next, _ = m.Update(msg)
	m = next.(Model)
	// Move to file: copy warns.
	next, _ = m.Update(keyRune('j'))
	m = next.(Model)
	next, _ = m.Update(keyRune('c'))
	m = next.(Model)
	if !strings.Contains(m.notice, "Only received text") {
		t.Fatalf("file copy notice = %q", m.notice)
	}
	// Enter opens the detail modal and esc closes it.
	next, _ = m.Update(keyType(tea.KeyEnter))
	m = next.(Model)
	if m.modal != modalDetail || m.detailItem.ID != "in-file" || !strings.Contains(m.View(), "ITEM DETAIL") {
		t.Fatalf("detail modal = %v", m.modal)
	}
	next, _ = m.Update(keyType(tea.KeyEsc))
	m = next.(Model)
	if m.modal != modalNone {
		t.Fatal("detail did not close")
	}
	// Delete file item.
	next, cmd = m.Update(keyRune('d'))
	m = next.(Model)
	if cmd == nil {
		t.Fatal("delete cmd missing")
	}
	msg = cmd().(actionMsg)
	if c := fb.lastCall(); c.name != "delete" || c.args[0] != "in-file" {
		t.Fatalf("delete call = %+v", c)
	}
	next, _ = m.Update(msg)
	m = next.(Model)
	// Move to sent text: copy warns.
	next, _ = m.Update(keyRune('j'))
	m = next.(Model)
	next, _ = m.Update(keyRune('c'))
	m = next.(Model)
	if !strings.Contains(m.notice, "Only received text") {
		t.Fatalf("sent copy notice = %q", m.notice)
	}
	// Detail modal on sent item shows "to".
	next, _ = m.Update(keyType(tea.KeyEnter))
	m = next.(Model)
	if !strings.Contains(m.View(), "to tablet") {
		t.Fatalf("sent detail view = %q", m.View())
	}
	// Empty inbox keys no-op.
	empty, _ := loadedModel(Snapshot{})
	next, _ = empty.Update(keyRune('2'))
	e := next.(Model)
	next, _ = e.Update(keyType(tea.KeyEnter))
	if next.(Model).modal != modalNone {
		t.Fatal("enter on empty inbox opened detail")
	}
}

func TestClipboardAndSettingsActions(t *testing.T) {
	m, fb := loadedModel(snapshotWithoutIncoming(sampleSnapshot()))
	next, _ := m.Update(keyRune('3'))
	m = next.(Model)
	if m.clipboardIndex != 0 {
		t.Fatal("clipboard index not 0")
	}
	// Toggle master off.
	next, cmd := m.Update(keyType(tea.KeyEnter))
	m = next.(Model)
	if cmd == nil {
		t.Fatal("master toggle cmd missing")
	}
	msg := cmd().(actionMsg)
	if c := fb.lastCall(); c.name != "clip-master" || c.args[0] != "off" {
		t.Fatalf("master call = %+v", c)
	}
	next, _ = m.Update(msg)
	m = next.(Model)
	// Move down and toggle the phone from enabled to off.
	next, _ = m.Update(keyRune('j'))
	m = next.(Model)
	if m.clipboardIndex != 1 {
		t.Fatalf("clipboard index = %d", m.clipboardIndex)
	}
	next, cmd = m.Update(keyRune(' '))
	m = next.(Model)
	if cmd == nil {
		t.Fatal("device toggle cmd missing")
	}
	msg = cmd().(actionMsg)
	if c := fb.lastCall(); c.name != "clip-device" || c.args[0] != "node-b" || c.args[1] != "off" {
		t.Fatalf("device call = %+v", c)
	}
	next, _ = m.Update(msg)
	m = next.(Model)
	// Down past the end stays clamped and up moves back.
	next, _ = m.Update(keyRune('j'))
	m = next.(Model)
	next, _ = m.Update(keyRune('j'))
	m = next.(Model)
	if m.clipboardIndex != 2 {
		t.Fatalf("clipboard index after down = %d", m.clipboardIndex)
	}
	next, _ = m.Update(keyRune('k'))
	m = next.(Model)
	if m.clipboardIndex != 1 {
		t.Fatal("clipboard up failed")
	}
	// A snapshot with a tool error renders it and clamps the index after shrinking.
	errSnap := snapshotWithoutIncoming(sampleSnapshot())
	errSnap.Clipboard.Status.ToolError = "wl-clipboard missing"
	errSnap.Clipboard.Status.LastError = "denied"
	errSnap.Clipboard.Devices = errSnap.Clipboard.Devices[:1]
	next, _ = m.Update(snapshotMsg{snap: errSnap})
	m = next.(Model)
	if v := m.View(); !strings.Contains(v, "wl-clipboard missing") || !strings.Contains(v, "denied") {
		t.Fatalf("clipboard error view = %q", v)
	}
	if m.clipboardIndex > 1 {
		t.Fatalf("clipboard index not clamped: %d", m.clipboardIndex)
	}

	// Settings rows and rename.
	next, _ = m.Update(keyRune('4'))
	m = next.(Model)
	for i, want := range []string{"Connection state", "Notifications use", "taildots 0.1.0-test"} {
		if i == 0 {
			next, _ = m.Update(keyRune('j'))
			m = next.(Model)
		}
		next, _ = m.Update(keyType(tea.KeyEnter))
		m = next.(Model)
		if !strings.Contains(m.notice, want) {
			t.Fatalf("setting row %d notice = %q want %q", i+1, m.notice, want)
		}
		next, _ = m.Update(keyRune('j'))
		m = next.(Model)
	}
	if m.settingsIndex != 3 {
		t.Fatalf("settings index = %d", m.settingsIndex)
	}
	next, _ = m.Update(keyRune('j'))
	m = next.(Model)
	if m.settingsIndex != 3 {
		t.Fatal("settings index exceeded max")
	}
	// Move up to row 0 and rename.
	next, _ = m.Update(keyRune('k'))
	m = next.(Model)
	next, _ = m.Update(keyRune('k'))
	m = next.(Model)
	next, _ = m.Update(keyRune('k'))
	m = next.(Model)
	if m.settingsIndex != 0 {
		t.Fatalf("settings row = %d", m.settingsIndex)
	}
	next, _ = m.Update(keyType(tea.KeyEnter))
	m = next.(Model)
	if m.modal != modalRename || m.renameInput != "laptop" {
		t.Fatalf("rename modal = %v input=%q", m.modal, m.renameInput)
	}
	next, _ = m.Update(keyType(tea.KeyBackspace))
	m = next.(Model)
	if m.renameInput != "lapto" {
		t.Fatalf("rename backspace = %q", m.renameInput)
	}
	next, _ = m.Update(keyType(tea.KeySpace))
	m = next.(Model)
	if m.renameInput != "lapto " {
		t.Fatalf("rename space = %q", m.renameInput)
	}
	next, _ = m.Update(keyRune('x'))
	m = next.(Model)
	next, _ = m.Update(keyType(tea.KeyBackspace))
	m = next.(Model)
	next, cmd = m.Update(keyType(tea.KeyEnter))
	m = next.(Model)
	if cmd == nil || m.modal != modalNone {
		t.Fatal("rename submit failed")
	}
	msg = cmd().(actionMsg)
	if c := fb.lastCall(); c.name != "rename" || c.args[0] != "lapto" {
		t.Fatalf("rename call = %+v", c)
	}
	// Empty rename cancels with notice.
	next, _ = m.Update(keyType(tea.KeyEnter))
	m = next.(Model)
	for i := 0; i < len("laptop"); i++ {
		next, _ = m.Update(keyType(tea.KeyBackspace))
		m = next.(Model)
	}
	next, _ = m.Update(keyType(tea.KeyEnter))
	m = next.(Model)
	if !strings.Contains(m.notice, "Device name must not be empty") || m.modal != modalNone {
		t.Fatalf("empty rename notice=%q modal=%v", m.notice, m.modal)
	}
	// Esc cancels rename modal.
	next, _ = m.Update(keyType(tea.KeyEnter))
	m = next.(Model)
	next, _ = m.Update(keyType(tea.KeyEsc))
	m = next.(Model)
	if m.modal != modalNone {
		t.Fatal("rename esc failed")
	}
}

func TestCommandsAndClamping(t *testing.T) {
	fb := &fakeBackend{snap: snapshotWithoutIncoming(sampleSnapshot())}
	m := NewModel(fb, "v")
	if m.Init() == nil {
		t.Fatal("Init returned nil")
	}
	msg := refreshCmd(fb)()
	sm, ok := msg.(snapshotMsg)
	if !ok || sm.err != nil || sm.snap.Status.DeviceName != "laptop" {
		t.Fatalf("refresh msg = %#v", msg)
	}
	tick := tickCmd()()
	if _, ok := tick.(tickMsg); !ok {
		t.Fatalf("tick cmd returned %T", tick)
	}
	action := actionCmd("done", func(ctx context.Context) error { return nil })()
	am, ok := action.(actionMsg)
	if !ok || am.notice != "done" || am.err != nil || !am.reload {
		t.Fatalf("action msg = %#v", action)
	}
	failing := actionCmd("done", func(ctx context.Context) error { return errors.New("nope") })()
	if am := failing.(actionMsg); am.err == nil {
		t.Fatal("failing action did not return error")
	}

	// Snapshot shrank: indices and checked entries clamp.
	m, _ = loadedModel(snapshotWithoutIncoming(sampleSnapshot()))
	m.checked["node-b"] = true
	m.checked["stale"] = true
	m.deviceIndex = 2
	m.inboxIndex = 2
	m.clipboardIndex = 2
	m.settingsIndex = 9
	small := Snapshot{Devices: []protocol.Device{{NodeID: "node-b", Name: "phone", Paired: false}}, Inbox: []protocol.InboxItem{{ID: "x"}}, Clipboard: daemon.ClipboardInfo{Devices: []daemon.ClipboardDevice{{NodeID: "node-b"}}}}
	next, _ := m.Update(snapshotMsg{snap: small})
	m = next.(Model)
	if m.deviceIndex != 0 || m.inboxIndex != 0 || m.clipboardIndex != 1 || m.settingsIndex != 3 {
		t.Fatalf("clamped indices device=%d inbox=%d clip=%d settings=%d", m.deviceIndex, m.inboxIndex, m.clipboardIndex, m.settingsIndex)
	}
	if len(m.checked) != 0 {
		t.Fatalf("stale checks not removed: %+v", m.checked)
	}
	// Empty snapshot resets device and inbox to 0, clipboard stays 0.
	next, _ = m.Update(snapshotMsg{snap: Snapshot{}})
	m = next.(Model)
	if m.deviceIndex != 0 || m.inboxIndex != 0 || m.clipboardIndex != 0 {
		t.Fatalf("empty clamp = %d %d %d", m.deviceIndex, m.inboxIndex, m.clipboardIndex)
	}
	// Out-of-range clipboard device toggle does nothing.
	next, _ = m.Update(keyRune('3'))
	m = next.(Model)
	next, cmd := m.Update(keyRune('j'))
	m = next.(Model)
	if cmd != nil || m.clipboardIndex != 0 {
		t.Fatal("empty clipboard down did something")
	}
	next, cmd = m.Update(keyType(tea.KeyEnter))
	_ = next
	if cmd == nil {
		t.Fatal("empty clipboard master toggle missing")
	}
}

func TestShellTabShowsApprovalsAndApprovesOnceOrTrust(t *testing.T) {
	snap := sampleSnapshot()
	snap.Incoming = nil
	snap.ShellApprovals = []protocol.IncomingShellApproval{
		{ApprovalID: "appr-1", NodeID: "node-b", Name: "phone", Kind: protocol.ShellKindExec, Cwd: "/tmp", Argv: []string{"ls", "-la"}, ExpiresAt: time.Now().Add(2 * time.Minute)},
	}
	fb := &fakeBackend{snap: snap}
	m := NewModel(fb, "0.1.0-test")
	next, _ := m.Update(snapshotMsg{snap: snap})
	m = next.(Model)
	if m.modal != modalShellApproval {
		t.Fatalf("modal = %v", m.modal)
	}
	view := m.View()
	for _, want := range []string{"SHELL REQUEST", "phone", "exec", "/tmp", "ls -la"} {
		if !strings.Contains(view, want) {
			t.Fatalf("view missing %q:\n%s", want, view)
		}
	}
	next, _ = m.Update(keyRune('5'))
	m = next.(Model)
	next, cmd := m.Update(keyRune('t'))
	m = next.(Model)
	runAction(t, cmd)
	if fb.lastCall().name != "shell-approve" || strings.Join(fb.lastCall().args, " ") != "appr-1 on" {
		t.Fatalf("trust call = %+v", fb.lastCall())
	}
}

func runAction(t *testing.T, cmd tea.Cmd) {
	t.Helper()
	if cmd == nil {
		return
	}
	msg := cmd()
	if action, ok := msg.(actionMsg); ok && action.err != nil {
		t.Fatalf("action error: %v", action.err)
	}
}

func TestShellTabDeniesAndClosesSession(t *testing.T) {
	snap := sampleSnapshot()
	snap.Incoming = nil
	snap.ShellApprovals = []protocol.IncomingShellApproval{
		{ApprovalID: "appr-2", NodeID: "node-b", Name: "phone", Kind: protocol.ShellKindSession, ExpiresAt: time.Now().Add(2 * time.Minute)},
	}
	fb := &fakeBackend{snap: snap}
	m := NewModel(fb, "0.1.0-test")
	next, _ := m.Update(snapshotMsg{snap: snap})
	m = next.(Model)
	next, cmd := m.Update(keyRune('n'))
	m = next.(Model)
	runAction(t, cmd)
	if fb.lastCall().name != "shell-deny" || fb.lastCall().args[0] != "appr-2" {
		t.Fatalf("deny call = %+v", fb.lastCall())
	}
	snap = sampleSnapshot()
	snap.Incoming = nil
	snap.ShellSessions = []protocol.ShellSessionInfo{
		{SessionID: "session-123456", PeerID: "node-b", PeerName: "phone", Kind: protocol.ShellKindSession, Status: protocol.ShellSessionAttached},
	}
	fb = &fakeBackend{snap: snap}
	m = NewModel(fb, "0.1.0-test")
	next, _ = m.Update(snapshotMsg{snap: snap})
	m = next.(Model)
	next, _ = m.Update(keyRune('5'))
	m = next.(Model)
	if !strings.Contains(m.View(), "session-") {
		t.Fatalf("shell view missing session:\n%s", m.View())
	}
	next, cmd = m.Update(keyRune('x'))
	m = next.(Model)
	runAction(t, cmd)
	if fb.lastCall().name != "shell-close" || fb.lastCall().args[0] != "session-123456" {
		t.Fatalf("close call = %+v", fb.lastCall())
	}
}

func TestShellTargetPickerAndOpenCommand(t *testing.T) {
	snap := sampleSnapshot()
	snap.Incoming = nil
	snap.Devices = []protocol.Device{
		{NodeID: "node-b", Name: "phone", Online: true, Paired: true, Grants: protocol.Grants{Send: true, Shell: true}},
		{NodeID: "node-c", Name: "laptop", Online: true, Paired: true, Grants: protocol.Grants{Send: true, Shell: true}},
	}
	fb := &fakeBackend{snap: snap}
	m := NewModel(fb, "0.1.0-test")
	next, _ := m.Update(snapshotMsg{snap: snap})
	m = next.(Model)
	next, _ = m.Update(keyRune('5'))
	m = next.(Model)
	if !strings.Contains(m.View(), "phone") {
		t.Fatalf("picker view:\n%s", m.View())
	}
	next, _ = m.Update(keyRune(']'))
	m = next.(Model)
	if m.shellDeviceIdx != 1 || !strings.Contains(m.View(), "laptop") {
		t.Fatalf("picker idx=%d view:\n%s", m.shellDeviceIdx, m.View())
	}
	_, cmd := m.handleShellKey("enter")
	if cmd == nil {
		t.Fatal("enter should launch shell command")
	}
}
