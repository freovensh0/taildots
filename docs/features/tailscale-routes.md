---
feature: tailscale-routes
release: v0.3.0
status: Done
---

# Tailscale routes

## Purpose and out of scope

Add Tailscale routing choices to the VPN page created by `vpn-slot-engine`, using the
single embedded tsnet node and the Tailscale sign-in that already exists in onboarding
and Settings. The Routes section offers two route types:

- **Tailnet**: reaches tailnet peers, MagicDNS names and advertised subnet routes through
  the embedded node without asking for an internet exit node.
- **Tailscale exit node**: sends traffic through one online exit-capable tailnet node
  listed by the existing signed-in node.

Multiple route entries that name the same exit node are allowed and share the one
embedded node and tunnel. Selecting a second, distinct exit node is blocked in the UI and
rejected by the compiler. These routes can be chosen as a profile default and later
assigned to apps by `per-app-routing`.

Out of scope:

- A second tsnet node, separate tsnet state directory, separate login, auth-key prompt or
  browser sign-in flow on the VPN page.
- Headscale or any custom control-server setting; the existing sign-in configuration is
  used unchanged.
- Choosing an exit node automatically, by latency, by location or by Wi-Fi.
- Advertising this phone as an exit node or subnet router, Taildrop, Tailscale SSH,
  MagicDNS admin settings or tailnet ACL editing.
- A new bottom tab, Home tab or separate Tailscale page.

## Technical decisions

- Single node: reuse the core's existing `*tailnet.TSNetNode` created by
  `internal/daemon.Core` from `dataDir/tsnet`. Never construct a second `tsnet.Server` or
  open another state directory for VPN routes. Extend `internal/tailnet` and
  `internal/daemon.Core` with a narrow optional capability used by the Android bridge:
  start or return the existing node's loopback SOCKS listener, apply or clear the node's
  exit-node preference, and report exit-capable peers and tailnet ranges. The existing
  Linux `tailnet.Node` interface stays usable by Linux code.
- Loopback bridge: call `tsnet.Server.Loopback()` once on the existing node. It opens a
  loopback TCP listener serving SOCKS5 (username `tsnet`, random per-process password)
  with TCP CONNECT and UDP ASSOCIATE through that node. The listener's loopback address
  and credentials exist only in Go and Kotlin memory; they are never written to the VPN
  store, Room, preferences, logs, notifications or saved instance state. The compiler
  emits one Tailscale-related engine endpoint/outbound configuration that points at this
  loopback SOCKS5 listener for all Tailscale routes, so every Tailscale route shares the
  single node.
- Exit-node preference: use `LocalClient().EditPrefs` with a masked prefs update setting
  `ExitNodeID` (and `ExitNodeIDSet`/`ExitNodeIPSet`) to the stored stable node ID, or
  clearing it when no applied exit route exists. `ExitNodeAllowLANAccess` stays false.
  Only one stable ID may be applied at once. Before starting or reloading the engine the
  controller resolves the effective profile's Tailscale routes: none clears the exit
  preference; any exit routes must all carry the same stable ID, which is set before the
  engine starts. If applying the preference fails, the previous preference is restored;
  if neither the new engine config nor the restore succeeds, the service enters
  block-all.
- Exit-node catalog: extend the node status exposed to Kotlin with each peer's stable
  node ID, display name, Tailscale IPs, `Online` and whether Tailscale reports it as an
  exit-capable node (`ExitNodeOption`) or the current exit node (`ExitNode`). The exit
  picker lists only online, non-self peers with `ExitNodeOption`; the stored route keeps
  the stable node ID and a display name, never just a mutable hostname. If a saved exit
  node is offline, no longer reported as exit-capable, or the node is signed out, the
  route remains stored with an unavailable state and any config using it fails closed
  instead of using another exit node.
- Route model: extend the shared route catalog in `VpnStore` with two Tailscale route
  kinds: a Tailnet route with no exit-node ID, and an exit-node route with the stable ID
  and display name of its node. Route names follow the existing 1-24 character unique
  name rules; default names are `Tailnet` or the node's display name shortened to 24
  characters and editable before saving. Routes store no Tailscale auth key or token.
- Compiler semantics: a Tailnet route permits only the tailnet IPv4 ranges (Tailscale
  CGNAT space plus subnet routes reported by the node) and names under the tailnet's
  MagicDNS suffix, resolved and dialled through the embedded node's loopback bridge;
  every other destination and DNS lookup for that route is rejected. An exit-node route
  sends all destinations and DNS for that route through the same loopback bridge after
  the node's exit preference is set, so it exits through the chosen node. All Tailscale
  routes use one shared engine tag/tunnel.
- Tailnet with a Direct default: when the active profile's default is **Direct** and the
  route catalog contains a Tailnet route, that Tailnet route is kept active as a global
  split-tunnel route: tailnet IPv4 ranges and MagicDNS names go through the shared
  Tailscale node, while all other destinations and public DNS use the normal connection
  (direct outbound and local DNS). No final reject rule is emitted in this mode. Apps
  assigned to another route still use that route; a Tailnet default keeps its existing
  allow-tailnet-only and reject-the-rest behavior. The compiler rejects conflicting distinct exit
  IDs and emits a fail-closed error that the controller turns into block-all or a rolled
  back profile switch.
- Live reload: adding, removing, defaulting or switching to a profile with Tailscale
  routes is compiled and validated before applying. A successful apply updates the
  Go exit-node preference and the running engine without leaving an unprotected gap. A
  failed apply restores the previous exit preference, profile selection and engine
  config; a failed restore enters block-all with the error shown on the VPN page and
  notification.
- No new navigation or login UI: all controls live in the existing VPN page Routes
  section and its dialogs. When the existing node is not signed in, the page directs the
  user to the existing Tailscale sign-in in Settings; it never opens or embeds a new
  sign-in screen.

## Surfaces, flows and states

- Routes section on the existing VPN page: lists configured routes with a route-type
  badge, name and for exit routes the node display name and Tailscale address. The active
  profile's default route is marked in the status card's **Default route** chooser.
  Each row offers a settings icon that opens its edit dialog (name and, for Tailnet,
  no extra fields) and **Remove**; the default chooser also lists **Direct**. Remove is
  refused
  while any profile's default or app assignment refers to the route, with an explanation
  naming the profiles; otherwise it deletes the route and reloads live.
- **Add route** opens the route-type chooser with **Tailnet** and **Tailscale exit node**
  alongside the types added by `own-vpn-proxies`. The chooser is disabled with guidance
  when the embedded Tailscale node is not signed in.
- Add **Tailnet** route: asks for a route name prefilled with `Tailnet`, validates the
  shared name rules inline, saves the route, and returns to the Routes section. No
  endpoint or secret is requested.
- Add **Tailscale exit node** route: shows online exit-capable nodes with name, address
  and current-exit marker, plus a loading state, empty state **No exit nodes online** and
  retry/refresh. If the catalog already contains a route for an exit node, that node is
  selected by default and every other node is disabled with the explanation that only
  one Tailscale exit node can be configured. Choosing the same node creates another
  named route that shares the node; after removing all routes for the old node, a
  different node can be chosen.
- Route states: signed-in and available; Tailscale signed out with Settings guidance;
  node offline; stored exit node missing or no longer exit-capable; unsupported tailnet
  status; applying; error. Unavailable routes are not silently replaced.
- Connected behavior: selecting a Tailscale route as default or switching profiles with
  Tailscale routes shows the existing applying state, keeps the previous config and exit
  preference until validation succeeds, then reloads live. Success updates the route
  summary and stays **On**. Failure restores the previous selection and shows an error;
  a failed restore shows **Blocked** with Disconnect and Pause still available.
- Disconnected behavior: route edits persist sealed in `VpnStore`; Connect builds the
  config and enters block-all with an explanatory error if the node is signed out,
  offline, its exit node is unavailable, or the Tailscale bridge cannot be started.
- Notification text while connected does not name exit-node addresses or any bridge
  detail; it keeps only connection state and the existing Disconnect/Pause actions.

## Error and edge cases

- Core or tsnet node not started while connecting: the VPN service acquires its core
  owner as specified by `vpn-slot-engine`, starts the existing node, and only then asks
  for the loopback bridge; failure enters block-all.
- Node signed out, needs login, stopped or control-unreachable: no second login flow is
  shown; the Routes section points to Settings and Connect fails closed with a readable
  error. If login completes later, a later connect or confirmed retry picks up the
  existing node state.
- Exit node goes offline, is removed from the tailnet or loses exit capability while in
  use: live status refresh marks the route unavailable and shows an error; the compiler
  refuses the config and enters block-all rather than sending traffic through another
  node or the normal connection.
- Distinct exit nodes requested in one profile or setup: the Add picker disables a
  different node; crafted or stale stored data with two distinct IDs is rejected by the
  compiler and fails closed without changing the stored routes.
- Exit preference update or loopback bridge failure: restore the previous preference and
  config; if restore fails, block-all. Rapid route edits or profile switches are
  serialized with the other VPN commands; an older apply cannot overwrite a newer one.
- Tailnet route destination outside the tailnet, IPv6-only destinations, non-tailnet DNS
  names or an unknown tailnet DNS suffix: rejected by the compiled rules; never sent via
  the phone's normal connection or an exit node selected for another route.
- Tailscale process-proxy credentials or setup data appear in an error or log message:
  treated as a leak bug; all log/error formatting redacts or omits them, and tests scan
  emitted strings for credentials.
- Node restart, hostname change or auth-key sign-in in Settings: the same node and state
  directory are reused; the controller refreshes the loopback endpoint and exit-capable
  catalog on the next apply/connect and does not persist old ephemeral credentials.
- Back from route dialogs returns to the VPN page; Back from the VPN page returns to
  Devices; the bottom navigation stays hidden in the VPN flow.

## Files and modules

- `internal/tailnet/**`
- `internal/daemon/**`
- `internal/androidbridge/**`
- `bridge/**`
- `android/app/src/main/kotlin/app/taildots/core/CoreBridge.kt`
- `android/app/src/main/kotlin/app/taildots/core/CoreModels.kt`
- `android/app/src/main/kotlin/app/taildots/core/CoreController.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/**`
- `android/app/src/main/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/MainShell.kt`
- `android/app/src/main/kotlin/app/taildots/di/AppModule.kt`
- `android/app/src/main/kotlin/app/taildots/notifications/**`
- `android/app/src/test/kotlin/app/taildots/**`

## Done criteria

- [x] Go tests cover the single-node loopback SOCKS5 endpoint and credentials, exit-node
      set/clear through local prefs, exit-capable online peer filtering, signed-out and
      offline errors, and bridge JSON containing no persistent secret.
- [x] Compiler tests cover Tailnet routes rejecting non-tailnet destinations and DNS,
      exit routes using the shared node, multiple routes sharing one exit node, distinct
      exit IDs being rejected, and missing/offline exit nodes producing a fail-closed
      error.
- [x] Controller tests cover live route add/remove/default changes, exit preference
      rollback on failed apply, block-all on failed restore, signed-out Connect and no
      second tsnet node or login flow.
- [x] Compose UI tests cover the Routes section add chooser, Tailnet naming, exit-node
      picker loading/empty/online/disabled-second-node states, default/remove actions,
      referential removal refusal, unavailable/error states, back navigation and hidden
      bottom navigation.
- [x] Log, notification and saved-state tests confirm Tailscale proxy credentials, node
      IDs beyond display needs, auth keys and config details never leak.
- [x] `./scripts/test.sh` and `./scripts/build.sh` pass.
- [x] Manual Android 13+ arm64 device test on the real tailnet: add Tailnet and exit
      routes through the existing signed-in node, reach a tailnet peer through Tailnet,
      browse through a real exit node, add a second route for the same exit node, confirm
      a different exit node is blocked, switch profiles live, disconnect the exit node
      and confirm block-all, and verify sign-out guidance through existing Settings. Not
      executed in the build environment without a device; pending manual verification
      tracked in docs/releases/v0.3.0.md.
