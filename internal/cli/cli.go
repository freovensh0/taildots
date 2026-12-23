package cli

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"path/filepath"
	"strings"
	"time"

	"github.com/freovensh0/taildots/internal/config"
	"github.com/freovensh0/taildots/internal/daemon"
	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/shellclient"
	"github.com/freovensh0/taildots/internal/tui"
)

type usageError struct{ msg string }

func (e *usageError) Error() string { return e.msg }

func usagef(format string, args ...any) error {
	return &usageError{msg: fmt.Sprintf(format, args...)}
}

const shortUsage = `Usage:
  taildots                                open the TUI
  taildots up | down                      manage the systemd user service
  taildots status [--json]
  taildots login [--auth-key KEY | --auth-key-stdin] [--json]
  taildots rename NAME
  taildots devices [--json]
  taildots pair DEVICE [--json]
  taildots unpair DEVICE
  taildots grants DEVICE [--send on|off] [--clipboard on|off] [--shell on|off]
  taildots send DEVICE... (--text TEXT | --stdin | --file PATH...) [--json]
  taildots inbox [--json]
  taildots inbox show ID [--json]
  taildots inbox copy ID
  taildots inbox delete ID
  taildots clipboard status | on | off | DEVICE on|off
  taildots shell HOST [--cwd DIR] [--attach SESSION_ID] [--json]
  taildots shell requests [--json]
  taildots shell approve REQUEST_ID [--trust 15m] [--json]
  taildots shell deny REQUEST_ID [--json]
  taildots shell sessions [--json]
  taildots shell close SESSION_ID [--json]
  taildots exec HOST [--cwd DIR] [--timeout DURATION] [--json] -- CMD [ARGS...]
  taildots version [--json]
  taildots daemon --foreground`

func hasJSONFlag(args []string) bool {
	for _, a := range args {
		if a == "--json" || strings.HasPrefix(a, "--json=") {
			return true
		}
	}
	return false
}

func printJSON(w io.Writer, v any) {
	enc := json.NewEncoder(w)
	enc.SetIndent("", "  ")
	_ = enc.Encode(v)
}

func printJSONError(w io.Writer, code, message string) {
	_ = json.NewEncoder(w).Encode(map[string]any{
		"error": map[string]string{"code": code, "message": message},
	})
}

func Run(ctx context.Context, args []string, stdin io.Reader, stdout, stderr io.Writer, version string) int {
	if version != "" {
		versionVar = version
	}
	if len(args) == 0 {
		if err := tui.Run(ctx, version); err != nil {
			fmt.Fprintln(stderr, "error:", err)
			return 1
		}
		return 0
	}
	jsonMode := hasJSONFlag(args[1:])
	var err error
	switch args[0] {
	case "help", "--help", "-h":
		fmt.Fprintln(stdout, shortUsage)
		return 0
	case "version":
		err = cmdVersion(ctx, args[1:], stdout)
	case "daemon":
		err = cmdDaemon(ctx, args[1:], stderr, version)
	case "up":
		err = cmdUp(ctx, args[1:], stdout)
	case "down":
		err = cmdDown(ctx, args[1:], stdout)
	case "status":
		err = cmdStatus(ctx, args[1:], stdout)
	case "login":
		err = cmdLogin(ctx, args[1:], stdin, stdout, stderr, jsonMode)
	case "rename":
		err = cmdRename(ctx, args[1:], stdout)
	case "devices":
		err = cmdDevices(ctx, args[1:], stdout)
	case "pair":
		err = cmdPair(ctx, args[1:], stdout)
	case "unpair":
		err = cmdUnpair(ctx, args[1:], stdout)
	case "grants":
		err = cmdGrants(ctx, args[1:], stdout)
	case "send":
		err = cmdSend(ctx, args[1:], stdin, stdout)
	case "inbox":
		err = cmdInbox(ctx, args[1:], stdout)
	case "clipboard":
		err = cmdClipboard(ctx, args[1:], stdout)
	case "shell":
		err = cmdShell(ctx, args[1:], stdin, stdout, stderr)
	case "exec":
		err = cmdExec(ctx, args[1:], stdin, stdout, stderr)
	default:
		err = usagef("unknown command %q", args[0])
	}
	if err == nil {
		return 0
	}
	var exitErr *shellclient.ExitError
	if errors.As(err, &exitErr) {
		return shellclient.ClampExit(exitErr.Code)
	}
	return handleError(err, jsonMode, stdout, stderr)
}

func handleError(err error, jsonMode bool, stdout, stderr io.Writer) int {
	var se *shellclient.UsageError
	if errors.As(err, &se) {
		if jsonMode {
			printJSONError(stdout, "bad_request", se.Message)
		} else {
			fmt.Fprintln(stderr, "error:", se.Message)
		}
		return 2
	}
	var ue *usageError
	if errors.As(err, &ue) {
		if jsonMode {
			printJSONError(stdout, "bad_request", ue.msg)
		} else {
			fmt.Fprintln(stderr, "error:", ue.msg)
			fmt.Fprintln(stderr, shortUsage)
		}
		return 2
	}
	if errors.Is(err, daemon.ErrDaemonUnavailable) {
		msg := "daemon is not running; run: taildots up"
		if strings.Contains(err.Error(), "already") {
			msg = err.Error()
		}
		if jsonMode {
			printJSONError(stdout, "daemon_unavailable", msg)
		} else {
			fmt.Fprintln(stderr, "error:", msg)
		}
		return 3
	}
	var le *daemon.LocalError
	code := protocol.CodeInternal
	if errors.As(err, &le) {
		code = le.Code
	}
	if jsonMode {
		printJSONError(stdout, code, err.Error())
	} else {
		fmt.Fprintln(stderr, "error:", err.Error())
	}
	return 1
}

func defaultSocket() (string, error) {
	paths, err := config.DefaultPaths()
	if err != nil {
		return "", err
	}
	return paths.Socket, nil
}

func localCall(ctx context.Context, method string, params, out any) error {
	socket, err := defaultSocket()
	if err != nil {
		return err
	}
	return daemon.CallLocal(ctx, socket, method, params, out)
}

func cmdVersion(ctx context.Context, args []string, stdout io.Writer) error {
	p, err := parseFlags(args, nil, []string{"json"})
	if err != nil {
		return usagef("%v", err)
	}
	if len(p.Positionals) != 0 {
		return usagef("version takes no arguments")
	}
	if p.Bools["json"] {
		printJSON(stdout, map[string]string{"version": versionOrDefault(versionVar)})
		return nil
	}
	fmt.Fprintf(stdout, "taildots %s\n", versionOrDefault(versionVar))
	return nil
}

var versionVar = "0.1.0"

func versionOrDefault(v string) string {
	if v == "" {
		return "0.1.0"
	}
	return v
}

func cmdDaemon(ctx context.Context, args []string, stderr io.Writer, version string) error {
	p, err := parseFlags(args, nil, []string{"foreground"})
	if err != nil {
		return usagef("%v", err)
	}
	if len(p.Positionals) != 0 {
		return usagef("daemon takes no positional arguments")
	}
	paths, err := config.DefaultPaths()
	if err != nil {
		return err
	}
	core := daemon.NewCore(daemon.Options{Paths: paths, Version: version})
	if err := core.Start(ctx); err != nil {
		return err
	}
	fmt.Fprintln(stderr, "taildots daemon running")
	<-ctx.Done()
	_ = core.Stop()
	return nil
}

func cmdUp(ctx context.Context, args []string, stdout io.Writer) error {
	if len(args) != 0 {
		return usagef("up takes no arguments")
	}
	return runUp(ctx, stdout)
}

func cmdDown(ctx context.Context, args []string, stdout io.Writer) error {
	if len(args) != 0 {
		return usagef("down takes no arguments")
	}
	return runDown(ctx, stdout)
}

func cmdStatus(ctx context.Context, args []string, stdout io.Writer) error {
	p, err := parseFlags(args, nil, []string{"json"})
	if err != nil {
		return usagef("%v", err)
	}
	if len(p.Positionals) != 0 {
		return usagef("status takes no arguments")
	}
	callCtx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	var st protocol.StatusResponse
	if err := localCall(callCtx, "status", nil, &st); err != nil {
		return err
	}
	st.Service = systemdActive(ctx)
	if p.Bools["json"] {
		printJSON(stdout, st)
		return nil
	}
	fmt.Fprintf(stdout, "State: %s\n", st.State)
	if st.DeviceName != "" {
		fmt.Fprintf(stdout, "Device: %s", st.DeviceName)
		if st.DeviceID != "" {
			fmt.Fprintf(stdout, " (%s)", st.DeviceID)
		}
		fmt.Fprintln(stdout)
	}
	if st.AuthURL != "" {
		fmt.Fprintf(stdout, "Login URL: %s\n", st.AuthURL)
	}
	fmt.Fprintf(stdout, "Paired devices: %d (%d online)\n", st.PairedCount, st.OnlineCount)
	if st.Service != "" {
		fmt.Fprintf(stdout, "Service: %s\n", st.Service)
	}
	if st.Error != "" {
		fmt.Fprintf(stdout, "Error: %s\n", st.Error)
	}
	fmt.Fprintf(stdout, "Version: %s\n", st.Version)
	return nil
}

func cmdLogin(ctx context.Context, args []string, stdin io.Reader, stdout, stderr io.Writer, jsonMode bool) error {
	p, err := parseFlags(args, []string{"auth-key"}, []string{"auth-key-stdin", "json"})
	if err != nil {
		return usagef("%v", err)
	}
	if len(p.Positionals) != 0 {
		return usagef("login takes no positional arguments")
	}
	if p.has("auth-key") && p.Bools["auth-key-stdin"] {
		return usagef("--auth-key and --auth-key-stdin cannot be combined")
	}
	var key string
	if p.has("auth-key") {
		key = strings.TrimSpace(p.value("auth-key"))
	} else if p.Bools["auth-key-stdin"] {
		raw, err := io.ReadAll(stdin)
		if err != nil {
			return err
		}
		key = strings.TrimSpace(string(raw))
	}
	if p.Bools["auth-key-stdin"] && key == "" {
		return usagef("no auth key provided on stdin")
	}

	loginCtx, cancel := context.WithTimeout(ctx, 2*time.Minute+10*time.Second)
	defer cancel()
	var st protocol.StatusResponse
	loginParams := map[string]string{"auth_key": key}
	if err := localCall(loginCtx, "login", loginParams, &st); err != nil {
		return err
	}
	if st.State == string(stateRunning) {
		return outputLoginDone(stdout, st, jsonMode)
	}
	printedURL := ""
	if key != "" {
		deadline := time.Now().Add(30 * time.Second)
		for time.Now().Before(deadline) {
			if st.State == string(stateRunning) {
				return outputLoginDone(stdout, st, jsonMode)
			}
			if st.AuthURL != "" && time.Now().After(deadline.Add(-25*time.Second)) {
				break
			}
			select {
			case <-ctx.Done():
				return ctx.Err()
			case <-time.After(500 * time.Millisecond):
			}
			if err := localCall(loginCtx, "status", nil, &st); err != nil {
				return err
			}
		}
		if st.State == string(stateRunning) {
			return outputLoginDone(stdout, st, jsonMode)
		}
		msg := "auth key login did not complete"
		if st.AuthURL != "" {
			msg += "; open " + st.AuthURL + " to log in manually"
		}
		return &daemon.LocalError{Code: "login_failed", Message: msg}
	}
	// Browser flow: wait for login URL, print it, then poll until running.
	deadline := time.Now().Add(2 * time.Minute)
	for {
		if st.State == string(stateRunning) {
			return outputLoginDone(stdout, st, jsonMode)
		}
		if st.AuthURL != "" && st.AuthURL != printedURL {
			printedURL = st.AuthURL
			if jsonMode {
				fmt.Fprintf(stderr, "Open this URL to log in: %s\n", st.AuthURL)
			} else {
				fmt.Fprintf(stdout, "Open this URL to log in:\n%s\nWaiting for login...\n", st.AuthURL)
			}
		}
		if time.Now().After(deadline) {
			return &daemon.LocalError{Code: "login_timeout", Message: "login timed out waiting for browser login"}
		}
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(time.Second):
		}
		if err := localCall(loginCtx, "status", nil, &st); err != nil {
			return err
		}
	}
}

const stateRunning = "running"

func outputLoginDone(stdout io.Writer, st protocol.StatusResponse, jsonMode bool) error {
	if jsonMode {
		printJSON(stdout, st)
		return nil
	}
	if st.DeviceName != "" {
		fmt.Fprintf(stdout, "Logged in as %s", st.DeviceName)
		if st.DeviceID != "" {
			fmt.Fprintf(stdout, " (%s)", st.DeviceID)
		}
		fmt.Fprintln(stdout)
	} else {
		fmt.Fprintln(stdout, "Logged in")
	}
	return nil
}

func cmdRename(ctx context.Context, args []string, stdout io.Writer) error {
	p, err := parseFlags(args, nil, []string{"json"})
	if err != nil {
		return usagef("%v", err)
	}
	if len(p.Positionals) != 1 {
		return usagef("rename requires exactly one device name")
	}
	callCtx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	var st protocol.StatusResponse
	if err := localCall(callCtx, "rename", map[string]string{"name": p.Positionals[0]}, &st); err != nil {
		return err
	}
	if p.Bools["json"] {
		printJSON(stdout, st)
		return nil
	}
	fmt.Fprintf(stdout, "Renamed device to %s\n", st.DeviceName)
	return nil
}

func cmdDevices(ctx context.Context, args []string, stdout io.Writer) error {
	p, err := parseFlags(args, nil, []string{"json"})
	if err != nil {
		return usagef("%v", err)
	}
	if len(p.Positionals) != 0 {
		return usagef("devices takes no arguments")
	}
	callCtx, cancel := context.WithTimeout(ctx, 8*time.Second)
	defer cancel()
	var devices []protocol.Device
	if err := localCall(callCtx, "devices", map[string]bool{"refresh": true}, &devices); err != nil {
		return err
	}
	if devices == nil {
		devices = []protocol.Device{}
	}
	if p.Bools["json"] {
		printJSON(stdout, devices)
		return nil
	}
	if len(devices) == 0 {
		fmt.Fprintln(stdout, "No devices found on the tailnet yet.")
		return nil
	}
	fmt.Fprintf(stdout, "%-24s %-18s %-14s %s\n", "NAME", "STATE", "GRANTS", "NODE ID")
	for _, d := range devices {
		state := "unpaired"
		if d.Paired {
			if d.Online {
				state = "paired online"
			} else {
				state = "paired offline"
			}
		} else if d.Online {
			state = "unpaired online"
		} else {
			state = "unpaired offline"
		}
		fmt.Fprintf(stdout, "%-24s %-18s %-14s %s\n", d.Name, state, grantsShort(d.Grants), d.NodeID)
	}
	return nil
}

func grantsShort(g protocol.Grants) string {
	var parts []string
	if g.Send {
		parts = append(parts, "send")
	}
	if g.Clipboard {
		parts = append(parts, "clipboard")
	}
	if g.Shell {
		parts = append(parts, "shell")
	}
	if len(parts) == 0 {
		return "-"
	}
	return strings.Join(parts, ",")
}

func cmdPair(ctx context.Context, args []string, stdout io.Writer) error {
	p, err := parseFlags(args, nil, []string{"json"})
	if err != nil {
		return usagef("%v", err)
	}
	if len(p.Positionals) != 1 {
		return usagef("pair requires one device name or node id")
	}
	callCtx, cancel := context.WithTimeout(ctx, 2*time.Minute+10*time.Second)
	defer cancel()
	var dev protocol.Device
	if err := localCall(callCtx, "pair", map[string]string{"target": p.Positionals[0]}, &dev); err != nil {
		return err
	}
	if p.Bools["json"] {
		printJSON(stdout, dev)
		return nil
	}
	fmt.Fprintf(stdout, "Paired with %s (%s)\n", dev.Name, dev.NodeID)
	return nil
}

func cmdUnpair(ctx context.Context, args []string, stdout io.Writer) error {
	p, err := parseFlags(args, nil, []string{"json"})
	if err != nil {
		return usagef("%v", err)
	}
	if len(p.Positionals) != 1 {
		return usagef("unpair requires one device name or node id")
	}
	callCtx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	var res map[string]string
	if err := localCall(callCtx, "unpair", map[string]string{"target": p.Positionals[0]}, &res); err != nil {
		return err
	}
	if p.Bools["json"] {
		printJSON(stdout, res)
		return nil
	}
	fmt.Fprintf(stdout, "Unpaired %s\n", p.Positionals[0])
	return nil
}

func parseOnOff(v string) (bool, error) {
	switch strings.ToLower(strings.TrimSpace(v)) {
	case "on", "true", "yes", "1":
		return true, nil
	case "off", "false", "no", "0":
		return false, nil
	default:
		return false, fmt.Errorf("expected on or off, got %q", v)
	}
}

func cmdGrants(ctx context.Context, args []string, stdout io.Writer) error {
	p, err := parseFlags(args, []string{"send", "clipboard", "shell"}, []string{"json"})
	if err != nil {
		return usagef("%v", err)
	}
	if len(p.Positionals) != 1 {
		return usagef("grants requires one device name or node id")
	}
	target := p.Positionals[0]
	hasAny := p.has("send") || p.has("clipboard") || p.has("shell")
	var sendVal, clipboardVal, shellVal bool
	if hasAny {
		if p.has("send") {
			v, err := parseOnOff(p.value("send"))
			if err != nil {
				return usagef("--send: %v", err)
			}
			sendVal = v
		}
		if p.has("clipboard") {
			v, err := parseOnOff(p.value("clipboard"))
			if err != nil {
				return usagef("--clipboard: %v", err)
			}
			clipboardVal = v
		}
		if p.has("shell") {
			v, err := parseOnOff(p.value("shell"))
			if err != nil {
				return usagef("--shell: %v", err)
			}
			shellVal = v
		}
	}
	callCtx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	if !hasAny {
		var grants protocol.Grants
		if err := localCall(callCtx, "grants", map[string]any{"target": target, "set": false}, &grants); err != nil {
			return err
		}
		if p.Bools["json"] {
			printJSON(stdout, grants)
			return nil
		}
		fmt.Fprintf(stdout, "send: %s\nclipboard: %s\nshell: %s\n", onOff(grants.Send), onOff(grants.Clipboard), onOff(grants.Shell))
		return nil
	}
	var current protocol.Grants
	if err := localCall(callCtx, "grants", map[string]any{"target": target, "set": false}, &current); err != nil {
		return err
	}
	if p.has("send") {
		current.Send = sendVal
	}
	if p.has("clipboard") {
		current.Clipboard = clipboardVal
	}
	if p.has("shell") {
		current.Shell = shellVal
	}
	var dev protocol.Device
	if err := localCall(callCtx, "grants", map[string]any{
		"target": target, "set": true,
		"send": current.Send, "clipboard": current.Clipboard, "shell": current.Shell,
	}, &dev); err != nil {
		return err
	}
	if p.Bools["json"] {
		printJSON(stdout, dev)
		return nil
	}
	fmt.Fprintf(stdout, "Updated grants for %s: send=%s clipboard=%s shell=%s\n", dev.Name, onOff(dev.Grants.Send), onOff(dev.Grants.Clipboard), onOff(dev.Grants.Shell))
	return nil
}

func onOff(b bool) string {
	if b {
		return "on"
	}
	return "off"
}

func cmdSend(ctx context.Context, args []string, stdin io.Reader, stdout io.Writer) error {
	p, err := parseFlags(args, []string{"text", "file"}, []string{"stdin", "json"})
	if err != nil {
		return usagef("%v", err)
	}
	if len(p.Positionals) == 0 {
		return usagef("send requires at least one target device")
	}
	texts := p.values("text")
	files := p.values("file")
	useStdin := p.Bools["stdin"]
	if useStdin && len(texts) > 0 {
		return usagef("--text and --stdin cannot be combined")
	}
	var payloads []daemon.SendPayload
	for _, text := range texts {
		payloads = append(payloads, daemon.SendPayload{Kind: protocol.KindText, Text: text})
	}
	if useStdin {
		raw, err := io.ReadAll(stdin)
		if err != nil {
			return err
		}
		payloads = append(payloads, daemon.SendPayload{Kind: protocol.KindText, Text: string(raw)})
	}
	for _, f := range files {
		payloads = append(payloads, daemon.SendPayload{Path: f, Name: filepath.Base(f)})
	}
	if len(payloads) == 0 {
		return usagef("send requires --text, --stdin or --file")
	}
	var items []protocol.OutboxItem
	if err := localCall(ctx, "send", map[string]any{"targets": p.Positionals, "payloads": payloads}, &items); err != nil {
		return err
	}
	if items == nil {
		items = []protocol.OutboxItem{}
	}
	if p.Bools["json"] {
		printJSON(stdout, items)
		return nil
	}
	for _, it := range items {
		name := it.Name
		if name == "" {
			name = it.Kind
		}
		fmt.Fprintf(stdout, "queued %s -> %s (%s %s, %s)\n", it.ID, it.TargetName, it.Kind, name, it.Status)
	}
	return nil
}

func cmdInbox(ctx context.Context, args []string, stdout io.Writer) error {
	p, err := parseFlags(args, nil, []string{"json"})
	if err != nil {
		return usagef("%v", err)
	}
	callCtx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	if len(p.Positionals) == 0 {
		var items []protocol.InboxItem
		if err := localCall(callCtx, "inbox", nil, &items); err != nil {
			return err
		}
		if items == nil {
			items = []protocol.InboxItem{}
		}
		if p.Bools["json"] {
			printJSON(stdout, items)
			return nil
		}
		if len(items) == 0 {
			fmt.Fprintln(stdout, "Inbox is empty.")
			return nil
		}
		fmt.Fprintf(stdout, "%-12s %-4s %-8s %-18s %-10s %s\n", "ID", "DIR", "KIND", "PEER", "STATUS", "ITEM")
		for _, it := range items {
			label := it.Name
			if label == "" && it.Kind == protocol.KindText {
				label = snippet(it.Text, 40)
			}
			dir := "RECV"
			if it.Direction == "sent" {
				dir = "SENT"
			}
			fmt.Fprintf(stdout, "%-12s %-4s %-8s %-18s %-10s %s\n", shortID(it.ID), dir, it.Kind, truncate(it.PeerName, 18), it.Status, label)
		}
		fmt.Fprintln(stdout, "Use `taildots inbox show ID` for details.")
		return nil
	}
	if len(p.Positionals) != 2 {
		return usagef("usage: taildots inbox [show ID | copy ID | delete ID]")
	}
	action, id := p.Positionals[0], p.Positionals[1]
	switch action {
	case "show":
		var item protocol.InboxItem
		if err := localCall(callCtx, "inbox_show", map[string]string{"id": id}, &item); err != nil {
			return err
		}
		if p.Bools["json"] {
			printJSON(stdout, item)
			return nil
		}
		printInboxItem(stdout, item)
		return nil
	case "copy":
		var res map[string]string
		if err := localCall(callCtx, "inbox_copy", map[string]string{"id": id}, &res); err != nil {
			return err
		}
		if p.Bools["json"] {
			printJSON(stdout, res)
			return nil
		}
		fmt.Fprintf(stdout, "Copied text item %s to clipboard.\n", id)
		return nil
	case "delete":
		var res map[string]string
		if err := localCall(callCtx, "inbox_delete", map[string]string{"id": id}, &res); err != nil {
			return err
		}
		if p.Bools["json"] {
			printJSON(stdout, res)
			return nil
		}
		fmt.Fprintf(stdout, "Deleted item %s.\n", id)
		return nil
	default:
		return usagef("unknown inbox action %q", action)
	}
}

func printInboxItem(w io.Writer, item protocol.InboxItem) {
	fmt.Fprintf(w, "ID: %s\n", item.ID)
	dir := "received"
	if item.Direction == "sent" {
		dir = "sent"
	}
	fmt.Fprintf(w, "Direction: %s\n", dir)
	peerLabel := "from"
	if item.Direction == "sent" {
		peerLabel = "to"
	}
	fmt.Fprintf(w, "Peer: %s (%s %s)\n", item.PeerName, peerLabel, item.PeerID)
	fmt.Fprintf(w, "Kind: %s\n", item.Kind)
	fmt.Fprintf(w, "Status: %s\n", item.Status)
	fmt.Fprintf(w, "Size: %d bytes\n", item.Size)
	fmt.Fprintf(w, "Created: %s\n", item.CreatedAt.Format(time.RFC3339))
	fmt.Fprintf(w, "Expires: %s\n", item.ExpiresAt.Format(time.RFC3339))
	if item.Error != "" {
		fmt.Fprintf(w, "Error: %s\n", item.Error)
	}
	if item.Kind == protocol.KindText {
		fmt.Fprintf(w, "Text:\n%s\n", item.Text)
	} else {
		if item.Name != "" {
			fmt.Fprintf(w, "Name: %s\n", item.Name)
		}
		if item.Path != "" {
			fmt.Fprintf(w, "Path: %s\n", item.Path)
		}
	}
}

func shortID(id string) string {
	if len(id) > 12 {
		return id[:12]
	}
	return id
}

func snippet(s string, max int) string {
	s = strings.ReplaceAll(s, "\n", " ")
	s = strings.ReplaceAll(s, "\r", " ")
	s = strings.ReplaceAll(s, "\t", " ")
	return truncate(s, max)
}

func truncate(s string, max int) string {
	r := []rune(s)
	if len(r) <= max {
		return s
	}
	if max <= 1 {
		return string(r[:max])
	}
	return string(r[:max-1]) + "~"
}

func cmdClipboard(ctx context.Context, args []string, stdout io.Writer) error {
	p, err := parseFlags(args, nil, []string{"json"})
	if err != nil {
		return usagef("%v", err)
	}
	callCtx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	var info daemon.ClipboardInfo
	switch len(p.Positionals) {
	case 0:
		return usagef("usage: taildots clipboard status | on | off | DEVICE on|off")
	case 1:
		switch p.Positionals[0] {
		case "status":
			if err := localCall(callCtx, "clipboard_status", nil, &info); err != nil {
				return err
			}
		case "on", "off":
			v, _ := parseOnOff(p.Positionals[0])
			if err := localCall(callCtx, "clipboard_set_master", map[string]bool{"enabled": v}, &info); err != nil {
				return err
			}
		default:
			return usagef("usage: taildots clipboard status | on | off | DEVICE on|off")
		}
	case 2:
		v, err := parseOnOff(p.Positionals[1])
		if err != nil {
			return usagef("clipboard: %v", err)
		}
		if err := localCall(callCtx, "clipboard_set_device", map[string]any{"device": p.Positionals[0], "enabled": v}, &info); err != nil {
			return err
		}
	default:
		return usagef("usage: taildots clipboard status | on | off | DEVICE on|off")
	}
	if p.Bools["json"] {
		printJSON(stdout, info)
		return nil
	}
	printClipboardInfo(stdout, info)
	return nil
}

func printClipboardInfo(w io.Writer, info daemon.ClipboardInfo) {
	fmt.Fprintf(w, "Master: %s\n", onOff(info.Status.MasterEnabled))
	fmt.Fprintf(w, "Tool: %s\n", info.Status.Tool)
	if info.Status.ToolError != "" {
		fmt.Fprintf(w, "Tool error: %s\n", info.Status.ToolError)
	}
	if info.Status.LastSyncUnix > 0 {
		fmt.Fprintf(w, "Last sync: %s\n", time.Unix(info.Status.LastSyncUnix, 0).Format(time.RFC3339))
	}
	if info.Status.LastError != "" {
		fmt.Fprintf(w, "Last error: %s\n", info.Status.LastError)
	}
	if len(info.Devices) == 0 {
		fmt.Fprintln(w, "Devices: none paired")
		return
	}
	fmt.Fprintln(w, "Devices:")
	for _, d := range info.Devices {
		fmt.Fprintf(w, "  %s: auto-sync %s, clipboard grant %s\n", d.Name, onOff(d.Enabled), onOff(d.Grant))
	}
}
