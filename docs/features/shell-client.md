---
feature: shell-client
release: v0.2.0
status: In progress
---

# Shell client and exec

## Purpose and out of scope

Deliver the Linux `taildots shell` interactive terminal client, the `taildots exec`
automation command and approval controls in the CLI/TUI so a user or agent can work on
another paired machine over the tailnet.

Out of scope: Android client (covered by `android-terminal`), shell server implementation
(covered by `remote-shell`), Windows/macOS clients, session recording, multiplexing beyond
one local terminal per invocation, and remote port forwarding.

## Technical decisions

- `taildots shell HOST [--cwd DIR] [--json]`: requests a PTY session, waits for local
  approval on the remote device, attaches with raw terminal mode, forwards stdin/stdout
  and window resize events, and propagates the remote exit code. `Ctrl-]` detaches and
  leaves the session running; the command prints the session id for reattach.
- `taildots shell HOST --attach SESSION_ID [--json]`: reattaches to an existing session
  when the stored session token is still valid; otherwise it requests a new approval.
- Session and approval commands:
  - `taildots shell requests [--json]`: list incoming shell approval requests.
  - `taildots shell approve REQUEST_ID [--trust 15m] [--json]`: approve once or trust
    the device for 15 minutes.
  - `taildots shell deny REQUEST_ID [--json]`: deny a pending request.
  - `taildots shell sessions [--json]`: list local active sessions.
  - `taildots shell close SESSION_ID`: close a local session.
- `taildots exec HOST [--cwd DIR] [--timeout DURATION] [--json] -- CMD [ARGS...]`:
  requests an exec approval, runs the argv on the remote host, streams stdout and stderr
  separately, and exits with the remote command's exit code. `--json` buffers up to
  10 MiB per stream and prints one JSON object with `exit_code`, `stdout`, `stderr`,
  `session_id`, `duration_ms`, `timed_out`, `cancelled` and `truncated`; when output is
  truncated the flag is true and the retained bytes are valid UTF-8. Without `--json`,
  stdout/stderr stream live and the exit code is the process exit code.
- Ctrl-C on `exec` sends a cancel to the remote session, waits briefly, then reports the
  cancelled status; `--timeout` cancels the process group after the duration.
- CLI waits for approval up to the 2 minute approval TTL, showing a pending message with
  the requesting session; errors map to exit codes: 0 success, 1 operation error
  (denied, expired, failed, non-zero remote exit for exec), 2 usage/validation, 3 daemon
  unavailable.
- TUI: add a fifth Shell tab (key `5`) listing pending shell approvals and active
  sessions; approvals open a modal with device, kind, cwd and argv and actions approve
  once, trust 15m, deny. Selecting a paired shell-granted device and pressing `Enter`
  opens `taildots shell HOST` through `tea.ExecProcess`; active sessions can be closed.
  Tabs remain Devices, Inbox, Clipboard, Settings, Shell with keys `1`-`5`.
- Visual system: quiet-instrument-ui terminal styling as in `linux-cli-tui`: monochrome
  ANSI, hairline separators, inverted solid active tab pill, dot-matrix status header,
  minimum 80x24, no emoji, inline text labels.
- Terminal session tokens are kept in memory only for the current CLI process; they are
  never written to disk or logs.

## Surfaces, flows and states

- Interactive shell: waiting for approval, connecting, attached terminal, detached notice
  with session id, remote exit, denied, expired, busy, error.
- Exec: waiting for approval, running with live stdout/stderr, completed with exit code,
  timed out, cancelled, denied, expired, error; JSON output in `--json` mode.
- Requests list: pending approvals with device, kind, cwd, argv and age; approve, trust,
  deny actions; empty state.
- Sessions list: local active sessions with kind, peer, cwd, attached state and age;
  close action; empty state.
- TUI Shell tab: approval modal, sessions list, device picker for opening a shell, help
  overlay entries for the new keys, terminal-too-small message, daemon unavailable prompt.

## Error and edge cases

- Shell grant off or device unpaired: clear error before opening any prompt or terminal.
- Approval denied or expired: message names the reason and exit code 1; nothing attached.
- Target device offline: `device_offline` error with retry instruction.
- Terminal resize before attach is ignored and initial size is sent on attach; resize
  while detached updates on reattach.
- Detach during output: output written after detach is discarded; reattach shows only new
  output.
- Local terminal not a TTY when running `taildots shell`: usage error with explanation;
  `taildots exec` works without a TTY.
- `taildots shell --attach` with unknown or expired session: clear error; `--json` emits
  valid error JSON.
- `taildots exec` with missing command after `--`, empty argv, invalid duration or
  negative timeout: usage error exit 2, no request sent.
- Remote exit code 0 with `--json` exits 0; non-zero remote exit exits with the same code
  (clamped to 1-255) while still printing the JSON object.
- Ctrl-C during approval wait cancels locally and marks the request cancelled if it was
  still pending.
- TUI approval modal updates or closes when the request is approved, denied, expired or
  cancelled elsewhere.
- Terminal too small: single centered message, no panic or clipped layout.

## Files and modules

- `cmd/taildots/**`
- `internal/cli/**`
- `internal/tui/**`
- `internal/shellclient/**`

## Done criteria

- [ ] Unit tests cover shell and exec argument parsing and validation, JSON schemas and
      exit codes, approval wait and cancellation, detach/reattach, timeout handling,
      output truncation and TUI model updates for the Shell tab and approval modal.
- [ ] Integration tests with a fake shell server cover interactive attach, resize,
      stdout/stderr separation, exit code propagation, denied/expired/busy errors and
      reattach with a session token.
- [ ] `./scripts/test.sh` and `./scripts/build.sh` pass.
- [ ] Manual two-device test on the real tailnet: `taildots shell` interactive session
      with resize and detach/reattach, `taildots exec` plain and `--json` with non-zero
      exit code, approval commands from CLI and TUI, and TUI Shell tab at 80x24 in dark
      and light terminals.
