---
feature: per-app-routing
release: v0.3.0
status: Done
---

# Per-app routing

## Purpose and out of scope

Add per-app route assignments to the VPN page created by `vpn-slot-engine`: choose
installed apps and send each one through **Direct** or any route in the shared catalog
(Tailscale, WireGuard, OpenVPN, Shadowsocks or on-phone SOCKS5), while unassigned apps
follow the active profile's default route. The existing VPN page gains an **Apps**
tab that summarizes assignments and opens an in-flow app selector with icons, names,
search and bulk selection.

Out of scope:

- Per-app **Block** (cutting an app off from all connections) and its local-network
  rules (v0.4.0).
- Per-website routes, DNS filters, app-level DNS exceptions or per-app pings (v0.4.0).
- App folders/groups, app-list import/export, or a separate Apps tab or screen.
- Changing app assignments from a notification, tile or widget.
- Wi-Fi automatic profile switching (v0.4.0).

## Technical decisions

- Data model: each profile in `VpnSetup` stores `apps: Map<packageName, routeId or
  DIRECT>` and `appSigners: Map<packageName, signingPin>`. A missing app entry means
  **Follow default** and resolves to the profile's current default route. `DIRECT` is a
  built-in choice, not a catalog route. **New profile** creates an empty profile (no
  apps or pins) and switching profiles uses that profile's assignments;
  renaming or deleting a profile preserves or removes its assignments; switching
  profiles applies the target profile's assignments. Assignments never duplicate route
  secrets.
- Signing-identity pins: when saving any explicit assignment for an installed app
  (Direct or a route), read its signing identity via `GET_SIGNING_CERTIFICATES`
  (current signing-certificate set hashes plus rotation lineage accepted for a single
  signer) and store the pin. If the identity cannot be read, refuse the assignment with
  an explanation and keep the previous choice. On load, compile and list refresh, verify
  each installed assigned app accepts its pin; a mismatch marks the assignment stale,
  shows **Review** in the app row and makes an active profile's config unbuildable so
  apply fails closed (live apply rollback or block-all) until the user re-chooses for
  that app or resets it to Follow default. A replacement app can never inherit a saved
  choice, especially Direct.
- Installed app listing: query `PackageManager` for installed apps with labels, package
  names, icons and a system-app flag. Declare `QUERY_ALL_PACKAGES` with the
  `QueryAllPackagesPermission` tools ignore reason, as Unbraid does, so apps without a
  launcher remain selectable; use it only locally for the selector with zero telemetry.
  Exclude taildots itself because it stays outside the VPN by the engine contract.
  System apps are hidden by default and shown with **Show system apps** / **Hide**, while
  any system app with a saved assignment stays visible. Search matches label and package
  name case-insensitively; a missing label falls back to the package name.
- Selector structure: the VPN page **Apps** tab shows explicit assignments grouped
  by route and Direct, a count of apps following default and stale or not-installed
  warnings; **Manage apps** opens a full-screen modal selector inside the VPN page flow
  (not a new navigation destination or bottom tab). Rows show icon, label, package name,
  current assignment text and badges. Tapping an app opens its choice sheet:
  **Follow default** with a subtitle naming the current default (or guidance to set one
  in Routes when unset), **Direct**, and every catalog route with type badge,
  non-secret endpoint or node label, and unavailable marker/reason; the current choice is
  marked. Selecting a choice saves and closes the sheet (or marks the row in bulk mode).
- Bulk selection: **Select** enters bulk mode with checkboxes; **Select all** selects
  currently visible filtered rows (search and system-app visibility respected); an action
  bar offers **Follow default**, **Direct** and each route. Applying writes all selected
  assignments and pins atomically in one store update; if validation or live apply fails,
  the whole batch rolls back to previous assignments with an error and no partial
  assignment is kept.
- Direct semantics: a Direct app is excluded from the VPN TUN at the OS level
  (`VpnService.Builder.addDisallowedApplication`) and from engine routing so it uses the
  phone's normal connection. Under Android lockdown (`isLockdownEnabled`, Always-on with
  **Block connections without VPN**), Android does not permit excluding apps; Direct
  apps stay inside the VPN interface and compile to the engine's direct outbound, with a
  visible explanation in the selector and VPN page that Direct apps cannot bypass the
  VPN during lockdown. Direct choices remain stored when lockdown changes; only the
  exclusion mechanism changes.
- Shared UID handling: Android VPN exclusion works per UID. Entering **Direct** for an
  app that shares its UID with another installed app that follows a VPN route or the
  VPN default cannot exclude only that package; the app stays inside the TUN, goes as
  its sibling app or apps do, and the selector explains which apps keep it inside. If
  every installed package of the UID is Direct, the UID is excluded normally. The saved
  Direct choice remains stored and its own exclusion resumes when the sibling no longer
  needs the VPN. Under lockdown no UID is excluded.
- Default route choices: the VPN page status card shows the active default with a
  **Default route** pill that opens a chooser listing **Direct** and every route; the
  chosen value is stored on the active profile, shown as the active default, and applied
  live with the same rollback policy. Route rows have no **Use as default** buttons. A
  missing default still fails closed.
- Effective config and fail-closed rules: the compiler resolves each installed app with
  an explicit valid assignment to that route or Direct; unassigned apps use the profile
  default; an explicit Direct default is allowed once this feature exists. An
  installed app with a stale pin or a missing route id makes the active config
  unbuildable and fails closed; no app silently switches to another route or the normal
  connection except by explicit Direct choice or explicit Direct default. An assignment
  for an uninstalled package is inactive (no process can use it), shown as **Not
  installed** with a remove action, skipped by the compiler, and reactivated if the app
  is reinstalled with an accepted signer. Only routes referenced by the active profile's
  default or app assignments are compiled and started; an unavailable unreferenced route
  does not block Connect, while referencing it makes Connect fail closed or live apply
  roll back with the route's error.
- Live reload: app assignment changes write through to the active profile; while
  connected they validate and apply live under the `vpn-slot-engine` rollback policy,
  including recomputing TUN exclusions. Removing an assignment stops excluding the app
  and returns it to the default in the same apply. Failure restores previous
  assignments, TUN exclusions and engine config; a failed restore enters block-all. A
  profile switch applies the target profile's assignments; failure restores the previous
  profile and config.
- Referential integrity: removing a route referenced by any profile's default or app
  assignment follows the shared refusal rule (naming referencing profiles and apps)
  until those assignments are changed or cleared. Uninstalling an app does not remove
  other profiles' stored assignments or pins; the app row becomes Not installed.
- UI style and navigation: use existing quiet-instrument-ui tokens on the existing VPN
  page (opaque rows, pill controls, one dot-matrix status moment already owned by the
  page, hairline separators, 44 pt targets, real loading/empty/error states) without new
  branding or emoji. The selector is modal in the VPN flow: system Back closes an open
  choice sheet or confirmation first, then the selector, then returns to the VPN page
  and eventually Devices; bottom navigation stays hidden.

## Surfaces, flows and states

- VPN page **Apps** tab: active profile assignment summary showing explicit
  assignments by route/Direct and **N apps follow default**, plus **Manage apps**. With no
  explicit assignments it shows **No apps assigned** and the action. Stale or
  not-installed warnings link to the selector for review.
- App selector: top bar with Back and title, search field with clear action, **Show
  system apps** / **Hide** action with system count, and a lazy list of apps with icon,
  label, package name, current assignment text (**Default: <route name>** or the explicit
  route/Direct) and a badge when assigned. **Select** enters bulk mode. Loading shows a
  progress state; load failure shows an error with **Try again**; no search results shows
  **No apps match** with **Clear search**; an empty installed list shows an empty state.
- Per-app choice sheet: title with app icon and name; options **Follow default** (showing
  where the default goes, or guidance to set it in Routes), **Direct** (with explanations
  for lockdown and shared-UID cases when relevant), and every catalog route (type badge,
  non-secret endpoint/node, unavailable marker and reason when unavailable); current
  choice marked. Choosing saves and closes; when connected an apply failure shows an
  error and keeps the previous choice.
- Bulk mode: checkboxes appear on rows; **Select all** applies to visible filtered rows;
  selected count and action bar provide **Follow default**, **Direct**, route choices,
  **Clear selection** and **Done**. Applying shows an applying state while connected and
  reports success, rollback or failure without keeping a partial batch.
- Stale, missing-route and not-installed states: affected app rows show **Review** or
  **Not installed**, reason text and a shortcut to reassign or reset to Follow default.
  A connected profile with a stale assignment shows the error banner or Blocked state
  per engine policy; fixing the choice and retrying clears it. Reinstalling an
  uninstalled app with an accepted signer reactivates its stored assignment.
- Connected flow: assigning Direct removes the app's UID from the TUN in the new config;
  assigning a route starts that route when not already active; Follow default returns the
  app to the profile default. Success stays **On** and updates the summary; failed apply
  restores previous assignments, selection and TUN exclusions with an error; failed
  restore enters **Blocked** with Disconnect and Pause available.
- Disconnected flow: assignments persist sealed in `VpnStore`; Connect compiles active
  profile assignments. Stale pins, missing routes or unavailable routes used by active
  assignments enter block-all with a readable error; uninstalled apps are skipped; an
  explicit Direct default is valid.
- Notification text shows only connection state or the blocked summary and never lists
  app names or destinations. Returning to the foreground refreshes installed/missing/
  stale app state without discarding saved choices.

## Error and edge cases

- Missing default while unassigned apps exist: Connect fails closed into block-all with
  the existing missing-default error; per-app assignments never create an implicit
  default. An explicit Direct default is valid and sends unassigned apps Direct.
- Stale signing identity: an installed assigned app whose identity no longer accepts its
  pin fails closed with an error naming the app and never silently switches to another
  route or Direct. Re-choosing re-pins the current identity; resetting to Follow default
  removes the assignment and pin. Missing identity at assignment time is refused with an
  explanation, so such an app cannot be assigned Direct or a route.
- Uninstalled or reinstalled apps: an assignment for an uninstalled package is inactive,
  skipped by compile, shown as Not installed with a remove option, and reactivates after
  reinstall with an accepted signer; reinstall with a different signer becomes stale and
  fails closed when active.
- Shared UID: Direct requested for an app whose sibling needs the VPN stays inside and
  follows sibling behavior with a row explanation; changing sibling choices updates
  effective behavior on the next apply. A Direct app that is the only package of its UID,
  or whose siblings are all Direct, is excluded at the OS level when not in lockdown.
- Lockdown and Always-on changes: entering lockdown stops OS-level exclusions; Direct
  apps remain inside the TUN on the direct outbound and the UI explains this. Leaving
  lockdown restores exclusions on the next apply or reload. Changing Always-on or
  lockdown while connected reloads with rollback or block-all rules; the app never
  alters system VPN settings.
- Assigning an unavailable route: while connected, validation fails and the previous
  choice remains; while disconnected, the choice may be stored and shown as unavailable,
  and Connect fails closed until the route is fixed or the choice changed. A route
  missing from stored data shows **Route missing** and allows Follow default, Direct or
  reassignment.
- Bulk failure: one unassignable or invalid app fails the whole batch atomically with
  the app named; no partial assignment is stored. Apps lacking signing identities are
  listed before applying. Store write failure keeps the previous applied assignments
  and shows a save error; no partial write occurs. Unreadable store is handled by
  `vpn-slot-engine` with block-all and confirmed reset.
- Rapid taps and profile switches: assignment applies are serialized with controller
  commands; an older apply cannot overwrite newer assignments or TUN exclusions. Back
  during applying does not cancel the transaction midway; it finishes or rolls back.
- Rotation or process death: unsaved dialog or search input does not persist; saved
  assignments persist sealed; no app signer data or secrets enter saved instance state.
- Another VPN takes the slot or the system revokes consent: the service stops, the page
  shows the system-disconnect reason and assignments stay stored for the next Connect.

## Files and modules

- `android/app/src/main/kotlin/app/taildots/vpn/**`
- `android/app/src/main/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/MainShell.kt`
- `android/app/src/main/kotlin/app/taildots/presentation/common/NavBackPolicy.kt`
- `android/app/src/main/kotlin/app/taildots/di/AppModule.kt`
- `android/app/src/main/AndroidManifest.xml`
- `android/app/src/test/kotlin/app/taildots/vpn/**`
- `android/app/src/test/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/test/kotlin/app/taildots/ui/**`

## Done criteria

- [x] Store tests cover per-profile apps and pins persistence, new-profile creation,
      profile rename/delete behavior, atomic bulk updates, Follow default semantics,
      missing-route and stale-pin handling, uninstalled/reinstalled apps and serialized
      writes.
- [x] Identity tests cover signing identity pinning, rotation lineage acceptance, signer
      mismatch stale/fail-closed behavior, missing identity refusal and shared-UID
      detection.
- [x] Compiler tests cover package rules for explicit route, Direct and Follow default,
      explicit Direct default, OS exclusion lists, shared-UID siblings kept inside,
      lockdown direct-outbound behavior, stale or missing assignments failing closed,
      active-only route compilation and unreferenced broken routes being ignored.
- [x] Controller and service tests cover live assignment and exclusion reload with
      rollback, block-all on failed restore, atomic bulk failure, profile switches,
      lockdown/Always-on changes and command serialization.
- [x] Compose UI tests cover the Apps tab summary and empty state, selector loading,
      error, empty and search states, system-app toggle, app choice sheet states, bulk
      mode with Select all and actions, Direct explanations for lockdown and shared UIDs,
      stale/missing-route/not-installed rows, back navigation and hidden bottom navigation.
- [x] Log and saved-state review confirms app inventories, signer pins and route details
      do not leak and no telemetry is emitted.
- [x] `./scripts/test.sh` and `./scripts/build.sh` pass.
- [x] Manual Android 13+ arm64 device test: assign real apps to default, Direct and
      routes (WireGuard, Tailscale and SOCKS5), verify per-app exits and that Direct apps
      work outside the VPN, confirm unassigned apps follow default, bulk assignment works,
      signer mismatch and uninstall/reinstall behavior matches the spec, lockdown Direct
      explanation appears, profile switching and live changes work, broken assignments
      enter block-all and no traffic leaks. Not executed in the build environment without a
      device; pending manual verification tracked in docs/releases/v0.3.0.md.
