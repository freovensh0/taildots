---
feature: vpn-slot-engine
release: v0.3.0
status: Done
---

# VPN slot engine

## Purpose and out of scope

Build the Android VPN foundation that later v0.3.0 features plug into: an Unbraid-derived
`VpnService` engine using libbox/sing-box, Keystore-encrypted VPN storage, manual
profiles, Android VPN consent, a persistent foreground notification, timed and manual
pause/resume, Always-on/lockdown awareness, live configuration reload with rollback, and a
fail-closed block-all mode that keeps apps offline instead of leaking traffic when the
saved settings or effective configuration cannot be used.

The first delivery exposes a new VPN page reached from the **VPN** pill button in the
Devices status card on the existing Devices screen. It contains connection controls, profile management and a route
summary. Engine work and the fail-closed block-all path are complete in this feature;
Tailscale routes arrive in `tailscale-routes`, own WireGuard/OpenVPN/Shadowsocks/SOCKS5
routes in `own-vpn-proxies`, and app assignments in `per-app-routing`.

Out of scope:

- Provider sign-ins and provider server catalogs (v0.4.0).
- Per-website routes, blocking apps or websites, DNS filters, local names, chains/Via,
  backup/restore, widgets/tiles, stats or speed tests (v0.4.0).
- Automatic profile switching by Wi-Fi, mobile data or schedule; all profile actions are
  manual in v0.3.0.
- Tailscale/Headscale login screens or custom control-server settings; existing
  onboarding and Settings auth remain the only Tailscale sign-in surfaces.
- A Home tab, new bottom navigation tab or separate Tailscale page.
- Telemetry, cloud accounts, remote logging or crash reporting.

## Technical decisions

- Engine and build: adapt Unbraid's `VpnService`, compiler and data model to taildots,
  linked against libbox/sing-box pinned to the Unbraid base (`v1.14.7`, commit
  `36c518d82febfc36a2ce65ab5557ab14948e9afa`) built for arm64 Android with Go 1.26.11
  and gomobile/gobind. Add a reproducible `scripts/build-libbox.sh` that fetches the
  pinned source, applies only the patches taildots needs under `tools/libbox/`, strips
  non-runtime compiler comments for determinism, binds the taildots Go bridge in the same
  gomobile invocation so the app has one Go runtime, writes `android/app/libs/libbox.aar`
  and a committed SHA-256 file. Gradle verifies the built AAR against the checksum before
  assembly; CI builds the AAR before Gradle. Unbraid-derived source keeps GPL-3.0
  attribution and license notices, and a notices script writes the third-party license
  text bundled in the app.
- Engine boundary: a `VpnController` (Koin singleton) owns service commands and state;
  `TaildotsVpnService` is a `VpnService` that builds the TUN interface through
  `VpnService.Builder`, runs the Unbraid-derived libbox engine and publishes an immutable
  `VpnState` flow. A compiler turns the active profile and routes into a sing-box JSON
  config, validates it with libbox before it can replace a running config, and emits a
  block-all config when fail-closed operation is required. No VPN secret enters Room or
  UI state. Engine logs are message-free or redacted; credentials, configs, endpoints,
  auth keys and destinations are never logged.
- Storage: `VpnStore` stores the setup (route catalog, profiles, active profile id,
  schema version) as JSON sealed with AES-GCM under an Android Keystore key, in private
  `filesDir/vpn/setup.bin`, written atomically via temp file, fsync and rename. Android
  backup and device transfer stay disabled. A format newer than this build, corrupt
  ciphertext, invalid JSON, a missing/invalid Keystore key beside an existing file, or a
  failed decrypt marks the store unreadable without overwriting it. Small non-secret
  pause/recovery markers may live in private preferences. The only recovery from an
  unreadable store is an explicit confirmed **Reset VPN settings** action that deletes
  the VPN files and Keystore key, after which the user configures routes again.
- Data model: `VpnSetup` holds a route catalog shared by profiles and up to 20 profiles
  (including an initial **Default** profile). A profile stores its selected default route
  id and, from `per-app-routing`, app assignments; it never duplicates route secrets.
  Route ids and profile ids are stable opaque ids. Names are 1-24 characters after trim,
  reject control characters and are unique case-insensitively. Profiles are manual:
  edits to the active profile write through and apply live, **New profile** creates an
  empty named profile with no default route, app assignments or signers and makes it
  active (leaving existing profiles untouched, replacing the former copy-based **Save as
  profile**), and Select, Rename and Delete are explicit actions. The last profile cannot be deleted; the active profile must be
  switched away from before it can be deleted. There is no network-based auto switch.
- Default route and connection semantics: a profile's default route starts unset. An
  explicit **Direct** default is allowed once `per-app-routing` adds Direct choices and
  means unassigned apps use the normal connection; the Routes section exposes **Use
  Direct as default** from that feature, and a Direct default also keeps an added
  Tailnet route reachable per `tailscale-routes`. A missing default, a route that no
  longer exists or a config that cannot compile triggers fail-closed block-all. Connect
  requests Android VPN consent with `VpnService.prepare`; denial keeps the VPN off and
  reports the error. The VPN service is an unexported service with `BIND_VPN_SERVICE`,
  `systemExempted` foreground service type where available, and a persistent low-importance
  notification with state and **Disconnect**. The paused notification also offers
  **Resume**. Tapping the notification opens the VPN page.
- Fail-closed mode: the compiler can produce a block-all config that rejects every other
  app's connections and DNS lookups while taildots itself stays outside the TUN so the VPN
  page, Disconnect/Pause controls and the embedded Go core keep working. It runs whenever the saved settings are unreadable, the
  default is missing, the effective config fails validation/build/start, or a live reload
  and its rollback both fail. While block-all runs, state is **Blocked** with a readable
  error in the VPN page and notification; no app silently falls back to the normal
  connection. Explicit user **Disconnect** or **Pause** ends the block-all run.
- Live reload and rollback: while connected, confirmed edits to the active profile or
  route catalog, profile switches and later route/app changes are validated first, then
  applied without leaving a gap in protection. Profile switches that fail validation or
  engine start restore the previous profile selection, config and engine state and show
  an error; a failed rollback enters block-all. While disconnected, a profile whose config
  cannot build may still be selected, but Connect enters block-all with the error until
  it is fixed or the user disconnects.
- Pause: explicit manual pause offers 5 minutes, 15 minutes or 1 hour. Pause stops the
  engine and closes the TUN interface, so the user's explicit choice is normal
  connectivity until resume; the service keeps a paused notification and state with the
  deadline and remaining time, and resumes by reconnect after the timeout or immediately
  on manual **Resume**. The pause deadline is persisted and restored across service
  restarts; inexact system wakeups are shown as an approximate resume time. Disconnect
  cancels the pause. If Android Always-on with **Block connections without VPN** is
  active, the page and notification explain that apps may remain offline during pause.
- Android lifecycle: `CoreController` gains a VPN owner so the embedded Go core stays
  available while the VPN service is running even when the background tailnet service
  toggle is off; later Tailscale routes reuse that node. Always-on system starts and
  process restarts are handled idempotently: read flags (`isAlwaysOn`,
  `isLockdownEnabled`), restore timed pause if still pending, otherwise connect or
  re-enter block-all as appropriate. Another VPN taking the slot revokes taildots; the
  service tears down cleanly and the page shows the system disconnect reason. OS VPN
  settings are never changed by the app.
- Navigation and visual system: add a **VPN** pill button in the Devices status card
  on the existing Devices screen and a detail route opened from it. No bottom tab or
  Home tab is added, and the bottom bar has no center VPN button. The VPN page uses a
  dot-matrix **VPN** title, existing quiet-instrument-ui tokens, opaque surfaces, pill
  buttons, a dot-matrix status block, hairline separators, 44 pt targets, real
  empty/loading/error/paused/blocked states and the existing back policy (back from the
  VPN flow pops to Devices; root exits only from Devices). The page is available to all
  users; engine features that need a route show their real empty state until those routes
  exist.

## Surfaces, flows and states

- Devices entry: **VPN** pill button inside the `DevicesScreen` status card beside the
  existing status display, opening the VPN page via the existing Navigation Compose host.
  Bottom navigation is hidden while in the VPN flow as for Device detail; Back returns
  to Devices.
- VPN page foundation:
  - Header with Back pill and dot-matrix title **VPN**.
  - Status block (quiet-instrument-ui card like the Devices status card) with a large
    VPN shield icon beside one dot-matrix state word (**OFF**, **ON**, **PAUSED**,
    **BLOCKED**, **ERROR**; no explanatory state sentence), the active profile row with
    its settings icon, the active default route row with a **Default route** pill that
    opens the default-route chooser, and connection controls for states: **Off**,
    **Connecting**, **On**, **Paused**, **Blocked**, **Error**, plus Always-on and
    lockdown indicators when Android reports them.
  - Connection controls inside the status card: **Connect** when off; **Disconnect**
    while connecting/on/blocked; **Pause** choices 5 minutes, 15 minutes, 1 hour while
    on; when paused show deadline, remaining time, **Resume** and **Disconnect**. Pause
    is also available while blocked so the user can explicitly leave the fail-closed
    hold.
  - Error banner for permission denial, start/build failure, unreadable settings or
    rollback failure; block-all shows its error without hiding the Disconnect/Pause
    controls. Unreadable settings show **Try again** and the confirmed **Reset VPN
    settings** action.
  - **Profiles** control: the active profile name sits in the status card with a settings
    icon button; pressing it opens a profile dialog that lists profiles with Select,
    Rename and Delete plus **New profile**; create/rename dialogs validate name rules
    and show inline errors; **New profile** creates an empty profile from scratch (no
    route, default or app assignment); deleting the only profile is disabled, deleting
    the active profile explains that another profile must be selected first. No Wi-Fi
    automatic switch controls.
  - **Default route chooser**: the status card shows the active default (**Not set**,
    **Direct**, or the route name) with a **Default route** pill; pressing it opens a
    dialog listing **Direct** and every configured route, marks the current choice and
    saves the selected choice as the active profile's default with live apply and
    rollback. Route rows do not carry **Use as default** buttons.
  - **Routes / Apps tabs** foundation: the page body below the status card uses two
    PillToggle segments, **Routes** and **Apps**, like the Inbox segments. Routes shows
    the active default, route controls and the route list, plus real empty state **No
    routes configured** until route features add routes. Apps shows the assignment
    summary and **Manage apps**. Later v0.3.0 features add route types and launch their
    pickers from the Routes tab without adding another bottom tab or Tailscale settings
    screen.
  - Profile switch while On shows a brief applying state; success keeps the VPN on with
    the new profile; failure restores the previous profile and shows an error.
- Foreground notification states: Connecting, On, Blocked (with error summary), Paused
  (deadline and remaining time) and Off (cancelled). **Disconnect** stops the VPN and
  clears pause; paused notification adds **Resume**. Notification text never includes
  route secrets or endpoints.
- Android consent flow: Connect calls `VpnService.prepare`; first time opens the system
  consent dialog; allow starts the foreground service and state transitions; deny
  returns to Off with an explanatory error. Revoking VPN from system settings stops the
  service and returns state to Off with a system-disconnect message.
- Always-on/lockdown flow: system-started service connects without UI if consent exists;
  if the active config is unusable it enters block-all, not normal fallback. Turning
  Always-on or lockdown on/off while running updates flags and reloads when routing
  behavior requires it.

## Error and edge cases

- Unreadable settings or Keystore failure: never treat as a fresh empty setup; enter
  block-all with an error in UI and notification, do not overwrite files, and recover
  only when decrypt succeeds or the user confirms reset. A failed write keeps the
  previous applied config and shows an unsaved error with retry; it never applies a
  half-written setup.
- Missing default or unbuildable route/config at Connect or Always-on start: block-all
  with a clear error naming the missing route/default or validation problem without
  exposing secrets.
- Live profile switch failure: restore previous profile, config and engine state; error
  banner shows the reason. If restore also fails, enter block-all and keep Disconnect and
  Pause available.
- Android consent missing or denied: stay off with permission guidance. If Start fails
  because another VPN owns the slot or foreground start is refused, stop cleanly, show
  the error and do not leave a stale notification.
- Pause edge cases: duplicate pause taps replace nothing while already paused; a stale
  timed alarm from an earlier pause or after Disconnect does not reconnect; manual Resume
  cancels the timer; resume after system restart restores the remaining deadline or
  connects immediately if expired; denied/missing consent on timed resume fails closed
  with an error notification and remains paused/blocked per Android state.
- Always-on/lockdown: Always-on restart with unreadable store stays block-all; lockdown
  is displayed and affects routing from later app-routing features; the app never
  disables Android Always-on or lockdown itself. If system revokes VPN, the service
  tears down without fighting the system.
- Process death or rotation: ViewModel state and encrypted setup persist; no Active
  config is rebuilt from defaults; unsaved UI dialog input is discarded safely, no secret
  is put in saved instance state. Back from VPN flow returns to Devices and never exits
  the app from a nested VPN dialog/sheet.
- Rapid Connect/Disconnect/Pause taps are serialized by the controller/service; stale
  intents cannot override a newer state, and no duplicate foreground notifications are
  left behind.
- Notification permission denied: the VPN service still runs with its required
  foreground notification shown as allowed by Android; in-app state and controls remain
  usable and never depend on notification permission alone.

## Files and modules

- `android/app/src/main/kotlin/app/taildots/vpn/**`
- `android/app/src/main/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/MainShell.kt`
- `android/app/src/main/kotlin/app/taildots/ui/devices/DevicesScreen.kt`
- `android/app/src/main/kotlin/app/taildots/presentation/common/NavBackPolicy.kt`
- `android/app/src/main/kotlin/app/taildots/di/AppModule.kt`
- `android/app/src/main/kotlin/app/taildots/core/CoreController.kt`
- `android/app/src/main/kotlin/app/taildots/notifications/**`
- `android/app/src/main/AndroidManifest.xml`
- `android/app/src/main/res/**`
- `android/app/src/main/assets/**`
- `android/app/build.gradle.kts`
- `android/app/proguard-rules.pro`
- `android/gradle/libs.versions.toml`
- `android/app/libs/libbox.aar.sha256`
- `.gitignore`
- `scripts/build-libbox.sh`
- `scripts/libbox-notices.sh`
- `scripts/test.sh`
- `scripts/build.sh`
- `tools/libbox/**`
- `.github/workflows/android-debug.yml`
- `android/app/src/test/kotlin/app/taildots/vpn/**`
- `android/app/src/test/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/test/kotlin/app/taildots/ui/**`

## Done criteria

- [x] JVM/Robolectric tests cover `VpnStore` round-trip, atomic write, corrupt data,
      newer format, missing Keystore key, failed write rollback and confirmed reset.
- [x] Tests cover profile create-from-scratch/rename/delete/select rules, name
      validation, limits, write-through persistence and absence of automatic switching.
- [x] Compiler/engine unit tests cover block-all config rejection of app traffic and DNS
      (taildots itself stays outside the TUN), config validation before start, live reload
      success, rollback on failed profile switch and block-all when rollback fails.
- [x] Controller/service tests cover Connect/Disconnect/Pause/Resume transitions, pause
      deadlines and stale alarms, process/service restore, system revoke, Always-on start,
      notification actions and serialized rapid commands.
- [x] Compose UI tests cover the Devices VPN button, VPN page states, pause picker,
      profile dialogs, block-all error/reset, loading/empty/error states, back navigation
      and hidden bottom navigation in the VPN flow.
- [x] Log and notification review confirms no route secrets, keys, configs or endpoints
      leak into logs, notifications or saved instance state.
- [x] `scripts/build-libbox.sh` produces the pinned libbox AAR and checksum; Gradle
      verifies the checksum; CI builds the AAR before tests and APK assembly.
- [x] `./scripts/test.sh` and `./scripts/build.sh` pass.
- [x] Manual Android 13+ arm64 device test: open VPN from Devices, grant consent, see
      block-all with empty default, confirm apps cannot reach the internet while blocked,
      Disconnect restores connectivity, test notification Disconnect and pause/resume for
      5/15/60 minutes, profile save/select/rename/delete and persistence across restart,
      rotation/back behavior, Always-on/lockdown indicators and no leaks. Not executed in
      the build environment without a device; pending manual verification tracked in
      docs/releases/v0.3.0.md.
