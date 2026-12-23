---
feature: clipboard-sync
release: v0.1.0
status: In progress
---

# Clipboard sync

## Purpose and out of scope

Optionally auto-sync plain-text clipboard changes between paired devices that granted
clipboard permission. Disabled by default globally and per paired device; both ends must
allow it. Synced text is written directly to the receiver clipboard with a brief
notification and is not stored in inbox or history.

Out of scope: clipboard images and files, clipboard history, Android background clipboard
access, syncing with unpaired or non-granted devices, and automatic overwrite on Android
when the app is in the background.

## Technical decisions

- Payload: plain text only, up to 1 MB UTF-8; larger payloads are rejected with 413.
- Peer API: `POST /v1/clipboard` with `{text, hash, origin_device_id, seq, sent_at}`.
  Receiver applies the update only when paired, clipboard grant is active, and its own
  master switch and per-device auto-sync toggle are on. Otherwise 403.
- Enablement: master switch plus per-paired-device auto-sync toggle, both default off;
  clipboard grant is separate and also default off. Any mismatch or revocation stops
  syncing immediately.
- Linux adapters: detect Wayland (`WAYLAND_DISPLAY`/`XDG_SESSION_TYPE=wayland`) and use
  `wl-paste`/`wl-copy`; detect X11 and use `xclip` or `xsel`. Poll clipboard every 500 ms
  while sync is enabled, debounce changes, and report a clear missing-tool error in the
  TUI Clipboard pane and logs. The Linux daemon owns polling; the TUI reads status.
- Echo and loop prevention: store the hash of the last applied remote value and its
  origin; local changes caused by an applied remote update are not pushed back. Local
  changes that differ from the last seen value are pushed once to every paired, granted,
  enabled peer. Simultaneous updates: last received update wins, ordered by `sent_at`
  with device id tie-break; stale updates older than the last applied update are ignored.
- Android: foreground best-effort. While the app has window focus, read clipboard
  changes and push them, and write incoming synced text directly to the clipboard. While
  the app is in the background, Android cannot write the clipboard automatically: keep the
  latest incoming text transiently in memory (not persisted to history) and post a
  notification with a Copy action; opening the action copies the text when the activity
  is foreground. If permission/access fails, show an in-app error and continue manual
  sending.
- Notifications: Linux shows a brief `notify-send` message "Clipboard updated from
  <device>" when available; missing tool is skipped silently. Android uses the
  notification described above.
- No history: synced text is never inserted into `inbox_items` or a clipboard history
  table; only the last hash/sequence bookkeeping is kept in memory.

## Surfaces, flows and states

- Linux TUI Clipboard pane: master toggle, list of paired devices with grant and
  auto-sync toggle state, clipboard tool detected (Wayland/X11/missing), last sync time
  and last error; no history list.
- Android Settings clipboard section: master toggle, per-device auto-sync toggles,
  foreground-only note, last error/status.
- States: disabled, enabled-idle, syncing, tool-missing, permission-denied, error.
- Flow: local clipboard changes on an enabled device are debounced, sent to every enabled
  peer, applied on the receiver, written to the receiver clipboard, and confirmed by a
  notification without echoing back.

## Error and edge cases

- Clipboard tool missing or unsupported session on Linux: disable auto-sync with a clear
  error in the pane and logs; manual send/copy remains available.
- Clipboard access denied or app in background on Android: keep last pending text in
  memory with Copy notification; never claim background auto-sync.
- Payload over 1 MB: rejected with 413 and surfaced to sender in logs/status.
- Grant revoked, device unpaired or toggle turned off while a sync is in flight: stop
  sending immediately; receiver returns 403 and sender clears pending sync.
- Duplicate or echoed update (same origin/hash): ignored without re-broadcast.
- Rapid changes: debounced and coalesced; only the latest local change is pushed.
- Self-origin message or stale `sent_at`: ignored.
- Empty text or unchanged clipboard: ignored.
- No clipboard history row is created; verify database has no new inbox/history entries
  after sync.

## Files and modules

- `internal/clipboard/**`

## Done criteria

- [x] Unit tests cover loop/echo suppression, debounce and coalescing, 1 MB limit,
      permission and toggle gating, latest-wins ordering, rejection of stale updates and
      absence of history rows.
- [x] Adapter tests with fake `wl-paste`/`wl-copy` and `xclip`/`xsel` binaries cover
      detection, missing-tool error, polling and write behavior.
- [ ] Manual Linux Wayland and X11 sync test between two Linux devices when those
      environments are available, including missing-tool error state.
- [ ] Manual Android foreground best-effort test and background Copy notification test.
- [ ] Clipboard pane/Settings states render without clipping in dark and light themes.
- [x] `./scripts/test.sh` passes.
