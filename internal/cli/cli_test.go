package cli

import (
	"bytes"
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/freovensh0/taildots/internal/clipboard"
	"github.com/freovensh0/taildots/internal/config"
	"github.com/freovensh0/taildots/internal/daemon"
	"github.com/freovensh0/taildots/internal/protocol"
	"github.com/freovensh0/taildots/internal/tailnet"
)

func TestParseFlags(t *testing.T) {
	p, err := parseFlags([]string{"target", "--json", "--text=hello", "--text", "world", "--file", "a b", "--", "--literal"}, []string{"text", "file"}, []string{"json", "stdin"})
	if err != nil {
		t.Fatal(err)
	}
	if len(p.Positionals) != 2 || p.Positionals[0] != "target" || p.Positionals[1] != "--literal" {
		t.Fatalf("positionals = %#v", p.Positionals)
	}
	if !p.Bools["json"] || !p.has("text") || p.value("text") != "world" || len(p.values("text")) != 2 {
		t.Fatalf("values = %#v bools=%#v", p.Values, p.Bools)
	}
	if p.value("file") != "a b" {
		t.Fatalf("file = %q", p.value("file"))
	}
	if _, err := parseFlags([]string{"--unknown"}, nil, nil); err == nil {
		t.Fatal("unknown long flag accepted")
	}
	if _, err := parseFlags([]string{"-x"}, nil, nil); err == nil {
		t.Fatal("unknown short flag accepted")
	}
	if _, err := parseFlags([]string{"--text"}, []string{"text"}, nil); err == nil {
		t.Fatal("missing value accepted")
	}
	if _, err := parseFlags([]string{"--json=maybe"}, nil, []string{"json"}); err == nil {
		t.Fatal("invalid bool value accepted")
	}
	p, err = parseFlags([]string{"--json=false"}, nil, []string{"json"})
	if err != nil || p.Bools["json"] {
		t.Fatalf("bool false = %#v err=%v", p.Bools, err)
	}
	if p, err = parseFlags([]string{"--json=1", "--stdin=yes"}, nil, []string{"json", "stdin"}); err != nil || !p.Bools["json"] || !p.Bools["stdin"] {
		t.Fatalf("bool true = %#v err=%v", p.Bools, err)
	}
	p, _ = parseFlags(nil, nil, nil)
	if p.value("missing") != "" || len(p.values("missing")) != 0 || p.has("missing") {
		t.Fatal("missing accessors should be zero")
	}
	for _, v := range []string{"on", "true", "yes", "1"} {
		got, err := parseOnOff(v)
		if err != nil || !got {
			t.Fatalf("parseOnOff(%q) = %v %v", v, got, err)
		}
	}
	for _, v := range []string{"off", "false", "no", "0"} {
		got, err := parseOnOff(v)
		if err != nil || got {
			t.Fatalf("parseOnOff(%q) = %v %v", v, got, err)
		}
	}
	if _, err := parseOnOff("maybe"); err == nil {
		t.Fatal("parseOnOff invalid accepted")
	}
}

func TestTextHelpersAndSystemdUnit(t *testing.T) {
	if shortID("short") != "short" || shortID("0123456789abcdef") != "0123456789ab" {
		t.Fatal("shortID mismatch")
	}
	if snippet("a\nb\tc", 10) != "a b c" {
		t.Fatalf("snippet = %q", snippet("a\nb\tc", 10))
	}
	if truncate("abcdef", 4) != "abc~" || truncate("abc", 4) != "abc" || truncate("abc", 1) != "a" || truncate("abc", 0) != "" {
		t.Fatalf("truncate mismatch: %q %q %q %q", truncate("abcdef", 4), truncate("abc", 4), truncate("abc", 1), truncate("abc", 0))
	}
	unit := systemdUnit("/usr/bin/taildots")
	for _, want := range []string{"ExecStart=/usr/bin/taildots daemon --foreground", "Restart=on-failure", "WantedBy=default.target"} {
		if !strings.Contains(unit, want) {
			t.Fatalf("unit missing %q:\n%s", want, unit)
		}
	}
	quoted := systemdUnit(`/opt/my "app"/taildots`)
	if !strings.Contains(quoted, `ExecStart="/opt/my \"app\"/taildots" daemon --foreground`) {
		t.Fatalf("quoted unit:\n%s", quoted)
	}
	if versionOrDefault("") != "0.1.0" || versionOrDefault("9.9.9") != "9.9.9" {
		t.Fatal("version fallback mismatch")
	}
	if grantsShort(protocol.Grants{}) != "-" || grantsShort(protocol.Grants{Send: true, Clipboard: true}) != "send,clipboard" {
		t.Fatal("grantsShort mismatch")
	}
	if onOff(true) != "on" || onOff(false) != "off" {
		t.Fatal("onOff mismatch")
	}
}

func runCLI(t *testing.T, args []string, stdin string) (int, string, string) {
	t.Helper()
	var stdout, stderr bytes.Buffer
	ctx, cancel := context.WithTimeout(context.Background(), 8*time.Second)
	defer cancel()
	code := Run(ctx, args, strings.NewReader(stdin), &stdout, &stderr, "0.1.0-test")
	return code, stdout.String(), stderr.String()
}

func TestRunWithoutDaemonAndUsage(t *testing.T) {
	root := t.TempDir()
	t.Setenv("XDG_CONFIG_HOME", filepath.Join(root, "config"))
	t.Setenv("XDG_DATA_HOME", filepath.Join(root, "data"))
	t.Setenv("XDG_RUNTIME_DIR", filepath.Join(root, "run"))
	if err := os.MkdirAll(filepath.Join(root, "run"), 0o700); err != nil {
		t.Fatal(err)
	}
	code, out, errOut := runCLI(t, []string{"version"}, "")
	if code != 0 || out != "taildots 0.1.0-test\n" || errOut != "" {
		t.Fatalf("version code=%d out=%q err=%q", code, out, errOut)
	}
	code, out, _ = runCLI(t, []string{"version", "--json"}, "")
	if code != 0 || !strings.Contains(out, `"0.1.0-test"`) {
		t.Fatalf("version json code=%d out=%q", code, out)
	}
	code, out, _ = runCLI(t, []string{"help"}, "")
	if code != 0 || !strings.Contains(out, "Usage:") {
		t.Fatalf("help code=%d out=%q", code, out)
	}
	code, out, errOut = runCLI(t, []string{"bogus"}, "")
	if code != 2 || !strings.Contains(errOut, "unknown command") || !strings.Contains(errOut, "Usage:") || out != "" {
		t.Fatalf("bogus code=%d out=%q err=%q", code, out, errOut)
	}
	code, out, _ = runCLI(t, []string{"bogus", "--json"}, "")
	if code != 2 || !strings.Contains(out, `"bad_request"`) {
		t.Fatalf("bogus json code=%d out=%q", code, out)
	}
	code, _, errOut = runCLI(t, []string{"status"}, "")
	if code != 3 || !strings.Contains(errOut, "daemon is not running") {
		t.Fatalf("status down code=%d err=%q", code, errOut)
	}
	code, out, _ = runCLI(t, []string{"status", "--json"}, "")
	if code != 3 || !strings.Contains(out, `"daemon_unavailable"`) {
		t.Fatalf("status json down code=%d out=%q", code, out)
	}
	code, _, errOut = runCLI(t, []string{"rename"}, "")
	if code != 2 || !strings.Contains(errOut, "rename requires") {
		t.Fatalf("rename missing code=%d err=%q", code, errOut)
	}
	code, _, errOut = runCLI(t, []string{"rename", "Bad Name"}, "")
	if code != 3 || !strings.Contains(errOut, "daemon is not running") {
		t.Fatalf("rename daemon down code=%d err=%q", code, errOut)
	}
	code, _, errOut = runCLI(t, []string{"daemon", "extra"}, "")
	if code != 2 || !strings.Contains(errOut, "daemon takes no positional") {
		t.Fatalf("daemon extra code=%d err=%q", code, errOut)
	}
	code, _, errOut = runCLI(t, []string{"login", "--auth-key", "x", "--auth-key-stdin"}, "")
	if code != 2 || !strings.Contains(errOut, "cannot be combined") {
		t.Fatalf("login conflict code=%d err=%q", code, errOut)
	}
	code, _, errOut = runCLI(t, []string{"login", "--auth-key-stdin"}, "   ")
	if code != 2 || !strings.Contains(errOut, "no auth key") {
		t.Fatalf("login empty stdin code=%d err=%q", code, errOut)
	}
	code, _, errOut = runCLI(t, []string{"send", "phone"}, "")
	if code != 2 || !strings.Contains(errOut, "requires --text") {
		t.Fatalf("send no payload code=%d err=%q", code, errOut)
	}
	code, _, errOut = runCLI(t, []string{"send", "--text", "x", "--stdin", "phone"}, "z")
	if code != 2 || !strings.Contains(errOut, "cannot be combined") {
		t.Fatalf("send conflict code=%d err=%q", code, errOut)
	}
	code, _, errOut = runCLI(t, []string{"send"}, "")
	if code != 2 || !strings.Contains(errOut, "at least one target") {
		t.Fatalf("send no target code=%d err=%q", code, errOut)
	}
	code, _, errOut = runCLI(t, []string{"grants", "phone", "--send", "maybe"}, "")
	if code != 2 || !strings.Contains(errOut, "--send") {
		t.Fatalf("grants invalid code=%d err=%q", code, errOut)
	}
	code, _, errOut = runCLI(t, []string{"clipboard", "phone", "maybe"}, "")
	if code != 2 || !strings.Contains(errOut, "clipboard") {
		t.Fatalf("clipboard invalid code=%d err=%q", code, errOut)
	}
	code, _, errOut = runCLI(t, []string{"inbox", "bogus", "id"}, "")
	if code != 2 || !strings.Contains(errOut, "unknown inbox action") {
		t.Fatalf("inbox bogus code=%d err=%q", code, errOut)
	}
	// Command-specific usage validation.
	for _, tc := range []struct {
		args []string
		want string
	}{
		{[]string{"version", "extra"}, "version takes no arguments"},
		{[]string{"status", "extra"}, "status takes no arguments"},
		{[]string{"devices", "extra"}, "devices takes no arguments"},
		{[]string{"pair"}, "pair requires"},
		{[]string{"unpair"}, "unpair requires"},
		{[]string{"grants"}, "grants requires"},
		{[]string{"inbox", "show"}, "usage: taildots inbox"},
		{[]string{"clipboard"}, "usage: taildots clipboard"},
		{[]string{"up", "extra"}, "up takes no arguments"},
		{[]string{"down", "extra"}, "down takes no arguments"},
	} {
		code, _, errOut = runCLI(t, tc.args, "")
		if code != 2 || !strings.Contains(errOut, tc.want) {
			t.Fatalf("%v code=%d err=%q want %q", tc.args, code, errOut, tc.want)
		}
	}
}

func startCLIDaemon(t *testing.T, status tailnet.Status) (*daemon.Core, config.Paths) {
	t.Helper()
	paths, err := config.DefaultPaths()
	if err != nil {
		t.Fatal(err)
	}
	node := &tailnet.MockNode{StatusVal: status, WhoIsMap: map[string][2]string{}}
	core := daemon.NewCore(daemon.Options{
		Paths:   paths,
		Version: "0.1.0-test",
		Node:    node,
		ClipboardAdapter: &clipboard.FuncAdapter{
			AdapterName: "test-tool",
			Manual:      true,
			WriteFunc:   func(ctx context.Context, text string) error { return nil },
			Unavailable: func() error { return nil },
		},
		DefaultHostname: "cli-host",
	})
	if err := core.Start(context.Background()); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = core.Stop() })
	return core, paths
}

func TestRunWithDaemonCommands(t *testing.T) {
	root := t.TempDir()
	t.Setenv("XDG_CONFIG_HOME", filepath.Join(root, "config"))
	t.Setenv("XDG_DATA_HOME", filepath.Join(root, "data"))
	t.Setenv("XDG_RUNTIME_DIR", filepath.Join(root, "run"))
	if err := os.MkdirAll(filepath.Join(root, "run"), 0o700); err != nil {
		t.Fatal(err)
	}
	startCLIDaemon(t, tailnet.Status{State: tailnet.StateRunning, DeviceID: "node-cli", DeviceName: "cli-host"})

	code, out, errOut := runCLI(t, []string{"status"}, "")
	if code != 0 || !strings.Contains(out, "State: running") || !strings.Contains(out, "Device: cli-host (node-cli)") || !strings.Contains(out, "Version: 0.1.0-test") {
		t.Fatalf("status code=%d out=%q err=%q", code, out, errOut)
	}
	code, out, _ = runCLI(t, []string{"status", "--json"}, "")
	if code != 0 || !strings.Contains(out, `"probe"`) && !strings.Contains(out, `"device_name": "cli-host"`) {
		t.Fatalf("status json code=%d out=%q", code, out)
	}
	code, out, errOut = runCLI(t, []string{"rename", "renamed-host"}, "")
	if code != 0 || !strings.Contains(out, "Renamed device to renamed-host") {
		t.Fatalf("rename code=%d out=%q err=%q", code, out, errOut)
	}
	code, out, _ = runCLI(t, []string{"devices", "--json"}, "")
	if code != 0 || strings.TrimSpace(out) != "[]" {
		t.Fatalf("devices json code=%d out=%q", code, out)
	}
	code, out, _ = runCLI(t, []string{"devices"}, "")
	if code != 0 || !strings.Contains(out, "No devices found") {
		t.Fatalf("devices code=%d out=%q", code, out)
	}
	code, out, errOut = runCLI(t, []string{"send", "phone", "--text", "hello", "--json"}, "")
	// device doesn't exist -> JSON error exit 1
	var env struct {
		Error struct{ Code, Message string } `json:"error"`
	}
	if code != 1 || json.Unmarshal([]byte(out), &env) != nil || env.Error.Code != protocol.CodeNotFound {
		t.Fatalf("send missing device code=%d out=%q err=%q", code, out, errOut)
	}
	code, _, errOut = runCLI(t, []string{"pair", "phone"}, "")
	if code != 1 || !strings.Contains(errOut, "not_found") {
		t.Fatalf("pair missing code=%d err=%q", code, errOut)
	}
	code, out, _ = runCLI(t, []string{"inbox", "--json"}, "")
	if code != 0 || strings.TrimSpace(out) != "[]" {
		t.Fatalf("inbox code=%d out=%q", code, out)
	}
	code, out, _ = runCLI(t, []string{"inbox"}, "")
	if code != 0 || !strings.Contains(out, "Inbox is empty") {
		t.Fatalf("inbox human code=%d out=%q", code, out)
	}
	code, out, errOut = runCLI(t, []string{"clipboard", "status"}, "")
	if code != 0 || !strings.Contains(out, "Master: off") || !strings.Contains(out, "Tool: test-tool") {
		t.Fatalf("clipboard status code=%d out=%q err=%q", code, out, errOut)
	}
	code, out, _ = runCLI(t, []string{"clipboard", "on"}, "")
	if code != 0 || !strings.Contains(out, "Master: on") || !strings.Contains(out, "Devices: none paired") {
		t.Fatalf("clipboard on code=%d out=%q", code, out)
	}
	code, out, _ = runCLI(t, []string{"clipboard", "off", "--json"}, "")
	if code != 0 || !strings.Contains(out, `"master_enabled": false`) {
		t.Fatalf("clipboard off json code=%d out=%q", code, out)
	}
	code, out, errOut = runCLI(t, []string{"login", "--auth-key", "tskey-test", "--json"}, "")
	if code != 0 || !strings.Contains(out, `"device_name": "renamed-host"`) {
		t.Fatalf("login key code=%d out=%q err=%q", code, out, errOut)
	}
	keyBytes, err := os.ReadFile(filepath.Join(root, "config", "taildots", "authkey"))
	if err != nil || strings.TrimSpace(string(keyBytes)) != "tskey-test" {
		t.Fatalf("authkey file = %q err=%v", string(keyBytes), err)
	}
	code, out, errOut = runCLI(t, []string{"login", "--auth-key-stdin"}, "tskey-stdin\n")
	if code != 0 || !strings.Contains(out, "Logged in as renamed-host") {
		t.Fatalf("login stdin code=%d out=%q err=%q", code, out, errOut)
	}
	code, _, errOut = runCLI(t, []string{"rename", "Bad Name"}, "")
	if code != 1 || !strings.Contains(errOut, "bad_request") {
		t.Fatalf("rename server rejection code=%d err=%q", code, errOut)
	}
}

func TestLoginNeedsLoginFlow(t *testing.T) {
	root := t.TempDir()
	t.Setenv("XDG_CONFIG_HOME", filepath.Join(root, "config"))
	t.Setenv("XDG_DATA_HOME", filepath.Join(root, "data"))
	t.Setenv("XDG_RUNTIME_DIR", filepath.Join(root, "run"))
	if err := os.MkdirAll(filepath.Join(root, "run"), 0o700); err != nil {
		t.Fatal(err)
	}
	startCLIDaemon(t, tailnet.Status{State: tailnet.StateNeedsLogin, DeviceID: "node-cli", DeviceName: "cli-host", AuthURL: "https://login.example/url"})
	// Auth key provided while daemon remains needs_login: command waits up to ~30s, so provide a context timeout via Run wrapper not possible here.
	// Instead test that browser status reports the URL quickly through status output.
	code, out, _ := runCLI(t, []string{"status"}, "")
	if code != 0 || !strings.Contains(out, "Login URL: https://login.example/url") {
		t.Fatalf("status needs login code=%d out=%q", code, out)
	}
	// Login with no key blocks for 2 minutes. Ensure it emits the URL before the context deadline.
	ctx, cancel := context.WithTimeout(context.Background(), 1200*time.Millisecond)
	defer cancel()
	var stdout, stderr bytes.Buffer
	code = Run(ctx, []string{"login"}, strings.NewReader(""), &stdout, &stderr, "0.1.0-test")
	if code == 0 || !strings.Contains(stdout.String(), "https://login.example/url") {
		t.Fatalf("browser login code=%d stdout=%q stderr=%q", code, stdout.String(), stderr.String())
	}
}

func TestSystemdUpDownWithFakeSystemctl(t *testing.T) {
	home := t.TempDir()
	bin := t.TempDir()
	log := filepath.Join(t.TempDir(), "systemctl.log")
	script := `#!/bin/sh
printf '%s\n' "$*" >> "$SYSTEMCTL_LOG"
if [ "$1" = "--user" ] && [ "$2" = "is-active" ]; then
  printf 'active\n'
fi
exit "${SYSTEMCTL_EXIT:-0}"
`
	if err := os.WriteFile(filepath.Join(bin, "systemctl"), []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}
	t.Setenv("HOME", home)
	t.Setenv("PATH", bin)
	t.Setenv("SYSTEMCTL_LOG", log)
	var stdout bytes.Buffer
	if err := runUp(context.Background(), &stdout); err != nil {
		t.Fatalf("runUp: %v", err)
	}
	if !strings.Contains(stdout.String(), "service enabled and started") {
		t.Fatalf("up output = %q", stdout.String())
	}
	unitPath := filepath.Join(home, ".config", "systemd", "user", "taildots.service")
	raw, err := os.ReadFile(unitPath)
	if err != nil {
		t.Fatalf("unit file: %v", err)
	}
	if !strings.Contains(string(raw), "daemon --foreground") {
		t.Fatalf("unit content = %s", string(raw))
	}
	calls, _ := os.ReadFile(log)
	if !strings.Contains(string(calls), "daemon-reload") || !strings.Contains(string(calls), "enable --now taildots") {
		t.Fatalf("systemctl calls = %q", string(calls))
	}
	if active := systemdActive(context.Background()); active != "active" {
		t.Fatalf("systemdActive = %q", active)
	}
	stdout.Reset()
	if err := runDown(context.Background(), &stdout); err != nil {
		t.Fatalf("runDown: %v", err)
	}
	if !strings.Contains(stdout.String(), "stopped and disabled") {
		t.Fatalf("down output = %q", stdout.String())
	}
	t.Setenv("SYSTEMCTL_EXIT", "1")
	if err := runUp(context.Background(), &stdout); err == nil || !strings.Contains(err.Error(), "foreground") {
		t.Fatalf("runUp failure = %v", err)
	}
	if err := runDown(context.Background(), &stdout); err == nil || !strings.Contains(err.Error(), "foreground") {
		t.Fatalf("runDown failure = %v", err)
	}
	t.Setenv("PATH", t.TempDir())
	if err := runUp(context.Background(), &stdout); err == nil || !strings.Contains(err.Error(), "systemctl --user is unavailable") {
		t.Fatalf("runUp missing systemctl = %v", err)
	}
	if err := runDown(context.Background(), &stdout); err == nil || !strings.Contains(err.Error(), "systemctl --user is unavailable") {
		t.Fatalf("runDown missing systemctl = %v", err)
	}
}

func TestShellCLIValidationAndJSONErrors(t *testing.T) {
	root := t.TempDir()
	t.Setenv("XDG_CONFIG_HOME", filepath.Join(root, "config"))
	t.Setenv("XDG_DATA_HOME", filepath.Join(root, "data"))
	t.Setenv("XDG_RUNTIME_DIR", filepath.Join(root, "run"))
	ctx := context.Background()
	var stdout, stderr bytes.Buffer
	code := Run(ctx, []string{"shell"}, strings.NewReader(""), &stdout, &stderr, "0.1.0-test")
	if code != 2 {
		t.Fatalf("shell no args code=%d out=%q err=%q", code, stdout.String(), stderr.String())
	}
	stdout.Reset()
	stderr.Reset()
	code = Run(ctx, []string{"shell", "laptop", "--cwd", "relative"}, strings.NewReader(""), &stdout, &stderr, "0.1.0-test")
	if code != 2 {
		t.Fatalf("shell relative cwd code=%d out=%q err=%q", code, stdout.String(), stderr.String())
	}
	stdout.Reset()
	stderr.Reset()
	code = Run(ctx, []string{"shell", "approve", "req", "--trust", "1h"}, strings.NewReader(""), &stdout, &stderr, "0.1.0-test")
	if code != 2 {
		t.Fatalf("shell trust too long code=%d out=%q err=%q", code, stdout.String(), stderr.String())
	}
	stdout.Reset()
	stderr.Reset()
	code = Run(ctx, []string{"shell", "requests"}, strings.NewReader(""), &stdout, &stderr, "0.1.0-test")
	if code != 3 {
		t.Fatalf("shell requests no daemon code=%d out=%q err=%q", code, stdout.String(), stderr.String())
	}
	stdout.Reset()
	stderr.Reset()
	code = Run(ctx, []string{"exec", "laptop"}, strings.NewReader(""), &stdout, &stderr, "0.1.0-test")
	if code != 2 {
		t.Fatalf("exec missing command code=%d out=%q err=%q", code, stdout.String(), stderr.String())
	}
	stdout.Reset()
	stderr.Reset()
	code = Run(ctx, []string{"exec", "laptop", "--timeout", "bad", "--", "echo", "hi"}, strings.NewReader(""), &stdout, &stderr, "0.1.0-test")
	if code != 2 {
		t.Fatalf("exec bad timeout code=%d out=%q err=%q", code, stdout.String(), stderr.String())
	}
}
