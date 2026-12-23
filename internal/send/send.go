package send

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math/rand"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/freovensh0/taildots/internal/config"
	"github.com/freovensh0/taildots/internal/notify"
	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/store"
	"github.com/freovensh0/taildots/internal/tailnet"
)

type ComposePayload struct {
	Kind       string
	Name       string
	Text       string
	MIME       string
	SourcePath string
}

type Service struct {
	store        *store.Store
	node         tailnet.Node
	version      string
	sink         Sink
	transfersDir string
	notify       notify.Notifier
	exportDir    func() (string, error)

	wake chan struct{}

	mu       sync.Mutex
	inFlight map[string]bool
	outSem   chan struct{}

	recv *Receiver
}

func NewService(st *store.Store, node tailnet.Node, version string, sink Sink, transfersDir string, n notify.Notifier) *Service {
	if n == nil {
		n = notify.NoopNotifier{}
	}
	if sink == nil {
		sink = LinuxSink{Dir: config.DefaultDownloadDir}
	}
	if transfersDir == "" {
		transfersDir = filepath.Join(os.TempDir(), "taildots-transfers")
	}
	s := &Service{
		store:        st,
		node:         node,
		version:      version,
		sink:         sink,
		transfersDir: transfersDir,
		notify:       n,
		exportDir:    config.DefaultDownloadDir,
		wake:         make(chan struct{}, 1),
		inFlight:     map[string]bool{},
		outSem:       make(chan struct{}, protocol.MaxConcurrentOut),
	}
	s.recv = NewReceiver(st, sink, transfersDir, n)
	return s
}

func (s *Service) Receiver() *Receiver { return s.recv }

func (s *Service) Notifier() notify.Notifier { return s.notify }

func (s *Service) DownloadDir() (string, error) { return s.exportDir() }

func (s *Service) SetDownloadDir(fn func() (string, error)) {
	if fn != nil {
		s.exportDir = fn
	}
}

func (s *Service) Wake() {
	select {
	case s.wake <- struct{}{}:
	default:
	}
}

func (s *Service) Enqueue(targets []protocol.Device, payload ComposePayload) ([]protocol.OutboxItem, error) {
	if len(targets) == 0 {
		return nil, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "at least one target device is required", Status: http.StatusBadRequest}
	}
	if err := s.validatePayload(&payload); err != nil {
		return nil, err
	}
	var sha string
	var size int64
	switch payload.Kind {
	case protocol.KindText:
		size = int64(len(payload.Text))
		sum := sha256.Sum256([]byte(payload.Text))
		sha = hex.EncodeToString(sum[:])
	default:
		info, err := os.Stat(payload.SourcePath)
		if err != nil {
			return nil, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "source file not accessible", Status: http.StatusBadRequest}
		}
		if info.IsDir() {
			return nil, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "source path is a directory", Status: http.StatusBadRequest}
		}
		if info.Size() > protocol.MaxFileBytes {
			return nil, &protocol.APIError{Code: protocol.CodeTooLarge, Message: "file exceeds 10 GB limit", Status: http.StatusRequestEntityTooLarge}
		}
		size = info.Size()
		sha, err = hashFile(payload.SourcePath)
		if err != nil {
			return nil, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "could not read source file", Status: http.StatusBadRequest}
		}
		payload.Name = SanitizeFilename(payload.Name)
	}
	now := time.Now()
	items := make([]protocol.OutboxItem, 0, len(targets))
	for _, target := range targets {
		if !target.Paired {
			return nil, &protocol.APIError{Code: protocol.CodeForbidden, Message: "device is not paired", Status: http.StatusForbidden}
		}
		if !target.Grants.Send {
			return nil, &protocol.APIError{Code: protocol.CodeForbidden, Message: "send permission is not granted for " + target.Name, Status: http.StatusForbidden}
		}
		id, err := protocol.RandomID()
		if err != nil {
			return nil, err
		}
		item := protocol.OutboxItem{
			ID:         id,
			TargetID:   target.NodeID,
			TargetName: target.Name,
			Kind:       payload.Kind,
			Name:       payload.Name,
			Size:       size,
			SHA256:     sha,
			Status:     protocol.StatusPending,
			CreatedAt:  now,
			UpdatedAt:  now,
			ExpiresAt:  now.Add(protocol.OutboxTTL),
		}
		text := ""
		if payload.Kind == protocol.KindText {
			text = payload.Text
		}
		if err := s.store.UpsertOutboxItem(item, text, payload.SourcePath); err != nil {
			return nil, err
		}
		items = append(items, item)
	}
	s.Wake()
	return items, nil
}

func (s *Service) validatePayload(p *ComposePayload) error {
	if p.Kind == "" {
		switch {
		case p.SourcePath != "":
			p.Kind = protocol.KindFile
			if p.MIME == "" {
				p.MIME = "application/octet-stream"
			}
		case p.Text != "":
			p.Kind = protocol.KindText
		default:
			return &protocol.APIError{Code: protocol.CodeBadRequest, Message: "no payload provided", Status: http.StatusBadRequest}
		}
	}
	switch p.Kind {
	case protocol.KindText:
		if strings.TrimSpace(p.Text) == "" {
			return &protocol.APIError{Code: protocol.CodeBadRequest, Message: "text must not be empty", Status: http.StatusBadRequest}
		}
		if len(p.Text) > protocol.MaxTextBytes {
			return &protocol.APIError{Code: protocol.CodeTooLarge, Message: "text exceeds 1 MB limit", Status: http.StatusRequestEntityTooLarge}
		}
	case protocol.KindImage, protocol.KindFile:
		if p.SourcePath == "" {
			return &protocol.APIError{Code: protocol.CodeBadRequest, Message: "file path is required", Status: http.StatusBadRequest}
		}
		if p.Name == "" {
			p.Name = filepath.Base(p.SourcePath)
		}
		if p.MIME == "" {
			p.MIME = "application/octet-stream"
		}
		if p.Kind == protocol.KindFile && strings.HasPrefix(p.MIME, "image/") {
			p.Kind = protocol.KindImage
		}
	default:
		return &protocol.APIError{Code: protocol.CodeBadRequest, Message: "unknown payload kind", Status: http.StatusBadRequest}
	}
	return nil
}

func hashFile(path string) (string, error) {
	f, err := os.Open(path)
	if err != nil {
		return "", err
	}
	defer f.Close()
	h := sha256.New()
	if _, err := io.Copy(h, f); err != nil {
		return "", err
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}

func (s *Service) Retry(ctx context.Context, id string) error {
	item, _, _, err := s.store.GetOutboxItem(id)
	if err != nil {
		if errors.Is(err, store.ErrNotFound) {
			return &protocol.APIError{Code: protocol.CodeNotFound, Message: "outbox item not found", Status: http.StatusNotFound}
		}
		return err
	}
	switch item.Status {
	case protocol.StatusFailed, protocol.StatusDenied, protocol.StatusCancelled:
	default:
		return &protocol.APIError{Code: protocol.CodeConflict, Message: "item cannot be retried from status " + item.Status, Status: http.StatusConflict}
	}
	now := time.Now()
	if err := s.store.RequeueOutbox(id, now, now.Add(protocol.OutboxTTL)); err != nil {
		return err
	}
	s.Wake()
	return nil
}

func (s *Service) Cancel(ctx context.Context, id string) error {
	item, _, _, err := s.store.GetOutboxItem(id)
	if err != nil {
		if errors.Is(err, store.ErrNotFound) {
			return &protocol.APIError{Code: protocol.CodeNotFound, Message: "outbox item not found", Status: http.StatusNotFound}
		}
		return err
	}
	if item.Status != protocol.StatusPending && item.Status != protocol.StatusSending {
		return &protocol.APIError{Code: protocol.CodeConflict, Message: "item is already " + item.Status, Status: http.StatusConflict}
	}
	return s.store.UpdateOutboxTerminal(id, protocol.StatusCancelled, "cancelled", time.Now().Add(protocol.HistoryTTL))
}

func (s *Service) ListOutbox() ([]protocol.OutboxItem, error) {
	items, err := s.store.ListOutboxItems()
	if err != nil {
		return nil, err
	}
	if items == nil {
		items = []protocol.OutboxItem{}
	}
	return items, nil
}

func (s *Service) Run(ctx context.Context) {
	_ = s.store.ResetSendingOutbox()
	_, _ = s.store.ExpireOutbox(time.Now())
	ticker := time.NewTicker(500 * time.Millisecond)
	defer ticker.Stop()
	for {
		s.dispatchDue(ctx)
		select {
		case <-ctx.Done():
			return
		case <-s.wake:
		case <-ticker.C:
		}
	}
}

func (s *Service) dispatchDue(ctx context.Context) {
	now := time.Now()
	items, err := s.store.DueOutbox(now)
	if err != nil {
		return
	}
	for _, item := range items {
		if ctx.Err() != nil {
			return
		}
		s.mu.Lock()
		if s.inFlight[item.ID] {
			s.mu.Unlock()
			continue
		}
		select {
		case s.outSem <- struct{}{}:
		default:
			s.mu.Unlock()
			return
		}
		s.inFlight[item.ID] = true
		s.mu.Unlock()
		go func(it protocol.OutboxItem) {
			defer func() {
				<-s.outSem
				s.mu.Lock()
				delete(s.inFlight, it.ID)
				s.mu.Unlock()
				s.Wake()
			}()
			s.process(ctx, it)
		}(item)
	}
}

func (s *Service) process(ctx context.Context, item protocol.OutboxItem) {
	current, text, sourcePath, err := s.store.GetOutboxItem(item.ID)
	if err != nil {
		return
	}
	if current.Status != protocol.StatusPending {
		return
	}
	attempts := current.Attempts + 1
	if err := s.store.UpdateOutboxState(item.ID, protocol.StatusSending, current.Progress, attempts, "", time.Time{}); err != nil {
		return
	}
	latest, _, _, err := s.store.GetOutboxItem(item.ID)
	if err != nil || latest.Status != protocol.StatusSending {
		return
	}
	target, err := s.store.GetDevice(current.TargetID)
	if err != nil || !target.Paired || !target.Grants.Send {
		currentAfter, _, _, _ := s.store.GetOutboxItem(item.ID)
		if currentAfter.Status == protocol.StatusCancelled {
			return
		}
		_ = s.store.UpdateOutboxTerminal(item.ID, protocol.StatusDenied, protocol.CodeForbidden, time.Now().Add(protocol.HistoryTTL))
		return
	}
	var deliveryErr error
	if current.Kind == protocol.KindText {
		deliveryErr = s.deliverText(ctx, item.ID, target, current, text)
	} else {
		deliveryErr = s.deliverFile(ctx, item.ID, target, current, sourcePath)
	}
	if deliveryErr == nil {
		after, _, _, err := s.store.GetOutboxItem(item.ID)
		if err != nil || after.Status == protocol.StatusCancelled {
			return
		}
		_ = s.store.UpdateOutboxTerminal(item.ID, protocol.StatusDelivered, "", time.Now().Add(protocol.HistoryTTL))
		return
	}
	s.failItem(ctx, item.ID, attempts, deliveryErr)
}

type permanentError struct {
	status string
	code   string
}

func (e *permanentError) Error() string { return e.code }

func (s *Service) failItem(ctx context.Context, id string, attempts int, deliveryErr error) {
	current, _, _, err := s.store.GetOutboxItem(id)
	if err != nil || current.Status == protocol.StatusCancelled {
		return
	}
	code := classifySendError(deliveryErr)
	switch code {
	case protocol.CodeForbidden, protocol.CodeUnauthorized, protocol.CodeDenied:
		_ = s.store.UpdateOutboxTerminal(id, protocol.StatusDenied, code, time.Now().Add(protocol.HistoryTTL))
		return
	case "source_missing", "source_changed", protocol.CodeTooLarge, protocol.CodeDiskFull, protocol.CodeChecksum:
		_ = s.store.UpdateOutboxTerminal(id, protocol.StatusFailed, code, time.Now().Add(protocol.HistoryTTL))
		return
	}
	now := time.Now()
	backoff := retryBackoff(attempts)
	if attempts >= 3 {
		backoff = 30*time.Second + time.Duration(rand.Int63n(int64(5*time.Second)))
	}
	next := now.Add(backoff)
	if next.After(current.ExpiresAt) {
		next = current.ExpiresAt
	}
	_ = s.store.UpdateOutboxRetry(id, attempts, code, next, current.ExpiresAt)
}

func retryBackoff(attempts int) time.Duration {
	switch attempts {
	case 1:
		return time.Second
	case 2:
		return 5 * time.Second
	default:
		return 30 * time.Second
	}
}

func classifySendError(err error) string {
	var pe *permanentError
	if errors.As(err, &pe) {
		return pe.code
	}
	var ae *protocol.APIError
	if errors.As(err, &ae) {
		return ae.Code
	}
	if errors.Is(err, tailnet.ErrOffline) {
		return protocol.CodeDeviceOffline
	}
	if errors.Is(err, context.DeadlineExceeded) || errors.Is(err, context.Canceled) {
		return "timeout"
	}
	msg := err.Error()
	if strings.Contains(msg, "connection refused") || strings.Contains(msg, "no route to host") || strings.Contains(msg, "connection reset") {
		return protocol.CodeDeviceOffline
	}
	return protocol.CodeInternal
}

func (s *Service) deliverText(ctx context.Context, id string, target protocol.Device, item protocol.OutboxItem, text string) error {
	_, token, err := s.store.GetDeviceTokens(target.NodeID)
	if err != nil || token == "" {
		return &protocol.APIError{Code: protocol.CodeForbidden, Message: "not paired", Status: http.StatusForbidden}
	}
	req := protocol.SendRequest{
		ID:   id,
		Kind: protocol.KindText,
		Text: text,
		Size: item.Size,
	}
	client := protocol.NewPeerClient(s.node, target.NodeID)
	callCtx, cancel := context.WithTimeout(ctx, 30*time.Second)
	defer cancel()
	var resp protocol.SendResponse
	if err := protocol.DoJSON(callCtx, client, http.MethodPost, "http://peer/v1/send", token, req, &resp); err != nil {
		return err
	}
	return nil
}

func (s *Service) deliverFile(ctx context.Context, id string, target protocol.Device, item protocol.OutboxItem, sourcePath string) error {
	_, token, err := s.store.GetDeviceTokens(target.NodeID)
	if err != nil || token == "" {
		return &protocol.APIError{Code: protocol.CodeForbidden, Message: "not paired", Status: http.StatusForbidden}
	}
	info, err := os.Stat(sourcePath)
	if err != nil {
		return &permanentError{status: protocol.StatusFailed, code: "source_missing"}
	}
	if info.Size() != item.Size {
		return &permanentError{status: protocol.StatusFailed, code: "source_changed"}
	}
	sum, err := hashFile(sourcePath)
	if err != nil {
		return &permanentError{status: protocol.StatusFailed, code: "source_missing"}
	}
	if item.SHA256 != "" && sum != item.SHA256 {
		return &permanentError{status: protocol.StatusFailed, code: "source_changed"}
	}
	client := protocol.NewPeerClient(s.node, target.NodeID)
	mime := mimeForKind(item.Kind, item.Name)
	createReq := protocol.SendRequest{
		ID:       item.ID,
		Kind:     item.Kind,
		Name:     item.Name,
		Size:     item.Size,
		MIME:     mime,
		SHA256:   sum,
		Transfer: true,
	}
	callCtx, cancel := context.WithTimeout(ctx, 30*time.Second)
	var created protocol.SendResponse
	err = protocol.DoJSON(callCtx, client, http.MethodPost, "http://peer/v1/transfers", token, createReq, &created)
	cancel()
	if err != nil {
		return err
	}
	if created.Status == protocol.StatusDelivered || created.Status == protocol.StatusReceived {
		return nil
	}
	offset := created.Offset
	f, err := os.Open(sourcePath)
	if err != nil {
		return &permanentError{status: protocol.StatusFailed, code: "source_missing"}
	}
	defer f.Close()
	buf := make([]byte, protocol.ChunkSize)
	for offset < item.Size {
		if err := ctx.Err(); err != nil {
			return err
		}
		n, readErr := io.ReadFull(f, buf[:minInt64(int64(len(buf)), item.Size-offset)])
		if readErr != nil && !errors.Is(readErr, io.ErrUnexpectedEOF) && !errors.Is(readErr, io.EOF) {
			return &permanentError{status: protocol.StatusFailed, code: "source_missing"}
		}
		if n == 0 {
			break
		}
		chunkCtx, cancelChunk := context.WithTimeout(ctx, protocol.UploadIdleTimeout)
		url := fmt.Sprintf("http://peer/v1/transfers/%s?offset=%d", item.ID, offset)
		req, reqErr := http.NewRequestWithContext(chunkCtx, http.MethodPut, url, bytes.NewReader(buf[:n]))
		if reqErr != nil {
			cancelChunk()
			return reqErr
		}
		req.Header.Set("Authorization", "Bearer "+token)
		req.Header.Set("Content-Type", "application/octet-stream")
		resp, doErr := client.Do(req)
		if doErr != nil {
			cancelChunk()
			return doErr
		}
		if resp.StatusCode >= 400 {
			apiErr := protocol.ReadAPIError(resp)
			cancelChunk()
			if ae, ok := apiErr.(*protocol.APIError); ok && ae.Code == protocol.CodeConflict {
				st, stErr := s.remoteTransferStatus(ctx, client, token, item.ID)
				if stErr != nil {
					return stErr
				}
				if st.Complete {
					return nil
				}
				offset = st.Offset
				if _, seekErr := f.Seek(offset, io.SeekStart); seekErr != nil {
					return seekErr
				}
				_ = s.store.UpdateOutboxState(id, protocol.StatusSending, offset, item.Attempts, "", time.Time{})
				continue
			}
			return apiErr
		}
		var st protocol.TransferStatus
		decodeErr := decodeJSONResponse(resp, &st)
		cancelChunk()
		if decodeErr != nil {
			return decodeErr
		}
		if st.Offset > offset {
			offset = st.Offset
		} else {
			offset += int64(n)
		}
		_ = s.store.UpdateOutboxState(id, protocol.StatusSending, offset, item.Attempts, "", time.Time{})
	}
	finCtx, cancelFin := context.WithTimeout(ctx, 2*time.Minute)
	defer cancelFin()
	var finResp protocol.SendResponse
	if err := protocol.DoJSON(finCtx, client, http.MethodPost, "http://peer/v1/transfers/"+item.ID+"/finalize", token, protocol.SendRequest{ID: item.ID}, &finResp); err != nil {
		return err
	}
	return nil
}

func (s *Service) remoteTransferStatus(ctx context.Context, client *http.Client, token, id string) (protocol.TransferStatus, error) {
	callCtx, cancel := context.WithTimeout(ctx, 30*time.Second)
	defer cancel()
	var st protocol.TransferStatus
	err := protocol.DoJSON(callCtx, client, http.MethodGet, "http://peer/v1/transfers/"+id, token, nil, &st)
	return st, err
}

func decodeJSONResponse(resp *http.Response, out any) error {
	defer resp.Body.Close()
	data, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if err != nil {
		return err
	}
	return json.Unmarshal(data, out)
}

func minInt64(a, b int64) int64 {
	if a < b {
		return a
	}
	return b
}

func mimeForKind(kind, name string) string {
	if kind == protocol.KindImage {
		switch strings.ToLower(filepath.Ext(name)) {
		case ".png":
			return "image/png"
		case ".jpg", ".jpeg":
			return "image/jpeg"
		case ".gif":
			return "image/gif"
		case ".webp":
			return "image/webp"
		default:
			return "image/*"
		}
	}
	return "application/octet-stream"
}

func classifyOSError(err error) error {
	if errors.Is(err, syscall.ENOSPC) || errors.Is(err, syscall.EDQUOT) {
		return &protocol.APIError{Code: protocol.CodeDiskFull, Message: "disk full", Status: http.StatusInsufficientStorage}
	}
	return err
}
