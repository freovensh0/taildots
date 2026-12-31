---
feature: network-profiles
release: v0.4.0
status: In progress
---

# Network profiles

## Purpose and out of scope

Switch profiles automatically by the network the phone is on: a profile for **Wi-Fi**
(including ethernet/cable transport) and one for **mobile data**, plus, when enabled, a
separate profile for each named Wi-Fi network the user trusts. Rules apply only while
the VPN is connected, a few seconds after the network settles, and never while the app
is open on screen. Manual picks hold on the network where they were made. The feature
lives in an in-flow **Profiles** screen opened from the VPN page and follows Unbraid's
`AutoSwitch`, `WifiTrust`, `WifiNames` and Profiles-page behavior.

Out of scope:

- Time schedules, calendar rules, location/geofence rules, app foreground rules or
  per-network route sets outside profiles.
- Reading Wi-Fi names without the required location permissions or changing Android's
  Private DNS, Wi-Fi or location settings.
- Wi-Fi scanning for nearby networks, signal-based selection or connecting to networks.
- Sharing Wi-Fi names over the tailnet, logging them, putting them in notifications,
  engine config, Room or saved instance state.
- Changing the VPN's own Pause on trusted Wi-Fi feature (`vpn-slot-engine`),
  network-triggered route selection, or backup/restore format beyond what this feature
  adds; the `backup-restore` feature handles backup files and `widgets-tiles` uses the
  same manual-pick hook when it switches a profile from a tile or widget.
- Automatic switching while disconnected or while the app is in the foreground; manual
  profile selection remains available there.
- Editing rules for a deleted or not-yet-ready profile; no rule is created for a
  profile without a default route.

## Technical decisions

- Data model: extend the sealed `VpnSetup` with whole-setup fields (never inside a
  `VpnProfile`), matching Unbraid:
  - `onNet: Map<String, String>` mapping `"wifi"` or `"mobile"` to a profile id.
    `"wifi"` applies to Wi-Fi and ethernet/cable transport; other recognized transport
    or unknown transport matches no kind rule. Rules store stable profile ids, so a
    profile rename keeps every rule pointing at the same profile without rewriting the
    map; deleting a profile removes all `onNet` and `onWifi` entries that point to it,
    and deleting the active profile follows `vpn-slot-engine` selection rules.
  - `perWifi: Boolean = false` — the **Switch profiles by Wi-Fi name** toggle, off by
    default. Turning it off keeps `onWifi` stored but not applied; turning it on
    applies the stored named rules again and re-evaluates the current network.
  - `onWifi: Map<String, String>` mapping each exact Wi-Fi name (`wifiRuleName`) to a
    profile id. At most 64 names (`MAX_WIFI_RULES`). One profile may be assigned to
    several networks; one network maps to one profile; reassigning an existing name to
    another profile shows a confirmation naming the old/new profile before saving.
    Empty `onWifi` and default `perWifi` are omitted from the stored JSON like
    Unbraid's `EncodeDefault` behavior.
  - Setup format version is bumped (Unbraid uses 12) so an older reader does not open a
    setup with Wi-Fi-name rules and switch by kinds alone without warning; restore/
    backup validation requires the newer version when `perWifi` is on or `onWifi` is
    non-empty.
- Wi-Fi name validation: one rule for typing, reading, saving and restoring:
  store the name verbatim (case and spaces matter and are never trimmed), reject blank
  names, Android's `<unknown ssid>` placeholder, any ISO control character, names over
  32 UTF-8 bytes, and names outside the per-setup limit. Reading Android's
  `WifiInfo.ssid` strips one pair of surrounding double quotes and rejects unquoted
  values (Android hands non-UTF-8 names back as unquoted hex); the result is then
  checked by the same rule. `readTrustedWifiChecks` equivalent reads fine location,
  background location and system location only while the feature needs them. Secure
  networks are only those whose `WifiInfo.currentSecurityType` proves credentials
  (WPA/WPA2/WPA3 personal or enterprise, WAPI, DPP); open, OWE, WEP, OSEN and unknown
  security types never match a named rule and fall back to the any-Wi-Fi kind rule (or
  no rule). A named rule matches only when the current network is secured, its name is
  readable and matches exactly.
- Permissions and privacy: add `ACCESS_WIFI_STATE`, `ACCESS_FINE_LOCATION` and
  `ACCESS_BACKGROUND_LOCATION` to the Android manifest. Permissions are requested only
  after the user turns on **Switch profiles by Wi-Fi name**, with a plain explanation of
  why background location is needed to read the network name while the VPN runs in the
  background. The app checks fine and background permission plus system location state
  while the feature is in use; when any is missing or system location is off, the
  current Wi-Fi name is not shown or used, persisted named rules are not applied, and
  the UI offers **Type Wi-Fi name** and a path to Android settings. Typed names can be
  saved and become active once the name becomes readable again. Location access is
  never requested while the toggle is off, and no location, SSID, BSSID or scan data is
  stored or transmitted outside the sealed setup's rule keys.
- Rule computation: port Unbraid's `AutoSwitch.rules` and `ruleKey` semantics. Effective
  rules are `onNet` plus `onWifi` keys prefixed for named Wi-Fi only while `perWifi` is
  true. The key for the current network is the named Wi-Fi rule when the network is
  Wi-Fi, the name is readable, secured and has a rule; otherwise the transport kind
  (`wifi` or `mobile`). Named Wi-Fi rules win over the any-Wi-Fi rule; mobile data never
  uses a named rule. A named rule for an unsecured or unreadable network is ignored even
  if the name was copied by an attacker, matching Unbraid's copy-name protection.
- Triggering and timing: an `AutoSwitch` controller ported from Unbraid maintains the
  in-memory state only. It watches the network through Android's ConnectivityManager
  callbacks while the VPN service runs (using the VPN's underlying network, not the VPN
  itself), tracks network change/loss/rejoin handles, and waits `SETTLE_MS = 5,000 ms`
  on a network before deciding, so handovers and short drops do not trigger a switch.
  Decisions require the VPN to be connected/On, a recognized network, at least one
  effective rule, and the app not in the foreground (`ProcessLifecycleOwner`/activity
  foreground state). If the app is open, the decision waits and is made after the user
  leaves the app and the network has stayed settled; pressing power/returning later
  re-evaluates. A lost/rejoined network or changed network handle starts a new stay;
  a decision is void if the phone leaves the network before it commits.
- Manual picks and holds: every manual profile selection (VPN page, Profiles screen,
  and the later tile/widget through the same hook) is recorded as a hand pick for the
  network where it was made. A hand pick holds while the phone stays on that network,
  including across turning the VPN off and on, and prevents an automatic rule from
  switching back; it ends when the phone joins another network or rejoins the same one
  (new network handle), when the rule for that network is edited, on a restore, or when
  the app/service restarts. With the VPN off, the underlying network is read from
  ConnectivityManager to bind the pick; if it cannot be determined, the pick holds on
  the first network seen when the VPN starts. A manual switch always runs the existing
  profile switch path even when no auto rule exists.
- Switch execution and errors: an auto switch uses the existing `VpnController` profile
  switch path: live apply when connected, with `vpn-slot-engine` validation and
  rollback. Only profiles with a default route set (including Direct as the chosen
  default) are offered as targets; profiles without one are shown as not ready and are
  rejected if a rule points at one after edit/restore. A switch that is blocked or fails
  leaves the current profile active and records a `NotSwitched` condition with the
  target profile and a readable reason (for example provider connection limit, live
  apply/engine failure, rollback failure, no room/profile not ready); the VPN page and
  Profiles screen show a **Not switched** card naming the target and reason, and the
  decision is retried after the reason clears (profile edited, provider account freed,
  network change). A failed rollback enters block-all as usual. Auto switches are
  serialized with Connect, Disconnect, Pause, manual profile switches, rule edits,
  route/app/site changes and restore.
- Wi-Fi name reader: port `WifiNames`/`WifiTrust` behavior: observe network names only
  while `perWifi` is on and at least one named rule exists; register separate Wi-Fi
  callbacks only when location access allows reading; drop the cache when permission or
  system location turns off, so stale names can never be used; reject unquoted and
  `<unknown ssid>` values; read the security type with the callback's `transportInfo`;
  keep the reader independent from any trusted-Wi-Fi pause reader. The foreground
  Profiles screen reads the current Wi-Fi once while visible to offer **Add the Wi-Fi
  I'm on now** (enabled only when readable and secured; otherwise a reason such as
  "No password: this Wi-Fi can't get its own profile" or "Not on a Wi-Fi now" or the
  permission hint).
- Rule edits and selection: editing/removing a rule for the current network triggers a
  re-key and fresh decision after settle (a rule for this network may switch at once
  once the network is settled; a manual pick is released only for the edited rule's
  network). Adding a named Wi-Fi rule while `perWifi` is off stores it but changes
  nothing until the toggle is on. Toggling `perWifi` re-registers the reader and
  re-evaluates the current network. Rule changes are saved sealed with the setup and
  persist across restarts; selections and pending decisions remain memory-only.
- Backup/restore interaction: `perWifi`, `onWifi` and `onNet` are included in backups.
  Backup and restore previews show only counts, never Wi-Fi names ("Includes the
  profiles of N Wi-Fi networks, by name", or "This restore turns off switching
  profiles by Wi-Fi name" when the restored setup has the toggle off/empty). Restore
  validates `MAX_WIFI_RULES`, every key with `wifiRuleName`, that every value names an
  existing profile, and the setup format version; an invalid backup is rejected with a
  reason that does not echo a Wi-Fi name. A restore resets auto-switch state and
  re-evaluates after the settle delay; backups never contain the reader cache or
  selection state.
- Privacy and logging: Wi-Fi names, BSSIDs, network handles, location state and the
  rules themselves stay in the sealed `VpnStore` (and in the user-requested backup file
  when that feature is used) and on-screen UI only. They never appear in logs,
  notifications, crash reports, Room, saved instance state outside the current screen
  input, or engine configuration; the engine only receives profile route data after the
  switch. Errors and the Not switched card use the target profile name and generic
  reason, never the SSID; the Profiles screen may show configured names while open.

## Surfaces, flows and states

- Profiles screen: the VPN page's existing profile control now opens an in-flow
  **Profiles** screen (instead of only a dialog) inside the VPN page flow; no new bottom
  tab, no separate destination, bottom navigation stays hidden. It keeps the existing
  profile actions (list in order, Select/in use marker, Rename, Delete, New profile,
  max 20) and adds a **Switch by itself** section below the profile list with an info
  icon explaining when switches run (connected, 5 seconds after a network change,
  never while taildots is open on screen; named Wi-Fi wins over any other Wi-Fi; a
  manual pick holds on the current network until the network changes/rejoins, the rule
  is edited, a restore happens or the app restarts; every app reconnects briefly).
- Switch by itself section:
  - When **Switch profiles by Wi-Fi name** is off: rows **On Wi-Fi** (subtitle "Any
    Wi-Fi, public ones too, and a cable") and **On mobile data**, each showing the
    chosen profile or **Don't switch**; tapping opens a radio picker of ready profiles
    plus **Don't switch**. A profile without a default route selected by an old rule
    shows "This profile needs a default route first".
  - When the toggle is on: named Wi-Fi rows sorted case-insensitively by name (each
    shows the exact name, chosen profile or Don't switch, and a remove **×** action),
    **Add the Wi-Fi I'm on now** with its enabled/disabled reason, **Type Wi-Fi
    name** action, then **On any other Wi-Fi** (subtitle "Public ones too, and a
    cable") and **On mobile data**. Tapping a Wi-Fi name opens the profile radio picker
    titled "On <name>, switch to"; reassigning an existing name to another profile shows
    the move confirmation naming old and new profile. The toggle itself explains it is
    off until enabled and turning it off keeps saved names for later.
  - Permission/state rows: permission not granted or location off shows a muted
    explanation and an **Open settings** action, never a fake current name; a short
    note under the section repeats "Switches by itself a few seconds after the network
    changes, never while taildots is open"; a save error for an invalid name or the
    64-name limit appears inline naming the reason.
  - Type Wi-Fi name dialog: field with hint matching an Android network name, inline
    validation (blank, control characters, over 32 UTF-8 bytes, invalid), duplicate
    handling with move confirmation when reassigning, then profile radio picker; cancel
    changes nothing.
- Not switched card: when an automatic switch could not happen while connected, the
  VPN page/Profiles screen shows a dismissible card naming the target profile and why
  it did not switch, without a Wi-Fi name; it retries or clears when the reason
  disappears, the network changes or the user picks a profile manually. Manual switch
  always remains available and clears a pending Not switched state.
- Profile actions: rename keeps rules (ids) and updates displayed names; delete shows a
  short note that rules pointing to the profile will be removed before the existing
  delete confirmation; New profile creates an empty profile as today and can be
  selected as a rule target only after it has a default route. Switching manually from
  the list records a hand pick for the current network.
- States: no rules (manual only), rule set, active auto switch (`applying` profile
  spinner), in use auto-selected profile, hand pick holding, named rules hidden while
  toggle off, named rules stored while permission missing (not applied plus
  explanation), settled wait (no visible spinner until decision), applying, switch
  error/rollback, Not switched card, block-all with Disconnect/Pause available.
- Navigation: back from dialogs/pickers returns to Profiles, back returns to the VPN
  page and then Devices; unsaved name input is discarded on rotation/process death;
  saved rules stay in `VpnStore`. Bottom navigation remains hidden in the flow.

## Error and edge cases

- Permissions or location off: turning the toggle on explains and requests fine
  location, then background location through Android's settings flow as required; if
  denied partially or fully, named rules remain stored but do not apply, the current
  network falls back to the any-Wi-Fi rule, **Add the Wi-Fi I'm on now** is disabled
  with the settings hint, and **Type Wi-Fi name** still works. Turning location off
  while connected drops the reader cache and stops named matching immediately; turning
  it back on re-reads and re-evaluates only after the network settles and the app is
  not in front.
- Invalid or duplicate Wi-Fi name: blank, `<unknown ssid>`, control characters, over 32
  UTF-8 bytes or invalid input shows an inline error and does not save; at 64 names a
  new name is refused with the limit message until one is removed; reassigning an
  existing name to another profile requires the move confirmation and updates one
  mapping, never duplicates a network row.
- Open, OWE, WEP, unknown or unreadable Wi-Fi: named rules never apply even if the name
  string matches; the phone uses the any-Wi-Fi rule if set, otherwise no automatic
  switch. **Add the Wi-Fi I'm on now** explains why it is unavailable; typing a name
  that later matches only a secured network behaves normally. A lost or unreadable name
  never falls back to a previously cached name after permission/location loss.
- Timing and foreground: a network change shorter than 5 seconds, a handover between
  bands or a rejoin causes no switch; if the app is in the foreground when settle
  expires, no switch is made and the decision waits until the app goes to the
  background on a settled network. If the VPN is disconnected, no auto switch happens
  and the active profile stays as chosen; on the next Connect, the settled network
  rule applies once the app is not foreground. Turning the VPN off and on does not
  release a hand pick for the same network; joining another network or reconnecting to
  the same network with a new handle does.
- Rule edits and concurrency: changing the rule for the current network while
  connected releases the current hand-pick hold for that rule and triggers a fresh
  settled decision; a rule change for another network does not affect the current one.
  Renaming a rule's profile keeps the rule; deleting the target profile removes every
  rule pointing to it (if the deleted profile was active, the existing active-profile
  switch rules run). Rapid rule edits, network changes and manual picks are serialized;
  a stale pending decision cannot overwrite a newer pick, edit, restore or switch.
- Blocked or failed switch: a target profile that is not ready, missing after a restore
  race, blocked by a provider connection limit, or failing live apply leaves the current
  profile active and records the Not switched card with the generic reason; retry
  happens after the reason clears. A rollback failure enters block-all with Disconnect
  and Pause available. A manual pick made while a Not switched card is showing clears
  it.
- Restore/backup: restore rejects setups with named rules pointing at missing
  profiles, invalid Wi-Fi names, more than 64 names, or Wi-Fi-name rules in an older
  format; the rejection never echoes a Wi-Fi name. Restore previews count rules but do
  not list Wi-Fi names; restoring clears old selection/pending state and re-evaluates
  once the accelerated/reconnected network settles. Backup without named rules or with
  `perWifi` off does not include the toggle as true; a restore turning `perWifi` off
  disables named matching while keeping stored names.
- App/service restart and rotation: app restart or VPN service restart loses memory-only
  selection and pending state, so the current network's rule applies again after the
  settle delay; saved rules persist. Rotation keeps open dialog text via ViewModel/
  saved state only for the current flow; no SSID or network handle is written to saved
  instance state. A service kill while connected restores rules from the sealed store
  and reassesses the network when the service restarts.
- Storage and secrets: corrupt or truncated sealed store follows `vpn-slot-engine`
  quarantine and confirmed reset; failed save keeps the previous stored rules and shows
  an error. Wi-Fi names, BSSID, location state, rules and target errors stay out of
  logs, notifications, Room, engine config and exception text; the engine only sees the
  selected profile after the switch. No background scanning or telemetry is added.

## Files and modules

- `android/app/src/main/kotlin/app/taildots/vpn/VpnModels.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnStore.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnController.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnRuntime.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnState.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/TaildotsVpnService.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/NetworkProfiles.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/WifiProfiles.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/AutoSwitch.kt`
- `android/app/src/main/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/vpn/**`
- `android/app/src/main/kotlin/app/taildots/di/AppModule.kt`
- `android/app/src/main/AndroidManifest.xml`
- `android/app/src/main/res/**`
- `android/app/src/test/kotlin/app/taildots/vpn/**`
- `android/app/src/test/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/test/kotlin/app/taildots/ui/**`

## Done criteria

- [x] Model tests cover `onNet`/`perWifi`/`onWifi` persistence and omission defaults,
  profile rename keeping rules, profile deletion removing rules, ready-profile checks,
  64-name limit, verbatim Wi-Fi name validation and reason messages, reassignment
  handling and setup format version bump.
- [x] Wi-Fi reader tests cover quoted/unquoted SSID parsing, `<unknown ssid>` and
  control/UTF-8 length rejections, security-type allow-list, cache dropping on
  permission/location loss, named-key selection with named rule precedence, open network
  fallback to any-Wi-Fi rule and secure-only matching.
- [x] AutoSwitch model tests cover settle delay, connected-only and foreground-only
  gating, network loss/rejoin/new handles, decision voiding, hand-pick holds across
  VPN off/on and release on network change/rejoin/rule edit/restore/restart, pending
  commit checks, rule/rename/delete/replaced events, re-keying on permission or toggle
  changes, and stale decision serialization.
- [x] Controller tests cover live profile switch via auto rule with rollback and
  block-all, Not switched card recording/clearing/retry after reason clears, provider
  limit blocking, manual pick hook from all surfaces, rule edits while connected and
  serialization with connection commands.
- [x] Backup/restore tests cover inclusion of rules, count-only preview wordings, restore
  validation of name/profile/version/limit rules without echoing names, reset of auto
  state after restore and rejection of invalid backups.
- [x] Compose UI tests cover the in-flow Profiles screen, Switch by itself section with
  toggle off/on, on-Wi-Fi/mobile and named rows, add-current states and reasons, typed
  name dialog validation, move confirmation, remove action, info dialog, permission
  explanations/settings action, Not switched card, profile rename/delete notes, back
  navigation and hidden bottom navigation.
- [x] Log, notification and saved-state review confirms no Wi-Fi names, BSSIDs, network
  handles or location state leak outside UI and sealed store (and backup when used).
- [ ] `./scripts/test.sh` and `./scripts/build.sh` pass.
- [ ] Manual Android 13+ arm64 device test: set On Wi-Fi/On mobile data profiles and
  verify switch ~5 seconds after network change only while connected and backgrounded,
  test named Wi-Fi with permissions granted/denied/location off and secure vs open
  network, verify manual pick holds across VPN toggle and releases on rejoin, test
  foreground delay, 64-name limit and invalid names, test Not switched retry and backup/
  restore round-trip without leaking names.
