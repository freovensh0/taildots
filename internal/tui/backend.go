package tui

import (
	"context"
	"time"

	"github.com/freovensh0/taildots/internal/config"
	"github.com/freovensh0/taildots/internal/daemon"
	"github.com/freovensh0/taildots/internal/protocol"
)

type Snapshot struct {
	Status         protocol.StatusResponse
	Devices        []protocol.Device
	Inbox          []protocol.InboxItem
	Outbox         []protocol.OutboxItem
	Clipboard      daemon.ClipboardInfo
	Incoming       []protocol.IncomingPairPrompt
	ShellApprovals []protocol.IncomingShellApproval
	ShellSessions  []protocol.ShellSessionInfo
}

type Backend interface {
	Snapshot(ctx context.Context) (Snapshot, error)
	Pair(ctx context.Context, target string) error
	Unpair(ctx context.Context, target string) error
	ApprovePair(ctx context.Context, requestID string, grants protocol.Grants) error
	DenyPair(ctx context.Context, requestID string) error
	SetGrants(ctx context.Context, target string, grants protocol.Grants) error
	SendText(ctx context.Context, targets []string, text string) error
	CopyInbox(ctx context.Context, id string) error
	DeleteInbox(ctx context.Context, id string) error
	Rename(ctx context.Context, name string) error
	SetClipboardMaster(ctx context.Context, enabled bool) error
	SetClipboardDevice(ctx context.Context, device string, enabled bool) error
	ApproveShell(ctx context.Context, requestID string, trust bool) error
	DenyShell(ctx context.Context, requestID string) error
	CloseShellSession(ctx context.Context, sessionID string) error
}

type localBackend struct {
	socket string
}

func newLocalBackend() (*localBackend, error) {
	paths, err := config.DefaultPaths()
	if err != nil {
		return nil, err
	}
	return &localBackend{socket: paths.Socket}, nil
}

func (b *localBackend) call(ctx context.Context, method string, params, out any) error {
	return daemon.CallLocal(ctx, b.socket, method, params, out)
}

func (b *localBackend) Snapshot(ctx context.Context) (Snapshot, error) {
	callCtx, cancel := context.WithTimeout(ctx, 4*time.Second)
	defer cancel()
	var snap Snapshot
	if err := b.call(callCtx, "status", nil, &snap.Status); err != nil {
		return snap, err
	}
	if err := b.call(callCtx, "devices", map[string]bool{"refresh": false}, &snap.Devices); err != nil {
		return snap, err
	}
	if err := b.call(callCtx, "inbox", nil, &snap.Inbox); err != nil {
		return snap, err
	}
	if err := b.call(callCtx, "outbox", nil, &snap.Outbox); err != nil {
		return snap, err
	}
	if err := b.call(callCtx, "clipboard_status", nil, &snap.Clipboard); err != nil {
		return snap, err
	}
	if err := b.call(callCtx, "incoming_pairs", nil, &snap.Incoming); err != nil {
		return snap, err
	}
	if err := b.call(callCtx, "shell_incoming", nil, &snap.ShellApprovals); err != nil {
		return snap, err
	}
	if err := b.call(callCtx, "shell_sessions", nil, &snap.ShellSessions); err != nil {
		return snap, err
	}
	if snap.Devices == nil {
		snap.Devices = []protocol.Device{}
	}
	if snap.ShellApprovals == nil {
		snap.ShellApprovals = []protocol.IncomingShellApproval{}
	}
	if snap.ShellSessions == nil {
		snap.ShellSessions = []protocol.ShellSessionInfo{}
	}
	if snap.Inbox == nil {
		snap.Inbox = []protocol.InboxItem{}
	}
	if snap.Incoming == nil {
		snap.Incoming = []protocol.IncomingPairPrompt{}
	}
	return snap, nil
}

func (b *localBackend) Pair(ctx context.Context, target string) error {
	var dev protocol.Device
	return b.call(ctx, "pair", map[string]string{"target": target}, &dev)
}

func (b *localBackend) Unpair(ctx context.Context, target string) error {
	return b.call(ctx, "unpair", map[string]string{"target": target}, nil)
}

func (b *localBackend) ApprovePair(ctx context.Context, requestID string, grants protocol.Grants) error {
	var dev protocol.Device
	return b.call(ctx, "approve_pair", map[string]any{"request_id": requestID, "grants": grants}, &dev)
}

func (b *localBackend) DenyPair(ctx context.Context, requestID string) error {
	return b.call(ctx, "deny_pair", map[string]any{"request_id": requestID, "reason": "denied"}, nil)
}

func (b *localBackend) SetGrants(ctx context.Context, target string, grants protocol.Grants) error {
	var dev protocol.Device
	return b.call(ctx, "grants", map[string]any{
		"target": target, "set": true,
		"send": grants.Send, "clipboard": grants.Clipboard, "shell": grants.Shell,
	}, &dev)
}

func (b *localBackend) SendText(ctx context.Context, targets []string, text string) error {
	var items []protocol.OutboxItem
	return b.call(ctx, "send", map[string]any{
		"targets":  targets,
		"payloads": []daemon.SendPayload{{Kind: protocol.KindText, Text: text}},
	}, &items)
}

func (b *localBackend) CopyInbox(ctx context.Context, id string) error {
	return b.call(ctx, "inbox_copy", map[string]string{"id": id}, nil)
}

func (b *localBackend) DeleteInbox(ctx context.Context, id string) error {
	return b.call(ctx, "inbox_delete", map[string]string{"id": id}, nil)
}

func (b *localBackend) Rename(ctx context.Context, name string) error {
	var st protocol.StatusResponse
	return b.call(ctx, "rename", map[string]string{"name": name}, &st)
}

func (b *localBackend) SetClipboardMaster(ctx context.Context, enabled bool) error {
	var info daemon.ClipboardInfo
	return b.call(ctx, "clipboard_set_master", map[string]bool{"enabled": enabled}, &info)
}

func (b *localBackend) SetClipboardDevice(ctx context.Context, device string, enabled bool) error {
	var info daemon.ClipboardInfo
	return b.call(ctx, "clipboard_set_device", map[string]any{"device": device, "enabled": enabled}, &info)
}

func (b *localBackend) ApproveShell(ctx context.Context, requestID string, trust bool) error {
	var resp protocol.ShellApprovalResponse
	return b.call(ctx, "shell_approve", map[string]any{"request_id": requestID, "trust": trust}, &resp)
}

func (b *localBackend) DenyShell(ctx context.Context, requestID string) error {
	return b.call(ctx, "shell_deny", map[string]string{"request_id": requestID}, nil)
}

func (b *localBackend) CloseShellSession(ctx context.Context, sessionID string) error {
	return b.call(ctx, "shell_close", map[string]string{"session_id": sessionID}, nil)
}
