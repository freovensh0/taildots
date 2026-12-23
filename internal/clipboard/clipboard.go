package clipboard

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"net/http"
	"sync"
	"time"

	"github.com/freovensh0/taildots/internal/notify"
	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/store"
	"github.com/freovensh0/taildots/internal/tailnet"
)

const (
	masterSetting = "clipboard.master"
	devicePrefix  = "clipboard.device."
)

type appliedState struct {
	hash    string
	origin  string
	sentAt  time.Time
	seq     int64
	applied bool
}

type Manager struct {
	store       *store.Store
	node        tailnet.Node
	adapter     Adapter
	notifier    notify.Notifier
	notifyApply bool

	PollInterval time.Duration
	Debounce     time.Duration

	mu               sync.Mutex
	lastApplied      appliedState
	lastObservedHash string
	pendingText      string
	pendingHash      string
	pendingSince     time.Time
	localSeq         int64
	lastSync         time.Time
	lastError        string
	toolError        string
	pendingClipboard string
	pendingSender    string
	OnDeferred       func(text, senderName string)
	manualInput      bool
}

func NewManager(st *store.Store, node tailnet.Node, adapter Adapter, n notify.Notifier) *Manager {
	if n == nil {
		n = notify.NoopNotifier{}
	}
	if adapter == nil {
		adapter = DetectLinuxAdapter()
	}
	return &Manager{
		store:        st,
		node:         node,
		adapter:      adapter,
		notifier:     n,
		notifyApply:  true,
		PollInterval: 500 * time.Millisecond,
		Debounce:     250 * time.Millisecond,
	}
}

func (m *Manager) SetNotifyOnApply(v bool) { m.notifyApply = v }

func (m *Manager) SetManualInput(v bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.manualInput = v
}

func (m *Manager) MasterEnabled() bool {
	return m.store.GetBoolSetting(masterSetting, false)
}

func (m *Manager) SetMaster(enabled bool) error {
	if err := m.store.SetBoolSetting(masterSetting, enabled); err != nil {
		return err
	}
	m.mu.Lock()
	if !enabled {
		m.pendingText = ""
		m.pendingHash = ""
	}
	m.mu.Unlock()
	return nil
}

func (m *Manager) DeviceEnabled(nodeID string) bool {
	return m.store.GetBoolSetting(devicePrefix+nodeID, false)
}

func (m *Manager) SetDeviceEnabled(nodeID string, enabled bool) error {
	if nodeID == "" {
		return &protocol.APIError{Code: protocol.CodeBadRequest, Message: "device id required", Status: http.StatusBadRequest}
	}
	if _, err := m.store.GetDevice(nodeID); err != nil {
		return &protocol.APIError{Code: protocol.CodeNotFound, Message: "device not found", Status: http.StatusNotFound}
	}
	return m.store.SetBoolSetting(devicePrefix+nodeID, enabled)
}

func (m *Manager) DeviceToggles() (map[string]bool, error) {
	devices, err := m.store.ListDevices()
	if err != nil {
		return nil, err
	}
	out := make(map[string]bool, len(devices))
	for _, d := range devices {
		if d.Paired {
			out[d.NodeID] = m.DeviceEnabled(d.NodeID)
		}
	}
	return out, nil
}

func (m *Manager) localDeviceID() string {
	id, _, _ := m.store.GetSetting("device_id")
	return id
}

func hashText(s string) string {
	sum := sha256.Sum256([]byte(s))
	return hex.EncodeToString(sum[:])
}

func (m *Manager) Status() protocol.ClipboardStatus {
	m.mu.Lock()
	defer m.mu.Unlock()
	st := protocol.ClipboardStatus{
		MasterEnabled: m.MasterEnabled(),
		Tool:          m.adapter.Name(),
		LastError:     m.lastError,
	}
	if m.toolError != "" {
		st.ToolError = m.toolError
	} else if uerr := m.adapter.UnavailableError(); uerr != nil {
		st.ToolError = uerr.Error()
	}
	if !m.lastSync.IsZero() {
		st.LastSyncUnix = m.lastSync.Unix()
	}
	return st
}

func (m *Manager) setToolError(err error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if err == nil {
		if m.toolError != "" && m.lastError == m.toolError {
			m.lastError = ""
		}
		m.toolError = ""
		return
	}
	m.toolError = err.Error()
}

// Receive applies a remote clipboard payload from a paired sender.
func (m *Manager) Receive(ctx context.Context, sender protocol.Device, payload protocol.ClipboardPayload) error {
	if len(payload.Text) > protocol.MaxTextBytes {
		return &protocol.APIError{Code: protocol.CodeTooLarge, Message: "clipboard text exceeds 1 MB", Status: http.StatusRequestEntityTooLarge}
	}
	if payload.Text == "" {
		return nil
	}
	if !sender.Paired {
		return &protocol.APIError{Code: protocol.CodeForbidden, Message: "device is not paired", Status: http.StatusForbidden}
	}
	if !sender.Grants.Clipboard {
		return &protocol.APIError{Code: protocol.CodeForbidden, Message: "clipboard grant is off", Status: http.StatusForbidden}
	}
	if !m.MasterEnabled() {
		return &protocol.APIError{Code: protocol.CodeForbidden, Message: "clipboard sync is off", Status: http.StatusForbidden}
	}
	if !m.DeviceEnabled(sender.NodeID) {
		return &protocol.APIError{Code: protocol.CodeForbidden, Message: "clipboard sync for this device is off", Status: http.StatusForbidden}
	}
	actualHash := hashText(payload.Text)
	if payload.Hash == "" {
		payload.Hash = actualHash
	} else if payload.Hash != actualHash {
		return &protocol.APIError{Code: protocol.CodeBadRequest, Message: "clipboard hash mismatch", Status: http.StatusBadRequest}
	}
	if payload.OriginDeviceID == "" {
		payload.OriginDeviceID = sender.NodeID
	}
	if local := m.localDeviceID(); local != "" && payload.OriginDeviceID == local {
		return nil
	}
	if !payload.SentAt.IsZero() {
		// tolerate small future skew. Ordering uses sent_at then origin.
		if payload.SentAt.After(time.Now().Add(5 * time.Minute)) {
			payload.SentAt = time.Now()
		}
	}
	now := time.Now()
	m.mu.Lock()
	cur := m.lastApplied
	if cur.applied {
		if payload.OriginDeviceID == cur.origin && payload.Hash == cur.hash {
			m.mu.Unlock()
			return nil
		}
		if payload.SentAt.Before(cur.sentAt) || (payload.SentAt.Equal(cur.sentAt) && payload.OriginDeviceID < cur.origin) {
			m.mu.Unlock()
			return nil
		}
	}
	m.mu.Unlock()
	writeCtx, cancel := context.WithTimeout(ctx, 3*time.Second)
	err := m.adapter.Write(writeCtx, payload.Text)
	cancel()
	if errors.Is(err, ErrDeferred) {
		m.mu.Lock()
		m.pendingClipboard = payload.Text
		m.pendingSender = sender.Name
		cb := m.OnDeferred
		m.mu.Unlock()
		if cb != nil {
			cb(payload.Text, sender.Name)
		}
		return nil
	}
	if err != nil {
		m.mu.Lock()
		m.lastError = err.Error()
		m.mu.Unlock()
		return &protocol.APIError{Code: protocol.CodeInternal, Message: err.Error(), Status: http.StatusInternalServerError}
	}
	m.mu.Lock()
	m.lastApplied = appliedState{hash: payload.Hash, origin: payload.OriginDeviceID, sentAt: payload.SentAt, seq: payload.Seq, applied: true}
	m.lastObservedHash = payload.Hash
	m.pendingText = ""
	m.pendingHash = ""
	m.pendingClipboard = ""
	m.pendingSender = ""
	m.lastSync = now
	m.lastError = ""
	m.toolError = ""
	m.mu.Unlock()
	if m.notifyApply {
		_ = m.notifier.Notify("taildots", "Clipboard updated from "+sender.Name)
	}
	return nil
}

func (m *Manager) PendingClipboard() (text, sender string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.pendingClipboard, m.pendingSender
}

func (m *Manager) ClearPendingClipboard() {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.pendingClipboard = ""
	m.pendingSender = ""
}

// OnLocalClipboard is used by the Android adapter when the app is in the foreground.
func (m *Manager) OnLocalClipboard(ctx context.Context, text string) error {
	if text == "" {
		return nil
	}
	if len(text) > protocol.MaxTextBytes {
		return &protocol.APIError{Code: protocol.CodeTooLarge, Message: "clipboard text exceeds 1 MB", Status: http.StatusRequestEntityTooLarge}
	}
	m.mu.Lock()
	m.pendingText = text
	m.pendingHash = hashText(text)
	m.pendingSince = time.Now().Add(-m.Debounce)
	m.lastObservedHash = ""
	m.mu.Unlock()
	return m.FlushPending(ctx, time.Now())
}

// PollOnce reads the local clipboard and records a pending change.
func (m *Manager) PollOnce(ctx context.Context, now time.Time) {
	if !m.MasterEnabled() {
		return
	}
	readCtx, cancel := context.WithTimeout(ctx, 2*time.Second)
	text, err := m.adapter.Read(readCtx)
	cancel()
	if err != nil {
		m.setToolError(err)
		m.mu.Lock()
		m.lastError = err.Error()
		m.mu.Unlock()
		return
	}
	m.setToolError(nil)
	if text == "" {
		return
	}
	if len(text) > protocol.MaxTextBytes {
		m.mu.Lock()
		m.lastError = "clipboard text exceeds 1 MB"
		m.mu.Unlock()
		return
	}
	h := hashText(text)
	m.mu.Lock()
	defer m.mu.Unlock()
	if h == m.lastObservedHash {
		return
	}
	m.lastObservedHash = h
	if m.lastApplied.applied && h == m.lastApplied.hash {
		return
	}
	m.pendingText = text
	m.pendingHash = h
	m.pendingSince = now
}

// FlushPending broadcasts the pending local clipboard after the debounce window.
func (m *Manager) FlushPending(ctx context.Context, now time.Time) error {
	if !m.MasterEnabled() {
		return nil
	}
	m.mu.Lock()
	if m.pendingText == "" || now.Sub(m.pendingSince) < m.Debounce {
		m.mu.Unlock()
		return nil
	}
	if len(m.pendingText) > protocol.MaxTextBytes {
		m.pendingText = ""
		m.pendingHash = ""
		m.mu.Unlock()
		return nil
	}
	if m.lastApplied.applied && m.pendingHash == m.lastApplied.hash {
		m.pendingText = ""
		m.pendingHash = ""
		m.mu.Unlock()
		return nil
	}
	text := m.pendingText
	h := m.pendingHash
	m.pendingText = ""
	m.pendingHash = ""
	m.localSeq++
	seq := m.localSeq
	origin := m.localDeviceID()
	if origin == "" {
		origin = "local"
	}
	m.lastApplied = appliedState{hash: h, origin: origin, sentAt: now, seq: seq, applied: true}
	m.mu.Unlock()

	devices, err := m.store.ListDevices()
	if err != nil {
		return err
	}
	payload := protocol.ClipboardPayload{
		Text:           text,
		Hash:           h,
		OriginDeviceID: origin,
		Seq:            seq,
		SentAt:         now,
	}
	var firstErr error
	for _, d := range devices {
		if !d.Paired {
			continue
		}
		if !m.DeviceEnabled(d.NodeID) {
			continue
		}
		_, token, err := m.store.GetDeviceTokens(d.NodeID)
		if err != nil || token == "" {
			continue
		}
		client := protocol.NewPeerClient(m.node, d.NodeID)
		callCtx, cancel := context.WithTimeout(ctx, 2*time.Second)
		err = protocol.DoJSON(callCtx, client, http.MethodPost, "http://peer/v1/clipboard", token, payload, nil)
		cancel()
		if err != nil {
			var ae *protocol.APIError
			if errors.As(err, &ae) && ae.Code == protocol.CodeForbidden {
				// Receiver is not allowing sync from this device. Clear pending sync.
				m.mu.Lock()
				m.lastError = "clipboard sync denied by " + d.Name
				m.mu.Unlock()
			} else if firstErr == nil {
				firstErr = err
			}
		}
	}
	if firstErr != nil {
		m.mu.Lock()
		m.lastError = firstErr.Error()
		m.mu.Unlock()
		return nil
	}
	m.mu.Lock()
	m.lastSync = now
	m.mu.Unlock()
	return nil
}

func (m *Manager) CopyTextToLocal(ctx context.Context, text string) error {
	writeCtx, cancel := context.WithTimeout(ctx, 3*time.Second)
	defer cancel()
	return m.adapter.Write(writeCtx, text)
}

func (m *Manager) Run(ctx context.Context) {
	if m.manualInput {
		return
	}
	pollTicker := time.NewTicker(m.PollInterval)
	defer pollTicker.Stop()
	debounceTicker := time.NewTicker(50 * time.Millisecond)
	defer debounceTicker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case now := <-pollTicker.C:
			m.PollOnce(ctx, now)
		case now := <-debounceTicker.C:
			_ = m.FlushPending(ctx, now)
		}
	}
}

func (m *Manager) Enabled() bool {
	return m.MasterEnabled()
}
