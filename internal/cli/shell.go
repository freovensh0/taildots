package cli

import (
	"context"
	"fmt"
	"io"
	"strings"
	"time"

	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/shellclient"
)

func shellBackend() (*shellclient.LocalBackend, error) {
	socket, err := defaultSocket()
	if err != nil {
		return nil, err
	}
	return shellclient.NewLocalBackend(socket), nil
}

func cmdShell(ctx context.Context, args []string, stdin io.Reader, stdout, stderr io.Writer) error {
	if len(args) > 0 && !strings.HasPrefix(args[0], "-") {
		switch args[0] {
		case "requests":
			return cmdShellRequests(ctx, args[1:], stdout)
		case "approve":
			return cmdShellApprove(ctx, args[1:], stdout)
		case "deny":
			return cmdShellDeny(ctx, args[1:], stdout)
		case "sessions":
			return cmdShellSessions(ctx, args[1:], stdout)
		case "close":
			return cmdShellClose(ctx, args[1:], stdout)
		}
	}
	return cmdShellOpen(ctx, args, stdin, stdout, stderr)
}

func cmdShellRequests(ctx context.Context, args []string, stdout io.Writer) error {
	p, err := parseFlags(args, nil, []string{"json"})
	if err != nil {
		return usagef("%v", err)
	}
	if len(p.Positionals) != 0 {
		return usagef("shell requests takes no arguments")
	}
	callCtx, cancel := context.WithTimeout(ctx, 6*time.Second)
	defer cancel()
	var list []protocol.IncomingShellApproval
	if err := localCall(callCtx, "shell_incoming", nil, &list); err != nil {
		return err
	}
	if list == nil {
		list = []protocol.IncomingShellApproval{}
	}
	if p.Bools["json"] {
		printJSON(stdout, list)
		return nil
	}
	if len(list) == 0 {
		fmt.Fprintln(stdout, "No pending shell requests.")
		return nil
	}
	for _, a := range list {
		detail := a.Cwd
		if len(a.Argv) > 0 {
			detail = strings.Join(a.Argv, " ")
		}
		fmt.Fprintf(stdout, "%s  %s  %s  %s  expires %s\n", a.ApprovalID, a.Name, a.Kind, detail, a.ExpiresAt.Format("15:04:05"))
	}
	return nil
}

func cmdShellApprove(ctx context.Context, args []string, stdout io.Writer) error {
	p, err := parseFlags(args, []string{"trust"}, []string{"json"})
	if err != nil {
		return usagef("%v", err)
	}
	if len(p.Positionals) != 1 {
		return usagef("shell approve requires a request id")
	}
	trust := false
	if p.has("trust") {
		d, err := time.ParseDuration(p.value("trust"))
		if err != nil || d <= 0 || d > protocol.ShellTrustDuration {
			return usagef("--trust must be a duration up to 15m")
		}
		trust = true
	}
	callCtx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	var resp protocol.ShellApprovalResponse
	if err := localCall(callCtx, "shell_approve", map[string]any{"request_id": p.Positionals[0], "trust": trust}, &resp); err != nil {
		return err
	}
	if p.Bools["json"] {
		printJSON(stdout, map[string]any{
			"approval_id": resp.ApprovalID,
			"status":      resp.Status,
			"session_id":  resp.SessionID,
			"error":       resp.Error,
		})
		return nil
	}
	if resp.Status == protocol.ShellStatusFailed {
		return &shellclient.ExitError{Code: 1}
	}
	fmt.Fprintf(stdout, "Approved %s (%s)\n", resp.ApprovalID, resp.Status)
	return nil
}

func cmdShellDeny(ctx context.Context, args []string, stdout io.Writer) error {
	p, err := parseFlags(args, nil, []string{"json"})
	if err != nil {
		return usagef("%v", err)
	}
	if len(p.Positionals) != 1 {
		return usagef("shell deny requires a request id")
	}
	callCtx, cancel := context.WithTimeout(ctx, 6*time.Second)
	defer cancel()
	var res map[string]string
	if err := localCall(callCtx, "shell_deny", map[string]string{"request_id": p.Positionals[0]}, &res); err != nil {
		return err
	}
	if p.Bools["json"] {
		printJSON(stdout, res)
		return nil
	}
	fmt.Fprintf(stdout, "Denied shell request %s.\n", p.Positionals[0])
	return nil
}

func cmdShellSessions(ctx context.Context, args []string, stdout io.Writer) error {
	p, err := parseFlags(args, nil, []string{"json"})
	if err != nil {
		return usagef("%v", err)
	}
	if len(p.Positionals) != 0 {
		return usagef("shell sessions takes no arguments")
	}
	callCtx, cancel := context.WithTimeout(ctx, 6*time.Second)
	defer cancel()
	var list []protocol.ShellSessionInfo
	if err := localCall(callCtx, "shell_sessions", nil, &list); err != nil {
		return err
	}
	if list == nil {
		list = []protocol.ShellSessionInfo{}
	}
	if p.Bools["json"] {
		printJSON(stdout, list)
		return nil
	}
	if len(list) == 0 {
		fmt.Fprintln(stdout, "No active shell sessions.")
		return nil
	}
	for _, s := range list {
		detail := s.Cwd
		if len(s.Argv) > 0 {
			detail = strings.Join(s.Argv, " ")
		}
		fmt.Fprintf(stdout, "%s  %s  %s  %s  %s\n", s.SessionID, s.PeerName, s.Kind, s.Status, detail)
	}
	return nil
}

func cmdShellClose(ctx context.Context, args []string, stdout io.Writer) error {
	p, err := parseFlags(args, nil, []string{"json"})
	if err != nil {
		return usagef("%v", err)
	}
	if len(p.Positionals) != 1 {
		return usagef("shell close requires a session id")
	}
	callCtx, cancel := context.WithTimeout(ctx, 6*time.Second)
	defer cancel()
	var res map[string]string
	if err := localCall(callCtx, "shell_close", map[string]string{"session_id": p.Positionals[0]}, &res); err != nil {
		return err
	}
	if p.Bools["json"] {
		printJSON(stdout, res)
		return nil
	}
	fmt.Fprintf(stdout, "Closed shell session %s.\n", p.Positionals[0])
	return nil
}

func cmdShellOpen(ctx context.Context, args []string, stdin io.Reader, stdout, stderr io.Writer) error {
	p, err := parseFlags(args, []string{"cwd", "attach"}, []string{"json"})
	if err != nil {
		return usagef("%v", err)
	}
	if len(p.Positionals) != 1 {
		return usagef("usage: taildots shell HOST [--cwd DIR] [--attach SESSION_ID]")
	}
	cwd, err := shellclient.NormalizeCwd(p.value("cwd"))
	if err != nil {
		return usagef("%v", err)
	}
	backend, err := shellBackend()
	if err != nil {
		return err
	}
	sr, err := shellclient.RunSession(ctx, backend, shellclient.SessionOptions{
		Target:   p.Positionals[0],
		Cwd:      cwd,
		AttachID: p.value("attach"),
		JSON:     p.Bools["json"],
		Stdin:    stdin,
		Stdout:   stdout,
		Stderr:   stderr,
	})
	if err != nil {
		return err
	}
	if p.Bools["json"] {
		printJSON(stdout, sr)
		return nil
	}
	if msg := shellclient.HumanSession(sr); msg != "" {
		fmt.Fprintln(stdout, msg)
	}
	if sr.ExitCode != 0 {
		return &shellclient.ExitError{Code: shellclient.ClampExit(sr.ExitCode)}
	}
	return nil
}

func cmdExec(ctx context.Context, args []string, stdin io.Reader, stdout, stderr io.Writer) error {
	jsonMode := hasJSONFlag(args)
	p, err := parseFlags(args, []string{"cwd", "timeout"}, []string{"json"})
	if err != nil {
		return usagef("%v", err)
	}
	if len(p.Positionals) < 2 {
		return usagef("usage: taildots exec HOST [--cwd DIR] [--timeout DURATION] [--json] -- CMD [ARGS...]")
	}
	host := p.Positionals[0]
	argv := p.Positionals[1:]
	if len(argv) == 0 || strings.TrimSpace(argv[0]) == "" {
		return usagef("exec requires a command after --")
	}
	cwd, err := shellclient.NormalizeCwd(p.value("cwd"))
	if err != nil {
		return usagef("%v", err)
	}
	var timeout time.Duration
	if p.has("timeout") {
		timeout, err = time.ParseDuration(p.value("timeout"))
		if err != nil || timeout <= 0 {
			return usagef("--timeout must be a positive duration")
		}
	}
	backend, err := shellBackend()
	if err != nil {
		return err
	}
	res, err := shellclient.RunExec(ctx, backend, shellclient.ExecOptions{
		Target:  host,
		Cwd:     cwd,
		Timeout: timeout,
		JSON:    jsonMode,
		Argv:    argv,
		Stdin:   stdin,
		Stdout:  stdout,
		Stderr:  stderr,
	})
	if err != nil {
		return err
	}
	if jsonMode {
		printJSON(stdout, res)
	}
	code := shellclient.ClampExit(res.ExitCode)
	if code != 0 {
		return &shellclient.ExitError{Code: code}
	}
	return nil
}
