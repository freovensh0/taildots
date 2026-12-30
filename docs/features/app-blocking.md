---
feature: app-blocking
release: v0.4.0
status: In progress
---

# App blocking

## Purpose and out of scope

Add **Block** as a per-app assignment in the shared per-app routing built by
`per-app-routing`: a blocked app cannot connect to anything while the VPN is connected, on
no route and with no DNS lookups. A profile-level **Block the local network too** setting
is on by default and decides whether blocked apps can reach devices on the local Wi-Fi or
ethernet network; turning it off is explained with the trade-off for casting and
printing.

Out of scope:

- Website Block and per-website routes (`website-routes`); Block rules for domains there
  stay separate and can combine with an app Block.
- DNS filters, local names, Via chains, network profiles, backup, widgets, stats and
  speed tests (later v0.4.0 features).
- Blocking apps while the VPN is paused, disconnected or not configured: Android runs
  the app outside the VPN then, so Block has no effect and the UI says so.
- Inbound connections to this phone, firewall rules for other apps, per-app notification
  blocking, time schedules, app folders or separate filtered/blocked app lists.
- Changing app Block from a notification, widget or tile.
- Blocking system-critical packages differently: any selectable installed app may be
  blocked, including system apps, with the same effects.

## Technical decisions

- Data model: `VpnProfile.apps` already maps package names to route ids, `DIRECT` or a
  missing entry for Follow default; add the built-in `BLOCK` value. `VpnProfile` gains
  `blockLan: Boolean = true` (per profile, copied with profile duplication and removed
  with profile deletion). Switching profiles applies the target profile's Block
  assignments and `blockLan` value; new profiles start with none and `blockLan` on.
- Assignment and signing pins: choosing Block saves the package name with `BLOCK` and
  drops any signing pin for that package, as Unbraid does. Blocking is keyed by package
  name only, so a reinstalled or replaced app with a different signer stays blocked until
  the user changes the assignment. Choosing a route or Direct again reads and stores the
  signing pin through the existing `per-app-routing` path; if the signer cannot be read
  the change is refused and Block stays in place.
- Shared UID behavior: query package UIDs while planning and applying. If a blocked
  package shares its Android UID with other packages, those packages follow the same
  Block result, and their Apps rows show that they share a user ID with a blocked app.
  The compiler rejects the blocked package set and every package sharing its UID before
  any website, tailnet, local-network, app or default rule, including DNS lookups. A
  package install, uninstall or update that changes the shared-UID grouping recalculates
  the plan and, while connected, reapplies live with rollback if needed. Packages that
  share a UID with both a Block app and a routed/Direct app resolve to Block, never to
  the permissive assignment.
- Compiler and fail-closed behavior: compile a reject rule for blocked packages (and
  their shared-UID kin) ahead of all other route rules in the active profile, plus DNS
  refusal for their lookups so no name leaks to any resolver, and reject everything
  else for them (no route, Direct or default fallback). While any app is blocked and
  `blockLan` is on, local-network bypass stays inside the VPN and local network ranges
  are refused for blocked apps; turning `blockLan` off allows local network ranges for
  blocked apps while internet and DNS stay refused. Pause and Disconnect remove the
  engine's Block effect as usual; resuming reapplies it. Only referenced routes compile
  as before; a profile with only Block apps and a Direct default still compiles the
  Block reject rules.
- Live behavior and serialization: Block assignment, `blockLan` changes, profile
  switching and shared-UID changes are serialized with Connect, Disconnect, Pause and
  profile commands. While connected, applying uses `vpn-slot-engine` live reload:
  success keeps the VPN on, failure keeps the previous assignments and setting and shows
  the error, and only a failed rollback enters block-all. While disconnected changes
  persist in the sealed `VpnStore`.
- Storage and privacy: assignments, signing pins and `blockLan` stay in the sealed
  `VpnStore` inside `VpnProfile`; no app inventory, package list, UID mapping or Block
  state enters Room, logs, notifications, saved instance state or backups outside the
  backup feature's own rules. The installed-app listing continues to use the local
  `QUERY_ALL_PACKAGES` path from `per-app-routing`; nothing is uploaded.
- Uninstalled and stale apps: a Block assignment stays saved for an uninstalled package
  and shows a not-installed state; if the package is installed again it is blocked
  immediately under the same rule. A shared-UID change that leaves another package
  blocked updates both rows without a new user choice; a stale signing pin from a
  previous route or Direct choice behaves as `per-app-routing` defines and is unrelated
  to Block pins.
- Reference and removal rules: Block and Direct are built-in choices, not catalog
  routes, so removing a route does not affect Block assignments. Existing route removal
  refusal covers only route references. Deleting or switching away from a profile keeps
  or removes its Block assignments with the rest of that profile.

## Surfaces, flows and states

- Apps tab summary: the existing Apps segment summary line reports routed, Direct and
  blocked counts (`routed · direct · blocked`), plus the summary sentence about blocked
  apps. When at least one app is blocked, a **Block the local network too** toggle
  appears in the Apps summary with the toggle description in both positions: on —
  blocked apps cannot reach devices on Wi-Fi either, and while an app is blocked the
  local network goes through taildots so casting or printing may not find devices; off —
  the local network stays outside taildots, and a blocked app cannot reach the internet
  but can reach devices on Wi-Fi. The same toggle is in the profile dialog, disabled
  with an explanation when the related local-network bypass is not active.
- App choice sheet: the existing choice sheet lists **Follow default** (with the current
  default subtitle), **Direct**, every catalog route, and a red **Block** pill with the
  subtitle **No traffic**, described as "Block: this app can't connect to anything while
  taildots is connected. Paused or off, taildots blocks nothing." Selecting Block saves
  immediately and shows applying while connected or saved while disconnected; selecting
  another choice leaves Block after the normal signing-pin check.
- App rows: a blocked app row shows a Block badge and the blocked state instead of a
  route; its choice sheet opens with Block selected and a short note about Pause/off.
  Shared-UID kin rows show a note that they share a user ID with a blocked app; an
  uninstalled blocked package shows not installed and stays removable or reassignable.
  Search, system-app visibility and bulk selection from `per-app-routing` continue to
  work, including assigning Block to a bulk selection after the normal confirmation
  that names the count.
- Profile dialog: profile-level `blockLan` switch with its description; changing it
  while connected applies live with rollback and an error banner naming the setting if
  it fails.
- States: applying, saved, rollback error, block-all with Disconnect/Pause available,
  shared-UID note, not-installed block, and the paused/disconnected note that Block has
  no effect. No new bottom tab, no separate Block screen, bottom navigation stays hidden
  in the VPN flow, and back closes sheets then returns to the VPN page and Devices.
- Notifications and summaries never list blocked package names or user choices; only
  aggregate counts may appear in the VPN page UI.

## Error and edge cases

- Selecting a route or Direct for a previously blocked package whose signing identity
  cannot be read: refuse with the existing explanation and keep Block unchanged. If the
  app was uninstalled, allow changing to Follow default or keep Block; choosing a route
  for a not-installed app shows the existing not-installed guidance.
- Shared-UID conflict or install/uninstall race: if a package joins a blocked UID while
  connected, the live reapply blocks it too; if compiling or applying the changed rule
  set fails, keep the previous rule set and assignments and show the error, entering
  block-all only if rollback also fails. Removing an app never unblocks its shared-UID
  kin silently.
- Block and website/tailnet/LAN ordering: app Block reject rules come before website
  routes, tailnet rules and local network rules; a website routed to Direct or a route,
  or a local-network bypass, can never let a blocked app out. A blocked app's DNS query
  is refused without a lookup; DNS caching or remembered fake addresses from a previous
  reload cannot let it connect.
- `blockLan` off: blocked apps may reach local network devices while internet, DNS and
  VPN routes remain refused; the UI keeps the casting/printing note visible. Toggling it
  while an app is blocked and connected applies live and rolls back on failure. Under
  lockdown, Android's own block-connections-without-VPN policy still applies so local
  network behavior follows Android; the toggle explanation reflects that the setting
  cannot open lockdown bypasses.
- Pause, Disconnect and service death: while paused or disconnected Block has no effect
  and the UI says so; resuming or reconnecting reapplies Block before any traffic is
  allowed. If the service is killed while connected and restarts, the saved Block rules
  and `blockLan` are restored from the sealed store and applied; a restore failure
  follows the existing fail-closed policy.
- Store and storage failures: corrupt sealed store follows `vpn-slot-engine` quarantine
  and confirmed reset; a failed save keeps the previous assignments and shows an error;
  Quick profiling/debugging never logs package names, UIDs or choices.
- Rotation, back and profile operations: rotation preserves the open Apps sheet
  selection from ViewModel state but never writes app inventory or secrets to saved
  instance state; back closes sheets in order. Duplicating a profile copies Block
  assignments and `blockLan`; deleting a profile removes them; switching to a profile
  with Block assignments applies its rules live with rollback.
- Package replaced or sideloaded: Block stays by package name across signer changes and
  reinstalls; a package that stops being installed leaves its row in the not-installed
  state rather than silently becoming unblocked. Bulk assigning Block skips packages
  that disappeared mid-flow with a count and continues, or fails the whole command when
  a live apply fails.

## Files and modules

- `android/app/src/main/kotlin/app/taildots/vpn/VpnModels.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnStore.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnApps.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/Compiler.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnController.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnRuntime.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnState.kt`
- `android/app/src/main/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/main/kotlin/app/taildots/presentation/apps/**`
- `android/app/src/main/kotlin/app/taildots/ui/vpn/**`
- `android/app/src/main/kotlin/app/taildots/di/AppModule.kt`
- `android/app/src/main/res/**`
- `android/app/src/test/kotlin/app/taildots/vpn/**`
- `android/app/src/test/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/test/kotlin/app/taildots/ui/**`

## Done criteria

- [ ] Model and app-plan tests cover Block assignment without a signing pin, signer
  changes and reinstalls staying blocked, shared-UID kin resolution to Block, install/
  uninstall/update regrouping, not-installed kept assignments, profile copy/switch/delete
  and `blockLan` per-profile defaults.
- [ ] Compiler tests cover Block reject rules before website/tailnet/LAN/app/default
  rules, DNS refusal for blocked apps, UID kin rejection, `blockLan` on and off, no
  fallback to Direct or any route, Block-only profiles with Direct default, and
  referenced route compilation unchanged.
- [ ] Store and controller tests cover sealed persistence of Block assignments and
  `blockLan`, live apply and rollback for single/bulk/profile/`blockLan`/shared-UID
  changes, serialized commands, failed saves, paused/disconnected no-block behavior and
  corrupt store handling.
- [ ] Compose UI tests cover the Apps summary counts and `blockLan` toggle in both
  positions, Block pill and description in the choice sheet, blocked and shared-UID
  notes, not-installed state, bulk Block confirmation, profile dialog toggle, error
  banner, back navigation and hidden bottom navigation.
- [ ] Log, notification and saved-state review confirms no app inventory, package names,
  UIDs or Block choices leak.
- [ ] `./scripts/test.sh` and `./scripts/build.sh` pass.
- [ ] Manual Android 13+ arm64 device test: assign real apps to Block, verify no network
  or DNS while connected, verify Pause/Disconnect makes them work again, toggle Block
  the local network too and verify LAN reachability and casting note behavior, test a
  shared-UID app pair, test reinstall with a changed signer and live profile switch with
  no traffic leaks.
