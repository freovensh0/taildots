---
feature: widgets-tiles
release: v0.4.0
status: In progress
---

# Widgets and quick settings tiles

## Purpose and out of scope

Put the VPN state, active profile and routes on the home screen and in Android's Quick
Settings, and let the user reach a profile from the launcher. The feature adds four home
screen widgets (**Status** 1x1, **Overview** 2x2, **Routes** 4x2 and **Board** 4x3), one
main Quick Settings tile, three profile Quick Settings tiles and dynamic launcher
shortcuts for the first three profiles. Widgets and tiles mirror the connection and
setup; they are event-driven, never poll, never measure route health and never expose
secrets or personal names beyond the user's profile name. It follows Unbraid's
`Tile`, `ProfileTile`, `Widgets` and `Profiles` shortcut behavior, adapted to
quiet-instrument-ui.

Out of scope:

- Route health checks, "working/OK" counts, latency, uptime, speed tests or statistics
  (`stats-speed` adds route-check evidence later; this feature reads none and performs
  no probes, and the shared glance model can carry those fields when that feature
  fills them).
- Editing profiles, routes, app/website rules, DNS, local names, Via chains or
  network-profile settings from a widget, tile or shortcut.
- App Block, per-app assignment, website or DNS controls from a widget, tile or
  shortcut; no app/package names, website names or Wi-Fi names are shown there.
- Disconnect or profile switching from a home-screen widget. Widgets only Connect,
  Resume and confirmed Pause; profile switching lives in the main app, the profile
  tiles and the profile shortcuts.
- Lock-screen widgets, Wear OS tiles, Widgets on foldable covers beyond normal launcher
  resizing, notification shortcuts, always-on widgets, periodic updates, alarms,
  WorkManager jobs, foreground services, sensors or background network calls.
- New permissions, libraries, backup data, telemetry or logging of profile/route usage.

## Technical decisions

- Widget glance model: a pure `WidgetGlance` computes everything the widgets show from
  `VpnState`, `VpnSetup`, the app's setup-unreadable state and (for time formatting)
  the current clock. It never calls the engine, probes the network, reads provider
  accounts or queries package/website/CIDR data beyond counting routes referenced by
  the active profile. Fields: phase (`Off`, `Connecting`, `On`, `Paused`, `Blocked`,
  `Error`), `held` (setup unreadable), `protects` (On and the active profile has at
  least one active non-Direct VPN route; a Direct-only profile shows **Connected**, not
  **Protected**), active profile id and sanitized display name, pause deadline and
  approximate flag, default route row, other active and saved route rows, no health
  counts. The model is structured so `stats-speed` can later add optional per-route
  check evidence without changing widget identities or layouts.
- Route rows for widgets: each row has an id, a short kind/provider badge, a display
  label, usage counts (app assignments and applied website rules that reference it,
  counts only), and flags for saved-only (not part of the active profile/runtime),
  unavailable (config needed, signed-out provider, broken Via/local reference) and
  Direct. The label rules preserve privacy: provider routes use their sanitized
  non-secret provider/location label (for example country or city name already shown
  as route summary, never server host/address or options); imported config routes use
  their sanitized display name; own WireGuard/OpenVPN/Shadowsocks/SOCKS5 routes show
  only their protocol kind (**WireGuard**, **OpenVPN**, **Shadowsocks**, **SOCKS5**),
  never the user's server name; Tailnet/Tailscale exit routes show only **Tailnet** or
  **Exit node**, never node names or addresses; Direct shows **Direct**. Routes are
  ordered: default first, then failing/unavailable first, then active others, saved-only
  and Direct last, with stable tie-break by display label/id. A route with zero app
  and website references shows no uses line; counts use "1 app", "2 apps", "1
  website", "2 websites", never names. Block assignments do not create a route row;
  blocked app counts are not shown on widgets.
- Widget set:
  - **Status** (`status`, 1x1, not resizable): dot-matrix status mark as the one
    dot-matrix moment, current status word, active profile tag (or no tag when none),
    and one flat pill action with a short label.
  - **Overview** (`overview`, 2x2, not resizable): header with status word and profile
    pill, subtitle with the state line, default route row (badge, label, uses), and the
    same action pill. When the default is unset it shows **Default not set**; when the
    setup is unreadable it shows only **Open taildots**.
  - **Routes** (`routes`, 4x2, horizontally resizable): header plus a remotely
    populated, scrollable collection of route tiles, three per row, default first and
    the rest as above. Tile height follows the widget height (clamped to a readable
    minimum); each tile shows the badge, label and uses count; saved-only routes use an
    outlined treatment, unavailable routes show a warning mark, Direct uses a distinct
    outline badge. Where the platform supports collection items in widgets
    (`RemoteCollectionItems`, Android 12+), the collection is used; otherwise the
    visible subset is rendered statically in the same order.
  - **Board** (`board`, 4x3, horizontally and vertically resizable): header plus the
    default route row, scrollable list of the remaining rows with badge, label, uses
    count and a state word (Off, Paused, Starting, Saved, Unavailable, Direct), an
    active profile row, and the action pill. The card opens the VPN page; rows open the
    VPN page focused on the Routes area; the profile row opens the Profiles screen.
- Widget state wording: **Protected** (On with a non-Direct active VPN route),
  **Connected** (On, Direct-only), **Apps offline** (Blocked or held unreadable setup),
  **Connecting**, **Paused**, **Not protected** (Off with a configured route) or **Off**
  (no routes), **Error**. State lines: On "VPN on" or the default route label; Paused
  "Until resumed" or "Back on at HH:mm" ("Back around HH:mm" when `pauseApprox`);
  Connecting "Starting"; Off "VPN is off"; Blocked "All apps offline"; Error "Couldn't
  connect"; held "Settings won't open". No raw error text, route names beyond the
  sanitized label, provider names beyond provider label, or server addresses appear on
  a widget.
- Widget actions: action pill is **Connect** for Off/Error, **Resume** for Paused,
  **Pause 15 min** (short "Pause") for On, disabled **Connecting** while Connecting,
  and **Open taildots** (short "Open") for Blocked/held/Error/connecting-tap states.
  Connect/Resume require valid setup and normal VPN consent: if `VpnService.prepare`
  has an intent, or the store is unreadable or the active profile has no default
  route, the button opens the app's VPN page instead of acting. Connect calls the
  controller's connect path; Resume calls resume; Pause launches a dedicated
  non-exported confirmation activity showing "Pause VPN for 15 minutes?", explaining
  that all connections stop until it resumes and apps use the normal connection, with
  **Pause** and **Cancel**; Cancel changes nothing, if the VPN is no longer On when it
  opens it closes and refreshes widgets. Card tap opens the VPN page. No disconnect
  action exists on widgets.
- Main Quick Settings tile: a standard `TileService` using `unlockAndRun` so a tap
  only acts after the device unlocks. It listens to `VpnState`/setup flows only while
  visible (`onStartListening` to `onStopListening`) and cancels its collector on stop.
  Tile `state` is active for On/Connecting/Blocked and inactive for Off/Paused/Error;
  subtitle text is **On**, **Connecting**, **Disconnecting** (local pending after a
  stop request until state changes or a 5-second fallback), **Paused**, **Blocked**,
  **Off**, **Error**, or **Open taildots** when the store is unreadable. Tap behavior:
  - Off/Error: if setup is ready and VPN consent is already granted, request Connect;
    otherwise open the app's VPN page (also for missing default route or unreadable
    store).
  - On: request Disconnect and show Disconnecting until the state settles.
  - Paused: request Resume if consent still holds, otherwise open the app.
  - Blocked: open the app's VPN page so the error and Disconnect/Pause controls are
    visible.
  - Connecting: open the app (no second toggle).
  - While a stop/connect command is pending, repeated taps are ignored for that short
    window.
  The tile declares `TOGGLEABLE_TILE` metadata; its manifest label is the app name
  and its icon is the monochrome VPN tile icon.
- Profile Quick Settings tiles: three fixed `TileService` classes for slots 0-2 mapped
  to the first three profiles in setup order. Label is the profile's sanitized name or
  **Profile 1/2/3** when empty; state is `STATE_UNAVAILABLE` when the slot is empty,
  `STATE_ACTIVE` when the profile equals the active profile and the VPN is On or
  Connecting, otherwise `STATE_INACTIVE`. Subtitles: **In use** (active and running),
  **Disconnecting** (local pending stop/pause until state settles), **Paused** (active
  and paused), **Blocked** (active and blocked), or none. Tap behavior after
  unlockAndRun:
  - Slot empty: unavailable tile does nothing.
  - Profile active and On/Connecting: Pause for 15 minutes.
  - Profile active and Paused: Resume (consent needed opens the app).
  - Profile active and Off: select the profile if needed and Connect; consent needed
    opens Profiles with the profile highlighted.
  - Profile active and Blocked/Error: open the app on the VPN page/Profiles with the
    error state visible.
  - Another profile active: if the target profile has a default route (ready), its
    provider limits are not exceeded (checked through the same limits rules as
    `vpn-providers`), VPN consent is present and the store is readable, switch to it
    through the controller's profile-switch path, live-applying when On and connecting
    when Off; record the manual pick through `network-profiles` only after the switch is
    accepted. If not ready, over limit, consent missing, store unreadable or the profile
    cannot compile, open Profiles with the target profile highlighted and the reason
    shown instead of changing the profile. A failed live switch rolls back in the
    controller, keeps the previous profile, leaves the manual-pick hold unchanged and
    surfaces the error in the app; the tile reflects the rolled-back profile.
  Tiles request listening-state refresh when profiles or the active profile change so
  Quick Settings shows renamed labels and active markers next time it opens.
- Launcher shortcuts: up to three dynamic shortcuts for the first three profiles, using
  stable ids `profile:<profile id>` so renaming keeps a pinned shortcut while updating
  its label, and reordering/adding/removing profiles updates labels and ranking.
  Short labels are the profile names (sanitized, inside Android's shortcut label
  limits); long label "Open <name> in taildots"; a monochrome profile icon; rank by
  profile order. Removing a profile or moving it beyond the first three removes its
  dynamic shortcut and disables any pinned instance with the reason "This profile is
  no longer among the first three". Shortcut intent is an explicit
  `app.taildots.action.OPEN_PROFILE` action with the profile id extra targeting
  `MainActivity`; no secrets in extras. Refresh runs when profiles change, after
  restore and when the app starts (shortcut state is system-managed and never backed
  up). Restore that changes profile ids disables stale pinned shortcuts.
- Shortcut and widget navigation: `MainActivity` handles `OPEN_PROFILE` on cold start
  and in `onNewIntent` (singleTask) and routes through the existing deep-link/nav
  plumbing to the VPN page's in-flow Profiles screen with the profile highlighted;
  it never changes the active profile or starts the VPN by itself. If the profile id no
  longer exists, it opens Profiles without a highlight and a short notice that the
  profile is gone. Widget cards open the VPN page; route rows/collection items open the
  VPN page focused on Routes (using a dedicated `OPEN_VPN_ROUTES` action for widget
  collection taps); the Board profile row opens the Profiles screen. Deep links are
  consumed once, survive cold start, and are ignored when the activity is in the
  history background without a fresh launch, matching the app's existing deep-link
  handling. Back behavior stays the app's normal VPN/Profiles navigation; bottom
  navigation remains hidden in the flow.
- Updates and lifecycle: `Widgets.update(context)` redraws every placed widget from
  `WidgetGlance` via `AppWidgetManager.updateAppWidget`, honoring each widget's
  `OPTION_APPWIDGET_MAX_HEIGHT` for route tile sizing. Updates are coalesced and driven
  only by changes in `VpnState`, sealed setup/profile changes, provider session/limit
  changes that affect route availability, app-blocking updates that affect route uses,
  network-profile switches, restore completion, and widget broadcasts
  (`ACTION_APPWIDGET_UPDATE`, enable-and-update, options-changed, restored). Widget
  providers accept only Android's system widget broadcast actions and, for update ids,
  only ids actually placed for that provider; other external broadcasts do nothing.
  `updatePeriodMillis` is 0 for every widget; no alarms, jobs, wakelocks or network
  calls are added. All widget providers and tile services register lazily; when the
  process starts for a widget/tile, the app opens the existing stores and renders the
  current state without starting the VPN service or provider refresh.
- Widget previews and resources: each provider XML declares description, initial
  layout, `previewLayout`, target cells, resize mode and `home_screen` category only.
  On Android 15+ the app supplies sample `setWidgetPreview` images drawn from a fixed
  sample glance (never the user's setup). Layouts use quiet-instrument-ui tokens:
  opaque monochrome surfaces, hairline borders, flat pill action with inverted active
  fill, no gradients or translucent launcher blur, no color-only status encoding; text
  is ellipsized with full TalkBack content descriptions naming status, profile and
  counts. The 1x1 widget uses the dot-matrix status word/mark; other widgets use the
  same compact mark in the header. All resources are vector/drawable XML plus ordinary
  RemoteViews layouts (no Compose in widgets, no new libraries).
- Widget and tile security: widget receivers are exported only because Android
  requires it for widget updates and ignore non-system actions; action receivers for
  Connect/Resume are non-exported and reachable only by the widgets' immutable
  PendingIntents; all PendingIntents are `FLAG_IMMUTABLE` with distinct request codes
  and explicit intents. The pause confirmation activity is non-exported,
  `excludeFromRecents` with empty task affinity and a prompt theme. Tile services are
  exported with `BIND_QUICK_SETTINGS_TILE` permission and act only after unlock. No
  widget/tile path logs profile names, route labels, SSIDs, package lists, addresses
  or setup contents, and none reads provider secrets into RemoteViews. Widgets/tiles
  never trigger network, stats or health activity.
- Interaction with other features: manual profile switches from the profile tiles use
  the same controller path and `network-profiles` hand-pick hook as the app; deleting,
  renaming, adding, switching profiles, restore, provider sign-out/limit changes and
  route/config changes update tiles, shortcuts and widgets reactively. Restored or
  switched profiles that are empty or unready show unavailable/Default not set states,
  never stale labels. A store-unreadable state hides all setup-derived labels and
  counts until a confirmed reset or recovery succeeds. Pause from a widget/tile uses
  the existing 15-minute pause and timed resume alarm; Pause remains available while
  blocked through the app (widget/tile show Blocked and open the app).

## Surfaces, flows and states

- Widgets in the launcher picker: **taildots Status** (1x1), **taildots Overview**
  (2x2), **taildots Routes** (4x2) and **taildots Board** (4x3), each with description
  text and preview art. Placed widgets show the states above; tapping the card opens
  the VPN page, collection route items open Routes, the profile row opens Profiles.
- Widget state flow: Off/Connect -> Connecting -> On/Protected (or Connected for
  Direct-only) -> Pause confirmation -> Paused -> Resume/Connect; Error/Blocked ->
  Open taildots; unreadable setup -> Open taildots with no setup content; paused
  deadline formats the resume time; a paused pausedApprox uses "around". The action
  switches immediately as state updates without showing stale "Pause" while off or
  "Connect" while on.
- Main tile flow in Quick Settings: tile visible -> listens -> shows current state and
  subtitle; tap after unlock -> Connect/Disconnect/Resume or open app; pending
  Disconnecting subtitle briefly; tile hidden -> collector stopped. Tile states update
  when the panel is opened and while it stays open.
- Profile tile flow: placed three tiles show slot profiles; empty slot is unavailable;
  active slot shows In use/Paused/Blocked; tapping an inactive ready profile switches
  and connects; tapping active On profile pauses 15 minutes; edge cases open Profiles
  with the target highlighted and a reason; successful switch moves the active marker
  and updates the other tiles/widgets.
- Profile shortcuts: long-press launcher icon shows up to three profiles; tapping opens
  the VPN flow's Profiles screen with that profile highlighted; pinned shortcuts whose
  profile is gone show the disabled message and open taildots.
- Confirmation prompt: Pause from a widget shows a compact quiet-instrument dialog
  activity over the launcher with title, 15-minute explanation and Pause/Cancel; no
  other widget action asks for confirmation. No new app screen or bottom tab is added.

## Error and edge cases

- Setup unreadable or loading: widgets show **Apps offline** / **Open taildots** (or
  **Open** tile subtitle) without profile/route names or counts. All three profile
  tiles show `STATE_UNAVAILABLE` with label **Open taildots** and open the app;
  shortcut taps open the app on the error state rather than a stale profile. Never
  leak cached setup labels after the store becomes unreadable.
- No profiles/routes or profile not ready: empty profile tile is unavailable; widget
  shows **Default not set** / **No routes yet** with Connect opening the app instead of
  attempting a failing connect; Direct-only profile shows **Connected** not
  **Protected**; profile with only Block/local rules still does not claim protection
  without a VPN route. A profile that becomes empty after edits updates tiles and
  widgets immediately.
- Provider limits, consent and switch failures: profile tile pre-checks readiness,
  provider limits and VPN consent, opening Profiles with the profile highlighted and a
  reason when action is not allowed. A race later caught by the controller (provider
  limit changed, config failed) rolls back to the old profile, records an error in the
  app, and the tile/widgets show the rolled-back state; no manual-pick hold is recorded
  for the refused target. Missing VPN consent on connect/resume opens the app VPN page
  with the consent prompt; denial leaves the state Off/Error and widgets show that.
- Network/auto-switch interaction: `network-profiles` automatic switches update widgets
  and tile labels through setup/VpnState changes; a manual tile pick records a
  hand-pick hold for the current network only after success. The tile never runs an
  automatic rule itself and never suppresses/overrides a pending auto switch outside
  the normal controller serialization.
- Pause/resume timing and process death: Pause from widget/tile pauses for 15 minutes
  and schedules the normal resume alarm; if the alarm is lost or the VPN was killed,
  state reflects Off/Paused on next process start. Widget/tile state is not persisted
  separately; on process restart, providers read current stores and rebuild glance
  and tile render from them. A pending Disconnecting subtitle expires after its short
  timeout if the service never changes state. Rotation of the pause prompt preserves
  local fields only in memory; process death dismisses the prompt without pausing.
- Locked device and external broadcasts: tile clicks while locked wait for
  `unlockAndRun` authentication; a cancelled unlock does nothing. Widget action
  receivers reject broadcasts from other apps; widget update providers ignore
  non-system actions and ids not placed; collection PendingIntents cannot be forged to
  run arbitrary extras. Widget actions never call hidden/internal APIs or background-
  start an activity other than the explicit pause prompt/consent paths allowed from
  widget interactions.
- Resizing, localization and accessibility: resizing routes/board updates layout and
  tile height/visible rows without crashing; very long profile/route names are
  ellipsized in views and fully spoken in content descriptions; counts and states are
  text, never color-only; TalkBack distinguishes Protected/Connected/Paused/Off/
  Blocked/Error and On/Off profile tiles; RTL mirrors layouts; system font scaling
  clamps within widget constraints. Missing launcher support for widgets/tiles leaves
  the app unaffected; shortcuts unavailable is a no-op.
- Shortcuts and restore: profile rename updates shortcut labels; deletion/restore
  disables stale pinned shortcuts with reason; profile beyond first three loses its
  shortcut; duplicate/unknown launch action ids are ignored; launching a deleted
  profile opens Profiles with a notice and no switch; restore refreshes shortcuts,
  tiles and widgets after commit, and a failed restore changes none of them.
- Activity/alarm/process limits: app process killed while widgets are placed does not
  cause polling; widgets refresh on the next system update or when the VPN service
  restarts and re-registers flow collectors. Pause alarm receiver stays the existing
  non-exported receiver; no new boot receiver is required because the system updates
  widgets on host load and VPN restart. Battery/doze does not affect event-driven
  updates beyond normal system scheduling.

## Files and modules

- `android/app/src/main/kotlin/app/taildots/vpn/Widgets.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/Tiles.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/ProfileShortcuts.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnController.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnState.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnModels.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/TaildotsVpnService.kt`
- `android/app/src/main/kotlin/app/taildots/MainActivity.kt`
- `android/app/src/main/kotlin/app/taildots/TaildotsApplication.kt`
- `android/app/src/main/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/main/kotlin/app/taildots/presentation/common/**`
- `android/app/src/main/kotlin/app/taildots/ui/MainShell.kt`
- `android/app/src/main/kotlin/app/taildots/ui/vpn/PausePromptActivity.kt`
- `android/app/src/main/kotlin/app/taildots/ui/vpn/**`
- `android/app/src/main/kotlin/app/taildots/di/AppModule.kt`
- `android/app/src/main/AndroidManifest.xml`
- `android/app/src/main/res/xml/widget_status.xml`
- `android/app/src/main/res/xml/widget_overview.xml`
- `android/app/src/main/res/xml/widget_routes.xml`
- `android/app/src/main/res/xml/widget_board.xml`
- `android/app/src/main/res/layout/widget_*.xml`
- `android/app/src/main/res/drawable/*widget*.xml`
- `android/app/src/main/res/values/**`
- `android/app/src/test/kotlin/app/taildots/vpn/**`
- `android/app/src/test/kotlin/app/taildots/ui/**`

## Done criteria

- [x] Widget glance model tests cover all phases, protects vs connected, Direct-only
  and empty setups, route ordering, route label privacy (own server/Tailscale names
  hidden, addresses/app/website/Wi-Fi names never present), usage counts, saved-only
  and unavailable flags, Block assignments not creating rows, held/unreadable setup
  hiding setup content, pause deadline exact/approximate formatting and sanitized
  profile names.
- [x] Widget action tests cover Connect/Resume/Pause action selection per state,
  consent-needed and unready setup opening the app, pause prompt confirm/cancel and
  no-longer-On dismissal, non-exported receiver handling, immutable/unique
  PendingIntents, and system-broadcast-only widget update receiver filtering.
- [x] Tile model tests cover main tile active/inactive/subtitle mapping, pending
  Disconnecting timeout, unlock-before-action, empty/unready/profile-active/other
  profile/Blocked/Error states, provider-limit and consent pre-checks, successful
  switch + hand-pick hook, failed switch rollback/no hold, and profile tile
  unavailable labeling.
- [x] Shortcut tests cover first-three ordering, stable profile-id shortcut ids,
  rename label update, deletion/beyond-three disable, restore stale-id disable,
  intent extras/action, no secrets in extras, and cold-start/onNewIntent routing to
  Profiles highlight without auto-switch or missing-profile notice.
- [x] Manifest/resource tests cover four widget providers with correct sizes,
  resize modes, home_screen category, `updatePeriodMillis=0`, previews; main and three
  profile tile services with correct permissions/meta; non-exported pause prompt and
  action receiver; no new permissions or dependencies; monochrome quiet-instrument
  assets.
- [x] Update coordinator tests cover coalesced redraw on VpnState/setup/profile/
  provider/restore events, options height handling, no polling/alarms/network, tile
  collector start/stop requestListeningState, and no secret/name leaks in RemoteViews
  or logs.
- [x] Navigation/UI tests cover widget card/route/profile intents, shortcut deep link
  highlight/notice, pause prompt activity back/rotation, hidden bottom navigation and
  no unintended profile switch on widget/shortcut launch.
- [ ] `./scripts/test.sh` and `./scripts/build.sh` pass.
- [ ] Manual Android 13+ arm64 device test: place all four widgets and resize them,
  add main and three profile tiles, pin/rename/delete profile shortcuts; verify
  Connect/Disconnect/Resume/Pause confirm, profile tile switch + pause + limit/consent
  fallbacks, auto-switch/manual-pick interaction, locked-device behavior, unreadable
  store state, restore refresh, and no personal names/secrets in widget views,
  TalkBack or logs.
