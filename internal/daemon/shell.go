package daemon

import (
	"context"
	"encoding/base64"
	"time"

	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/shell"
)

func (c *Core) IncomingShellApprovals() ([]protocol.IncomingShellApproval, error) {
	if c.shell == nil {
		return []protocol.IncomingShellApproval{}, nil
	}
	list, err := c.shell.ListIncoming(time.Now())
	if err != nil {
		return nil, err
	}
	if list == nil {
		list = []protocol.IncomingShellApproval{}
	}
	return list, nil
}

func (c *Core) ApproveShell(ctx context.Context, id string, trust bool) (protocol.ShellApprovalResponse, error) {
	if c.shell == nil {
		return protocol.ShellApprovalResponse{}, &protocol.APIError{Code: protocol.CodeInternal, Message: "shell server unavailable", Status: 503}
	}
	return c.shell.Approve(id, trust)
}

func (c *Core) DenyShell(ctx context.Context, id string) error {
	if c.shell == nil {
		return &protocol.APIError{Code: protocol.CodeInternal, Message: "shell server unavailable", Status: 503}
	}
	return c.shell.Deny(id)
}

func (c *Core) ShellSessions() ([]protocol.ShellSessionInfo, error) {
	if c.shell == nil {
		return []protocol.ShellSessionInfo{}, nil
	}
	list := c.shell.Sessions()
	if list == nil {
		list = []protocol.ShellSessionInfo{}
	}
	return list, nil
}

func (c *Core) CloseShellSession(ctx context.Context, id string) error {
	if c.shell == nil {
		return &protocol.APIError{Code: protocol.CodeNotFound, Message: "session not found", Status: 404}
	}
	return c.shell.CloseSession(id)
}

func (c *Core) OpenShell(ctx context.Context, target, kind, cwd string, cols, rows int, argv []string) (protocol.ShellClientSession, error) {
	dev, err := c.resolveTarget(target)
	if err != nil {
		return protocol.ShellClientSession{}, err
	}
	s, err := c.shellClient.OpenApproval(ctx, dev, protocol.ShellRequestPayload{Kind: kind, Cwd: cwd, Cols: cols, Rows: rows, Argv: argv})
	if err != nil {
		return protocol.ShellClientSession{}, err
	}
	return s.Info(), nil
}

func (c *Core) AttachShellExisting(ctx context.Context, target, sessionID string, cols, rows int) (protocol.ShellClientSession, error) {
	dev, err := c.resolveTarget(target)
	if err != nil {
		return protocol.ShellClientSession{}, err
	}
	s, err := c.shellClient.AttachExisting(ctx, dev, sessionID, cols, rows)
	if err != nil {
		return protocol.ShellClientSession{}, err
	}
	return s.Info(), nil
}

func (c *Core) ShellClientStatus(ctx context.Context, localID string) (protocol.ShellClientSession, error) {
	return c.shellClient.Status(localID)
}

func (c *Core) AttachShell(ctx context.Context, localID string) (protocol.ShellClientSession, error) {
	if err := c.shellClient.Attach(ctx, localID, ""); err != nil {
		return protocol.ShellClientSession{}, err
	}
	return c.shellClient.Status(localID)
}

func (c *Core) WaitShellApproval(ctx context.Context, localID string) (protocol.ShellClientSession, error) {
	return c.shellClient.WaitApproval(ctx, localID)
}

func (c *Core) ReadShellFrame(ctx context.Context, localID string, wait time.Duration) (protocol.ShellFrame, error) {
	s, err := c.shellClient.Session(localID)
	if err != nil {
		return protocol.ShellFrame{}, err
	}
	if wait <= 0 {
		wait = 20 * time.Second
	}
	readCtx, cancel := context.WithTimeout(ctx, wait)
	defer cancel()
	kind, data, timeout, err := s.ReadFrame(readCtx)
	if err != nil {
		return protocol.ShellFrame{}, err
	}
	if timeout {
		return protocol.ShellFrame{Type: 0}, nil
	}
	return protocol.ShellFrame{Type: kind, Data: base64.StdEncoding.EncodeToString(data)}, nil
}

func (c *Core) WriteShell(localID string, kind byte, data []byte) error {
	return c.shellClient.Write(localID, kind, data)
}

func (c *Core) ResizeShell(localID string, cols, rows int) error {
	return c.shellClient.Resize(localID, cols, rows)
}

func (c *Core) DetachShell(localID string) error {
	return c.shellClient.Detach(localID)
}

func (c *Core) CancelShell(localID string) error {
	return c.shellClient.Cancel(localID)
}

func (c *Core) ShellClientSession(localID string) (*shell.ClientSession, error) {
	return c.shellClient.Session(localID)
}
