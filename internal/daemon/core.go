package daemon

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/freovensh0/taildots/internal/api"
	"github.com/freovensh0/taildots/internal/clipboard"
	"github.com/freovensh0/taildots/internal/config"
	"github.com/freovensh0/taildots/internal/notify"
	"github.com/freovensh0/taildots/internal/pair"
	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/send"
	"github.com/freovensh0/taildots/internal/shell"
	"github.com/freovensh0/taildots/internal/store"
	"github.com/freovensh0/taildots/internal/tailnet"
)

type Options struct {
	Paths              config.Paths
	Version            string
	Node               tailnet.Node
	Notifier           notify.Notifier
	Sink               send.Sink
	ClipboardAdapter   clipboard.Adapter
	TransfersDir       string
	DefaultHostname    string
	Port               int
	DisableLocalSocket bool
	ShellPath          string
	HomeDir            string
}

type Core struct {
	opts Options

	store       *store.Store
	node        tailnet.Node
	pair        *pair.Service
	send        *send.Service
	clipboard   *clipboard.Manager
	shell       *shell.Manager
	shellClient *shell.ClientHub
	api         *api.Server

	ctx    context.Context
	cancel context.CancelFunc
	wg     sync.WaitGroup

	localLn  net.Listener
	localSrv *http.Server
	peerLn   net.Listener
	peerSrv  *http.Server

	mu           sync.RWMutex
	status       protocol.StatusResponse
	lastState    string
	startingDone bool

	discoveryMu sync.Mutex
	clientMu    sync.Mutex
	done        chan struct{}
}

func NewCore(opts Options) *Core {
	return &Core{opts: opts, done: make(chan struct{})}
}

func (c *Core) Start(parent context.Context) error {
	if c.opts.Paths.ConfigDir == "" {
		paths, err := config.DefaultPaths()
		if err != nil {
			return err
		}
		c.opts.Paths = paths
	}
	if err := c.opts.Paths.Ensure(); err != nil {
		return err
	}
	if !c.opts.DisableLocalSocket && c.opts.Paths.Socket != "" {
		if conn, err := net.DialTimeout("unix", c.opts.Paths.Socket, 300*time.Millisecond); err == nil {
			_ = conn.Close()
			return errors.New("another taildots daemon is already running")
		}
	}
	if c.opts.Port == 0 {
		c.opts.Port = protocol.PeerPort
	}
	if c.opts.Notifier == nil {
		c.opts.Notifier = notify.Default()
	}
	if c.opts.TransfersDir == "" {
		c.opts.TransfersDir = filepath.Join(c.opts.Paths.DataDir, "transfers")
	}
	st, err := store.Open(c.opts.Paths.DBPath)
	if err != nil {
		return fmt.Errorf("open store: %w", err)
	}
	c.store = st
	deviceName, err := c.ensureDeviceName()
	if err != nil {
		_ = st.Close()
		return err
	}
	if c.opts.Node == nil {
		authKey := ""
		if raw, err := os.ReadFile(filepath.Join(c.opts.Paths.ConfigDir, "authkey")); err == nil {
			authKey = strings.TrimSpace(string(raw))
		}
		tsnode := tailnet.NewTSNetNode(tailnet.TSNetConfig{
			Dir:      c.opts.Paths.TSNetDir,
			Hostname: deviceName,
			AuthKey:  authKey,
			Port:     c.opts.Port,
		})
		tsnode.UpdateHostname(deviceName)
		c.node = tsnode
	} else {
		c.node = c.opts.Node
	}
	if c.opts.ClipboardAdapter == nil {
		c.opts.ClipboardAdapter = clipboard.DetectLinuxAdapter()
	}
	c.pair = pair.NewService(c.store, c.node, c.opts.Version, c.opts.Notifier)
	c.send = send.NewService(c.store, c.node, c.opts.Version, c.opts.Sink, c.opts.TransfersDir, c.opts.Notifier)
	c.clipboard = clipboard.NewManager(c.store, c.node, c.opts.ClipboardAdapter, c.opts.Notifier)
	if fa, ok := c.opts.ClipboardAdapter.(*clipboard.FuncAdapter); ok && fa.Manual {
		c.clipboard.SetManualInput(true)
	}
	c.shell = shell.NewManager(c.store, c.opts.Notifier)
	c.shell.SetPaths(c.opts.ShellPath, c.opts.HomeDir)
	c.shellClient = shell.NewClientHub(c.store, c.node)
	c.pair.OnUnpaired = func(nodeID string) {
		if c.shell != nil {
			c.shell.ClosePeer(nodeID)
		}
	}
	c.api = api.NewServer(c.store, c.node, c.pair, c.send, c.clipboard, c.opts.Version).WithShell(c.shell)
	c.status = protocol.StatusResponse{State: string(tailnet.StateStarting), DeviceName: deviceName, Version: c.opts.Version}

	c.ctx, c.cancel = context.WithCancel(parent)
	deviceID, _, _ := c.store.GetSetting("device_id")
	c.mu.Lock()
	c.status.DeviceID = strings.TrimSpace(deviceID)
	c.mu.Unlock()

	if err := c.node.Start(c.ctx); err != nil {
		c.setStatusError(err)
	}
	c.pollStatusOnce(c.ctx)

	if !c.opts.DisableLocalSocket {
		if err := c.startLocalServer(); err != nil {
			c.cleanup()
			return err
		}
	}
	c.startPeerServer()

	c.wg.Add(5)
	go func() { defer c.wg.Done(); c.send.Run(c.ctx) }()
	go func() { defer c.wg.Done(); c.clipboard.Run(c.ctx) }()
	go func() { defer c.wg.Done(); c.pollLoop() }()
	go func() { defer c.wg.Done(); c.discoveryLoop() }()
	go func() { defer c.wg.Done(); c.janitorLoop() }()
	if c.status.State == string(tailnet.StateRunning) {
		go c.RefreshDevices(context.Background())
	}
	return nil
}

func (c *Core) ensureDeviceName() (string, error) {
	if name, ok, err := c.store.GetSetting("device_name"); err == nil && ok && config.ValidateDeviceName(name) == nil {
		return name, nil
	}
	base := c.opts.DefaultHostname
	if base == "" {
		base, _ = os.Hostname()
	}
	name := sanitizeDeviceName(base)
	if name == "" {
		name = "taildots"
	}
	if err := c.store.SetSetting("device_name", name); err != nil {
		return "", err
	}
	return name, nil
}

func sanitizeDeviceName(raw string) string {
	var b strings.Builder
	lastHyphen := false
	for _, r := range strings.ToLower(raw) {
		ok := (r >= 'a' && r <= 'z') || (r >= '0' && r <= '9')
		if ok {
			b.WriteRune(r)
			lastHyphen = false
		} else if !lastHyphen && b.Len() > 0 {
			b.WriteByte('-')
			lastHyphen = true
		}
		if b.Len() >= 63 {
			break
		}
	}
	out := strings.Trim(b.String(), "-")
	if len(out) > 63 {
		out = strings.Trim(out[:63], "-")
	}
	return out
}

func (c *Core) startLocalServer() error {
	socket := c.opts.Paths.Socket
	if socket == "" {
		return errors.New("control socket path is empty")
	}
	if err := os.MkdirAll(filepath.Dir(socket), 0o700); err != nil {
		return err
	}
	if conn, err := net.DialTimeout("unix", socket, 300*time.Millisecond); err == nil {
		_ = conn.Close()
		return errors.New("another taildots daemon is already running")
	}
	_ = os.Remove(socket)
	ln, err := net.Listen("unix", socket)
	if err != nil {
		return fmt.Errorf("listen control socket: %w", err)
	}
	_ = os.Chmod(socket, 0o600)
	c.localLn = ln
	c.localSrv = &http.Server{Handler: c.localHandler()}
	c.wg.Add(1)
	go func() {
		defer c.wg.Done()
		_ = c.localSrv.Serve(ln)
	}()
	return nil
}

func (c *Core) startPeerServer() {
	ln, err := c.node.Listen(c.opts.Port)
	if err != nil {
		c.setStatusError(fmt.Errorf("peer listener: %w", err))
		return
	}
	srv := &http.Server{Handler: c.api.Handler(), ReadHeaderTimeout: 10 * time.Second}
	c.mu.Lock()
	c.peerLn = ln
	c.peerSrv = srv
	c.mu.Unlock()
	c.wg.Add(1)
	go func() {
		defer c.wg.Done()
		_ = srv.Serve(ln)
	}()
}

func (c *Core) restartPeerServer() {
	c.mu.Lock()
	oldSrv := c.peerSrv
	oldLn := c.peerLn
	c.peerSrv = nil
	c.peerLn = nil
	c.mu.Unlock()
	if oldSrv != nil {
		_ = oldSrv.Close()
	}
	if oldLn != nil {
		_ = oldLn.Close()
	}
	c.startPeerServer()
}

func (c *Core) pollLoop() {
	ticker := time.NewTicker(time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-c.ctx.Done():
			return
		case <-ticker.C:
			c.pollStatusOnce(c.ctx)
		}
	}
}

func (c *Core) pollStatusOnce(ctx context.Context) {
	stCtx, cancel := context.WithTimeout(ctx, 3*time.Second)
	defer cancel()
	st, err := c.node.Status(stCtx)
	if err != nil {
		c.mu.Lock()
		c.status.State = string(tailnet.StateOffline)
		c.status.Error = err.Error()
		c.mu.Unlock()
		return
	}
	c.mu.Lock()
	prev := c.lastState
	c.status.State = stateString(st.State)
	c.status.AuthURL = st.AuthURL
	c.status.Error = st.Error
	if st.DeviceID != "" {
		c.status.DeviceID = st.DeviceID
	}
	if name, ok, _ := c.store.GetSetting("device_name"); ok && name != "" {
		c.status.DeviceName = name
	} else if st.DeviceName != "" {
		c.status.DeviceName = st.DeviceName
	}
	nowState := c.status.State
	c.lastState = nowState
	deviceID := st.DeviceID
	c.mu.Unlock()
	if deviceID != "" {
		_ = c.store.SetSetting("device_id", deviceID)
	}
	if nowState == string(tailnet.StateRunning) && prev != nowState {
		go c.RefreshDevices(context.Background())
	}
}

func stateString(s tailnet.State) string {
	switch s {
	case tailnet.StateStarting:
		return string(tailnet.StateStarting)
	case tailnet.StateNeedsLogin:
		return string(tailnet.StateNeedsLogin)
	case tailnet.StateConnecting:
		return string(tailnet.StateConnecting)
	case tailnet.StateRunning:
		return string(tailnet.StateRunning)
	case tailnet.StateOffline:
		return string(tailnet.StateOffline)
	case tailnet.StateStopped:
		return string(tailnet.StateStopped)
	default:
		return string(tailnet.StateStarting)
	}
}

func (c *Core) setStatusError(err error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if err == nil {
		c.status.Error = ""
		return
	}
	c.status.Error = err.Error()
	if c.status.State == "" || c.status.State == string(tailnet.StateStarting) {
		c.status.State = string(tailnet.StateOffline)
	}
}

func (c *Core) Stop() error {
	c.mu.RLock()
	cancel := c.cancel
	c.mu.RUnlock()
	if cancel != nil {
		cancel()
	}
	return c.cleanup()
}

func (c *Core) cleanup() error {
	var firstErr error
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	c.mu.Lock()
	localSrv := c.localSrv
	peerSrv := c.peerSrv
	peerLn := c.peerLn
	c.mu.Unlock()
	if localSrv != nil {
		_ = localSrv.Shutdown(shutdownCtx)
	}
	if peerSrv != nil {
		_ = peerSrv.Shutdown(shutdownCtx)
	}
	if peerLn != nil {
		_ = peerLn.Close()
	}
	localBound := c.localLn != nil
	if c.localLn != nil {
		_ = c.localLn.Close()
		c.localLn = nil
	}
	if c.shell != nil {
		c.shell.Close()
	}
	if c.shellClient != nil {
		c.shellClient.CloseAll()
	}
	if c.node != nil {
		if err := c.node.Close(); err != nil && firstErr == nil {
			firstErr = err
		}
	}
	c.wg.Wait()
	if localBound && c.opts.Paths.Socket != "" {
		_ = os.Remove(c.opts.Paths.Socket)
	}
	if c.store != nil {
		if err := c.store.Close(); err != nil && firstErr == nil {
			firstErr = err
		}
	}
	return firstErr
}

func (c *Core) Status(ctx context.Context) protocol.StatusResponse {
	c.pollStatusOnce(ctx)
	devices, _ := c.store.ListDevices()
	paired, online := 0, 0
	for _, d := range devices {
		if d.Paired {
			paired++
			if d.Online {
				online++
			}
		}
	}
	c.mu.RLock()
	resp := c.status
	c.mu.RUnlock()
	resp.Version = c.opts.Version
	resp.PairedCount = paired
	resp.OnlineCount = online
	return resp
}

func (c *Core) Login(ctx context.Context, authKey string) (protocol.StatusResponse, error) {
	authKey = strings.TrimSpace(authKey)
	if authKey != "" {
		if err := writeAuthKey(c.opts.Paths.ConfigDir, authKey); err != nil {
			return protocol.StatusResponse{}, err
		}
	}
	name, _, _ := c.store.GetSetting("device_name")
	if tsnode, ok := c.node.(*tailnet.TSNetNode); ok {
		if authKey != "" {
			if err := tsnode.Authenticate(ctx, authKey, name); err != nil {
				c.setStatusError(err)
				return c.Status(ctx), err
			}
			c.restartPeerServer()
		} else {
			if err := tsnode.Start(ctx); err != nil {
				c.setStatusError(err)
				return c.Status(ctx), err
			}
		}
	} else if authKey != "" {
		if err := c.node.Start(ctx); err != nil {
			c.setStatusError(err)
			return c.Status(ctx), err
		}
		c.restartPeerServer()
	}
	return c.Status(ctx), nil
}

func writeAuthKey(configDir, key string) error {
	if err := os.MkdirAll(configDir, 0o700); err != nil {
		return err
	}
	path := filepath.Join(configDir, "authkey")
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, []byte(key+"\n"), 0o600); err != nil {
		return err
	}
	if err := os.Chmod(tmp, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, path)
}

func (c *Core) tailscaleRoutes() (tailnet.RouteCapability, error) {
	node, ok := c.node.(tailnet.RouteCapability)
	if !ok || node == nil {
		return nil, errors.New("Tailscale routes are not available.")
	}
	return node, nil
}

func (c *Core) TailscaleStatus(ctx context.Context) (tailnet.TailnetStatus, error) {
	node, err := c.tailscaleRoutes()
	if err != nil {
		return tailnet.TailnetStatus{}, err
	}
	return node.TailnetStatus(ctx)
}

func (c *Core) TailscaleDNSConfig(ctx context.Context) (tailnet.TailnetDNSConfig, error) {
	node, err := c.tailscaleRoutes()
	if err != nil {
		return tailnet.TailnetDNSConfig{Available: false}, err
	}
	return node.TailnetDNSConfig(ctx)
}

func (c *Core) TailscaleLoopback(ctx context.Context) (tailnet.LoopbackEndpoint, error) {
	node, err := c.tailscaleRoutes()
	if err != nil {
		return tailnet.LoopbackEndpoint{}, err
	}
	status, err := node.TailnetStatus(ctx)
	if err != nil {
		return tailnet.LoopbackEndpoint{}, tailnet.ErrLoopbackUnavailable
	}
	if !status.SignedIn || status.State != tailnet.StateRunning {
		return tailnet.LoopbackEndpoint{}, tailnet.ErrSignedOut
	}
	endpoint, err := node.Loopback(ctx)
	if err != nil {
		return tailnet.LoopbackEndpoint{}, tailnet.ErrLoopbackUnavailable
	}
	return endpoint, nil
}

func (c *Core) SetTailscaleExitNode(ctx context.Context, nodeID string) error {
	node, err := c.tailscaleRoutes()
	if err != nil {
		return err
	}
	return node.SetExitNode(ctx, nodeID)
}

func (c *Core) ClearTailscaleExitNode(ctx context.Context) error {
	node, err := c.tailscaleRoutes()
	if err != nil {
		return err
	}
	return node.ClearExitNode(ctx)
}

func (c *Core) Rename(ctx context.Context, name string) (protocol.StatusResponse, error) {
	if err := config.ValidateDeviceName(name); err != nil {
		return protocol.StatusResponse{}, &protocol.APIError{Code: protocol.CodeBadRequest, Message: err.Error(), Status: http.StatusBadRequest}
	}
	if err := c.store.SetSetting("device_name", name); err != nil {
		return protocol.StatusResponse{}, err
	}
	if tsnode, ok := c.node.(*tailnet.TSNetNode); ok {
		tsnode.UpdateHostname(name)
	}
	c.mu.Lock()
	c.status.DeviceName = name
	c.mu.Unlock()
	return c.Status(ctx), nil
}
