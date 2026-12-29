---
feature: tailnet-core
release: v0.1.0
status: In progress
---

# Tailnet core

## Purpose and out of scope

Provide the shared Go core that makes every taildots install a member of the existing
Tailscale tailnet without depending on a system Tailscale daemon: embedded tsnet node,
login, peer discovery, pairing with per-capability grants, authenticated HTTP/JSON v1
peer API, canonical local SQLite store, local control IPC and the Android bridge.

Out of scope: Android VPN slot or routing features (v0.3.0), remote shell endpoints and
`taildots exec` (v0.2.0), Windows and macOS support, telemetry, cloud services, a custom
coordination server and encryption at rest beyond OS disk encryption.

## Technical decisions

- Language and runtime: Go 1.24+; single Go module `github.com/freovensh0/taildots`.
- Tailnet node: `github.com/sagernet/tailscale/tsnet` embedded in every install, using
  the existing tailnet. It is the same tailscale module/version that sing-box links into
  libbox, so the combined AAR contains one Tailscale implementation and one Go runtime.
  tsnet state lives under the data directory.
- Login: browser AuthURL flow by default and optional Tailscale auth key
  (`--auth-key` / `--auth-key-stdin` on Linux, field in Android Settings). Auth keys and
  node state are stored in owner-only files (0600) under the config/state directory.
- Paths on Linux: config in `~/.config/taildots`, data (tsnet state, `taildots.db`) in
  `~/.local/share/taildots`, control socket `$XDG_RUNTIME_DIR/taildots.sock` (fallback
  `/tmp/taildots-$UID.sock`, mode 0600). Android uses app-private storage.
- Device name: defaults to the sanitized Linux hostname or Android device model, must
  match Tailscale node-name rules (1-63 ASCII letters, digits, hyphens), editable in
  settings and saved in the store.
- Peer API: HTTP/JSON versioned under `/v1` on TCP port 47821 over the tsnet listener.
  Tailscale WireGuard provides transport encryption; paired calls additionally require
  `Authorization: Bearer <token>`.
- Public peer endpoints: `GET /v1/hello` (device id, name, version, protocol),
  `POST /v1/pair/request`, `GET /v1/pair/{id}/status`, `POST /v1/unpair`. Unpaired
  requests are identified by mapping the source tailnet IP to the node via tsnet
  `WhoIs`; a request body can never claim another node identity.
- Local control API: Go interface used in-process by the Android bridge and the CLI/TUI;
  Linux exposes the same operations over the Unix socket with JSON request/response.
- Discovery: read the tsnet peer list, send `GET /v1/hello` to each peer in parallel with
  an 800 ms timeout, cache taildots peers (node id, name, online, last seen) in SQLite.
  Refresh on daemon start, every 30 seconds while a UI is connected, and on demand.
- Pairing flow: initiator selects an unpaired online peer and sends a pair request. The
  receiver gets a notification/prompt showing device name and grants: send default on,
  clipboard sync default off, shell default off (stored for v0.2.0, no shell endpoints in
  v0.1.0). Pending requests expire after 2 minutes. Approval stores paired records on
  both sides with directional random 32-byte bearer tokens (only SHA-256 hashes are
  stored locally). Send is granted in both directions on approval; clipboard and shell
  stay off until explicitly enabled. Grants are edited per receiving device. Unpairing
  removes local tokens and grants immediately and notifies the peer best-effort; a peer
  receiving 401 from a previously paired device marks it unpaired.
- Store: pure-Go SQLite (`modernc.org/sqlite`) at `<data>/taildots.db`, WAL mode,
  versioned migrations. Core tables: `settings`, `devices` (node id, name, paired flag,
  grants, token hash, last seen, timestamps), `pair_requests`, `inbox_items`,
  `outbox_items`. Shared schema changes are recorded under `internal/store`.
- Expiry janitor runs in the daemon: 30-day expiry for inbox/sent history rows and text,
  7-day expiry for undelivered outbox entries. Received files already saved in Downloads
  are never deleted by expiry.
- Data at rest relies on OS disk encryption; no extra database encryption or passphrase.
  Android disables cloud backup for app data.
- Zero telemetry. Logs are local only (stderr/journald on Linux, logcat on Android) and
  never include message content, clipboard content, auth keys or bearer tokens. Only
  metadata (node ids, event types, errors) is logged.

## Surfaces, flows and states

- Backend surfaces: peer HTTP API, local control API/Unix socket and the Android
  gomobile bridge facade. UI surfaces are specified in `linux-cli-tui` and `android-app`.
- Node states: `starting`, `needs_login` (with login URL), `connecting`, `running`,
  `offline_error` (network/tailnet failure), `stopped`.
- Device states: paired online, paired offline, unpaired online, unpaired offline; plus
  pairing pending, approved, denied, expired.
- Login flow: start tsnet node; if login needed, expose AuthURL; browser completion moves
  the node to running. Auth key login completes without a browser step. Runtime state is
  observable by CLI/TUI and Android UI.
- Pairing flow: initiator sends request; receiver sees pending prompt; approval records
  grants and tokens and returns approval to initiator; denial or timeout returns the
  reason; both device lists update.

## Error and edge cases

- Invalid, expired or revoked auth key: stay in `needs_login`, show a clear error and
  allow retry. Browser login abandoned: request times out and can be restarted.
- Tailnet network loss: node stays configured, state becomes `offline_error`/reconnecting,
  retries with backoff 1 s, 5 s, 30 s, then every 30 s; local inbox and history remain
  readable.
- Pair request to an offline peer: error `device_offline`, nothing queued. Duplicate
  pending request: new request replaces the old pending one for that peer; a second
  approve on an already paired device returns `already_paired`.
- Pair denial or 2-minute timeout: initiator sees denied or expired state; no tokens
  stored. Revoked grant or unpair mid-operation: receiver returns 401/403 and the
  operation fails without retrying with stale permission.
- Corrupt database or failed migration: daemon refuses to start with a clear error
  instead of resetting data; migration tests cover each version step.
- Clock skew: timeouts and token generation rely on monotonic durations and random
  values; expiry uses stored timestamps with documented tolerance.
- Duplicate local daemon start: second daemon detects the existing control socket/pid
  lock and exits with a clear message instead of corrupting state.

## Files and modules

- `internal/tailnet/**`
- `internal/pair/**`
- `internal/api/**`
- `internal/protocol/**`
- `internal/store/**`
- `internal/config/**`
- `internal/daemon/**`
- `internal/androidbridge/**`
- `internal/notify/**`
- `scripts/test.sh`
- `scripts/build.sh`
- `scripts/build-libbox.sh`

## Done criteria

- [x] Unit tests cover bearer token generation/hash verification, tsnet WhoIs identity
      binding, pairing state machine (approve, deny, timeout, duplicate, unpair), grant
      revocation, discovery probe timeout/cache and store migrations/expiry.
- [x] Integration tests with a mocked tailnet client cover hello probing and pair
      request delivery without needing a real tailnet.
- [ ] Manual two-device test on the real tailnet: browser login, auth-key login, device
      discovery, pair approve/deny/timeout, grants edit, unpair blocking the former peer.
- [x] Log review confirms no message content, clipboard content, auth keys or tokens are
      logged.
- [x] `./scripts/test.sh` and `./scripts/build.sh` pass.
