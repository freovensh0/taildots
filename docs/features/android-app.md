---
feature: android-app
release: v0.1.0
status: In progress
---

# Android app

## Purpose and out of scope

Android 13+ (API 33) arm64-only Kotlin and Jetpack Compose app (`app.taildots`) that
provides the v0.1.0 phone experience: tailnet onboarding/login, device list and pairing,
Send, Inbox, Settings, share-sheet target, notifications and a foreground service that
keeps the embedded Go core connected.

Out of scope: VPN slot and routing features (v0.3.0), full Unbraid parity (v0.4.0),
remote shell or terminal client (v0.2.0), background clipboard reads/writes, KMP shared
module, desktop Compose, iOS, and any telemetry or update checks.

## Technical decisions

- Stack: Kotlin, Jetpack Compose, Koin DI, Coroutines/Flow, immutable UI state,
  Navigation Compose, Material 3 primitives restyled by quiet-instrument-ui tokens.
  Android-only architecture following akici-uygulama patterns where applicable.
- Package/applicationId: `app.taildots`; minSdk 33; target/compile SDK matching the
  installed Android SDK 37 toolchain; ABI arm64-v8a only.
- Persistence: the shared Go core (gomobile AAR from `internal/androidbridge`) owns
  tailnet/protocol state in its SQLite store. Room stores Android-local settings/drafts
  and cached device/inbox snapshots for offline-first reads; Koin provides repositories
  and ViewModels; UI reads `Flow` state.
- Go core integration: `scripts/build-libbox.sh` binds the taildots Go bridge together
  with libbox in one `libbox.aar` for `android/arm64` (one Go runtime per process);
  Gradle consumes the AAR. `TaildotsService` is a
  foreground service with a persistent low-priority notification that starts the core,
  keeps tsnet connected and receives sends/clipboard updates; on by default after login
  and can be turned off in Settings (connection then lives only while the app is open).
  Notification permission (POST_NOTIFICATIONS) is requested during onboarding; if denied
  the service still runs and in-app inbox remains available.
- Login: Android browser/custom tab opens the tsnet AuthURL and returns when login
  completes; auth key can be pasted in Settings/onboarding. Device name is editable.
- Android backup disabled (`allowBackup=false`); no analytics, crash reporting or update
  checks.
- Screens: a floating pill bottom bar with tabs **Devices**, **Send**, **Inbox**,
  **Terminal**, **Settings** (Terminal added by `android-terminal`). The bar is centered,
  compact (wrap-content, not full width), has a hairline border and only the selected
  tab shows icon and label inside an inverted active pill; the other tabs show their icon
  only, each with a 44 pt target. There is no center VPN button in the bar.
  - Every page and surface header uses the large dot-matrix display font as its title
    (Devices, Send, Inbox, Terminal, Settings, VPN, Device detail, Apps); no small meta
    label sits above a page title.
  - Onboarding/login: intro, login button, auth key input, device name, notification
    permission button.
  - Devices: dot-matrix title with a circular refresh icon button, status card with the
    dot-matrix state/count and the **VPN** pill beside it, paired devices in a card list
    with online state and grant badges, unpaired tailnet peers in a card list with a Pair
    action, incoming approval dialog with grant toggles (send on, clipboard off, shell
    off), pair pending/denied/timeout states, rename/unpair/grants actions.
  - Send: composer card with text field and inline image/file icon buttons plus the
    primary Send pill, multi-select paired send-granted targets as a card list, per-target
    progress and outbox cancel/retry; share target `ACTION_SEND` for text/images/files
    opens this tab prefilled.
  - Inbox: Received and Sent segments, text copy action, file open/share/delete actions,
    expiry notice, empty/loading/error states.
  - Settings: connection toggle, device name, notification toggle, clipboard master and
    per-device auto-sync toggles, paired device management, about/version.
- Visual system: quiet-instrument-ui tokens in system light and dark themes: opaque
  monochrome surfaces, flat solid pill buttons with inverted active states, hairline
  dividers and cards, 8/4 pt grid, 44 pt targets, inline SVG icons, large dot-matrix page
  titles, brand name shown at most once per screen, no gradients/shadows, fluid motion
  with reduced-motion fallback, real empty/loading/error/disabled states. Explanatory
  helper paragraphs under buttons, toggles and headings are not shown; only functional
  status text, validation errors, confirmations and required privacy notices remain.
- Bottom pill bar motion: selecting a tab expands its pill from the compact icon-only
  state to the icon and label, revealing the label left-to-right with a clipped fade,
  while the previously selected pill shrinks back to icon-only. When the expansion
  finishes, the selected pill plays one very light decaying horizontal jiggle. Uses
  Compose animation APIs only with no new dependency; the initial tab renders expanded
  without motion and reduced motion snaps between states without expand or jiggle.
- System back: Navigation Compose plus BackHandler so back pops tabs/screens to root and
  exits only from root (akici rule).

## Surfaces, flows and states

- App states: not configured, needs login (browser URL or auth key), connecting, running,
  tailnet offline/reconnecting, stopped service, error.
- Device list states: empty, loading, paired online/offline, unpaired online, pending
  pairing, denied/expired error, offline peer pair error.
- Send states: no payload, no target, disabled send, per-target pending/sending/
  delivered/failed/queued/expired/cancelled, share intent payload prefilled.
- Inbox states: empty, loading, received/sent lists, item actions, expired notice.
- Settings states: toggles reflect core state immediately, clipboard foreground-only note,
  login/logout or rename errors, version display.
- Share target flow: another app shares text/image/file to taildots, Send tab opens with
  payload attached and target picker focused.

## Error and edge cases

- Invalid or expired auth key: stay on login screen with clear error and retry.
- Browser login cancelled or never completed: pending state times out with retry option.
- Network loss or tailnet reconnect: show offline/reconnecting banner, keep cached lists
  and inbox readable, retry automatically.
- Foreground service killed by system or app process death: service restarts when enabled
  and restores/resumes state from the Go core store; pending transfers resume from stored
  offsets.
- Rotation or configuration change: ViewModel and saved state preserve selection,
  drafts and in-progress UI.
- Double tap send: blocked while submitting and deduplicated by item id.
- Revoked grant or unpair mid-send: operation fails with message, no retry with stale
  token; paired list updates.
- Payload over limits (text > 1 MB, file/image > 10 GB, empty text): client-side
  validation message matching server rules.
- Disk full or MediaStore failure: item marked failed with retry; text delivery still
  works.
- Share intent with unsupported MIME type: treated as a file; missing URI permission
  shows clear error.
- Notification permission denied: no system notification, items remain in inbox; in-app
  explanation.
- Clipboard unavailable or app backgrounded: clipboard sync shows foreground-only notice;
  background incoming clipboard uses notification Copy action without persisting history.
- Back button: pops to tab root, never skips tabs; root exits app.

## Files and modules

- `android/**`

## Done criteria

- [x] JVM unit tests cover ViewModels, repositories, Koin wiring, bridge wrapper,
      back-navigation behavior, form validation and error states.
- [x] Compose UI tests cover tabs, onboarding/login fields, pairing dialog with grants,
      send flow, inbox actions and empty/loading/error states.
- [ ] Manual test on an Android 13+ arm64 device: browser and auth-key login, foreground
      service persistence and stop/start toggle, pairing approve/deny/grants, send and
      receive text/image/file with Linux, share-sheet send, notifications, foreground
      clipboard sync, rotation and back navigation.
- [ ] Dark and light themes render without clipping or contrast issues and show the
      dot-matrix page titles and opaque pill controls per quiet-instrument-ui.
- [x] `./scripts/test.sh` and `./scripts/build.sh` pass.
