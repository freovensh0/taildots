package shell

import (
	"crypto/subtle"
	"errors"
	"net/http"
	"os"
	"path/filepath"
	"sync"
	"time"

	"github.com/freovensh0/taildots/internal/notify"
	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/store"
)

type Manager struct {
	store  *store.Store
	notify notify.Notifier

	shellPath string
	homeDir   string

	mu         sync.Mutex
	approvals  map[string]*approval
	sessions   map[string]*Session
	closed     bool
	stopReaper chan struct{}
	reapOnce   sync.Once
}

type approval struct {
	record      protocol.ShellApprovalRecord
	cwd         string
	argv        []string
	cols        int
	rows        int
	token       string
	tokenIssued bool
}

func NewManager(st *store.Store, n notify.Notifier) *Manager {
	if n == nil {
		n = notify.NoopNotifier{}
	}
	shellPath := os.Getenv("SHELL")
	if shellPath == "" {
		shellPath = "/bin/sh"
	}
	if _, err := os.Stat(shellPath); err != nil {
		shellPath = "/bin/sh"
	}
	home, _ := os.UserHomeDir()
	if home == "" {
		home = "/"
	}
	m := &Manager{
		store:      st,
		notify:     n,
		shellPath:  shellPath,
		homeDir:    home,
		approvals:  map[string]*approval{},
		sessions:   map[string]*Session{},
		stopReaper: make(chan struct{}),
	}
	_ = st.ExpireShellApprovals(time.Now())
	go m.reaperLoop()
	return m
}

func (m *Manager) SetPaths(shellPath, homeDir string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if shellPath != "" {
		if _, err := os.Stat(shellPath); err == nil {
			m.shellPath = shellPath
		}
	}
	if homeDir != "" {
		m.homeDir = homeDir
	}
}

func (m *Manager) reaperLoop() {
	ticker := time.NewTicker(10 * time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-m.stopReaper:
			return
		case <-ticker.C:
			m.Reap(time.Now())
		}
	}
}

func (m *Manager) Close() {
	m.mu.Lock()
	if m.closed {
		m.mu.Unlock()
		return
	}
	m.closed = true
	sessions := make([]*Session, 0, len(m.sessions))
	for _, s := range m.sessions {
		sessions = append(sessions, s)
	}
	m.sessions = map[string]*Session{}
	m.mu.Unlock()
	m.reapOnce.Do(func() { close(m.stopReaper) })
	for _, s := range sessions {
		s.terminate()
	}
	_ = m.store.ExpireShellApprovals(time.Now())
}

func (m *Manager) Reap(now time.Time) {
	_ = m.store.ExpireShellApprovals(now)
	m.mu.Lock()
	var stale []*Session
	for id, s := range m.sessions {
		if s.Kind == protocol.ShellKindSession && s.isDetachedIdle(now) {
			stale = append(stale, s)
			delete(m.sessions, id)
		}
	}
	m.mu.Unlock()
	for _, s := range stale {
		s.terminate()
	}
}

func (m *Manager) shellGrant(dev protocol.Device) error {
	if !dev.Paired {
		return &protocol.APIError{Code: protocol.CodeForbidden, Message: "device is not paired", Status: http.StatusForbidden}
	}
	if !dev.Grants.Shell {
		return &protocol.APIError{Code: protocol.CodeForbidden, Message: "shell grant is off", Status: http.StatusForbidden}
	}
	return nil
}

func (m *Manager) resolveCwd(requested string) (string, error) {
	if requested == "" {
		return m.homeDir, nil
	}
	if !filepath.IsAbs(requested) {
		return "", &protocol.APIError{Code: protocol.CodeBadRequest, Message: "cwd must be an absolute path", Status: http.StatusBadRequest}
	}
	info, err := os.Stat(requested)
	if err != nil || !info.IsDir() {
		return "", &protocol.APIError{Code: protocol.CodeBadRequest, Message: "cwd is not an existing directory", Status: http.StatusBadRequest}
	}
	return requested, nil
}

func clampSize(cols, rows int) (int, int) {
	if cols == 0 {
		cols = protocol.ShellDefaultCols
	}
	if rows == 0 {
		rows = protocol.ShellDefaultRows
	}
	if cols < protocol.ShellClampColsMin {
		cols = protocol.ShellClampColsMin
	}
	if cols > protocol.ShellClampColsMax {
		cols = protocol.ShellClampColsMax
	}
	if rows < protocol.ShellClampRowsMin {
		rows = protocol.ShellClampRowsMin
	}
	if rows > protocol.ShellClampRowsMax {
		rows = protocol.ShellClampRowsMax
	}
	return cols, rows
}

// Request creates a shell approval for a paired peer, or immediately starts a
// session when the peer has unexpired trust.
func (m *Manager) Request(dev protocol.Device, payload protocol.ShellRequestPayload) (protocol.ShellApprovalResponse, error) {
	if err := m.shellGrant(dev); err != nil {
		return protocol.ShellApprovalResponse{}, err
	}
	if payload.Kind != protocol.ShellKindSession && payload.Kind != protocol.ShellKindExec {
		return protocol.ShellApprovalResponse{}, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "kind must be session or exec", Status: http.StatusBadRequest}
	}
	if payload.Kind == protocol.ShellKindExec && len(payload.Argv) == 0 {
		return protocol.ShellApprovalResponse{}, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "argv is required for exec", Status: http.StatusBadRequest}
	}
	cwd, err := m.resolveCwd(payload.Cwd)
	if err != nil {
		return protocol.ShellApprovalResponse{}, err
	}
	cols, rows := clampSize(payload.Cols, payload.Rows)
	now := time.Now()
	_ = m.store.ExpireShellApprovals(now)
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.closed {
		return protocol.ShellApprovalResponse{}, &protocol.APIError{Code: protocol.CodeInternal, Message: "shell manager closed", Status: http.StatusServiceUnavailable}
	}
	if len(m.sessions) >= protocol.MaxShellSessions {
		return protocol.ShellApprovalResponse{}, &protocol.APIError{Code: protocol.CodeBusy, Message: "too many active shell sessions", Status: http.StatusTooManyRequests}
	}
	pending, err := m.store.ListShellApprovals(protocol.ShellStatusPending)
	if err != nil {
		return protocol.ShellApprovalResponse{}, err
	}
	if len(pending) >= protocol.MaxShellApprovals {
		return protocol.ShellApprovalResponse{}, &protocol.APIError{Code: protocol.CodeBusy, Message: "too many pending shell approvals", Status: http.StatusTooManyRequests}
	}
	id, err := protocol.RandomID()
	if err != nil {
		return protocol.ShellApprovalResponse{}, err
	}
	base := protocol.ShellApprovalRecord{
		ID:        id,
		NodeID:    dev.NodeID,
		Name:      dev.Name,
		Kind:      payload.Kind,
		Status:    protocol.ShellStatusPending,
		CreatedAt: now,
		ExpiresAt: now.Add(protocol.ShellApprovalTTL),
	}
	rec := base
	if until, trusted, err := m.store.GetShellTrust(dev.NodeID, now); err == nil && trusted {
		rec.Status = protocol.ShellStatusApproved
		rec.ExpiresAt = until
	}
	if err := m.store.CreateShellApproval(rec, cwd, payload.Argv, cols, rows); err != nil {
		return protocol.ShellApprovalResponse{}, err
	}
	if rec.Status == protocol.ShellStatusApproved {
		m.approvals[id] = &approval{record: base, cwd: cwd, argv: payload.Argv, cols: cols, rows: rows}
		m.approvals[id].record.Status = protocol.ShellStatusApproved
		resp, err := m.startLocked(m.approvals[id])
		if err != nil {
			_ = m.store.BridgeShellApproval(id, protocol.ShellStatusFailed, "", "")
			m.approvals[id].record.Status = protocol.ShellStatusFailed
			return protocol.ShellApprovalResponse{ApprovalID: id, Status: protocol.ShellStatusFailed, Error: err.Error()}, nil
		}
		return resp, nil
	}
	if m.notify != nil {
		_ = m.notify.Notify("taildots shell request", dev.Name+" requests shell access")
	}
	return protocol.ShellApprovalResponse{ApprovalID: id, Status: protocol.ShellStatusPending, ExpiresAt: base.ExpiresAt}, nil
}

func (m *Manager) ListIncoming(now time.Time) ([]protocol.IncomingShellApproval, error) {
	_ = m.store.ExpireShellApprovals(now)
	list, err := m.store.ListShellApprovals(protocol.ShellStatusPending)
	if err != nil {
		return nil, err
	}
	out := make([]protocol.IncomingShellApproval, 0, len(list))
	for _, a := range list {
		if a.ExpiresAt.After(now) {
			out = append(out, a)
		}
	}
	return out, nil
}

func (m *Manager) Approve(id string, trust bool) (protocol.ShellApprovalResponse, error) {
	now := time.Now()
	m.mu.Lock()
	defer m.mu.Unlock()
	rec, cwd, argv, cols, rows, err := m.store.GetShellApprovalRequest(id)
	if err != nil {
		if errors.Is(err, store.ErrNotFound) {
			return protocol.ShellApprovalResponse{}, &protocol.APIError{Code: protocol.CodeNotFound, Message: "approval not found", Status: http.StatusNotFound}
		}
		return protocol.ShellApprovalResponse{}, err
	}
	if rec.Status == protocol.ShellStatusExpired || (rec.Status == protocol.ShellStatusPending && now.After(rec.ExpiresAt)) {
		_ = m.store.SetShellApprovalStatus(id, protocol.ShellStatusExpired)
		return protocol.ShellApprovalResponse{}, &protocol.APIError{Code: protocol.CodeExpired, Message: "approval expired", Status: http.StatusGone}
	}
	if rec.Status != protocol.ShellStatusPending {
		status := http.StatusConflict
		code := protocol.CodeConflict
		switch rec.Status {
		case protocol.ShellStatusDenied, protocol.ShellStatusCancelled:
			status = http.StatusForbidden
			code = protocol.CodeDenied
		case protocol.ShellStatusExpired:
			status = http.StatusGone
			code = protocol.CodeExpired
		case protocol.ShellStatusFailed:
			status = http.StatusConflict
		}
		return protocol.ShellApprovalResponse{}, &protocol.APIError{Code: code, Message: "approval is " + rec.Status, Status: status}
	}
	if len(m.sessions) >= protocol.MaxShellSessions {
		return protocol.ShellApprovalResponse{}, &protocol.APIError{Code: protocol.CodeBusy, Message: "too many active shell sessions", Status: http.StatusTooManyRequests}
	}
	if trust {
		_ = m.store.SetShellTrust(rec.NodeID, now.Add(protocol.ShellTrustDuration))
	}
	m.approvals[id] = &approval{record: rec, cwd: cwd, argv: argv, cols: cols, rows: rows}
	resp, err := m.startLocked(m.approvals[id])
	if err != nil {
		_ = m.store.BridgeShellApproval(id, protocol.ShellStatusFailed, "", "")
		m.approvals[id].record.Status = protocol.ShellStatusFailed
		return protocol.ShellApprovalResponse{ApprovalID: id, Status: protocol.ShellStatusFailed, Error: err.Error()}, nil
	}
	return resp, nil
}

func (m *Manager) Deny(id string) error {
	now := time.Now()
	m.mu.Lock()
	defer m.mu.Unlock()
	rec, _, _, _, _, err := m.store.GetShellApprovalRequest(id)
	if err != nil {
		if errors.Is(err, store.ErrNotFound) {
			return &protocol.APIError{Code: protocol.CodeNotFound, Message: "approval not found", Status: http.StatusNotFound}
		}
		return err
	}
	if rec.Status == protocol.ShellStatusExpired || (rec.Status == protocol.ShellStatusPending && now.After(rec.ExpiresAt)) {
		_ = m.store.SetShellApprovalStatus(id, protocol.ShellStatusExpired)
		return &protocol.APIError{Code: protocol.CodeExpired, Message: "approval expired", Status: http.StatusGone}
	}
	if rec.Status != protocol.ShellStatusPending {
		return &protocol.APIError{Code: protocol.CodeConflict, Message: "approval is " + rec.Status, Status: http.StatusConflict}
	}
	return m.store.SetShellApprovalStatus(id, protocol.ShellStatusDenied)
}

func (m *Manager) Cancel(remoteNodeID, id string) error {
	now := time.Now()
	m.mu.Lock()
	defer m.mu.Unlock()
	rec, _, _, _, _, err := m.store.GetShellApprovalRequest(id)
	if err != nil {
		if errors.Is(err, store.ErrNotFound) {
			return &protocol.APIError{Code: protocol.CodeNotFound, Message: "approval not found", Status: http.StatusNotFound}
		}
		return err
	}
	if rec.NodeID != remoteNodeID {
		return &protocol.APIError{Code: protocol.CodeForbidden, Message: "approval does not belong to this peer", Status: http.StatusForbidden}
	}
	if rec.Status == protocol.ShellStatusExpired || (rec.Status == protocol.ShellStatusPending && now.After(rec.ExpiresAt)) {
		_ = m.store.SetShellApprovalStatus(id, protocol.ShellStatusExpired)
		return &protocol.APIError{Code: protocol.CodeExpired, Message: "approval expired", Status: http.StatusGone}
	}
	if rec.Status != protocol.ShellStatusPending {
		return &protocol.APIError{Code: protocol.CodeConflict, Message: "approval is " + rec.Status, Status: http.StatusConflict}
	}
	return m.store.SetShellApprovalStatus(id, protocol.ShellStatusCancelled)
}

func (m *Manager) Poll(remoteNodeID, id string) (protocol.ShellApprovalResponse, error) {
	now := time.Now()
	m.mu.Lock()
	defer m.mu.Unlock()
	rec, _, _, _, _, err := m.store.GetShellApprovalRequest(id)
	if err != nil {
		if errors.Is(err, store.ErrNotFound) {
			return protocol.ShellApprovalResponse{}, &protocol.APIError{Code: protocol.CodeNotFound, Message: "approval not found", Status: http.StatusNotFound}
		}
		return protocol.ShellApprovalResponse{}, err
	}
	if rec.NodeID != remoteNodeID {
		return protocol.ShellApprovalResponse{}, &protocol.APIError{Code: protocol.CodeForbidden, Message: "approval does not belong to this peer", Status: http.StatusForbidden}
	}
	if rec.Status == protocol.ShellStatusPending && now.After(rec.ExpiresAt) {
		_ = m.store.SetShellApprovalStatus(id, protocol.ShellStatusExpired)
		rec.Status = protocol.ShellStatusExpired
	}
	resp := protocol.ShellApprovalResponse{ApprovalID: id, Status: rec.Status, ExpiresAt: rec.ExpiresAt}
	switch rec.Status {
	case protocol.ShellStatusApproved:
		sid, hash, err := m.store.GetShellApprovalSession(id)
		if err != nil || sid == "" {
			resp.Status = protocol.ShellStatusFailed
			return resp, nil
		}
		resp.SessionID = sid
		if ap := m.approvals[id]; ap != nil {
			resp.SessionToken = ap.token
		} else if _, ok := m.sessions[sid]; !ok {
			resp.Status = protocol.ShellStatusExpired
			return resp, nil
		}
		_ = hash
	case protocol.ShellStatusFailed:
		if ap := m.approvals[id]; ap != nil {
			resp.Error = "failed to start shell session"
		}
	}
	return resp, nil
}

func (m *Manager) startLocked(ap *approval) (protocol.ShellApprovalResponse, error) {
	id := ap.record.ID
	token, err := protocol.RandomToken()
	if err != nil {
		return protocol.ShellApprovalResponse{}, err
	}
	sessionID, err := protocol.RandomID()
	if err != nil {
		return protocol.ShellApprovalResponse{}, err
	}
	s := &Session{
		ID:         sessionID,
		ApprovalID: id,
		NodeID:     ap.record.NodeID,
		Name:       ap.record.Name,
		Kind:       ap.record.Kind,
		Cwd:        ap.cwd,
		Argv:       append([]string(nil), ap.argv...),
		Cols:       ap.cols,
		Rows:       ap.rows,
		Status:     protocol.ShellSessionStarting,
		CreatedAt:  time.Now(),
		TokenHash:  protocol.HashToken(token),
		done:       make(chan struct{}),
	}
	if ap.record.Kind == protocol.ShellKindSession {
		if err := s.startPTY(m.shellPath, ap.cwd, ap.cols, ap.rows); err != nil {
			return protocol.ShellApprovalResponse{}, err
		}
	} else {
		if err := s.startExec(ap.cwd, ap.argv); err != nil {
			return protocol.ShellApprovalResponse{}, err
		}
	}
	m.sessions[sessionID] = s
	ap.token = token
	if err := m.store.BridgeShellApproval(id, protocol.ShellStatusApproved, sessionID, s.TokenHash); err != nil {
		delete(m.sessions, sessionID)
		s.terminate()
		return protocol.ShellApprovalResponse{}, err
	}
	ap.record.Status = protocol.ShellStatusApproved
	go m.waitSession(s)
	return protocol.ShellApprovalResponse{
		ApprovalID:   id,
		Status:       protocol.ShellStatusApproved,
		SessionID:    sessionID,
		SessionToken: token,
	}, nil
}

func (m *Manager) waitSession(s *Session) {
	code := s.wait()
	m.mu.Lock()
	if cur := m.sessions[s.ID]; cur == s {
		s.Status = protocol.ShellSessionExited
		delete(m.sessions, s.ID)
	}
	m.mu.Unlock()
	s.finish(code)
}

func (m *Manager) Sessions() []protocol.ShellSessionInfo {
	m.mu.Lock()
	defer m.mu.Unlock()
	out := make([]protocol.ShellSessionInfo, 0, len(m.sessions))
	for _, s := range m.sessions {
		out = append(out, s.Info())
	}
	return out
}

func (m *Manager) ClosePeerSession(remoteNodeID, id string) error {
	m.mu.Lock()
	s := m.sessions[id]
	if s != nil && s.NodeID != remoteNodeID {
		m.mu.Unlock()
		return &protocol.APIError{Code: protocol.CodeForbidden, Message: "session does not belong to this peer", Status: http.StatusForbidden}
	}
	if s != nil {
		delete(m.sessions, id)
	}
	m.mu.Unlock()
	if s == nil {
		return &protocol.APIError{Code: protocol.CodeNotFound, Message: "session not found", Status: http.StatusNotFound}
	}
	s.terminate()
	return nil
}

func (m *Manager) CloseSession(id string) error {
	m.mu.Lock()
	s := m.sessions[id]
	if s != nil {
		delete(m.sessions, id)
	}
	m.mu.Unlock()
	if s == nil {
		return &protocol.APIError{Code: protocol.CodeNotFound, Message: "session not found", Status: http.StatusNotFound}
	}
	s.terminate()
	return nil
}

func (m *Manager) ClosePeer(nodeID string) {
	m.mu.Lock()
	var list []*Session
	for id, s := range m.sessions {
		if s.NodeID == nodeID {
			list = append(list, s)
			delete(m.sessions, id)
		}
	}
	m.mu.Unlock()
	_ = m.store.ClearShellTrust(nodeID)
	for _, s := range list {
		s.terminate()
	}
}

func (m *Manager) Attach(remoteNodeID, sessionID, token string) (*Stream, error) {
	m.mu.Lock()
	s := m.sessions[sessionID]
	if s == nil {
		m.mu.Unlock()
		return nil, &protocol.APIError{Code: protocol.CodeNotFound, Message: "session not found", Status: http.StatusNotFound}
	}
	if s.NodeID != remoteNodeID {
		m.mu.Unlock()
		return nil, &protocol.APIError{Code: protocol.CodeForbidden, Message: "session does not belong to this peer", Status: http.StatusForbidden}
	}
	if token == "" || subtle.ConstantTimeCompare([]byte(protocol.HashToken(token)), []byte(s.TokenHash)) != 1 {
		m.mu.Unlock()
		return nil, &protocol.APIError{Code: protocol.CodeUnauthorized, Message: "invalid session token", Status: http.StatusUnauthorized}
	}
	stream := s.attach()
	if s.Kind == protocol.ShellKindSession {
		s.Status = protocol.ShellSessionAttached
	}
	m.mu.Unlock()
	return stream, nil
}

func (m *Manager) SessionInfo(id string) (protocol.ShellSessionInfo, bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	s := m.sessions[id]
	if s == nil {
		return protocol.ShellSessionInfo{}, false
	}
	return s.Info(), true
}
