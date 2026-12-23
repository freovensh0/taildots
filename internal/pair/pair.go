package pair

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/freovensh0/taildots/internal/notify"
	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/store"
	"github.com/freovensh0/taildots/internal/tailnet"
)

const (
	DirectionIncoming = "incoming"
	DirectionOutgoing = "outgoing"
)

type Service struct {
	store   *store.Store
	node    tailnet.Node
	version string
	notify  notify.Notifier

	mu           sync.Mutex
	OnIncoming   func(protocol.IncomingPairPrompt)
	OnPaired     func(protocol.Device)
	OnUnpaired   func(nodeID string)
	pollInterval time.Duration
}

func NewService(st *store.Store, node tailnet.Node, version string, n notify.Notifier) *Service {
	if n == nil {
		n = notify.NoopNotifier{}
	}
	return &Service{store: st, node: node, version: version, notify: n, pollInterval: 500 * time.Millisecond}
}

func (s *Service) localName() string {
	name, ok, err := s.store.GetSetting("device_name")
	if err != nil || !ok || name == "" {
		return "taildots"
	}
	return name
}

func (s *Service) localNodeID() string {
	if id, ok, err := s.store.GetSetting("device_id"); err == nil && ok && id != "" {
		return id
	}
	if st, err := s.node.Status(context.Background()); err == nil {
		return st.DeviceID
	}
	return ""
}

func (s *Service) HandleIncoming(ctx context.Context, remoteNodeID, remoteName string, payload protocol.PairRequestPayload) error {
	if remoteNodeID == "" {
		return &protocol.APIError{Code: protocol.CodeForbidden, Message: "unknown tailnet peer", Status: http.StatusForbidden}
	}
	if payload.RequestID == "" {
		return &protocol.APIError{Code: protocol.CodeBadRequest, Message: "request_id required", Status: http.StatusBadRequest}
	}
	if existing, err := s.store.GetDevice(remoteNodeID); err == nil && existing.Paired {
		return &protocol.APIError{Code: protocol.CodeAlreadyPaired, Message: "already paired", Status: http.StatusConflict}
	}
	now := time.Now()
	req := protocol.PairRequestRecord{
		ID:        payload.RequestID,
		Direction: DirectionIncoming,
		NodeID:    remoteNodeID,
		Name:      firstNonEmpty(remoteName, payload.Name),
		Grants:    protocol.DefaultGrantsForPeer(),
		Status:    protocol.StatusPending,
		CreatedAt: now,
		ExpiresAt: now.Add(protocol.PairRequestTTL),
	}
	if err := s.store.ExpirePairRequests(now); err != nil {
		return err
	}
	if pending, err := s.store.ListPairRequests(DirectionIncoming, protocol.StatusPending); err == nil {
		for _, old := range pending {
			if old.NodeID == remoteNodeID && old.ID != req.ID {
				_ = s.store.UpdatePairRequestStatus(old.ID, protocol.StatusExpiredReq)
			}
		}
	}
	if err := s.store.CreatePairRequest(req); err != nil {
		return err
	}
	prompt := protocol.IncomingPairPrompt{
		RequestID: req.ID,
		NodeID:    req.NodeID,
		Name:      req.Name,
		Grants:    req.Grants,
		ExpiresAt: req.ExpiresAt,
	}
	if s.notify != nil {
		_ = s.notify.Notify("taildots pairing request", req.Name+" wants to pair")
	}
	s.mu.Lock()
	cb := s.OnIncoming
	s.mu.Unlock()
	if cb != nil {
		cb(prompt)
	}
	return nil
}

func (s *Service) ListIncoming(ctx context.Context) ([]protocol.IncomingPairPrompt, error) {
	_ = s.store.ExpirePairRequests(time.Now())
	reqs, err := s.store.ListPairRequests(DirectionIncoming, protocol.StatusPending)
	if err != nil {
		return nil, err
	}
	now := time.Now()
	out := make([]protocol.IncomingPairPrompt, 0, len(reqs))
	for _, r := range reqs {
		if r.ExpiresAt.After(now) {
			out = append(out, protocol.IncomingPairPrompt{RequestID: r.ID, NodeID: r.NodeID, Name: r.Name, Grants: r.Grants, ExpiresAt: r.ExpiresAt})
		}
	}
	return out, nil
}

func (s *Service) Approve(ctx context.Context, requestID string, grants protocol.Grants) (protocol.Device, error) {
	s.mu.Lock()
	req, err := s.store.GetPairRequest(requestID)
	if err != nil {
		s.mu.Unlock()
		if errors.Is(err, store.ErrNotFound) {
			return protocol.Device{}, &protocol.APIError{Code: protocol.CodeNotFound, Message: "pair request not found", Status: http.StatusNotFound}
		}
		return protocol.Device{}, err
	}
	if req.Direction != DirectionIncoming {
		s.mu.Unlock()
		return protocol.Device{}, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "not an incoming request", Status: http.StatusBadRequest}
	}
	if req.Status == protocol.StatusExpiredReq || (req.Status == protocol.StatusPending && time.Now().After(req.ExpiresAt)) {
		if req.Status != protocol.StatusExpiredReq {
			_ = s.store.UpdatePairRequestStatus(req.ID, protocol.StatusExpiredReq)
		}
		s.mu.Unlock()
		return protocol.Device{}, &protocol.APIError{Code: protocol.CodeExpired, Message: "pair request expired", Status: http.StatusGone}
	}
	if req.Status != protocol.StatusPending {
		s.mu.Unlock()
		return protocol.Device{}, &protocol.APIError{Code: protocol.CodeConflict, Message: "request is " + req.Status, Status: http.StatusConflict}
	}
	peerToken, err := protocol.RandomToken()
	if err != nil {
		s.mu.Unlock()
		return protocol.Device{}, err
	}
	localToken, err := protocol.RandomToken()
	if err != nil {
		s.mu.Unlock()
		return protocol.Device{}, err
	}
	if err := s.store.SetDevicePaired(req.NodeID, req.Name, grants, protocol.HashToken(peerToken), localToken); err != nil {
		s.mu.Unlock()
		return protocol.Device{}, err
	}
	_ = s.store.CreatePairRequest(protocol.PairRequestRecord{
		ID: req.ID, Direction: req.Direction, NodeID: req.NodeID, Name: req.Name,
		Grants: grants, Status: "approved", CreatedAt: req.CreatedAt, ExpiresAt: req.ExpiresAt,
	})
	if err := s.store.SetPairRequestTokens(req.ID, peerToken, localToken); err != nil {
		s.mu.Unlock()
		return protocol.Device{}, err
	}
	dev, err := s.store.GetDevice(req.NodeID)
	cb := s.OnPaired
	s.mu.Unlock()
	if err != nil {
		return protocol.Device{}, err
	}
	if s.notify != nil {
		_ = s.notify.Notify("taildots paired", "Paired with "+dev.Name)
	}
	if cb != nil {
		cb(dev)
	}
	return dev, nil
}

func (s *Service) Deny(ctx context.Context, requestID, reason string) error {
	req, err := s.store.GetPairRequest(requestID)
	if err != nil {
		if errors.Is(err, store.ErrNotFound) {
			return &protocol.APIError{Code: protocol.CodeNotFound, Message: "pair request not found", Status: http.StatusNotFound}
		}
		return err
	}
	if req.Direction != DirectionIncoming {
		return &protocol.APIError{Code: protocol.CodeBadRequest, Message: "not an incoming request", Status: http.StatusBadRequest}
	}
	if req.Status != protocol.StatusPending {
		return &protocol.APIError{Code: protocol.CodeConflict, Message: "request is " + req.Status, Status: http.StatusConflict}
	}
	return s.store.UpdatePairRequestStatus(requestID, protocol.StatusDenied)
}

// HandleStatus serves the initiator's poll for an outgoing pairing request.
func (s *Service) HandleStatus(ctx context.Context, remoteNodeID, requestID string) (*protocol.PairApproveResponse, error) {
	req, err := s.store.GetPairRequest(requestID)
	if err != nil {
		if errors.Is(err, store.ErrNotFound) {
			return nil, &protocol.APIError{Code: protocol.CodeNotFound, Message: "pair request not found", Status: http.StatusNotFound}
		}
		return nil, err
	}
	if req.Direction != DirectionIncoming || req.NodeID != remoteNodeID {
		return nil, &protocol.APIError{Code: protocol.CodeForbidden, Message: "request does not belong to this peer", Status: http.StatusForbidden}
	}
	if req.Status == protocol.StatusPending && time.Now().After(req.ExpiresAt) {
		_ = s.store.UpdatePairRequestStatus(req.ID, protocol.StatusExpiredReq)
		req.Status = protocol.StatusExpiredReq
	}
	switch req.Status {
	case "approved":
		peerToken, localToken, err := s.store.GetPairRequestTokens(req.ID)
		if err != nil {
			return nil, err
		}
		return &protocol.PairApproveResponse{
			Status:     "approved",
			Grants:     req.Grants,
			DeviceName: s.localName(),
			NodeID:     s.localNodeID(),
			PeerToken:  peerToken,
			LocalToken: localToken,
		}, nil
	case protocol.StatusDenied:
		return &protocol.PairApproveResponse{Status: protocol.StatusDenied}, nil
	case protocol.StatusExpiredReq:
		return &protocol.PairApproveResponse{Status: protocol.StatusExpired}, nil
	default:
		return &protocol.PairApproveResponse{Status: req.Status}, nil
	}
}

func (s *Service) Initiate(ctx context.Context, target protocol.Device) (protocol.Device, error) {
	if target.NodeID == "" {
		return protocol.Device{}, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "target node id required", Status: http.StatusBadRequest}
	}
	if target.Paired {
		return protocol.Device{}, &protocol.APIError{Code: protocol.CodeAlreadyPaired, Message: "already paired", Status: http.StatusConflict}
	}
	requestID, err := protocol.RandomID()
	if err != nil {
		return protocol.Device{}, err
	}
	now := time.Now()
	rec := protocol.PairRequestRecord{
		ID: requestID, Direction: DirectionOutgoing, NodeID: target.NodeID, Name: target.Name,
		Status: protocol.StatusPending, CreatedAt: now, ExpiresAt: now.Add(protocol.PairRequestTTL),
	}
	if err := s.store.CreatePairRequest(rec); err != nil {
		return protocol.Device{}, err
	}
	client := protocol.NewPeerClient(s.node, target.NodeID)
	req := protocol.PairRequestPayload{RequestID: requestID, Name: s.localName(), Version: s.version}
	callCtx, cancel := context.WithTimeout(ctx, 5*time.Second)
	err = protocol.DoJSON(callCtx, client, http.MethodPost, "http://peer/v1/pair/request", "", req, nil)
	cancel()
	if err != nil {
		_ = s.store.UpdatePairRequestStatus(requestID, protocol.StatusFailed)
		return protocol.Device{}, pairTransportError(err)
	}
	pollCtx, cancelPoll := context.WithTimeout(ctx, protocol.PairRequestTTL+2*time.Second)
	defer cancelPoll()
	ticker := time.NewTicker(s.pollInterval)
	defer ticker.Stop()
	for {
		select {
		case <-pollCtx.Done():
			_ = s.store.UpdatePairRequestStatus(requestID, protocol.StatusExpiredReq)
			return protocol.Device{}, &protocol.APIError{Code: protocol.CodeExpired, Message: "pair request expired", Status: http.StatusGone}
		case <-ticker.C:
			var resp protocol.PairApproveResponse
			statusCtx, cancel := context.WithTimeout(pollCtx, 5*time.Second)
			err := protocol.DoJSON(statusCtx, client, http.MethodGet, "http://peer/v1/pair/"+requestID+"/status", "", nil, &resp)
			cancel()
			if err != nil {
				var ae *protocol.APIError
				if errors.As(err, &ae) && ae.Status >= 400 && ae.Status < 500 {
					return protocol.Device{}, ae
				}
				continue
			}
			switch resp.Status {
			case "approved":
				dev, err := s.completeOutgoing(target.NodeID, target.Name, requestID, &resp)
				if err != nil {
					return protocol.Device{}, err
				}
				return dev, nil
			case protocol.StatusDenied:
				_ = s.store.UpdatePairRequestStatus(requestID, protocol.StatusDenied)
				return protocol.Device{}, &protocol.APIError{Code: protocol.CodeDenied, Message: "pair request denied", Status: http.StatusForbidden}
			case protocol.StatusExpired:
				_ = s.store.UpdatePairRequestStatus(requestID, protocol.StatusExpiredReq)
				return protocol.Device{}, &protocol.APIError{Code: protocol.CodeExpired, Message: "pair request expired", Status: http.StatusGone}
			}
		}
	}
}

func (s *Service) completeOutgoing(nodeID, name, requestID string, resp *protocol.PairApproveResponse) (protocol.Device, error) {
	if resp.NodeID != "" && resp.NodeID != nodeID {
		return protocol.Device{}, &protocol.APIError{Code: protocol.CodeForbidden, Message: "pair response node mismatch", Status: http.StatusForbidden}
	}
	if resp.DeviceName != "" {
		name = resp.DeviceName
	}
	if name == "" {
		name = nodeID
	}
	// peer_token is what the initiator sends and local_token is what the peer sends.
	if err := s.store.SetDevicePaired(nodeID, name, resp.Grants, protocol.HashToken(resp.LocalToken), resp.PeerToken); err != nil {
		return protocol.Device{}, err
	}
	_ = s.store.UpdatePairRequestStatus(requestID, "approved")
	if !resp.Grants.Shell {
		_ = s.store.ClearShellTrust(nodeID)
	}
	dev, err := s.store.GetDevice(nodeID)
	if err != nil {
		return protocol.Device{}, err
	}
	if s.notify != nil {
		_ = s.notify.Notify("taildots paired", "Paired with "+dev.Name)
	}
	s.mu.Lock()
	cb := s.OnPaired
	s.mu.Unlock()
	if cb != nil {
		cb(dev)
	}
	return dev, nil
}

func (s *Service) Unpair(ctx context.Context, nodeID string) error {
	dev, err := s.store.GetDevice(nodeID)
	if err != nil {
		if errors.Is(err, store.ErrNotFound) {
			return &protocol.APIError{Code: protocol.CodeNotFound, Message: "device not found", Status: http.StatusNotFound}
		}
		return err
	}
	if !dev.Paired {
		return &protocol.APIError{Code: protocol.CodeBadRequest, Message: "device is not paired", Status: http.StatusBadRequest}
	}
	_, outgoing, err := s.store.GetDeviceTokens(nodeID)
	if err == nil && outgoing != "" {
		client := protocol.NewPeerClient(s.node, nodeID)
		callCtx, cancel := context.WithTimeout(ctx, 3*time.Second)
		_ = protocol.DoJSON(callCtx, client, http.MethodPost, "http://peer/v1/unpair", outgoing, protocol.PairUnpairPayload{NodeID: ""}, nil)
		cancel()
	}
	if err := s.store.SetDeviceUnpaired(nodeID); err != nil {
		return err
	}
	_ = s.store.ClearShellTrust(nodeID)
	if cb := s.OnUnpaired; cb != nil {
		cb(nodeID)
	}
	return nil
}

func (s *Service) HandleRemoteUnpair(nodeID string) error {
	if err := s.store.SetDeviceUnpaired(nodeID); err != nil {
		return err
	}
	_ = s.store.ClearShellTrust(nodeID)
	if cb := s.OnUnpaired; cb != nil {
		cb(nodeID)
	}
	return nil
}

func (s *Service) SetGrants(ctx context.Context, nodeID string, grants protocol.Grants) (protocol.Device, error) {
	dev, err := s.store.GetDevice(nodeID)
	if err != nil {
		if errors.Is(err, store.ErrNotFound) {
			return protocol.Device{}, &protocol.APIError{Code: protocol.CodeNotFound, Message: "device not found", Status: http.StatusNotFound}
		}
		return protocol.Device{}, err
	}
	if !dev.Paired {
		return protocol.Device{}, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "device is not paired", Status: http.StatusBadRequest}
	}
	if err := s.store.SetDeviceGrants(nodeID, grants); err != nil {
		return protocol.Device{}, err
	}
	if !grants.Shell {
		_ = s.store.ClearShellTrust(nodeID)
		if cb := s.OnUnpaired; cb != nil {
			cb(nodeID)
		}
	}
	return s.store.GetDevice(nodeID)
}

func pairTransportError(err error) error {
	var ae *protocol.APIError
	if errors.As(err, &ae) {
		return ae
	}
	msg := err.Error()
	if strings.Contains(msg, "refused") || strings.Contains(msg, "timeout") || strings.Contains(msg, "no route") || errors.Is(err, context.DeadlineExceeded) || errors.Is(err, tailnet.ErrOffline) {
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

func FormatRequest(r protocol.IncomingPairPrompt) string {
	return fmt.Sprintf("%s (%s)", r.Name, r.NodeID)
}
