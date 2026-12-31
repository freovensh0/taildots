package androidbridge

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sync"
	"time"

	"github.com/freovensh0/taildots/internal/clipboard"
	"github.com/freovensh0/taildots/internal/config"
	"github.com/freovensh0/taildots/internal/daemon"
	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/send"
	"github.com/freovensh0/taildots/internal/tailnet"
)

// FileSink is implemented on the Android side. PublishFile receives a
// temporary file path and returns a JSON object with path, name and error fields.
type FileSink interface {
	PublishFile(name string, srcPath string) string
}

type Bridge struct {
	localSocket     string
	configDir       string
	dataDir         string
	version         string
	defaultHostname string
	sink            FileSink
	node            tailnet.Node

	mu     sync.Mutex
	core   *daemon.Core
	cancel context.CancelFunc

	clipMu     sync.Mutex
	foreground bool
	writeQueue []string
}

func NewBridge(configDir, dataDir, version, defaultHostname string, sink FileSink) *Bridge {
	return &Bridge{
		configDir:       configDir,
		dataDir:         dataDir,
		version:         version,
		defaultHostname: defaultHostname,
		sink:            sink,
	}
}

func (b *Bridge) Start() error {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.core != nil {
		return nil
	}
	logsDir := filepath.Join(b.dataDir, "logs")
	if err := os.MkdirAll(logsDir, 0o700); err != nil {
		return fmt.Errorf("create logs dir: %w", err)
	}
	if err := os.Setenv("TS_LOGS_DIR", logsDir); err != nil {
		return fmt.Errorf("set TS_LOGS_DIR: %w", err)
	}
	socketPath := filepath.Join(b.dataDir, "taildots.sock")
	_ = os.Remove(socketPath)
	b.localSocket = socketPath
	paths := config.Paths{
		ConfigDir: b.configDir,
		DataDir:   b.dataDir,
		DBPath:    filepath.Join(b.dataDir, "taildots.db"),
		TSNetDir:  filepath.Join(b.dataDir, "tsnet"),
		Socket:    socketPath,
	}
	adapter := &clipboard.FuncAdapter{
		AdapterName: "android",
		Manual:      true,
		ReadFunc: func(ctx context.Context) (string, error) {
			return "", errors.New("android clipboard is read by the app while in foreground")
		},
		WriteFunc:   b.androidClipboardWrite,
		Unavailable: func() error { return nil },
	}
	var sink send.Sink
	if b.sink != nil {
		sink = sinkAdapter{sink: b.sink}
	} else {
		stageDir := filepath.Join(b.dataDir, "downloads")
		sink = send.LinuxSink{Dir: func() (string, error) { return stageDir, nil }}
	}
	core := daemon.NewCore(daemon.Options{
		Paths:              paths,
		Version:            b.version,
		Node:               b.node,
		Sink:               sink,
		ClipboardAdapter:   adapter,
		TransfersDir:       filepath.Join(b.dataDir, "transfers"),
		DefaultHostname:    b.defaultHostname,
		DisableLocalSocket: false,
		Port:               protocol.PeerPort,
	})
	ctx, cancel := context.WithCancel(context.Background())
	if err := core.Start(ctx); err != nil {
		cancel()
		return err
	}
	b.core = core
	b.cancel = cancel
	core.SetNotifyOnApply(false)
	return nil
}

func (b *Bridge) Stop() error {
	b.mu.Lock()
	core := b.core
	cancel := b.cancel
	b.core = nil
	b.cancel = nil
	b.mu.Unlock()
	if cancel != nil {
		cancel()
	}
	if core != nil {
		return core.Stop()
	}
	return nil
}

type sinkAdapter struct {
	sink FileSink
}

func (s sinkAdapter) Publish(ctx context.Context, name, srcPath string) (string, string, error) {
	raw := s.sink.PublishFile(name, srcPath)
	var res struct {
		Path  string `json:"path"`
		Name  string `json:"name"`
		Error string `json:"error"`
	}
	if err := json.Unmarshal([]byte(raw), &res); err != nil {
		return "", "", fmt.Errorf("android file sink returned invalid response: %w", err)
	}
	if res.Error != "" {
		if res.Error == protocol.CodeDiskFull {
			return "", "", &protocol.APIError{Code: protocol.CodeDiskFull, Message: "disk full", Status: 507}
		}
		return "", "", errors.New(res.Error)
	}
	if res.Path == "" {
		return "", "", errors.New("android file sink returned empty path")
	}
	return res.Path, res.Name, nil
}

func (b *Bridge) getCore() (*daemon.Core, error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.core == nil {
		return nil, errors.New("taildots core is not running")
	}
	return b.core, nil
}

func jsonString(v any) (string, error) {
	raw, err := json.Marshal(v)
	if err != nil {
		return "", err
	}
	return string(raw), nil
}

func (b *Bridge) StatusJSON() (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	st := core.Status(context.Background())
	return jsonString(st)
}

func (b *Bridge) TailscaleStatusJSON() (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 8*time.Second)
	defer cancel()
	st, err := core.TailscaleStatus(ctx)
	if err != nil {
		return "", err
	}
	return jsonString(st)
}

func (b *Bridge) TailscaleDNSConfigJSON() (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 8*time.Second)
	defer cancel()
	cfg, err := core.TailscaleDNSConfig(ctx)
	if err != nil {
		return "", err
	}
	return jsonString(cfg)
}

func (b *Bridge) TailscaleLoopbackJSON() (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	endpoint, err := core.TailscaleLoopback(ctx)
	if err != nil {
		return "", err
	}
	return jsonString(endpoint)
}

func (b *Bridge) SetTailscaleExitNode(nodeID string) error {
	core, err := b.getCore()
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	return core.SetTailscaleExitNode(ctx, nodeID)
}

func (b *Bridge) ClearTailscaleExitNode() error {
	core, err := b.getCore()
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	return core.ClearTailscaleExitNode(ctx)
}

func (b *Bridge) LoginJSON(authKey string) (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 45*time.Second)
	defer cancel()
	st, err := core.Login(ctx, authKey)
	if err != nil {
		return "", err
	}
	return jsonString(st)
}

func (b *Bridge) RenameJSON(name string) (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	st, err := core.Rename(ctx, name)
	if err != nil {
		return "", err
	}
	return jsonString(st)
}

func (b *Bridge) DevicesJSON(refresh bool) (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 8*time.Second)
	defer cancel()
	devices, err := core.ListDevices(ctx, refresh)
	if err != nil {
		return "", err
	}
	return jsonString(devices)
}

func (b *Bridge) PairJSON(target string) (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute+15*time.Second)
	defer cancel()
	dev, err := core.Pair(ctx, target)
	if err != nil {
		return "", err
	}
	return jsonString(dev)
}

func (b *Bridge) Unpair(target string) error {
	core, err := b.getCore()
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	return core.Unpair(ctx, target)
}

func (b *Bridge) GrantsJSON(target string) (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	ctx := context.Background()
	grants, err := core.GetGrants(ctx, target)
	if err != nil {
		return "", err
	}
	return jsonString(grants)
}

func (b *Bridge) SetGrantsJSON(target string, sendGrant, clipboardGrant, shellGrant bool) (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	ctx := context.Background()
	dev, err := core.SetGrants(ctx, target, protocol.Grants{Send: sendGrant, Clipboard: clipboardGrant, Shell: shellGrant})
	if err != nil {
		return "", err
	}
	return jsonString(dev)
}

func (b *Bridge) IncomingPairsJSON() (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	ctx := context.Background()
	list, err := core.IncomingPairs(ctx)
	if err != nil {
		return "", err
	}
	return jsonString(list)
}

func (b *Bridge) ApprovePairJSON(requestID string, sendGrant, clipboardGrant, shellGrant bool) (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	ctx := context.Background()
	dev, err := core.ApprovePair(ctx, requestID, protocol.Grants{Send: sendGrant, Clipboard: clipboardGrant, Shell: shellGrant})
	if err != nil {
		return "", err
	}
	return jsonString(dev)
}

func (b *Bridge) DenyPair(requestID string) error {
	core, err := b.getCore()
	if err != nil {
		return err
	}
	return core.DenyPair(context.Background(), requestID, "denied")
}

func parseTargets(raw string) ([]string, error) {
	var targets []string
	if err := json.Unmarshal([]byte(raw), &targets); err != nil {
		return nil, fmt.Errorf("invalid targets: %w", err)
	}
	return targets, nil
}

func (b *Bridge) SendTextJSON(targetsJSON, text string) (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	targets, err := parseTargets(targetsJSON)
	if err != nil {
		return "", err
	}
	ctx := context.Background()
	items, err := core.SendRequest(ctx, targets, []daemon.SendPayload{{Kind: protocol.KindText, Text: text}})
	if err != nil {
		return "", err
	}
	return jsonString(items)
}

func (b *Bridge) SendFileJSON(targetsJSON, path, name, mime string) (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	targets, err := parseTargets(targetsJSON)
	if err != nil {
		return "", err
	}
	ctx := context.Background()
	items, err := core.SendRequest(ctx, targets, []daemon.SendPayload{{Path: path, Name: name, MIME: mime}})
	if err != nil {
		return "", err
	}
	return jsonString(items)
}

func (b *Bridge) OutboxJSON() (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	items, err := core.Outbox(context.Background())
	if err != nil {
		return "", err
	}
	return jsonString(items)
}

func (b *Bridge) CancelOutbox(id string) error {
	core, err := b.getCore()
	if err != nil {
		return err
	}
	return core.CancelOutbox(context.Background(), id)
}

func (b *Bridge) RetryOutbox(id string) error {
	core, err := b.getCore()
	if err != nil {
		return err
	}
	return core.RetryOutbox(context.Background(), id)
}

func (b *Bridge) InboxJSON() (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	items, err := core.History(context.Background())
	if err != nil {
		return "", err
	}
	return jsonString(items)
}

func (b *Bridge) InboxShowJSON(id string) (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	item, err := core.ShowInbox(context.Background(), id)
	if err != nil {
		return "", err
	}
	return jsonString(item)
}

func (b *Bridge) InboxCopy(id string) error {
	core, err := b.getCore()
	if err != nil {
		return err
	}
	return core.CopyInbox(context.Background(), id)
}

func (b *Bridge) InboxDelete(id string) error {
	core, err := b.getCore()
	if err != nil {
		return err
	}
	return core.DeleteInbox(context.Background(), id)
}

func (b *Bridge) ClipboardJSON() (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	info, err := core.ClipboardState()
	if err != nil {
		return "", err
	}
	return jsonString(info)
}

func (b *Bridge) SetClipboardMaster(enabled bool) (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	if err := core.SetClipboardMaster(context.Background(), enabled); err != nil {
		return "", err
	}
	info, err := core.ClipboardState()
	if err != nil {
		return "", err
	}
	return jsonString(info)
}

func (b *Bridge) SetClipboardDevice(device string, enabled bool) (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	if err := core.SetClipboardDevice(context.Background(), device, enabled); err != nil {
		return "", err
	}
	info, err := core.ClipboardState()
	if err != nil {
		return "", err
	}
	return jsonString(info)
}

func (b *Bridge) androidClipboardWrite(ctx context.Context, text string) error {
	b.clipMu.Lock()
	defer b.clipMu.Unlock()
	if !b.foreground {
		return clipboard.ErrDeferred
	}
	b.writeQueue = append(b.writeQueue, text)
	return nil
}

func (b *Bridge) SetClipboardForeground(foreground bool) {
	b.clipMu.Lock()
	b.foreground = foreground
	b.clipMu.Unlock()
}

func (b *Bridge) TakeClipboardWrite() string {
	b.clipMu.Lock()
	defer b.clipMu.Unlock()
	if len(b.writeQueue) == 0 {
		return ""
	}
	next := b.writeQueue[0]
	b.writeQueue = b.writeQueue[1:]
	return next
}

func (b *Bridge) LocalClipboardChanged(text string) error {
	core, err := b.getCore()
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	return core.LocalClipboardChanged(ctx, text)
}

func (b *Bridge) PendingClipboardJSON() (string, error) {
	core, err := b.getCore()
	if err != nil {
		return "", err
	}
	text, sender := core.PendingClipboard()
	return jsonString(map[string]string{"text": text, "sender": sender})
}

func (b *Bridge) ClearPendingClipboard() {
	if core, err := b.getCore(); err == nil {
		core.ClearPendingClipboard()
	}
}

func (b *Bridge) shellEndpoint() (string, error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if b.core == nil || b.localSocket == "" {
		return "", fmt.Errorf("taildots core is not running")
	}
	return b.localSocket, nil
}

func (b *Bridge) shellCall(method string, params, out any) error {
	return b.shellCallTimeout(method, params, out, 10*time.Second)
}

func (b *Bridge) shellCallTimeout(method string, params, out any, timeout time.Duration) error {
	socket, err := b.shellEndpoint()
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	return daemon.CallLocal(ctx, socket, method, params, out)
}

func (b *Bridge) IncomingShellApprovalsJSON() (string, error) {
	var list []protocol.IncomingShellApproval
	if err := b.shellCall("shell_incoming", nil, &list); err != nil {
		return "", err
	}
	if list == nil {
		list = []protocol.IncomingShellApproval{}
	}
	return jsonString(list)
}

func (b *Bridge) ApproveShellJSON(requestID string, trust bool) (string, error) {
	var resp protocol.ShellApprovalResponse
	if err := b.shellCall("shell_approve", map[string]any{"request_id": requestID, "trust": trust}, &resp); err != nil {
		return "", err
	}
	return jsonString(resp)
}

func (b *Bridge) DenyShell(requestID string) error {
	return b.shellCall("shell_deny", map[string]string{"request_id": requestID}, nil)
}

func (b *Bridge) ShellSessionsJSON() (string, error) {
	var list []protocol.ShellSessionInfo
	if err := b.shellCall("shell_sessions", nil, &list); err != nil {
		return "", err
	}
	if list == nil {
		list = []protocol.ShellSessionInfo{}
	}
	return jsonString(list)
}

func (b *Bridge) CloseShellSession(sessionID string) error {
	return b.shellCall("shell_close", map[string]string{"session_id": sessionID}, nil)
}

func (b *Bridge) ShellClientSessionsJSON() (string, error) {
	var list []protocol.ShellClientSession
	if err := b.shellCall("shell_client_sessions", nil, &list); err != nil {
		return "", err
	}
	if list == nil {
		list = []protocol.ShellClientSession{}
	}
	return jsonString(list)
}

func (b *Bridge) OpenShellJSON(target, kind, cwd string, cols, rows int, argvJSON string) (string, error) {
	var argv []string
	if argvJSON != "" {
		if err := json.Unmarshal([]byte(argvJSON), &argv); err != nil {
			return "", fmt.Errorf("invalid argv: %w", err)
		}
	}
	var sess protocol.ShellClientSession
	if err := b.shellCall("shell_open", map[string]any{
		"target": target, "kind": kind, "cwd": cwd, "cols": cols, "rows": rows, "argv": argv,
	}, &sess); err != nil {
		return "", err
	}
	return jsonString(sess)
}

func (b *Bridge) AttachShellExistingJSON(target, sessionID string, cols, rows int) (string, error) {
	var sess protocol.ShellClientSession
	if err := b.shellCall("shell_attach_existing", map[string]any{
		"target": target, "session_id": sessionID, "cols": cols, "rows": rows,
	}, &sess); err != nil {
		return "", err
	}
	return jsonString(sess)
}

func (b *Bridge) ShellClientStatusJSON(localID string) (string, error) {
	var sess protocol.ShellClientSession
	if err := b.shellCall("shell_client_status", map[string]string{"local_id": localID}, &sess); err != nil {
		return "", err
	}
	return jsonString(sess)
}

func (b *Bridge) WaitShellApprovalJSON(localID string) (string, error) {
	var sess protocol.ShellClientSession
	if err := b.shellCallTimeout("shell_wait_approval", map[string]string{"local_id": localID}, &sess, protocol.ShellApprovalTTL+30*time.Second); err != nil {
		return "", err
	}
	return jsonString(sess)
}

func (b *Bridge) AttachShellJSON(localID string) (string, error) {
	var sess protocol.ShellClientSession
	if err := b.shellCall("shell_attach", map[string]string{"local_id": localID}, &sess); err != nil {
		return "", err
	}
	return jsonString(sess)
}

func (b *Bridge) ReadShellFrameJSON(localID string, waitMS int) (string, error) {
	var frame protocol.ShellFrame
	if err := b.shellCall("shell_read", map[string]any{"local_id": localID, "wait_ms": waitMS}, &frame); err != nil {
		return "", err
	}
	return jsonString(frame)
}

func (b *Bridge) WriteShell(localID string, kind int, base64Data string) error {
	return b.shellCall("shell_write", map[string]any{"local_id": localID, "kind": kind, "data": base64Data}, nil)
}

func (b *Bridge) ResizeShell(localID string, cols, rows int) error {
	return b.shellCall("shell_resize", map[string]any{"local_id": localID, "cols": cols, "rows": rows}, nil)
}

func (b *Bridge) DetachShell(localID string) error {
	return b.shellCall("shell_detach", map[string]string{"local_id": localID}, nil)
}

func (b *Bridge) CancelShell(localID string) error {
	return b.shellCall("shell_cancel", map[string]string{"local_id": localID}, nil)
}
