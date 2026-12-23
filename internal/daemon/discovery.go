package daemon

import (
	"context"
	"errors"
	"fmt"
	"sort"
	"strings"
	"time"

	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/send"
	"github.com/freovensh0/taildots/internal/store"
)

func (c *Core) janitorLoop() {
	c.runJanitor()
	ticker := time.NewTicker(10 * time.Minute)
	defer ticker.Stop()
	for {
		select {
		case <-c.ctx.Done():
			return
		case <-ticker.C:
			c.runJanitor()
		}
	}
}

func (c *Core) runJanitor() {
	now := time.Now()
	_, _ = c.store.ExpireOutbox(now)
	_, _ = c.store.ExpireInbox(now)
	_ = c.store.ExpirePairRequests(now)
	if c.shell != nil {
		c.shell.Reap(now)
	}
	c.send.Receiver().CleanupTransfers(24 * time.Hour)
}

func (c *Core) discoveryLoop() {
	ticker := time.NewTicker(protocol.DiscoveryRefresh)
	defer ticker.Stop()
	for {
		select {
		case <-c.ctx.Done():
			return
		case <-ticker.C:
			c.mu.RLock()
			state := c.status.State
			c.mu.RUnlock()
			if state == string(tailnetStateRunning) {
				c.RefreshDevices(c.ctx)
			}
		}
	}
}

const tailnetStateRunning = "running"

type probeResult struct {
	peer  peerKey
	hello protocol.HelloResponse
	ok    bool
}

type peerKey struct {
	NodeID string
	Name   string
	Online bool
}

func (c *Core) RefreshDevices(ctx context.Context) {
	c.discoveryMu.Lock()
	defer c.discoveryMu.Unlock()
	runCtx, cancel := context.WithTimeout(ctx, 6*time.Second)
	defer cancel()
	peers, err := c.node.Peers(runCtx)
	if err != nil {
		return
	}
	type peerInfo struct {
		NodeID string
		Name   string
		Online bool
	}
	infos := make([]peerInfo, 0, len(peers))
	online := make([]peerInfo, 0)
	for _, p := range peers {
		info := peerInfo{NodeID: p.NodeID, Name: p.Name, Online: p.Online}
		infos = append(infos, info)
		if p.Online {
			online = append(online, info)
		}
	}
	results := make(chan probeResult, len(online))
	for _, p := range online {
		go func(p peerInfo) {
			var hello protocol.HelloResponse
			client := protocol.NewPeerClient(c.node, p.NodeID)
			probeCtx, cancelProbe := context.WithTimeout(ctx, protocol.DiscoveryTimeout)
			err := protocol.DoJSON(probeCtx, client, "GET", "http://peer/v1/hello", "", nil, &hello)
			cancelProbe()
			ok := err == nil && strings.HasPrefix(hello.Protocol, "taildots/")
			results <- probeResult{peer: peerKey{NodeID: p.NodeID, Name: p.Name, Online: p.Online}, hello: hello, ok: ok}
		}(p)
	}
	probed := map[string]protocol.HelloResponse{}
	for range online {
		res := <-results
		if res.ok {
			probed[res.peer.NodeID] = res.hello
		}
	}
	existing, err := c.store.ListDevices()
	if err != nil {
		return
	}
	existingMap := map[string]protocol.Device{}
	for _, d := range existing {
		existingMap[d.NodeID] = d
	}
	now := time.Now()
	seen := map[string]bool{}
	for _, info := range infos {
		seen[info.NodeID] = true
		hello, ok := probed[info.NodeID]
		if ok {
			name := hello.Name
			if name == "" {
				name = info.Name
			}
			dev := existingMap[info.NodeID]
			dev.NodeID = info.NodeID
			if dev.NodeID == "" {
				dev.NodeID = info.NodeID
			}
			if dev.Name == "" || !dev.Paired {
				dev.Name = name
			}
			dev.Online = true
			dev.LastSeen = now
			if dev.CreatedAt.IsZero() {
				dev.CreatedAt = now
			}
			if dev.NodeID != "" && !dev.Paired && dev.Grants == (protocol.Grants{}) {
				dev.Grants = protocol.Grants{}
			}
			_ = c.store.UpsertDevice(dev)
		} else if ex, found := existingMap[info.NodeID]; found {
			ex.Online = false
			_ = c.store.UpsertDevice(ex)
		}
	}
	for _, ex := range existing {
		if seen[ex.NodeID] {
			continue
		}
		ex.Online = false
		_ = c.store.UpsertDevice(ex)
	}
}

func (c *Core) ListDevices(ctx context.Context, refresh bool) ([]protocol.Device, error) {
	if refresh {
		c.RefreshDevices(ctx)
	}
	devices, err := c.store.ListDevices()
	if err != nil {
		return nil, err
	}
	if devices == nil {
		devices = []protocol.Device{}
	}
	return devices, nil
}

func (c *Core) resolveTarget(target string) (protocol.Device, error) {
	target = strings.TrimSpace(target)
	if target == "" {
		return protocol.Device{}, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "device name required", Status: 400}
	}
	devices, err := c.store.ListDevices()
	if err != nil {
		return protocol.Device{}, err
	}
	var matches []protocol.Device
	for _, d := range devices {
		if d.NodeID == target || strings.EqualFold(d.Name, target) {
			matches = append(matches, d)
		}
	}
	if len(matches) == 0 {
		return protocol.Device{}, &protocol.APIError{Code: protocol.CodeNotFound, Message: "device not found: " + target, Status: 404}
	}
	if len(matches) > 1 {
		return protocol.Device{}, &protocol.APIError{Code: protocol.CodeConflict, Message: "ambiguous device: " + target, Status: 409}
	}
	return matches[0], nil
}

type SendPayload struct {
	Kind string `json:"kind"`
	Name string `json:"name,omitempty"`
	Text string `json:"text,omitempty"`
	MIME string `json:"mime,omitempty"`
	Path string `json:"path,omitempty"`
}

func (c *Core) SendRequest(ctx context.Context, targets []string, payloads []SendPayload) ([]protocol.OutboxItem, error) {
	if len(targets) == 0 {
		return nil, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "at least one target device is required", Status: 400}
	}
	if len(payloads) == 0 {
		return nil, &protocol.APIError{Code: protocol.CodeBadRequest, Message: "no payload provided", Status: 400}
	}
	devices := make([]protocol.Device, 0, len(targets))
	for _, t := range targets {
		dev, err := c.resolveTarget(t)
		if err != nil {
			return nil, err
		}
		devices = append(devices, dev)
	}
	var all []protocol.OutboxItem
	for _, p := range payloads {
		payload := send.ComposePayload{
			Kind:       p.Kind,
			Name:       p.Name,
			Text:       p.Text,
			MIME:       p.MIME,
			SourcePath: p.Path,
		}
		if payload.Kind == "" && payload.SourcePath != "" {
			payload.Kind = inferKind(p.Path, payload.MIME)
		}
		items, err := c.send.Enqueue(devices, payload)
		if err != nil {
			return nil, err
		}
		all = append(all, items...)
	}
	return all, nil
}

func inferKind(path, mime string) string {
	lower := strings.ToLower(mime)
	if strings.HasPrefix(lower, "image/") {
		return protocol.KindImage
	}
	ext := strings.ToLower(path)
	for _, img := range []string{".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp", ".heic", ".heif", ".svg"} {
		if strings.HasSuffix(ext, img) {
			return protocol.KindImage
		}
	}
	return protocol.KindFile
}

func (c *Core) listInbox() ([]protocol.InboxItem, error) {
	received, err := c.store.ListInboxItems()
	if err != nil {
		return nil, err
	}
	out := make([]protocol.InboxItem, 0, len(received))
	for _, it := range received {
		it.Direction = "in"
		out = append(out, it)
	}
	outbox, err := c.store.ListOutboxItems()
	if err != nil {
		return nil, err
	}
	for _, o := range outbox {
		item := protocol.InboxItem{
			ID:        o.ID,
			Direction: "sent",
			PeerID:    o.TargetID,
			PeerName:  o.TargetName,
			Kind:      o.Kind,
			Name:      o.Name,
			Size:      o.Size,
			SHA256:    o.SHA256,
			Status:    o.Status,
			Error:     o.Error,
			CreatedAt: o.CreatedAt,
			ExpiresAt: o.ExpiresAt,
		}
		if o.Kind == protocol.KindText {
			if _, text, _, err := c.store.GetOutboxItem(o.ID); err == nil {
				item.Text = text
			}
		}
		out = append(out, item)
	}
	sort.SliceStable(out, func(i, j int) bool { return out[i].CreatedAt.After(out[j].CreatedAt) })
	return out, nil
}

func (c *Core) getInboxItem(id string) (protocol.InboxItem, error) {
	item, err := c.store.GetInboxItem(id)
	if err == nil {
		item.Direction = "in"
		return item, nil
	}
	if !errors.Is(err, store.ErrNotFound) {
		return protocol.InboxItem{}, err
	}
	o, text, _, oerr := c.store.GetOutboxItem(id)
	if oerr != nil {
		if errors.Is(oerr, store.ErrNotFound) {
			return protocol.InboxItem{}, &protocol.APIError{Code: protocol.CodeNotFound, Message: "inbox item not found", Status: 404}
		}
		return protocol.InboxItem{}, oerr
	}
	item = protocol.InboxItem{
		ID: o.ID, Direction: "sent", PeerID: o.TargetID, PeerName: o.TargetName, Kind: o.Kind,
		Name: o.Name, Size: o.Size, SHA256: o.SHA256, Status: o.Status, Error: o.Error,
		CreatedAt: o.CreatedAt, ExpiresAt: o.ExpiresAt,
	}
	if o.Kind == protocol.KindText {
		item.Text = text
	}
	return item, nil
}

func (c *Core) deleteInboxItem(id string) error {
	if _, err := c.store.GetInboxItem(id); err == nil {
		return c.store.DeleteInboxItem(id)
	}
	o, _, _, err := c.store.GetOutboxItem(id)
	if err != nil {
		if errors.Is(err, store.ErrNotFound) {
			return &protocol.APIError{Code: protocol.CodeNotFound, Message: "inbox item not found", Status: 404}
		}
		return err
	}
	if o.Status == protocol.StatusPending || o.Status == protocol.StatusSending {
		return &protocol.APIError{Code: protocol.CodeConflict, Message: "cancel the pending item before deleting", Status: 409}
	}
	return c.store.DeleteOutboxItem(id)
}

func (c *Core) copyInboxItem(ctx context.Context, id string) error {
	item, err := c.store.GetInboxItem(id)
	if err != nil {
		if errors.Is(err, store.ErrNotFound) {
			return &protocol.APIError{Code: protocol.CodeNotFound, Message: "inbox item not found", Status: 404}
		}
		return err
	}
	if item.Kind != protocol.KindText {
		return &protocol.APIError{Code: protocol.CodeBadRequest, Message: "only text items can be copied", Status: 400}
	}
	if err := c.clipboard.CopyTextToLocal(ctx, item.Text); err != nil {
		return &protocol.APIError{Code: protocol.CodeInternal, Message: err.Error(), Status: 500}
	}
	return nil
}

type ClipboardDevice struct {
	NodeID  string `json:"node_id"`
	Name    string `json:"name"`
	Paired  bool   `json:"paired"`
	Enabled bool   `json:"enabled"`
	Grant   bool   `json:"grant"`
}

type ClipboardInfo struct {
	Status  protocol.ClipboardStatus `json:"status"`
	Devices []ClipboardDevice        `json:"devices"`
}

func (c *Core) ClipboardInfo() (ClipboardInfo, error) {
	devices, err := c.store.ListDevices()
	if err != nil {
		return ClipboardInfo{}, err
	}
	toggles, err := c.clipboard.DeviceToggles()
	if err != nil {
		return ClipboardInfo{}, err
	}
	info := ClipboardInfo{Status: c.clipboard.Status(), Devices: []ClipboardDevice{}}
	for _, d := range devices {
		if !d.Paired {
			continue
		}
		info.Devices = append(info.Devices, ClipboardDevice{
			NodeID: d.NodeID, Name: d.Name, Paired: d.Paired, Enabled: toggles[d.NodeID], Grant: d.Grants.Clipboard,
		})
	}
	return info, nil
}

func formatVersion(version string) string {
	if version == "" {
		return "dev"
	}
	return fmt.Sprintf("%s", version)
}
