package daemon

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/http"
	"time"

	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/store"
)

type localRequest struct {
	Method string          `json:"method"`
	Params json.RawMessage `json:"params,omitempty"`
}

type localError struct {
	Code    string `json:"code"`
	Message string `json:"message"`
}

type localResponse struct {
	Result json.RawMessage `json:"result,omitempty"`
	Error  *localError     `json:"error,omitempty"`
}

var ErrDaemonUnavailable = errors.New("daemon unavailable")

type LocalError struct {
	Code    string
	Message string
}

func (e *LocalError) Error() string {
	if e.Message == "" {
		return e.Code
	}
	return e.Code + ": " + e.Message
}

func (c *Core) localHandler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/local", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			w.WriteHeader(http.StatusMethodNotAllowed)
			return
		}
		var req localRequest
		if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4<<20)).Decode(&req); err != nil {
			writeLocalError(w, "bad_request", "invalid request", http.StatusBadRequest)
			return
		}
		result, err := c.dispatch(r.Context(), req.Method, req.Params)
		w.Header().Set("Content-Type", "application/json")
		if err != nil {
			code, msg := localErrorFrom(err)
			_ = json.NewEncoder(w).Encode(localResponse{Error: &localError{Code: code, Message: msg}})
			return
		}
		raw, mErr := json.Marshal(result)
		if mErr != nil {
			_ = json.NewEncoder(w).Encode(localResponse{Error: &localError{Code: protocol.CodeInternal, Message: mErr.Error()}})
			return
		}
		_ = json.NewEncoder(w).Encode(localResponse{Result: raw})
	})
	return mux
}

func writeLocalError(w http.ResponseWriter, code, msg string, status int) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(localResponse{Error: &localError{Code: code, Message: msg}})
}

func localErrorFrom(err error) (string, string) {
	var ae *protocol.APIError
	if errors.As(err, &ae) {
		code := ae.Code
		if code == "" {
			code = protocol.CodeInternal
		}
		return code, ae.Message
	}
	if errors.Is(err, store.ErrNotFound) {
		return protocol.CodeNotFound, err.Error()
	}
	if errors.Is(err, context.DeadlineExceeded) {
		return "timeout", "operation timed out"
	}
	return protocol.CodeInternal, err.Error()
}

func decodeParams(raw json.RawMessage, out any) error {
	if len(raw) == 0 || string(raw) == "null" {
		return nil
	}
	return json.Unmarshal(raw, out)
}

func (c *Core) dispatch(ctx context.Context, method string, raw json.RawMessage) (any, error) {
	switch method {
	case "status":
		return c.Status(ctx), nil
	case "version":
		return map[string]string{"version": c.opts.Version}, nil
	case "login":
		var p struct {
			AuthKey string `json:"auth_key"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		return c.Login(ctx, p.AuthKey)
	case "rename":
		var p struct {
			Name string `json:"name"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		return c.Rename(ctx, p.Name)
	case "devices":
		var p struct {
			Refresh bool `json:"refresh"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		return c.ListDevices(ctx, p.Refresh)
	case "refresh":
		c.RefreshDevices(ctx)
		return c.ListDevices(ctx, false)
	case "pair":
		var p struct {
			Target string `json:"target"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		return c.Pair(ctx, p.Target)
	case "unpair":
		var p struct {
			Target string `json:"target"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		if err := c.Unpair(ctx, p.Target); err != nil {
			return nil, err
		}
		return map[string]string{"status": "ok"}, nil
	case "grants":
		var p struct {
			Target    string `json:"target"`
			Set       bool   `json:"set"`
			Send      bool   `json:"send"`
			Clipboard bool   `json:"clipboard"`
			Shell     bool   `json:"shell"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		if p.Set {
			return c.SetGrants(ctx, p.Target, protocol.Grants{Send: p.Send, Clipboard: p.Clipboard, Shell: p.Shell})
		}
		return c.GetGrants(ctx, p.Target)
	case "incoming_pairs":
		return c.IncomingPairs(ctx)
	case "approve_pair":
		var p struct {
			RequestID string          `json:"request_id"`
			Grants    protocol.Grants `json:"grants"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		return c.ApprovePair(ctx, p.RequestID, p.Grants)
	case "deny_pair":
		var p struct {
			RequestID string `json:"request_id"`
			Reason    string `json:"reason"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		if err := c.DenyPair(ctx, p.RequestID, p.Reason); err != nil {
			return nil, err
		}
		return map[string]string{"status": "ok"}, nil
	case "send":
		var p struct {
			Targets  []string      `json:"targets"`
			Payloads []SendPayload `json:"payloads"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		return c.SendRequest(ctx, p.Targets, p.Payloads)
	case "outbox":
		return c.Outbox(ctx)
	case "cancel_outbox":
		var p struct {
			ID string `json:"id"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		if err := c.CancelOutbox(ctx, p.ID); err != nil {
			return nil, err
		}
		return map[string]string{"status": "ok"}, nil
	case "retry_outbox":
		var p struct {
			ID string `json:"id"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		if err := c.RetryOutbox(ctx, p.ID); err != nil {
			return nil, err
		}
		return map[string]string{"status": "ok"}, nil
	case "inbox":
		return c.History(ctx)
	case "inbox_show":
		var p struct {
			ID string `json:"id"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		return c.ShowInbox(ctx, p.ID)
	case "inbox_copy":
		var p struct {
			ID string `json:"id"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		if err := c.CopyInbox(ctx, p.ID); err != nil {
			return nil, err
		}
		return map[string]string{"status": "ok"}, nil
	case "inbox_delete":
		var p struct {
			ID string `json:"id"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		if err := c.DeleteInbox(ctx, p.ID); err != nil {
			return nil, err
		}
		return map[string]string{"status": "ok"}, nil
	case "clipboard_status":
		return c.ClipboardState()
	case "clipboard_set_master":
		var p struct {
			Enabled bool `json:"enabled"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		if err := c.SetClipboardMaster(ctx, p.Enabled); err != nil {
			return nil, err
		}
		return c.ClipboardState()
	case "clipboard_set_device":
		var p struct {
			Device  string `json:"device"`
			Enabled bool   `json:"enabled"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		if err := c.SetClipboardDevice(ctx, p.Device, p.Enabled); err != nil {
			return nil, err
		}
		return c.ClipboardState()
	case "clipboard_run_once":
		c.clipboard.PollOnce(ctx, time.Now())
		_ = c.clipboard.FlushPending(ctx, time.Now().Add(c.clipboard.Debounce))
		return c.ClipboardState()
	case "shell_incoming":
		return c.IncomingShellApprovals()
	case "shell_approve":
		var p struct {
			ID    string `json:"request_id"`
			Trust bool   `json:"trust"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		return c.ApproveShell(ctx, p.ID, p.Trust)
	case "shell_deny":
		var p struct {
			ID string `json:"request_id"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		if err := c.DenyShell(ctx, p.ID); err != nil {
			return nil, err
		}
		return map[string]string{"status": "ok"}, nil
	case "shell_sessions":
		return c.ShellSessions()
	case "shell_close":
		var p struct {
			ID string `json:"session_id"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		if err := c.CloseShellSession(ctx, p.ID); err != nil {
			return nil, err
		}
		return map[string]string{"status": "ok"}, nil
	case "shell_client_sessions":
		return c.shellClient.List(), nil
	case "shell_open":
		var p struct {
			Target string   `json:"target"`
			Kind   string   `json:"kind"`
			Cwd    string   `json:"cwd"`
			Cols   int      `json:"cols"`
			Rows   int      `json:"rows"`
			Argv   []string `json:"argv"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		return c.OpenShell(ctx, p.Target, p.Kind, p.Cwd, p.Cols, p.Rows, p.Argv)
	case "shell_attach_existing":
		var p struct {
			Target    string `json:"target"`
			SessionID string `json:"session_id"`
			Cols      int    `json:"cols"`
			Rows      int    `json:"rows"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		return c.AttachShellExisting(ctx, p.Target, p.SessionID, p.Cols, p.Rows)
	case "shell_client_status":
		var p struct {
			LocalID string `json:"local_id"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		return c.ShellClientStatus(ctx, p.LocalID)
	case "shell_wait_approval":
		var p struct {
			LocalID string `json:"local_id"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		return c.WaitShellApproval(ctx, p.LocalID)
	case "shell_attach":
		var p struct {
			LocalID string `json:"local_id"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		return c.AttachShell(ctx, p.LocalID)
	case "shell_read":
		var p struct {
			LocalID string `json:"local_id"`
			WaitMS  int    `json:"wait_ms"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		return c.ReadShellFrame(ctx, p.LocalID, time.Duration(p.WaitMS)*time.Millisecond)
	case "shell_write":
		var p struct {
			LocalID string `json:"local_id"`
			Kind    int    `json:"kind"`
			Data    string `json:"data"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		data, err := base64.StdEncoding.DecodeString(p.Data)
		if err != nil {
			return nil, badParam(err)
		}
		if p.Kind < 0 || p.Kind > 255 {
			return nil, badParam(errors.New("kind out of range"))
		}
		if err := c.WriteShell(p.LocalID, byte(p.Kind), data); err != nil {
			return nil, err
		}
		return map[string]string{"status": "ok"}, nil
	case "shell_resize":
		var p struct {
			LocalID string `json:"local_id"`
			Cols    int    `json:"cols"`
			Rows    int    `json:"rows"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		if err := c.ResizeShell(p.LocalID, p.Cols, p.Rows); err != nil {
			return nil, err
		}
		return map[string]string{"status": "ok"}, nil
	case "shell_detach":
		var p struct {
			LocalID string `json:"local_id"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		if err := c.DetachShell(p.LocalID); err != nil {
			return nil, err
		}
		return map[string]string{"status": "ok"}, nil
	case "shell_cancel":
		var p struct {
			LocalID string `json:"local_id"`
		}
		if err := decodeParams(raw, &p); err != nil {
			return nil, badParam(err)
		}
		if err := c.CancelShell(p.LocalID); err != nil {
			return nil, err
		}
		return map[string]string{"status": "ok"}, nil
	default:
		return nil, &LocalError{Code: "unknown_method", Message: "unknown method: " + method}
	}
}

func badParam(err error) error {
	return &protocol.APIError{Code: protocol.CodeBadRequest, Message: "invalid params: " + err.Error(), Status: http.StatusBadRequest}
}

func CallLocal(ctx context.Context, socket, method string, params, out any) error {
	var rawParams json.RawMessage
	if params != nil {
		raw, err := json.Marshal(params)
		if err != nil {
			return err
		}
		rawParams = raw
	}
	body, err := json.Marshal(localRequest{Method: method, Params: rawParams})
	if err != nil {
		return err
	}
	tr := &http.Transport{
		DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			return (&net.Dialer{Timeout: 2 * time.Second}).DialContext(ctx, "unix", socket)
		},
	}
	client := &http.Client{Transport: tr}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, "http://unix/local", bytes.NewReader(body))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/json")
	resp, err := client.Do(req)
	if err != nil {
		return fmt.Errorf("%w: %v", ErrDaemonUnavailable, err)
	}
	defer resp.Body.Close()
	var env localResponse
	if err := json.NewDecoder(http.MaxBytesReader(nil, resp.Body, 32<<20)).Decode(&env); err != nil {
		return fmt.Errorf("invalid daemon response: %w", err)
	}
	if env.Error != nil {
		return &LocalError{Code: env.Error.Code, Message: env.Error.Message}
	}
	if out != nil && len(env.Result) > 0 {
		if err := json.Unmarshal(env.Result, out); err != nil {
			return err
		}
	}
	return nil
}

func (c *Core) Pair(ctx context.Context, target string) (protocol.Device, error) {
	dev, err := c.resolveTarget(target)
	if err != nil {
		return protocol.Device{}, err
	}
	return c.pair.Initiate(ctx, dev)
}

func (c *Core) Unpair(ctx context.Context, target string) error {
	dev, err := c.resolveTarget(target)
	if err != nil {
		return err
	}
	return c.pair.Unpair(ctx, dev.NodeID)
}

func (c *Core) GetGrants(ctx context.Context, target string) (protocol.Grants, error) {
	dev, err := c.resolveTarget(target)
	if err != nil {
		return protocol.Grants{}, err
	}
	return dev.Grants, nil
}

func (c *Core) SetGrants(ctx context.Context, target string, grants protocol.Grants) (protocol.Device, error) {
	dev, err := c.resolveTarget(target)
	if err != nil {
		return protocol.Device{}, err
	}
	return c.pair.SetGrants(ctx, dev.NodeID, grants)
}

func (c *Core) IncomingPairs(ctx context.Context) ([]protocol.IncomingPairPrompt, error) {
	list, err := c.pair.ListIncoming(ctx)
	if err != nil {
		return nil, err
	}
	if list == nil {
		list = []protocol.IncomingPairPrompt{}
	}
	return list, nil
}

func (c *Core) ApprovePair(ctx context.Context, requestID string, grants protocol.Grants) (protocol.Device, error) {
	return c.pair.Approve(ctx, requestID, grants)
}

func (c *Core) DenyPair(ctx context.Context, requestID, reason string) error {
	return c.pair.Deny(ctx, requestID, reason)
}

func (c *Core) Outbox(ctx context.Context) ([]protocol.OutboxItem, error) {
	return c.send.ListOutbox()
}

func (c *Core) CancelOutbox(ctx context.Context, id string) error {
	return c.send.Cancel(ctx, id)
}

func (c *Core) RetryOutbox(ctx context.Context, id string) error {
	return c.send.Retry(ctx, id)
}

func (c *Core) History(ctx context.Context) ([]protocol.InboxItem, error) {
	items, err := c.listInbox()
	if err != nil {
		return nil, err
	}
	if items == nil {
		items = []protocol.InboxItem{}
	}
	return items, nil
}

func (c *Core) ShowInbox(ctx context.Context, id string) (protocol.InboxItem, error) {
	return c.getInboxItem(id)
}

func (c *Core) DeleteInbox(ctx context.Context, id string) error {
	return c.deleteInboxItem(id)
}

func (c *Core) CopyInbox(ctx context.Context, id string) error {
	return c.copyInboxItem(ctx, id)
}

func (c *Core) ClipboardState() (ClipboardInfo, error) {
	return c.ClipboardInfo()
}

func (c *Core) SetClipboardMaster(ctx context.Context, enabled bool) error {
	return c.clipboard.SetMaster(enabled)
}

func (c *Core) SetClipboardDevice(ctx context.Context, device string, enabled bool) error {
	dev, err := c.resolveTarget(device)
	if err != nil {
		return err
	}
	if !dev.Paired {
		return &protocol.APIError{Code: protocol.CodeBadRequest, Message: "device is not paired", Status: http.StatusBadRequest}
	}
	return c.clipboard.SetDeviceEnabled(dev.NodeID, enabled)
}

func (c *Core) SetNotifyOnApply(v bool) { c.clipboard.SetNotifyOnApply(v) }

func (c *Core) LocalClipboardChanged(ctx context.Context, text string) error {
	return c.clipboard.OnLocalClipboard(ctx, text)
}

func (c *Core) PendingClipboard() (text, sender string) {
	return c.clipboard.PendingClipboard()
}

func (c *Core) ClearPendingClipboard() {
	c.clipboard.ClearPendingClipboard()
}
