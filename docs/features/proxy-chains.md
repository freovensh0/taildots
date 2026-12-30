---
feature: proxy-chains
release: v0.4.0
status: In progress
---

# Proxy chains (Via)

## Purpose and out of scope

Let a route in the catalog go through another catalog route first ("Via"): a WireGuard or
provider WireGuard route can be reached through an entry route that connects straight to
its own server, so the phone's network sees the entry and the exit sees the entry's
address. Provider-native one-tunnel multi-hop is included for providers that offer it
(IVPN): two routes of the same provider in different countries form one tunnel forwarded
at the entry server.

Out of scope:

- Chains longer than one entry hop: no A through B through C, and no loops. A route
  either goes straight to its server, goes through one entry route, or uses its
  provider's one-tunnel multi-hop.
- Remote or LAN SOCKS5 proxy servers and SOCKS5 URLs; the phone SOCKS5 proxy from
  `own-vpn-proxies` is neither a Via entry nor a Via exit. Proxy chains built from
  SOCKS5 servers stay out of scope.
- OpenVPN, Shadowsocks, SOCKS5 and Tailscale exit routes using a Via as exit; only
  WireGuard routes (own or provider) can be an exit.
- Tailscale exit nodes used as Via entries, Shadowsocks entries with plugins, PIA routes
  using Via (`viaUnsafe`), imported configs used as provider native multi-hop hops.
- Changing a route's server, protocol or provider settings from the Via picker; Via only
  picks an existing catalog route or clears the choice.
- Via with a provider disguise (Mullvad Shadowsocks, IVPN V2Ray, or another provider
  disguise): disguised routes cannot use Via and cannot be a Via entry.
- Per-profile Via definitions; a route's Via is catalog-wide.
- Fallback to the exit's direct server when the Via entry fails; any failure is
  fail-closed.
- A separate bottom tab, screen outside the VPN page flow, widget or tile.

## Technical decisions

- Data model: extend `VpnRoute` with `via: String? = null` (id of the entry catalog
  route) and `viaNative: Boolean = false` (one-tunnel provider-native multi-hop through
  `via`). Both are saved inside the sealed `VpnSetup` in `VpnStore` and kept when routes
  are serialized, backed up and restored. They are catalog-wide: profiles that use the
  route inherit its Via; profile copy/delete/switch does not change it. A new route starts
  with no Via. The stored setup format/version is bumped so a setup with Via routes is not
  opened by an older reader that would drop the field and send the exit straight to its
  server (Unbraid format 4 behavior).
- Route eligibility and `viaProblem`: port Unbraid's `viaProblem` with its readable
  messages, adapted to taildots route kinds:
  - The route carrying a Via must be a WireGuard route (`kind == wireguard` or a
    provider WireGuard route); OpenVPN, Shadowsocks, SOCKS5 and Tailscale exit routes
    cannot use Via. A route using native one-tunnel multi-hop must be a provider
    WireGuard route that is not imported and whose provider reports `nativeHop`.
  - The entry must exist and must not be the route itself, must have `via == null`,
    must not be a SOCKS5 route, must not be a Tailscale exit route and must not be a
    Shadowsocks route with a plugin configured.
  - The route and its entry must not be hidden behind provider disguise: a disguised
    route or disguised entry cannot use Via.
  - A route whose provider marks Via unsafe (Unbraid's PIA `viaUnsafe`) cannot use Via,
    because setting the route up contacts the exit server directly and would reveal the
    phone's address. Imported WireGuard configs can use a Via entry and can be a Via
    entry; a provider native one-tunnel hop requires both routes to be non-imported from
    the same provider that offers `nativeHop`, and different countries when both have a
    country code.
  - Two-tunnel Via requires the exit's WireGuard endpoint to be an IPv4 address literal,
    not a hostname and not IPv6, because the tunnel through the entry carries IPv4 only;
    the error asks for a server address rather than a name. The shadowed WireGuard
    endpoint inside the tunnel gets MTU capped at 1200, matching Unbraid's `VIA_MTU`.
  - Routes with Via cannot be added or saved while their `viaProblem` is non-null; an
    existing route whose entry changes later keeps the Via visible as broken and fails
    closed at compile/connect time until the user picks another entry or clears it.
- Active routes and tunnel setup: extend the active-route calculation so a route used by
  the active profile (default, app assignment, website rule, local-name rule, speed test
  or provider refresh) that has a two-tunnel Via also includes its entry route as an
  active route, even when nothing else uses the entry. Native one-tunnel routes do not
  add the entry's tunnel; only the entry server lookup/connect from its provider is
  needed. The entry is started before the exit; if the entry cannot connect, the exit
  route is blocked and fails closed while other unrelated routes may still run. Multiple
  exits may share one entry; the entry tunnel starts once and is reused. A route used
  only by another route's Via starts only when that exit is active.
- Compiler: port Unbraid's detour and multi-hop compilation behavior into sing-box
  endpoints:
  - Two-tunnel Via: the entry route compiles normally under its own tag; the exit
    WireGuard endpoint gets `detour` set to the entry's outbound tag (with the entry tag
    shared like Unbraid's `shared` map) and its inner peer endpoint keeps the exit's
    server and port. DNS and routing for the exit still use only the exit's tunnel, and
    nothing in the entry's routes may leak the exit's server address as a DNS lookup;
    reject any endpoint that needs a hostname lookup with the readable IPv4-address
    message.
  - Native one-tunnel multi-hop: the exit tunnels directly to the entry server's
    forwarding port from the provider's multi-hop data (`hopPort`), with the entry
    server address resolved through the provider's normal server selection. If the port
    or entry server is missing, the route fails closed with a readable error; no direct
    fallback to the exit server and no cached tunnel reuse for a native hop. The entry
    route is not started as a separate tunnel solely for the hop. A missing or unusable
    provider entry during connect blocks the route.
  - Disguise refusal is also enforced in the compiler: if either side of a Via carries
    provider disguise, compilation fails with the readable disguise/Via message rather
    than dropping the disguise or the Via.
  - A broken Via (missing entry, wrong kind, entry with Via, disguise, plugin, unsafe
    provider, bad endpoint) fails compilation/connect closed with the specific reason;
    the exit never compiles straight to its server. Referenced routes compile only as
    before, now including entries pulled in by active Via routes.
- Provider integration: the `vpn-providers` model gains the provider metadata needed for
  Via (`nativeHop`, `viaUnsafe`, disguised-route flags and the multi-hop forwarding port
  returned with a server / native hop data). Provider native multi-hop obeys the same
  country/provider checks as Unbraid, and the provider-side "one tunnel" choice is
  available only when both entries are provider routes of the same native-hop provider
  in different countries and neither is imported. AirVPN's Automatic TCP fallback never
  combines with a Via: a route with Via uses its selected WireGuard configuration and
  fails closed if every WireGuard candidate fails. A disguised route (for example
  Mullvad Shadowsocks or IVPN V2Ray) shows Via disabled with the reason.
- Reference and removal rules: extend route reference checks so removing a route that
  is referenced as a Via entry by any catalog route is refused with the referencing
  route names or count; the user clears or changes those Via choices first. A route
  referencing a missing entry stays visible with "Entry route removed" and can be
  edited to clear it; it is never silently sent straight. Profile deletion/copy does not
  remove catalog Via links; backup/restore and sync include `via` and `viaNative` and
  apply the same format guard.
- Live behavior and serialization: setting, changing or clearing a Via, and any route
  edit that changes eligibility of another route's Via, is serialized with Connect,
  Disconnect, Pause, profile switching, provider refresh and route apply
  commands. While connected, apply uses `vpn-slot-engine` live reload: on success
  updated tunnels replace the old set keeping the VPN on; if either entry or exit cannot
  be built or started the previous link set and route choices are restored and the
  error names the route and reason; only a failed rollback enters block-all. While
  disconnected the Via persists sealed and applies on the next Connect. A via change
  does not rewrite provider account data, keys or other routes.
- Privacy and logging: Via choices, entry/exit server addresses, provider multi-hop
  data and tunnel errors with server details stay out of notifications, logs, Room and
  saved instance state; route names and reasons may appear only on the VPN page. The
  existing key validation keeps engine errors that quote keys from escaping.

## Surfaces, flows and states

- Route editor: the existing route editor gains a **Via** section after the route's
  connection details. It shows a dropdown/chip labeled **Via** with the current value:
  **Straight to the server** when none, the selected entry's disambiguated label when
  set, **Entry route removed** when the stored entry is gone. Opening it lists
  **Straight to the server**, a heading **Connect through another route first**, then
  eligible entry routes. Labels use route name plus provider and, when names collide,
  exit location and profile names to disambiguate, matching Unbraid's `viaLabels`
  rules. When the route's provider supports `nativeHop` and the entry is a non-imported
  route of the same provider, an extra row **<entry>, one tunnel** appears with subtitle
  **Faster; your network can see the exit server**; selecting it sets `viaNative = true`.
  If no entry is eligible, the list shows an explanatory row instead of empty choices.
  Selecting a Via saves it immediately into the route (and applies live when connected);
  Cancel/back closes the picker without changing it. The section explains that setting a
  Via makes the route go through the entry first, and shows a note when the route is not
  eligible (proxy, Tailscale exit, disguised, PIA, OpenVPN/Shadowsocks/SOCKS5, IPv6 or
  hostname endpoint).
- Route rows: each route using a Via shows a small outlined entry tag after its place
  line (`!`-style mono code from the entry name/code, or a bolt for one-tunnel native
  hops), with TalkBack text such as "via Netherlands, one tunnel". A missing or broken
  entry tag turns red with `?`; the row's detail says **Entry route removed** or the
  Via problem reason. The route detail text otherwise keeps its protocol/location line,
  and the row's edit action opens the route editor where Via is changed.
- Provider/server picker: for a provider route, the server picker sheet keeps its
  location/protocol choice and exposes Via only after a route exists, in the route editor
  or the picker's route detail section; selecting a provider native hop requires the
  entry server to belong to the same provider. Routes without an eligible entry show the
  Via picker state disabled with the reason rather than hiding the field silently.
- States: straight, two-tunnel Via applied, one-tunnel native Via applied, Via saved
  while disconnected, applying, rollback error with the reason, broken Via ("Entry route
  removed", entry unavailable, disguise conflict, entry provider not nativeHop, same
  country for native hop, entry missing forwarding port, endpoint must be IPv4) and
  block-all when rollback fails with Disconnect and Pause available.
- Navigation: the route editor and server picker live inside the existing VPN page flow;
  no new bottom tab, no separate destination, bottom navigation stays hidden while in
  the flow. Back closes the Via picker first, then the editor, then returns to the VPN
  page and then Devices. Unsaved editor text is discarded; saved Via choices remain.
- Notifications and summaries show only counts or route names where existing summaries
  already show them; entry/exit server addresses and provider hop details never appear
  in notifications.

## Error and edge cases

- Ineligible route or entry: trying to set a Via on an OpenVPN, Shadowsocks, SOCKS5 or
  Tailscale exit route, on a disguised route, on a PIA route, or on a route whose
  entry has its own Via, is a SOCKS5 proxy, a Tailscale exit, is the route itself, or is
  a Shadowsocks entry with a plugin shows the specific reason and keeps the previous
  choice. Setting a native one-tunnel hop for an imported route, across providers, for a
  provider without `nativeHop`, or between two routes in the same country is refused
  with the matching message.
- Endpoint problems: a two-tunnel Via whose exit endpoint is a hostname or IPv6 is
  refused with "needs a server address, not a name" / "needs an IPv4 server address";
  an imported WireGuard route is still parsed as before, and changing its endpoint later
  rechecks any Via using it. A Shadowsocks plugin entry is refused; a pluginless
  Shadowsocks entry can be used as a two-tunnel entry (matching Unbraid) as long as both
  sides are not disguised.
- Disguise conflicts: enabling a provider disguise on a route that has a Via, on a Via
  entry used by another route, or choosing an entry whose provider or route is disguised
  shows the "Disguise doesn't work with Via yet" reason and refuses the change; if the
  provider refresh flips disguise on for an active route, apply fails closed and rolls
  back with that reason.
- Native hop failures: entry server gone, no forwarding port, same IP/server, same
  country, missing account or provider connect failure blocks the exit route with a
  readable reason; the exit is never connected directly to its own server as fallback
  and a cached tunnel is not reused for a native hop. If the entry server is no longer
  offered, the route stays blocked until another entry is chosen.
- Entry tunnel failure and availability: if the entry route cannot build, is
  unavailable, cannot reach its server, is missing at compile time, or its provider
  refuses the account, the exit fails closed with "waits for <entry>" style reason and
  is not sent straight; unrelated routes can still run. A broken Via makes Connect fail
  into block-all when no valid route setup can be built, following the slot-engine
  fail-closed policy.
- Sharing and cycles: two exits sharing one entry start the entry once; changing the
  shared entry affects both and a failure restores both previous choices on rollback.
  Because an entry must have no Via, cycles are impossible by construction; editing an
  entry to add a Via while another route points to it is refused until the referencing
  exits are changed. Removing an entry route is refused with the referencing exits;
  removing an exit route leaves the entry in the catalog untouched.
- Profiles and backup: switching to a profile using a Via route activates both tunnels;
  switching away stops an entry that only that route used. Backup/restore preserves
  `via`/`viaNative`; restoring an older backup with a Via pointing to a route that is
  absent in the current catalog shows the broken Via state and fails closed until fixed,
  rather than silently clearing it. Importing a config or restoring a setup never drops
  a Via reference without telling the user.
- Live apply, concurrency and storage: rapid Via changes, provider refreshes, route
  edits and connection commands are serialized; a stale compile cannot overwrite a
  newer command. A failed live apply keeps the previous link set and Via; a failed
  rollback enters block-all with Disconnect and Pause available. A failed save to the
  sealed store keeps previous stored routes and shows an error. Corrupt or truncated
  sealed store follows `vpn-slot-engine` quarantine and confirmed reset; rotation and
  process death discard open picker input while saved Via values remain in `VpnStore`.
  Logs, notifications, Room and saved instance state contain no Via choices, endpoints
  or hop ports.

## Files and modules

- `android/app/src/main/kotlin/app/taildots/vpn/VpnModels.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnStore.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/Compiler.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnController.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnRuntime.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnState.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnApps.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/provider/**` (which is added by `vpn-providers`; the feature consumes its `nativeHop`/`viaUnsafe`/hop metadata)
- `android/app/src/main/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/vpn/**`
- `android/app/src/main/kotlin/app/taildots/di/AppModule.kt`
- `android/app/src/main/res/**`
- `android/app/src/test/kotlin/app/taildots/vpn/**`
- `android/app/src/test/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/test/kotlin/app/taildots/ui/**`

## Done criteria

- [ ] Model tests cover `via`/`viaNative` persistence, profile independence, format
  version guard, every `viaProblem` case (route kinds, self, entry with Via, SOCKS5,
  Tailscale exit, Shadowsocks plugin, disguise, PIA/unsafe provider, imported/nativeHop
  mismatches, same country, hostname/IPv6 endpoints), and active-route inclusion of
  two-tunnel entries without activating native-hop entries.
- [ ] Compiler tests cover two-tunnel detour compilation with shared entry tags and
  MTU cap, native one-tunnel forwarding-port compilation, fail-closed errors for broken
  or missing entries and missing hop ports, disguise-with-Via refusal, no fallback of an
  exit straight to its server, referenced route compilation including Via entries and
  entry sharing across multiple exits.
- [ ] Provider bridge tests cover `nativeHop`/`viaUnsafe` metadata and hop forwarding
  data mapping, AirVPN fallback exclusion with Via, and disguise flags driving Via
  eligibility.
- [ ] Store/controller tests cover sealed persistence and backup/restore of Via fields,
  reference refusal when removing a Via entry, serialized live apply/rollback for
  set/change/clear Via, shared entry changes, provider flip failures, failed saves,
  corrupt store handling and stale backups with missing entries failing closed.
- [ ] Compose UI tests cover the Via section and picker labels/disambiguation, hidden
  ineligibility explanation, one-tunnel option and subtitle, route row tag/TalkBack text
  and broken tag, states (straight/applied/saved/applying/rollback error/broken/block-all),
  back navigation and hidden bottom navigation.
- [ ] Log, notification and saved-state review confirms no Via choices, endpoints, hop
  ports or provider hop data leak outside the UI and sealed store.
- [ ] `./scripts/test.sh` and `./scripts/build.sh` pass.
- [ ] Manual Android 13+ arm64 device test: chain a WireGuard route through another
  route and verify both tunnels start and traffic exits via the entry then exit, test a
  shared entry with two exits, test an OpenVPN or provider entry, test IVPN one-tunnel
  multi-hop in different countries, stop/break the entry and confirm the exit fails
  closed without sending traffic straight, remove/rename routes and check reference
  refusal and broken Via display, toggle disguise and confirm refusal, and check backup/
  restore and profile switching with Via routes.
