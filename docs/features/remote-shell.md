---
feature: remote-shell
release: v0.2.0
status: In progress
---

# Remote shell server

## Purpose and out of scope

Provide the built-in remote shell server inside the existing taildots daemon so a paired,
shell-granted device can request a PTY session or run a single command on this machine,
with a one-time local approval per paired device that is remembered until shell access is revoked.

Out of scope: root or privilege escalation, running commands without an approved shell
grant, shell access from unpaired devices, persistent session restore after daemon
restart, session recording, command history storage, remote file editing, Windows/macOS
support, and Android acting as a shell server (Android is a client only in v0.2.0).

## Technical decisions

- PTY dependency: add `github.com/creack/pty` for allocating a real PTY on Linux; PTY
  sessions start `$SHELL` (fallback `/bin/sh`) in the user's home directory or a
  requested existing directory, with `TERM=xterm-256color` and the user's environment.
- Exec runs without a PTY using separate stdout/stderr pipes so automation gets clean
  streams and an exit code; argv is executed directly with no implicit shell parsing.
- Every new request (interactive session or exec command) requires the `shell` grant on
  the requesting paired device plus a local approval. Default grants stay send on,
  clipboard off, shell off.
- Approval is asked once per paired device: approving stores a persistent shell trust
  for that device, so later sessions or commands from the same device start without
  another prompt. Denying rejects the request; trust is cleared when the `shell` grant
  is turned off, the device is unpaired, or the user denies/clears trust explicitly.
- Approval requests are stored in SQLite (`shell_approvals`, schema migration) with
  statuses pending, approved, denied, expired, cancelled; pending requests expire after
  2 minutes. Persistent trust lives in `shell_trust(node_id)`.
- Runtime sessions live in memory only; a daemon restart closes them and expires pending
  approvals. No output, command text or clipboard content is stored or logged.
- Limits: at most 2 active shell sessions (PTY or exec) per server, at most 8 pending
  approvals; a detached PTY session stays alive for 30 minutes before being closed.
- Peer API (paired bearer token + shell grant required):
  - `POST /v1/shell/requests` with `{kind: "session"|"exec", cols, rows, cwd, argv}`
    creates a pending approval and returns `{approval_id, status, expires_at}`.
  - `GET /v1/shell/approvals/{id}` polls the approval; once approved it returns the
    session id and a random one-time session token (stored hashed) for attaching.
  - `GET /v1/shell/sessions/{id}/attach` upgrades to WebSocket (`github.com/coder/websocket`)
    using the session token; frames carry a 1-byte type and payload for stdin, stdout,
    stderr, resize (JSON cols/rows), exit (JSON exit code) and error.
  - `POST /v1/shell/sessions/{id}/close` terminates the session.
- Disconnecting the attach stream keeps a PTY session alive for reattach until the idle
  timeout; closing the session or shell exit ends it. Exec sessions end when the process
  exits or is cancelled.
- Local control API and Android bridge expose: list incoming shell approvals, approve
  once (persisting trust), deny, list active sessions, close a session, open an attach stream
  to a peer session, read/write/resize/close that stream, and run an exec request for the
  Android terminal client. Bridge methods use JSON state and base64/byte chunks for PTY
  I/O.
- Notifications announce that a paired device requests shell access without including the
  command text; the approval surface shows the requesting device, kind, cwd and argv.
- Shell endpoints enforce the `shell` grant, constant-time token checks and per-session
  tokens; every failure maps to protocol error codes (`forbidden`, `denied`, `expired`,
  `busy`, `not_found`, `bad_request`).

## Surfaces, flows and states

- Incoming approval on Linux: desktop notification plus pending entry in CLI/TUI
  (`taildots shell requests`, Shell tab approval modal); approving starts the PTY or exec
  process and notifies the requester.
- Incoming approval on Android: notification with Approve/Deny actions plus approval
  dialog in the Terminal tab showing device, kind, cwd and argv; approving remembers the
  device until shell access is revoked.
- Approval states: pending, approved, denied, expired, cancelled, failed.
- Session states: pending approval, starting, attached, detached, exited, closed, failed.
- Exec states: pending approval, running, completed with exit code, timed out, cancelled,
  failed to start.
- Session list shows session id, peer name, kind, cwd, attached/detached state and age;
  closing a session sends SIGHUP to the process group and reaps the child.
- Reattach: a client that knows the session id and still holds a valid session token (or
  requests a new approval when no valid token exists) can attach again before the idle
  timeout; expired tokens require a new approval.

## Error and edge cases

- Missing shell grant or unpaired device: request rejected with `forbidden`, nothing
  queued, no approval prompt.
- Denied approval: requester receives `denied`; denied request cannot be approved later.
- Approval timeout after 2 minutes: request becomes expired; late approval returns
  `expired`.
- Device offline or client disconnect during pending approval: request stays pending
  until TTL or cancellation by requester.
- Requested cwd missing or not a directory: reject with `bad_request` before prompting.
- Shell binary missing or PTY allocation fails: approval is marked failed and the
  requester gets an error; daemon keeps running.
- Max active sessions reached: new request rejected with `busy` before prompting.
- Shell exits or process crashes: attach stream receives exit frame with code and
  session is removed; reattach returns `not_found`.
- Daemon stop/restart: active PTY/exec processes are terminated and pending approvals are
  expired on startup; no zombie processes remain.
- Exec timeout or cancel kills the process group; partial output already streamed is
  kept by the client; `--json` reports timeout/cancel status.
- WebSocket drop during attach: PTY session stays alive; client can reattach; exec
  continues and output is lost only for the disconnected interval.
- Shell grant revoked or device unpaired mid-session: existing session is closed
  immediately and future requests are rejected.
- Approval request ID or session token unknown: `not_found`; invalid token: `unauthorized`.

## Files and modules

- `internal/shell/**`
- `internal/protocol/**`
- `internal/store/**`
- `internal/api/**`
- `internal/daemon/**`
- `internal/androidbridge/**`
- `internal/notify/**`
- `bridge/**`

## Done criteria

- [ ] Unit tests cover approval lifecycle (persistent trust, deny, expiry, cancel),
      trust cleared on revoke/unpair, grant and unpaired enforcement, session limit and
      pending limit, cwd validation, session token hashing and reattach rules.
- [ ] Integration tests with a mock tailnet node cover request, approval, WebSocket
      attach, stdin/stdout/resize/exit frames, exec stdout/stderr separation and exit
      codes, timeout/cancel, reattach and cleanup on daemon stop.
- [ ] Tests confirm logs and notifications never include command text, output or tokens.
- [ ] `./scripts/test.sh` and `./scripts/build.sh` pass.
- [ ] Manual two-device test on the real tailnet: shell approval remembered across
      requests, deny and expiry, interactive PTY session with resize and reattach, exec
      with separate streams and exit codes, grant revocation mid-session and daemon
      restart.
