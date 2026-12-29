---
feature: android-terminal
release: v0.2.0
status: Done
---

# Android terminal client

## Purpose and out of scope

Add an in-app terminal tab to the existing Android app so a paired, shell-granted Linux
device can be used interactively from the phone, and shell approval requests from paired
devices can be reviewed on the phone.

Out of scope: Android acting as a shell server, local Android shell, root access,
background terminal sessions while the app is killed, terminal multiplexing, and remote
port forwarding. Android terminal works only while the app is open in the foreground.

## Technical decisions

- Add a fifth tab **Terminal** after Devices, Send, Inbox, Settings in the floating pill
  bottom bar; follows quiet-instrument-ui tokens and akici-uygulama patterns already used
  by the app, with a dot-matrix **Terminal** page title and icon-only inactive tab.
- Terminal tab shows paired devices with the shell grant; selecting a device requests a
  PTY session with the current terminal grid size, shows waiting-for-approval state, and
  attaches when approved.
- Terminal rendering: monospace grid view rendering ANSI/VT output with 16-color and
  256-color support, cursor movement, clear/scroll, and a dark terminal canvas independent
  of the app theme; output buffer is bounded (5000 lines) and not persisted.
- Input: command bar with a persistent text buffer that sends on Enter/Send without
  clearing typed characters per keystroke; compact key row for Esc, Tab, Ctrl, arrows
  and a toggleable extra row; Ctrl combines with the next character; IME composition
  sends committed text. Window size changes send resize frames.
- Disconnect keeps the remote session alive; a Disconnect button detaches and the tab
  shows the session id and Reconnect action. Reconnect reuses the in-memory session token
  when still valid, otherwise requests a new approval. Leaving the app or backgrounding
  detaches without closing the remote session.
- Incoming shell approvals from paired devices appear in the Terminal tab as a pending
  list and as a high-priority notification with Approve and Deny actions; the in-app
  dialog shows device name, kind, cwd and argv and offers Approve and Deny; approving
  remembers the device until shell access is revoked. Notification text never includes
  command text.
- Shell bridge calls are exposed through the existing gomobile AAR and wrapped in the
  Kotlin `CoreBridge`/repository layer: list/approve/deny shell requests, list/close
  sessions, open attach stream with initial cols/rows, read output chunks, write input,
  resize, and close; the terminal ViewModel polls or collects chunks on the IO dispatcher
  and updates immutable UI state.
- Session tokens stay in memory in the Go bridge for the app process lifetime; no shell
  output, command text or tokens are stored in Room, files or logs.
- Terminal access requires the `shell` grant on the remote device and local approval on
  the remote device; the Android app never auto-approves.

## Surfaces, flows and states

- Terminal tab states: no shell-granted devices, device picker, waiting for approval,
  connecting, attached, detached with session id, session exited with exit code, error,
  loading.
- Incoming approval states: none, pending list, approval dialog, approving, denied,
  expired, failed.
- Terminal view: output grid, status line with device name and connection state, key row,
  Disconnect and Close session actions, keyboard focus handling, back button pops to
  Terminal tab root before leaving the tab.
- Approval notification actions open the app on the Terminal tab and either approve or
  deny the request; approving remembers the device until shell access is revoked.
- Screen rotation and configuration changes keep the attached session and output buffer
  via ViewModel and saved state; the terminal re-sends the new grid size.

## Error and edge cases

- No shell grant or unpaired device: device is not listed for terminal; stale selection
  shows a clear error and returns to the picker.
- Remote device denies or approval expires: dialog/banner explains the result and returns
  to the device picker; retry available.
- Remote device offline: clear offline error, no pending terminal; retry when online.
- Max sessions busy or session ended remotely: error banner with Close session/Reconnect.
- Network drop while attached: terminal shows reconnecting/detached state, keeps the
  output buffer, and offers Reconnect; remote session stays alive until idle timeout.
- App backgrounded or process killed: socket closes and remote session detaches; on
  return the tab offers Reconnect; tokens are lost on process death and a new approval is
  required.
- Large output burst: buffer stays bounded, rendering remains responsive, no ANR; output
  is not persisted.
- Notification permission denied: approvals remain visible in the Terminal tab; no
  system notification.
- Approval action from notification after request expired: opens the tab and shows
  expired state without crashing.
- Back button: closes terminal to the Terminal tab, then follows existing tab root
  navigation and exits only from root.

## Files and modules

- `android/**`

## Done criteria

- [x] JVM unit tests cover the terminal ViewModel states (picker, approval wait, attach,
      detach/reconnect, exit, errors), ANSI parser behavior, key-row input mapping and
      approval actions.
- [x] Compose UI tests cover the Terminal tab picker, approval dialog, waiting and
      attached states, key row and back navigation.
- [x] Go bridge tests cover shell approval/session bridge methods and stream chunking.
- [x] `./scripts/test.sh` and `./scripts/build.sh` pass.
- [x] Manual Android 13+ arm64 device test on the real tailnet: open shell to Linux with
      local approval, type commands in the command bar, Ctrl/ESC/Tab/arrows, resize on
      rotation, disconnect and reconnect, approve/deny an incoming shell request from the
      phone, second request auto-approved after first approval, and background/foreground
      behavior.
