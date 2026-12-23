---
feature: linux-cli-tui
release: v0.1.0
status: In progress
---

# Linux CLI and TUI

## Purpose and out of scope

Deliver the single Linux `taildots` binary with a scriptable CLI, a keyboard-first
Bubble Tea TUI, and systemd user service management for the daemon.

Out of scope: remote shell client and `taildots exec` (v0.2.0), Windows and macOS,
graphical desktop UI, VPN routing, clipboard history, and auto-installing packages.

## Technical decisions

- Binary: `cmd/taildots`, built as `taildots`, version injected from `VERSION`.
- CLI framework: standard Go flag/subcommand structure (Cobra optional only if needed,
  recorded in code), JSON output for read commands and `send`.
- Data paths follow `tailnet-core`: config `~/.config/taildots`, data
  `~/.local/share/taildots`, control socket `$XDG_RUNTIME_DIR/taildots.sock`.
- Commands:
  - `taildots`: open the TUI.
  - `taildots up`: write `~/.config/systemd/user/taildots.service` if missing with
    `ExecStart=<current binary> daemon --foreground` and `Restart=on-failure`, run
    `systemctl --user daemon-reload`, then `systemctl --user enable --now taildots`.
  - `taildots down`: `systemctl --user stop taildots` and disable it.
  - `taildots status [--json]`: service state, node state and paired/online counts.
  - `taildots login [--auth-key KEY | --auth-key-stdin] [--json]`: browser URL flow or
    auth key; waits until running or a timeout/error.
  - `taildots rename NAME`: set the device name.
  - `taildots devices [--json]`: paired and unpaired peers with online state and grants.
  - `taildots pair DEVICE [--json]`: send pairing request and report approved, denied,
    expired or offline.
  - `taildots unpair DEVICE`: remove pairing locally and notify peer best-effort.
  - `taildots grants DEVICE [--send on|off] [--clipboard on|off] [--shell on|off]`:
    print grants when no flag is given, otherwise update them.
  - `taildots send DEVICE... (--text TEXT | --stdin | --file PATH...)... [--json]`:
    send text from argument or stdin and/or one or more files/images to one or more
    devices; at least one payload is required.
  - `taildots inbox [--json]`, `taildots inbox show ID [--json]`,
    `taildots inbox copy ID`, `taildots inbox delete ID`: list, inspect, copy text or
    open/print file path, and delete inbox items.
  - `taildots clipboard status|on|off` and `taildots clipboard DEVICE on|off`: master
    and per-device clipboard auto-sync toggles.
  - `taildots version [--json]`.
- Exit codes: 0 success, 1 operation error, 2 usage/validation error, 3 daemon
  unavailable. JSON errors use `{"error":{"code":"...","message":"..."}}`; every read
  command and `send --json` emits valid JSON with stable fields.
- systemd errors: if `systemctl --user` is unavailable or fails, print the underlying
  error and the fallback instruction to run `taildots daemon --foreground`.
- TUI: Bubble Tea with Lip Gloss; top tab bar with Devices, Inbox, Clipboard, Settings;
  device selection opens Send; status line shows daemon/tailnet state; help overlay on
  `?`. Keys: `1`-`4` tabs, arrows and `j/k` move, `Enter` act, `s` send, `p` pair,
  `c` copy, `d` delete, `?` help, `q` quit.
- Visual system: quiet-instrument-ui adapted to terminal: monochrome ANSI palette in
  system light/dark, hairline separators, inverted solid pills for active tabs and
  buttons, tabular text, one dot-matrix header moment for connection status, inline
  text labels instead of emoji, minimum 80x24 with a clear too-small message. Motion is
  limited to short fades/instant state changes and honors reduced motion.
- Notifications and clipboard use the shared adapters (`notify-send`, `wl-copy`/`xclip`).

## Surfaces, flows and states

- First run: daemon unavailable prompt to run `taildots up`, then login state with URL or
  auth key instruction, then device list.
- Devices tab: status header, paired devices with online/offline and grant badges,
  unpaired online peers with pair action, incoming pairing request dialog with grant
  toggles, send action to selected/checked devices, unpair/rename/grants actions.
- Inbox tab: Received and Sent sections; text/image/file items; copy, open/show, delete;
  empty, loading and error states; expiry notice.
- Clipboard tab: master toggle, per-device toggles, clipboard tool status, last sync and
  errors; no history.
- Settings tab: device name, connection state, paired device management, clipboard
  controls, notifications toggle where applicable, version.
- Transfer feedback: per-target pending, sending with progress, delivered, failed,
  queued-for-offline, expired, cancelled.
- CLI states mirror the same operations with human-readable output by default and JSON
  on request.

## Error and edge cases

- Daemon not running: CLI exits 3 with instruction to run `taildots up`; TUI shows the
  same prompt with an action to start it when allowed.
- Invalid or ambiguous device target, unknown subcommand, missing payload, `--text` with
  `--stdin`, invalid grant value: usage error exit 2, nothing sent.
- `taildots up` when systemd user bus is unavailable: clear error and foreground fallback
  instruction; no half-written unit file.
- `inbox copy` on an image/file item: rejected with explanation; file items show path
  instead. Expired or missing item: not found error.
- Clipboard tool missing: copy action and clipboard tab show the missing-tool error.
- Terminal too small: render a single centered message, no panic or clipped layout.
- Ctrl-C interrupts waiting commands cleanly; partial input never leaves corrupted state.
- JSON and human output stay equivalent for the same state; errors are valid JSON when
  `--json` is passed.
- Pair/send failures surface daemon error codes (`device_offline`, `denied`, `expired`,
  `forbidden`) without stack traces.

## Files and modules

- `cmd/taildots/**`
- `internal/cli/**`
- `internal/tui/**`

## Done criteria

- [x] Unit tests cover command parsing and validation, JSON output schemas, exit codes,
      systemd unit generation, and TUI model updates for tabs, selection, pairing and
      transfer states.
- [ ] Manual run of `up`, `down`, `status`, `login`, `rename`, `devices`, `pair`,
      `unpair`, `grants`, `send`, `inbox`, `clipboard` and `version` on Linux.
- [ ] Manual TUI check of all four tabs, pairing dialog, send flow, inbox actions,
      80x24 rendering, dark and light terminal palettes and missing-clipboard-tool error.
- [x] `./scripts/test.sh` and `./scripts/build.sh` pass.
