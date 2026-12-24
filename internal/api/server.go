package api

import (
	"context"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"strconv"
	"strings"
	"time"

	"github.com/coder/websocket"
	"github.com/freovensh0/taildots/internal/clipboard"

	"github.com/freovensh0/taildots/internal/pair"
	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/send"
	"github.com/freovensh0/taildots/internal/shell"
	"github.com/freovensh0/taildots/internal/store"
	"github.com/freovensh0/taildots/internal/tailnet"
)

type Server struct {
	store     *store.Store
	node      tailnet.Node
	pair      *pair.Service
	send      *send.Service
	clipboard *clipboard.Manager
	shell     *shell.Manager
	version   string
}

func NewServer(st *store.Store, node tailnet.Node, pairSvc *pair.Service, sendSvc *send.Service, clip *clipboard.Manager, version string) *Server {
	return &Server{store: st, node: node, pair: pairSvc, send: sendSvc, clipboard: clip, version: version}
}

func (s *Server) WithShell(m *shell.Manager) *Server {
	s.shell = m
	return s
}

func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/v1/hello", s.handleHello)
	mux.HandleFunc("/v1/pair/request", s.handlePairRequest)
	mux.HandleFunc("/v1/pair/", s.handlePairPath)
	mux.HandleFunc("/v1/unpair", s.auth(s.handleUnpair))
	mux.HandleFunc("/v1/send", s.auth(s.handleSend))
	mux.HandleFunc("/v1/transfers", s.auth(s.handleTransfers))
	mux.HandleFunc("/v1/transfers/", s.auth(s.handleTransferPath))
	mux.HandleFunc("/v1/clipboard", s.auth(s.handleClipboard))
	mux.HandleFunc("/v1/shell/requests", s.auth(s.handleShellRequests))
	mux.HandleFunc("/v1/shell/approvals/", s.auth(s.handleShellApproval))
	mux.HandleFunc("/v1/shell/sessions/", s.auth(s.handleShellSession))
	return mux
}

func (s *Server) deviceName() string {
	name, ok, err := s.store.GetSetting("device_name")
	if err == nil && ok && name != "" {
		return name
	}
	st, _ := s.node.Status(context.Background())
	return st.DeviceName
}

func (s *Server) deviceID() string {
	id, ok, err := s.store.GetSetting("device_id")
	if err == nil && ok && id != "" {
		return id
	}
	st, _ := s.node.Status(context.Background())
	return st.DeviceID
}

func (s *Server) handleHello(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		protocol.WriteError(w, http.StatusMethodNotAllowed, protocol.CodeBadRequest, "method not allowed")
		return
	}
	writeJSON(w, http.StatusOK, protocol.HelloResponse{
		DeviceID: s.deviceID(),
		Name:     s.deviceName(),
		Version:  s.version,
		Protocol: protocol.ProtocolVersion,
	})
}

func (s *Server) handlePairRequest(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		protocol.WriteError(w, http.StatusMethodNotAllowed, protocol.CodeBadRequest, "method not allowed")
		return
	}
	nodeID, whoName, err := s.node.WhoIs(r.Context(), r.RemoteAddr)
	if err != nil {
		protocol.WriteError(w, http.StatusForbidden, protocol.CodeForbidden, "unknown tailnet peer")
		return
	}
	var payload protocol.PairRequestPayload
	if err := decodeBody(r, &payload, 64<<10); err != nil {
		protocol.WriteError(w, http.StatusBadRequest, protocol.CodeBadRequest, "invalid json")
		return
	}
	if err := s.pair.HandleIncoming(r.Context(), nodeID, whoName, payload); err != nil {
		writeAPIError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, protocol.PairStatusResponse{Status: protocol.StatusPending})
}

func (s *Server) handlePairPath(w http.ResponseWriter, r *http.Request) {
	rest := strings.TrimPrefix(r.URL.Path, "/v1/pair/")
	parts := strings.Split(rest, "/")
	if len(parts) != 2 || parts[1] != "status" || r.Method != http.MethodGet {
		protocol.WriteError(w, http.StatusNotFound, protocol.CodeNotFound, "not found")
		return
	}
	nodeID, _, err := s.node.WhoIs(r.Context(), r.RemoteAddr)
	if err != nil {
		protocol.WriteError(w, http.StatusForbidden, protocol.CodeForbidden, "unknown tailnet peer")
		return
	}
	resp, err := s.pair.HandleStatus(r.Context(), nodeID, parts[0])
	if err != nil {
		writeAPIError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, resp)
}

func (s *Server) auth(next func(http.ResponseWriter, *http.Request, protocol.Device)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		token := bearerToken(r)
		if token == "" {
			protocol.WriteError(w, http.StatusUnauthorized, protocol.CodeUnauthorized, "missing bearer token")
			return
		}
		nodeID, _, err := s.node.WhoIs(r.Context(), r.RemoteAddr)
		if err != nil {
			protocol.WriteError(w, http.StatusForbidden, protocol.CodeForbidden, "unknown tailnet peer")
			return
		}
		dev, storedHash, err := s.store.GetDeviceByIncomingHash(nodeID)
		if err != nil || !dev.Paired || storedHash == "" {
			protocol.WriteError(w, http.StatusUnauthorized, protocol.CodeUnauthorized, "device is not paired")
			return
		}
		got := protocol.HashToken(token)
		if subtle.ConstantTimeCompare([]byte(got), []byte(storedHash)) != 1 {
			protocol.WriteError(w, http.StatusUnauthorized, protocol.CodeUnauthorized, "invalid token")
			return
		}
		next(w, r, dev)
	}
}

func (s *Server) handleUnpair(w http.ResponseWriter, r *http.Request, dev protocol.Device) {
	if r.Method != http.MethodPost {
		protocol.WriteError(w, http.StatusMethodNotAllowed, protocol.CodeBadRequest, "method not allowed")
		return
	}
	var payload protocol.PairUnpairPayload
	if err := decodeBody(r, &payload, 4<<10); err != nil && !errors.Is(err, io.EOF) {
		protocol.WriteError(w, http.StatusBadRequest, protocol.CodeBadRequest, "invalid json")
		return
	}
	if err := s.pair.HandleRemoteUnpair(dev.NodeID); err != nil {
		writeAPIError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{"status": "ok"})
}

func (s *Server) handleSend(w http.ResponseWriter, r *http.Request, dev protocol.Device) {
	if r.Method != http.MethodPost {
		protocol.WriteError(w, http.StatusMethodNotAllowed, protocol.CodeBadRequest, "method not allowed")
		return
	}
	if !dev.Grants.Send {
		protocol.WriteError(w, http.StatusForbidden, protocol.CodeForbidden, "send grant is off")
		return
	}
	var req protocol.SendRequest
	if err := decodeBody(r, &req, protocol.MaxTextBytes+64<<10); err != nil {
		protocol.WriteError(w, http.StatusBadRequest, protocol.CodeBadRequest, "invalid request")
		return
	}
	if req.Kind == "" {
		req.Kind = protocol.KindText
	}
	if req.Kind != protocol.KindText {
		req.Transfer = true
		resp, err := s.send.Receiver().CreateTransfer(r.Context(), dev, req)
		if err != nil {
			writeAPIError(w, err)
			return
		}
		writeJSON(w, http.StatusOK, resp)
		return
	}
	resp, err := s.send.Receiver().ReceiveText(r.Context(), dev, req)
	if err != nil {
		writeAPIError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, resp)
}

func (s *Server) handleTransfers(w http.ResponseWriter, r *http.Request, dev protocol.Device) {
	if r.Method != http.MethodPost {
		protocol.WriteError(w, http.StatusMethodNotAllowed, protocol.CodeBadRequest, "method not allowed")
		return
	}
	if !dev.Grants.Send {
		protocol.WriteError(w, http.StatusForbidden, protocol.CodeForbidden, "send grant is off")
		return
	}
	var req protocol.SendRequest
	if err := decodeBody(r, &req, 64<<10); err != nil {
		protocol.WriteError(w, http.StatusBadRequest, protocol.CodeBadRequest, "invalid request")
		return
	}
	resp, err := s.send.Receiver().CreateTransfer(r.Context(), dev, req)
	if err != nil {
		writeAPIError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, resp)
}

func (s *Server) handleTransferPath(w http.ResponseWriter, r *http.Request, dev protocol.Device) {
	if !dev.Grants.Send {
		protocol.WriteError(w, http.StatusForbidden, protocol.CodeForbidden, "send grant is off")
		return
	}
	rest := strings.TrimPrefix(r.URL.Path, "/v1/transfers/")
	if rest == "" {
		protocol.WriteError(w, http.StatusNotFound, protocol.CodeNotFound, "not found")
		return
	}
	if strings.HasSuffix(rest, "/finalize") {
		id := strings.TrimSuffix(rest, "/finalize")
		if r.Method != http.MethodPost {
			protocol.WriteError(w, http.StatusMethodNotAllowed, protocol.CodeBadRequest, "method not allowed")
			return
		}
		resp, err := s.send.Receiver().Finalize(r.Context(), dev, id)
		if err != nil {
			writeAPIError(w, err)
			return
		}
		writeJSON(w, http.StatusOK, resp)
		return
	}
	id := rest
	switch r.Method {
	case http.MethodGet:
		st, err := s.send.Receiver().TransferStatus(dev, id)
		if err != nil {
			writeAPIError(w, err)
			return
		}
		writeJSON(w, http.StatusOK, st)
	case http.MethodPut:
		offset, err := strconv.ParseInt(r.URL.Query().Get("offset"), 10, 64)
		if err != nil || offset < 0 {
			protocol.WriteError(w, http.StatusBadRequest, protocol.CodeBadRequest, "invalid offset")
			return
		}
		st, err := s.send.Receiver().Upload(dev, id, offset, r.Body)
		if err != nil {
			writeAPIError(w, err)
			return
		}
		writeJSON(w, http.StatusOK, st)
	default:
		protocol.WriteError(w, http.StatusMethodNotAllowed, protocol.CodeBadRequest, "method not allowed")
	}
}

func (s *Server) handleClipboard(w http.ResponseWriter, r *http.Request, dev protocol.Device) {
	if r.Method != http.MethodPost {
		protocol.WriteError(w, http.StatusMethodNotAllowed, protocol.CodeBadRequest, "method not allowed")
		return
	}
	if !dev.Grants.Clipboard {
		protocol.WriteError(w, http.StatusForbidden, protocol.CodeForbidden, "clipboard grant is off")
		return
	}
	var payload protocol.ClipboardPayload
	if err := decodeBody(r, &payload, protocol.MaxTextBytes+64<<10); err != nil {
		var ae *protocol.APIError
		if errors.As(err, &ae) {
			writeAPIError(w, err)
			return
		}
		protocol.WriteError(w, http.StatusBadRequest, protocol.CodeBadRequest, "invalid request")
		return
	}
	if err := s.clipboard.Receive(r.Context(), dev, payload); err != nil {
		writeAPIError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{"status": "ok"})
}

func (s *Server) shellServer(w http.ResponseWriter) bool {
	if s.shell == nil {
		protocol.WriteError(w, http.StatusServiceUnavailable, protocol.CodeInternal, "shell server unavailable")
		return false
	}
	return true
}

func (s *Server) handleShellRequests(w http.ResponseWriter, r *http.Request, dev protocol.Device) {
	if !s.shellServer(w) {
		return
	}
	if r.Method != http.MethodPost {
		protocol.WriteError(w, http.StatusMethodNotAllowed, protocol.CodeBadRequest, "method not allowed")
		return
	}
	if !dev.Grants.Shell {
		protocol.WriteError(w, http.StatusForbidden, protocol.CodeForbidden, "shell grant is off")
		return
	}
	var payload protocol.ShellRequestPayload
	if err := decodeBody(r, &payload, 256<<10); err != nil {
		protocol.WriteError(w, http.StatusBadRequest, protocol.CodeBadRequest, "invalid request")
		return
	}
	resp, err := s.shell.Request(dev, payload)
	if err != nil {
		writeAPIError(w, err)
		return
	}
	writeJSON(w, http.StatusOK, resp)
}

func (s *Server) handleShellApproval(w http.ResponseWriter, r *http.Request, dev protocol.Device) {
	if !s.shellServer(w) {
		return
	}
	if !dev.Grants.Shell {
		protocol.WriteError(w, http.StatusForbidden, protocol.CodeForbidden, "shell grant is off")
		return
	}
	id := strings.TrimPrefix(r.URL.Path, "/v1/shell/approvals/")
	if id == "" || strings.Contains(id, "/") {
		protocol.WriteError(w, http.StatusNotFound, protocol.CodeNotFound, "not found")
		return
	}
	switch r.Method {
	case http.MethodGet:
		resp, err := s.shell.Poll(dev.NodeID, id)
		if err != nil {
			writeAPIError(w, err)
			return
		}
		writeJSON(w, http.StatusOK, resp)
	case http.MethodDelete:
		if err := s.shell.Cancel(dev.NodeID, id); err != nil {
			writeAPIError(w, err)
			return
		}
		writeJSON(w, http.StatusOK, map[string]string{"status": "ok"})
	default:
		protocol.WriteError(w, http.StatusMethodNotAllowed, protocol.CodeBadRequest, "method not allowed")
	}
}

func (s *Server) handleShellSession(w http.ResponseWriter, r *http.Request, dev protocol.Device) {
	if !s.shellServer(w) {
		return
	}
	if !dev.Grants.Shell {
		protocol.WriteError(w, http.StatusForbidden, protocol.CodeForbidden, "shell grant is off")
		return
	}
	rest := strings.TrimPrefix(r.URL.Path, "/v1/shell/sessions/")
	parts := strings.Split(rest, "/")
	if len(parts) != 2 || parts[0] == "" {
		protocol.WriteError(w, http.StatusNotFound, protocol.CodeNotFound, "not found")
		return
	}
	id, action := parts[0], parts[1]
	switch action {
	case "attach":
		if r.Method != http.MethodGet {
			protocol.WriteError(w, http.StatusMethodNotAllowed, protocol.CodeBadRequest, "method not allowed")
			return
		}
		s.attachShellWebSocket(w, r, dev, id)
	case "close":
		if r.Method != http.MethodPost {
			protocol.WriteError(w, http.StatusMethodNotAllowed, protocol.CodeBadRequest, "method not allowed")
			return
		}
		if err := s.shell.ClosePeerSession(dev.NodeID, id); err != nil {
			writeAPIError(w, err)
			return
		}
		writeJSON(w, http.StatusOK, map[string]string{"status": "ok"})
	default:
		protocol.WriteError(w, http.StatusNotFound, protocol.CodeNotFound, "not found")
	}
}

func (s *Server) attachShellWebSocket(w http.ResponseWriter, r *http.Request, dev protocol.Device, sessionID string) {
	token := strings.TrimSpace(r.Header.Get("X-Taildots-Session-Token"))
	stream, err := s.shell.Attach(dev.NodeID, sessionID, token)
	if err != nil {
		writeAPIError(w, err)
		return
	}
	conn, err := websocket.Accept(w, r, &websocket.AcceptOptions{InsecureSkipVerify: true})
	if err != nil {
		stream.Detach()
		return
	}
	conn.SetReadLimit(1 << 20)
	defer conn.CloseNow()
	ctx, cancel := context.WithCancel(r.Context())
	defer cancel()
	defer stream.Detach()
	done := make(chan struct{})
	defer close(done)
	go func() {
		defer cancel()
		for {
			typ, data, err := conn.Read(ctx)
			if err != nil {
				return
			}
			if typ != websocket.MessageBinary || len(data) == 0 {
				continue
			}
			kind, payload := data[0], data[1:]
			switch kind {
			case protocol.ShellFrameStdin:
				stream.WriteInput(payload)
			case protocol.ShellFrameResize:
				var resize protocol.ShellResizeFrame
				if err := json.Unmarshal(payload, &resize); err == nil {
					stream.Resize(resize.Cols, resize.Rows)
				}
			}
		}
	}()
	for {
		kind, payload, ok := stream.Next(ctx.Done())
		if !ok {
			return
		}
		frame := make([]byte, 1+len(payload))
		frame[0] = kind
		copy(frame[1:], payload)
		writeCtx, cancelWrite := context.WithTimeout(ctx, 10*time.Second)
		err := conn.Write(writeCtx, websocket.MessageBinary, frame)
		cancelWrite()
		if err != nil {
			return
		}
		if kind == protocol.ShellFrameExit {
			_ = conn.Close(websocket.StatusNormalClosure, "exit")
			return
		}
	}
}

func bearerToken(r *http.Request) string {
	auth := r.Header.Get("Authorization")
	if !strings.HasPrefix(auth, "Bearer ") {
		return ""
	}
	return strings.TrimSpace(strings.TrimPrefix(auth, "Bearer "))
}

func decodeBody(r *http.Request, out any, limit int64) error {
	if r.Body == nil {
		return io.EOF
	}
	data, err := io.ReadAll(io.LimitReader(r.Body, limit+1))
	if err != nil {
		return err
	}
	if int64(len(data)) > limit {
		return &protocol.APIError{Code: protocol.CodeTooLarge, Message: "request body too large", Status: http.StatusRequestEntityTooLarge}
	}
	if len(data) == 0 {
		return io.EOF
	}
	if err := json.Unmarshal(data, out); err != nil {
		return err
	}
	return nil
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func writeAPIError(w http.ResponseWriter, err error) {
	var ae *protocol.APIError
	if errors.As(err, &ae) {
		status := ae.Status
		if status == 0 {
			status = http.StatusInternalServerError
		}
		if ae.Code == protocol.CodeBusy {
			w.Header().Set("Retry-After", "1")
		}
		code := ae.Code
		if code == "" {
			code = protocol.CodeInternal
		}
		protocol.WriteError(w, status, code, ae.Message)
		return
	}
	protocol.WriteError(w, http.StatusInternalServerError, protocol.CodeInternal, err.Error())
}
