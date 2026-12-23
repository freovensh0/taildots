package send

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/freovensh0/taildots/internal/notify"
	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/store"
)

type transferMeta struct {
	Request    protocol.SendRequest `json:"request"`
	SenderID   string               `json:"sender_id"`
	SenderName string               `json:"sender_name"`
	CreatedAt  time.Time            `json:"created_at"`
}

type Receiver struct {
	store  *store.Store
	sink   Sink
	dir    string
	notify notify.Notifier

	mu     sync.Mutex
	active map[string]bool
	slots  chan struct{}
}

func NewReceiver(st *store.Store, sink Sink, dir string, n notify.Notifier) *Receiver {
	if n == nil {
		n = notify.NoopNotifier{}
	}
	return &Receiver{
		store:  st,
		sink:   sink,
		dir:    dir,
		notify: n,
		active: map[string]bool{},
		slots:  make(chan struct{}, protocol.MaxConcurrentIn),
	}
}

func (r *Receiver) acquire(id string) bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.active[id] {
		return true
	}
	select {
	case r.slots <- struct{}{}:
		r.active[id] = true
		return true
	default:
		return false
	}
}

func (r *Receiver) release(id string) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.active[id] {
		delete(r.active, id)
		<-r.slots
	}
}

func (r *Receiver) isActive(id string) bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.active[id]
}

func validID(id string) bool {
	if len(id) == 0 || len(id) > 80 {
		return false
	}
	for i := 0; i < len(id); i++ {
		c := id[i]
		if (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_' {
			continue
		}
		return false
	}
	return true
}

func (r *Receiver) metaPath(id string) string { return filepath.Join(r.dir, id+".meta.json") }
func (r *Receiver) partPath(id string) string { return filepath.Join(r.dir, id+".part") }

func (r *Receiver) loadMeta(id string) (transferMeta, error) {
	var m transferMeta
	raw, err := os.ReadFile(r.metaPath(id))
	if err != nil {
		return m, err
	}
	if err := json.Unmarshal(raw, &m); err != nil {
		return m, err
	}
	return m, nil
}

func (r *Receiver) saveMeta(m transferMeta) error {
	if err := os.MkdirAll(r.dir, 0o700); err != nil {
		return err
	}
	raw, err := json.Marshal(m)
	if err != nil {
		return err
	}
	return os.WriteFile(r.metaPath(m.Request.ID), raw, 0o600)
}

func (r *Receiver) cleanupTransfer(id string) {
	_ = os.Remove(r.partPath(id))
	_ = os.Remove(r.metaPath(id))
	r.release(id)
}

func (r *Receiver) partSize(id string) int64 {
	info, err := os.Stat(r.partPath(id))
	if err != nil || info.IsDir() {
		return 0
	}
	return info.Size()
}

func validateTransferRequest(req protocol.SendRequest) error {
	if !validID(req.ID) {
		return &protocol.APIError{Code: protocol.CodeBadRequest, Message: "invalid transfer id", Status: http.StatusBadRequest}
	}
	if req.Kind != protocol.KindImage && req.Kind != protocol.KindFile {
		return &protocol.APIError{Code: protocol.CodeBadRequest, Message: "invalid transfer kind", Status: http.StatusBadRequest}
	}
	if req.Size < 0 || req.Size > protocol.MaxFileBytes {
		return &protocol.APIError{Code: protocol.CodeTooLarge, Message: "file exceeds 10 GB limit", Status: http.StatusRequestEntityTooLarge}
	}
	if req.SHA256 != "" && len(req.SHA256) != 64 {
		return &protocol.APIError{Code: protocol.CodeBadRequest, Message: "invalid sha256", Status: http.StatusBadRequest}
	}
	return nil
}

func (r *Receiver) CreateTransfer(ctx context.Context, sender protocol.Device, req protocol.SendRequest) (protocol.SendResponse, error) {
	if err := validateTransferRequest(req); err != nil {
		return protocol.SendResponse{}, err
	}
	if existing, err := r.store.GetInboxItem(req.ID); err == nil && existing.Direction == "in" {
		return protocol.SendResponse{ItemID: req.ID, TransferID: req.ID, Status: protocol.StatusReceived, Offset: existing.Size}, nil
	}
	meta, err := r.loadMeta(req.ID)
	if err == nil {
		if meta.SenderID != sender.NodeID {
			return protocol.SendResponse{}, &protocol.APIError{Code: protocol.CodeForbidden, Message: "transfer belongs to another peer", Status: http.StatusForbidden}
		}
		if !r.acquire(req.ID) {
			return protocol.SendResponse{}, &protocol.APIError{Code: protocol.CodeBusy, Message: "too many incoming transfers", Status: http.StatusTooManyRequests}
		}
		return protocol.SendResponse{
			ItemID: req.ID, TransferID: req.ID, Status: protocol.StatusPending, Offset: r.partSize(req.ID),
		}, nil
	}
	if !r.acquire(req.ID) {
		return protocol.SendResponse{}, &protocol.APIError{Code: protocol.CodeBusy, Message: "too many incoming transfers", Status: http.StatusTooManyRequests}
	}
	req.Name = SanitizeFilename(req.Name)
	meta = transferMeta{Request: req, SenderID: sender.NodeID, SenderName: sender.Name, CreatedAt: time.Now()}
	if err := r.saveMeta(meta); err != nil {
		r.release(req.ID)
		return protocol.SendResponse{}, err
	}
	if err := os.WriteFile(r.partPath(req.ID), nil, 0o600); err != nil {
		r.cleanupTransfer(req.ID)
		return protocol.SendResponse{}, classifyOSError(err)
	}
	return protocol.SendResponse{ItemID: req.ID, TransferID: req.ID, Status: protocol.StatusPending, Offset: 0}, nil
}

func (r *Receiver) Upload(sender protocol.Device, id string, offset int64, body io.Reader) (protocol.TransferStatus, error) {
	if !validID(id) {
		return protocol.TransferStatus{}, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "invalid transfer id", Status: http.StatusBadRequest}
	}
	meta, err := r.loadMeta(id)
	if err != nil {
		return protocol.TransferStatus{}, &protocol.APIError{Code: protocol.CodeNotFound, Message: "transfer not found", Status: http.StatusNotFound}
	}
	if meta.SenderID != sender.NodeID {
		return protocol.TransferStatus{}, &protocol.APIError{Code: protocol.CodeForbidden, Message: "transfer belongs to another peer", Status: http.StatusForbidden}
	}
	if existing, err := r.store.GetInboxItem(id); err == nil && existing.Direction == "in" {
		return protocol.TransferStatus{TransferID: id, Received: meta.Request.Size, Complete: true, Offset: meta.Request.Size}, nil
	}
	if !r.acquire(id) {
		return protocol.TransferStatus{}, &protocol.APIError{Code: protocol.CodeBusy, Message: "too many incoming transfers", Status: http.StatusTooManyRequests}
	}
	current := r.partSize(id)
	if offset != current {
		return protocol.TransferStatus{}, &protocol.APIError{Code: protocol.CodeConflict, Message: fmt.Sprintf("offset mismatch, expected %d", current), Status: http.StatusConflict}
	}
	data, readErr := io.ReadAll(io.LimitReader(body, protocol.ChunkSize+1))
	if readErr != nil {
		return protocol.TransferStatus{}, readErr
	}
	if len(data) > protocol.ChunkSize {
		return protocol.TransferStatus{}, &protocol.APIError{Code: protocol.CodeTooLarge, Message: "chunk exceeds 4 MiB", Status: http.StatusRequestEntityTooLarge}
	}
	if int64(len(data)) > meta.Request.Size-current {
		return protocol.TransferStatus{}, &protocol.APIError{Code: protocol.CodeTooLarge, Message: "upload exceeds declared size", Status: http.StatusRequestEntityTooLarge}
	}
	f, err := os.OpenFile(r.partPath(id), os.O_WRONLY|os.O_APPEND, 0o600)
	if err != nil {
		r.cleanupTransfer(id)
		return protocol.TransferStatus{}, classifyOSError(err)
	}
	if len(data) > 0 {
		if _, err := f.Write(data); err != nil {
			_ = f.Close()
			r.cleanupTransfer(id)
			return protocol.TransferStatus{}, classifyOSError(err)
		}
	}
	if err := f.Sync(); err != nil {
		_ = f.Close()
		r.cleanupTransfer(id)
		return protocol.TransferStatus{}, classifyOSError(err)
	}
	if err := f.Close(); err != nil {
		r.cleanupTransfer(id)
		return protocol.TransferStatus{}, classifyOSError(err)
	}
	now := r.partSize(id)
	return protocol.TransferStatus{TransferID: id, Received: now, Complete: false, Offset: now}, nil
}

func (r *Receiver) TransferStatus(sender protocol.Device, id string) (protocol.TransferStatus, error) {
	if !validID(id) {
		return protocol.TransferStatus{}, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "invalid transfer id", Status: http.StatusBadRequest}
	}
	meta, err := r.loadMeta(id)
	if err != nil {
		if existing, ierr := r.store.GetInboxItem(id); ierr == nil && existing.Direction == "in" {
			return protocol.TransferStatus{TransferID: id, Received: existing.Size, Complete: true, Offset: existing.Size}, nil
		}
		return protocol.TransferStatus{}, &protocol.APIError{Code: protocol.CodeNotFound, Message: "transfer not found", Status: http.StatusNotFound}
	}
	if meta.SenderID != sender.NodeID {
		return protocol.TransferStatus{}, &protocol.APIError{Code: protocol.CodeForbidden, Message: "transfer belongs to another peer", Status: http.StatusForbidden}
	}
	if existing, err := r.store.GetInboxItem(id); err == nil && existing.Direction == "in" {
		return protocol.TransferStatus{TransferID: id, Received: existing.Size, Complete: true, Offset: existing.Size}, nil
	}
	return protocol.TransferStatus{TransferID: id, Received: r.partSize(id), Complete: false, Offset: r.partSize(id)}, nil
}

func (r *Receiver) Finalize(ctx context.Context, sender protocol.Device, id string) (protocol.SendResponse, error) {
	if !validID(id) {
		return protocol.SendResponse{}, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "invalid transfer id", Status: http.StatusBadRequest}
	}
	meta, err := r.loadMeta(id)
	if err != nil {
		if existing, ierr := r.store.GetInboxItem(id); ierr == nil && existing.Direction == "in" {
			return protocol.SendResponse{ItemID: id, TransferID: id, Status: protocol.StatusReceived}, nil
		}
		return protocol.SendResponse{}, &protocol.APIError{Code: protocol.CodeNotFound, Message: "transfer not found", Status: http.StatusNotFound}
	}
	if meta.SenderID != sender.NodeID {
		return protocol.SendResponse{}, &protocol.APIError{Code: protocol.CodeForbidden, Message: "transfer belongs to another peer", Status: http.StatusForbidden}
	}
	if existing, err := r.store.GetInboxItem(id); err == nil && existing.Direction == "in" {
		r.cleanupTransfer(id)
		return protocol.SendResponse{ItemID: id, TransferID: id, Status: protocol.StatusReceived}, nil
	}
	if !r.acquire(id) {
		return protocol.SendResponse{}, &protocol.APIError{Code: protocol.CodeBusy, Message: "too many incoming transfers", Status: http.StatusTooManyRequests}
	}
	size := r.partSize(id)
	if size != meta.Request.Size {
		return protocol.SendResponse{}, &protocol.APIError{Code: protocol.CodeConflict, Message: fmt.Sprintf("incomplete transfer: have %d of %d bytes", size, meta.Request.Size), Status: http.StatusConflict}
	}
	sum, err := hashFile(r.partPath(id))
	if err != nil {
		r.cleanupTransfer(id)
		return protocol.SendResponse{}, err
	}
	if meta.Request.SHA256 != "" && sum != meta.Request.SHA256 {
		r.cleanupTransfer(id)
		return protocol.SendResponse{}, &protocol.APIError{Code: protocol.CodeChecksum, Message: "checksum mismatch", Status: http.StatusUnprocessableEntity}
	}
	publishedPath, finalName, err := r.sink.Publish(ctx, meta.Request.Name, r.partPath(id))
	if err != nil {
		r.cleanupTransfer(id)
		return protocol.SendResponse{}, classifyOSError(err)
	}
	if finalName == "" {
		finalName = SanitizeFilename(meta.Request.Name)
	}
	if publishedPath == "" {
		publishedPath = finalName
	}
	now := time.Now()
	item := protocol.InboxItem{
		ID:        id,
		Direction: "in",
		PeerID:    sender.NodeID,
		PeerName:  firstNonEmpty(sender.Name, meta.SenderName),
		Kind:      meta.Request.Kind,
		Name:      finalName,
		Path:      publishedPath,
		Size:      meta.Request.Size,
		SHA256:    sum,
		Status:    protocol.StatusReceived,
		CreatedAt: now,
		ExpiresAt: now.Add(protocol.HistoryTTL),
	}
	if err := r.store.SaveInboxItem(item); err != nil {
		return protocol.SendResponse{}, err
	}
	_ = os.Remove(r.partPath(id))
	_ = os.Remove(r.metaPath(id))
	r.release(id)
	_ = r.notify.Notify("taildots", fmt.Sprintf("New %s from %s: %s", item.Kind, item.PeerName, item.Name))
	return protocol.SendResponse{ItemID: id, TransferID: id, Status: protocol.StatusReceived}, nil
}

func (r *Receiver) ReceiveText(ctx context.Context, sender protocol.Device, req protocol.SendRequest) (protocol.SendResponse, error) {
	if req.ID == "" || !validID(req.ID) {
		return protocol.SendResponse{}, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "invalid item id", Status: http.StatusBadRequest}
	}
	if req.Kind != protocol.KindText {
		return protocol.SendResponse{}, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "send endpoint accepts text", Status: http.StatusBadRequest}
	}
	if strings.TrimSpace(req.Text) == "" {
		return protocol.SendResponse{}, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "text must not be empty", Status: http.StatusBadRequest}
	}
	if len(req.Text) > protocol.MaxTextBytes || req.Size > protocol.MaxTextBytes {
		return protocol.SendResponse{}, &protocol.APIError{Code: protocol.CodeTooLarge, Message: "text exceeds 1 MB limit", Status: http.StatusRequestEntityTooLarge}
	}
	if existing, err := r.store.GetInboxItem(req.ID); err == nil && existing.Direction == "in" {
		return protocol.SendResponse{ItemID: req.ID, Status: protocol.StatusReceived}, nil
	}
	sum := sha256.Sum256([]byte(req.Text))
	now := time.Now()
	item := protocol.InboxItem{
		ID:        req.ID,
		Direction: "in",
		PeerID:    sender.NodeID,
		PeerName:  sender.Name,
		Kind:      protocol.KindText,
		Text:      req.Text,
		Size:      int64(len(req.Text)),
		SHA256:    hex.EncodeToString(sum[:]),
		Status:    protocol.StatusReceived,
		CreatedAt: now,
		ExpiresAt: now.Add(protocol.HistoryTTL),
	}
	if err := r.store.SaveInboxItem(item); err != nil {
		return protocol.SendResponse{}, err
	}
	_ = r.notify.Notify("taildots", "New text from "+firstNonEmpty(sender.Name, "paired device"))
	return protocol.SendResponse{ItemID: req.ID, Status: protocol.StatusReceived}, nil
}

func (r *Receiver) CleanupTransfers(maxAge time.Duration) {
	entries, err := os.ReadDir(r.dir)
	if err != nil {
		return
	}
	now := time.Now()
	for _, e := range entries {
		if e.IsDir() || !strings.HasSuffix(e.Name(), ".meta.json") {
			continue
		}
		id := strings.TrimSuffix(e.Name(), ".meta.json")
		if r.isActive(id) {
			continue
		}
		meta, err := r.loadMeta(id)
		if err != nil {
			continue
		}
		if now.Sub(meta.CreatedAt) > maxAge {
			_ = os.Remove(r.partPath(id))
			_ = os.Remove(r.metaPath(id))
		}
	}
}

func firstNonEmpty(values ...string) string {
	for _, v := range values {
		if v != "" {
			return v
		}
	}
	return ""
}
