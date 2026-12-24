package shell

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/coder/websocket"

	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/store"
	"github.com/freovensh0/taildots/internal/tailnet"
)

type ClientHub struct {
	store *store.Store
	node  protocol.Dialer

	mu       sync.Mutex
	sessions map[string]*ClientSession
	nextID   int
}

type ClientSession struct {
	LocalID    string
	Kind       string
	PeerID     string
	PeerName   string
	ApprovalID string
	SessionID  string
	Token      string
	Status     string
	Error      string
	ExpiresAt  time.Time

	mu           sync.Mutex
	stream       *wsStream
	cancel       context.CancelFunc
	cols         int
	rows         int
	closed       bool
	attachedOnce bool
	closeCh      chan struct{}
}

type wsFrame struct {
	kind byte
	data []byte
}

var errLocalDetach = errors.New("local detach")

type wsStream struct {
	conn      *websocket.Conn
	mu        sync.Mutex
	frames    chan wsFrame
	done      chan struct{}
	closeOnce sync.Once
	errMu     sync.Mutex
	err       error
	local     bool
}

func newWSStream(conn *websocket.Conn) *wsStream {
	conn.SetReadLimit(1 << 20)
	w := &wsStream{
		conn:   conn,
		frames: make(chan wsFrame, 256),
		done:   make(chan struct{}),
	}
	go w.readLoop()
	return w
}

func (w *wsStream) readLoop() {
	for {
		typ, data, err := w.conn.Read(context.Background())
		if err != nil {
			w.finish(err)
			return
		}
		if typ != websocket.MessageBinary || len(data) == 0 {
			continue
		}
		frame := wsFrame{kind: data[0], data: append([]byte(nil), data[1:]...)}
		select {
		case w.frames <- frame:
		case <-w.done:
			return
		}
	}
}

func (w *wsStream) finish(err error) {
	w.closeOnce.Do(func() {
		w.errMu.Lock()
		if w.local {
			w.err = errLocalDetach
		} else {
			w.err = err
		}
		w.errMu.Unlock()
		_ = w.conn.CloseNow()
		close(w.done)
	})
}

func (w *wsStream) close() {
	w.errMu.Lock()
	w.local = true
	w.errMu.Unlock()
	w.finish(errLocalDetach)
}

func (w *wsStream) closedErr() error {
	w.errMu.Lock()
	defer w.errMu.Unlock()
	if w.local || w.err == nil {
		return errLocalDetach
	}
	return w.err
}

func (w *wsStream) open() bool {
	if w == nil || w.conn == nil {
		return false
	}
	select {
	case <-w.done:
		return false
	default:
		return true
	}
}

func NewClientHub(st *store.Store, node protocol.Dialer) *ClientHub {
	return &ClientHub{store: st, node: node, sessions: map[string]*ClientSession{}}
}

func (h *ClientHub) peerClient(nodeID string) *http.Client {
	return protocol.NewPeerClient(h.node, nodeID)
}

func (h *ClientHub) OpenApproval(ctx context.Context, dev protocol.Device, payload protocol.ShellRequestPayload) (*ClientSession, error) {
	if !dev.Paired {
		return nil, &protocol.APIError{Code: protocol.CodeForbidden, Message: "device is not paired", Status: http.StatusForbidden}
	}
	if !dev.Grants.Shell {
		return nil, &protocol.APIError{Code: protocol.CodeForbidden, Message: "shell grant is off", Status: http.StatusForbidden}
	}
	if payload.Kind != protocol.ShellKindSession && payload.Kind != protocol.ShellKindExec {
		return nil, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "kind must be session or exec", Status: http.StatusBadRequest}
	}
	if payload.Kind == protocol.ShellKindExec && len(payload.Argv) == 0 {
		return nil, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "argv is required for exec", Status: http.StatusBadRequest}
	}
	cols, rows := clampSize(payload.Cols, payload.Rows)
	client := h.peerClient(dev.NodeID)
	callCtx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	var resp protocol.ShellApprovalResponse
	err := protocol.DoJSON(callCtx, client, http.MethodPost, "http://peer/v1/shell/requests", outgoingToken(h, dev.NodeID), payload, &resp)
	if err != nil {
		return nil, transportError(err)
	}
	h.mu.Lock()
	h.nextID++
	localID := fmt.Sprintf("sh-%d-%d", h.nextID, time.Now().UnixNano())
	s := &ClientSession{
		LocalID:    localID,
		Kind:       payload.Kind,
		PeerID:     dev.NodeID,
		PeerName:   dev.Name,
		ApprovalID: resp.ApprovalID,
		SessionID:  resp.SessionID,
		Token:      resp.SessionToken,
		Status:     resp.Status,
		ExpiresAt:  resp.ExpiresAt,
		cols:       cols,
		rows:       rows,
		closeCh:    make(chan struct{}),
	}
	h.sessions[localID] = s
	h.mu.Unlock()
	if resp.Status == protocol.ShellStatusApproved && resp.SessionID != "" {
		return s, nil
	}
	if resp.Status == protocol.ShellStatusPending {
		go h.pollApproval(s)
	}
	return s, nil
}

func outgoingToken(h *ClientHub, nodeID string) string {
	_, outgoing, err := h.store.GetDeviceTokens(nodeID)
	if err != nil {
		return ""
	}
	return outgoing
}

func (h *ClientHub) pollApproval(s *ClientSession) {
	client := h.peerClient(s.PeerID)
	token := outgoingToken(h, s.PeerID)
	deadline := s.ExpiresAt
	if deadline.IsZero() {
		deadline = time.Now().Add(protocol.ShellApprovalTTL + 5*time.Second)
	}
	ticker := time.NewTicker(400 * time.Millisecond)
	defer ticker.Stop()
	for {
		if time.Now().After(deadline) {
			h.setStatus(s, protocol.ShellStatusExpired, "approval expired")
			return
		}
		select {
		case <-s.closeCh:
			return
		case <-ticker.C:
		}
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		var resp protocol.ShellApprovalResponse
		err := protocol.DoJSON(ctx, client, http.MethodGet, "http://peer/v1/shell/approvals/"+s.ApprovalID, token, nil, &resp)
		cancel()
		if err != nil {
			if code := protocol.ErrorCode(err); code == protocol.CodeDenied || code == protocol.CodeExpired || code == protocol.CodeNotFound {
				h.setStatus(s, codeToStatus(code), err.Error())
				return
			}
			continue
		}
		switch resp.Status {
		case protocol.ShellStatusPending:
			if !resp.ExpiresAt.IsZero() {
				h.mu.Lock()
				s.ExpiresAt = resp.ExpiresAt
				h.mu.Unlock()
				deadline = resp.ExpiresAt
			}
		case protocol.ShellStatusApproved:
			h.mu.Lock()
			s.SessionID = resp.SessionID
			s.Token = resp.SessionToken
			s.Status = protocol.ShellStatusApproved
			h.mu.Unlock()
			return
		case protocol.ShellStatusDenied:
			h.setStatus(s, protocol.ShellStatusDenied, "shell request denied")
			return
		case protocol.ShellStatusExpired:
			h.setStatus(s, protocol.ShellStatusExpired, "approval expired")
			return
		case protocol.ShellStatusCancelled:
			h.setStatus(s, protocol.ShellStatusCancelled, "shell request cancelled")
			return
		case protocol.ShellStatusFailed:
			h.setStatus(s, protocol.ShellStatusFailed, firstNonEmpty(resp.Error, "failed to start shell session"))
			return
		}
	}
}

func codeToStatus(code string) string {
	switch code {
	case protocol.CodeDenied:
		return protocol.ShellStatusDenied
	case protocol.CodeExpired:
		return protocol.ShellStatusExpired
	case protocol.CodeNotFound:
		return protocol.ShellStatusExpired
	default:
		return protocol.ShellStatusFailed
	}
}

func (h *ClientHub) setStatus(s *ClientSession, status, msg string) {
	h.mu.Lock()
	if cur := h.sessions[s.LocalID]; cur == s {
		s.Status = status
		s.Error = msg
	}
	h.mu.Unlock()
}

func (h *ClientHub) Session(localID string) (*ClientSession, error) {
	h.mu.Lock()
	s := h.sessions[localID]
	h.mu.Unlock()
	if s == nil {
		return nil, &protocol.APIError{Code: protocol.CodeNotFound, Message: "client session not found", Status: http.StatusNotFound}
	}
	return s, nil
}

func (s *ClientSession) Info() protocol.ShellClientSession {
	return s.clientInfo()
}

func (h *ClientHub) List() []protocol.ShellClientSession {
	h.mu.Lock()
	defer h.mu.Unlock()
	out := make([]protocol.ShellClientSession, 0, len(h.sessions))
	for _, s := range h.sessions {
		out = append(out, s.clientInfo())
	}
	return out
}

func (h *ClientHub) Status(localID string) (protocol.ShellClientSession, error) {
	h.mu.Lock()
	s := h.sessions[localID]
	if s == nil {
		h.mu.Unlock()
		return protocol.ShellClientSession{}, &protocol.APIError{Code: protocol.CodeNotFound, Message: "client session not found", Status: http.StatusNotFound}
	}
	h.mu.Unlock()
	return s.clientInfo(), nil
}

func (s *ClientSession) clientInfo() protocol.ShellClientSession {
	info := protocol.ShellClientSession{
		LocalID:    s.LocalID,
		ApprovalID: s.ApprovalID,
		Status:     s.Status,
		PeerID:     s.PeerID,
		PeerName:   s.PeerName,
		Kind:       s.Kind,
		SessionID:  s.SessionID,
		Error:      s.Error,
		ExpiresAt:  s.ExpiresAt,
	}
	s.mu.Lock()
	if s.stream != nil && s.stream.open() {
		info.Status = "attached"
	} else if s.Status == protocol.ShellStatusApproved && s.SessionID != "" && s.attachedOnce {
		info.Status = "detached"
	}
	s.mu.Unlock()
	return info
}

func (h *ClientHub) Cancel(localID string) error {
	h.mu.Lock()
	s := h.sessions[localID]
	if s == nil {
		h.mu.Unlock()
		return &protocol.APIError{Code: protocol.CodeNotFound, Message: "client session not found", Status: http.StatusNotFound}
	}
	delete(h.sessions, localID)
	h.mu.Unlock()
	s.mu.Lock()
	wasPending := s.Status == protocol.ShellStatusPending
	sessionID := s.SessionID
	s.mu.Unlock()
	s.shutdown()
	client := h.peerClient(s.PeerID)
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if wasPending && s.ApprovalID != "" {
		_ = protocol.DoJSON(ctx, client, http.MethodDelete, "http://peer/v1/shell/approvals/"+s.ApprovalID, outgoingToken(h, s.PeerID), nil, nil)
	} else if sessionID != "" {
		_ = protocol.DoJSON(ctx, client, http.MethodPost, "http://peer/v1/shell/sessions/"+sessionID+"/close", outgoingToken(h, s.PeerID), nil, nil)
	}
	return nil
}

func (s *ClientSession) shutdown() {
	s.mu.Lock()
	if s.closed {
		s.mu.Unlock()
		return
	}
	s.closed = true
	close(s.closeCh)
	if s.cancel != nil {
		s.cancel()
	}
	if s.stream != nil {
		s.stream.close()
	}
	s.stream = nil
	s.mu.Unlock()
}

func (h *ClientHub) Attach(ctx context.Context, localID, remoteNodeID string) error {
	if remoteNodeID != "" {
		return h.attachAsPeer(ctx, localID, remoteNodeID)
	}
	return h.attachLocal(ctx, localID)
}

func (h *ClientHub) attachLocal(ctx context.Context, localID string) error {
	h.mu.Lock()
	s := h.sessions[localID]
	if s == nil {
		h.mu.Unlock()
		return &protocol.APIError{Code: protocol.CodeNotFound, Message: "client session not found", Status: http.StatusNotFound}
	}
	h.mu.Unlock()
	if s.SessionID == "" || s.Token == "" {
		return &protocol.APIError{Code: protocol.CodeConflict, Message: "session is not approved yet", Status: http.StatusConflict}
	}
	s.mu.Lock()
	if s.stream != nil && s.stream.open() {
		s.attachedOnce = true
		s.mu.Unlock()
		return nil
	}
	s.mu.Unlock()
	conn, err := dialSession(ctx, h.peerClient(s.PeerID), outgoingToken(h, s.PeerID), s.SessionID, s.Token)
	if err != nil {
		if code := protocol.ErrorCode(err); code == protocol.CodeUnauthorized || code == protocol.CodeNotFound || code == protocol.CodeForbidden {
			h.mu.Lock()
			s.Status = protocol.ShellStatusExpired
			s.Error = "session is no longer available; request a new approval"
			s.Token = ""
			h.mu.Unlock()
		}
		return err
	}
	stream := newWSStream(conn)
	s.mu.Lock()
	old := s.stream
	s.stream = stream
	s.attachedOnce = true
	cols, rows := s.cols, s.rows
	s.mu.Unlock()
	if old != nil && old != stream {
		old.close()
	}
	if cols > 0 && rows > 0 {
		payload, _ := jsonMarshal(protocol.ShellResizeFrame{Cols: cols, Rows: rows})
		_ = stream.writeFrame(protocol.ShellFrameResize, payload)
	}
	return nil
}

func (h *ClientHub) attachAsPeer(ctx context.Context, localID, remoteNodeID string) error {
	h.mu.Lock()
	s := h.sessions[localID]
	if s == nil || s.PeerID != remoteNodeID {
		h.mu.Unlock()
		return &protocol.APIError{Code: protocol.CodeNotFound, Message: "client session not found", Status: http.StatusNotFound}
	}
	h.mu.Unlock()
	if s.SessionID == "" || s.Token == "" {
		return &protocol.APIError{Code: protocol.CodeConflict, Message: "session is not approved yet", Status: http.StatusConflict}
	}
	conn, err := dialSession(ctx, h.peerClient(s.PeerID), outgoingToken(h, s.PeerID), s.SessionID, s.Token)
	if err != nil {
		return err
	}
	s.mu.Lock()
	s.stream = &wsStream{conn: conn}
	s.attachedOnce = true
	s.mu.Unlock()
	return nil
}

func dialSession(ctx context.Context, client *http.Client, peerToken, sessionID, sessionToken string) (*websocket.Conn, error) {
	opts := &websocket.DialOptions{
		HTTPClient: client,
		HTTPHeader: http.Header{
			"Authorization":            {"Bearer " + peerToken},
			"X-Taildots-Session-Token": {sessionToken},
		},
	}
	conn, resp, err := websocket.Dial(ctx, "http://peer/v1/shell/sessions/"+sessionID+"/attach", opts)
	if err != nil {
		if resp != nil && resp.Body != nil {
			apiErr := protocol.ReadAPIError(resp)
			return nil, apiErr
		}
		return nil, transportError(err)
	}
	return conn, nil
}

func (w *wsStream) writeFrame(kind byte, payload []byte) error {
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.conn == nil || !w.open() {
		return errors.New("stream closed")
	}
	frame := make([]byte, 1+len(payload))
	frame[0] = kind
	copy(frame[1:], payload)
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	return w.conn.Write(ctx, websocket.MessageBinary, frame)
}

func (s *ClientSession) ReadFrame(ctx context.Context) (byte, []byte, bool, error) {
	s.mu.Lock()
	stream := s.stream
	s.mu.Unlock()
	if stream == nil {
		return 0, nil, false, &protocol.APIError{Code: protocol.CodeConflict, Message: "session is detached", Status: http.StatusConflict}
	}
	for {
		select {
		case frame := <-stream.frames:
			return frame.kind, frame.data, false, nil
		case <-ctx.Done():
			return 0, nil, true, nil
		case <-stream.done:
			select {
			case frame := <-stream.frames:
				return frame.kind, frame.data, false, nil
			default:
			}
			if errors.Is(stream.closedErr(), errLocalDetach) {
				return 0, nil, true, nil
			}
			s.mu.Lock()
			if s.stream == stream {
				s.stream = nil
			}
			s.mu.Unlock()
			return 0, nil, false, &protocol.APIError{Code: protocol.CodeConflict, Message: "shell connection closed", Status: http.StatusServiceUnavailable}
		}
	}
}

func (h *ClientHub) Write(localID string, kind byte, data []byte) error {
	h.mu.Lock()
	s := h.sessions[localID]
	h.mu.Unlock()
	if s == nil {
		return &protocol.APIError{Code: protocol.CodeNotFound, Message: "client session not found", Status: http.StatusNotFound}
	}
	s.mu.Lock()
	stream := s.stream
	s.mu.Unlock()
	if stream == nil {
		return &protocol.APIError{Code: protocol.CodeConflict, Message: "session is detached", Status: http.StatusConflict}
	}
	return stream.writeFrame(kind, data)
}

func (h *ClientHub) Resize(localID string, cols, rows int) error {
	cols, rows = clampSize(cols, rows)
	h.mu.Lock()
	s := h.sessions[localID]
	h.mu.Unlock()
	if s == nil {
		return &protocol.APIError{Code: protocol.CodeNotFound, Message: "client session not found", Status: http.StatusNotFound}
	}
	s.mu.Lock()
	s.cols, s.rows = cols, rows
	stream := s.stream
	s.mu.Unlock()
	if stream == nil {
		return nil
	}
	payload, _ := jsonMarshal(protocol.ShellResizeFrame{Cols: cols, Rows: rows})
	return stream.writeFrame(protocol.ShellFrameResize, payload)
}

func (h *ClientHub) Detach(localID string) error {
	h.mu.Lock()
	s := h.sessions[localID]
	h.mu.Unlock()
	if s == nil {
		return &protocol.APIError{Code: protocol.CodeNotFound, Message: "client session not found", Status: http.StatusNotFound}
	}
	s.mu.Lock()
	stream := s.stream
	s.stream = nil
	s.mu.Unlock()
	if stream != nil {
		stream.close()
	}
	return nil
}

func (h *ClientHub) FindByRemote(nodeID, sessionID string) *ClientSession {
	h.mu.Lock()
	defer h.mu.Unlock()
	for _, s := range h.sessions {
		if s.PeerID == nodeID && s.SessionID == sessionID {
			return s
		}
	}
	return nil
}

func (h *ClientHub) AttachExisting(ctx context.Context, dev protocol.Device, sessionID string, cols, rows int) (*ClientSession, error) {
	cols, rows = clampSize(cols, rows)
	if existing := h.FindByRemote(dev.NodeID, sessionID); existing != nil && existing.Token != "" {
		if err := h.attachLocal(ctx, existing.LocalID); err == nil {
			_ = h.Resize(existing.LocalID, cols, rows)
			return existing, nil
		}
	}
	payload := protocol.ShellRequestPayload{Kind: protocol.ShellKindSession, Cols: cols, Rows: rows}
	return h.OpenApproval(ctx, dev, payload)
}

func (h *ClientHub) CloseAll() {
	h.mu.Lock()
	list := make([]*ClientSession, 0, len(h.sessions))
	for _, s := range h.sessions {
		list = append(list, s)
	}
	h.sessions = map[string]*ClientSession{}
	h.mu.Unlock()
	for _, s := range list {
		s.shutdown()
	}
}

func (h *ClientHub) WaitApproval(ctx context.Context, localID string) (protocol.ShellClientSession, error) {
	for {
		info, err := h.Status(localID)
		if err != nil {
			return info, err
		}
		switch info.Status {
		case protocol.ShellStatusPending:
		case protocol.ShellStatusApproved, "attached", "detached":
			return info, nil
		default:
			return info, &protocol.APIError{Code: codeFromStatus(info.Status), Message: firstNonEmpty(info.Error, "shell request "+info.Status), Status: http.StatusForbidden}
		}
		select {
		case <-ctx.Done():
			return info, ctx.Err()
		case <-time.After(150 * time.Millisecond):
		}
	}
}

func codeFromStatus(status string) string {
	switch status {
	case protocol.ShellStatusDenied:
		return protocol.CodeDenied
	case protocol.ShellStatusExpired:
		return protocol.CodeExpired
	case protocol.ShellStatusCancelled:
		return protocol.CodeDenied
	case protocol.ShellStatusApproved, "attached", "detached":
		return ""
	default:
		return protocol.CodeInternal
	}
}

func transportError(err error) error {
	var ae *protocol.APIError
	if errors.As(err, &ae) {
		return ae
	}
	msg := err.Error()
	if strings.Contains(msg, "refused") || strings.Contains(msg, "timeout") || strings.Contains(msg, "no route") ||
		errors.Is(err, context.DeadlineExceeded) || errors.Is(err, tailnet.ErrOffline) {
		return &protocol.APIError{Code: protocol.CodeDeviceOffline, Message: "device offline", Status: http.StatusServiceUnavailable}
	}
	return &protocol.APIError{Code: protocol.CodeDeviceOffline, Message: msg, Status: http.StatusServiceUnavailable}
}

func firstNonEmpty(values ...string) string {
	for _, v := range values {
		if v != "" {
			return v
		}
	}
	return ""
}

func jsonMarshal(v any) ([]byte, error) {
	return json.Marshal(v)
}
