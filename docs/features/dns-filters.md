---
feature: dns-filters
release: v0.4.0
status: In progress
---

# DNS filters

## Purpose and out of scope

Add a global DNS filter to the VPN setup: choose a public filtering resolver, a NextDNS
profile or the user's own DNS server (DNS over HTTPS, DNS over TLS or plain IPv4) and
decide where it applies — to VPN routes inside each route's tunnel, to Direct traffic
that follows a Direct default route, and to apps assigned to Direct, with per-app
exceptions. On VPN routes the filter replaces each route's own DNS and provider-native
blocking while the provider choices stay saved; Direct apps that pass through taildots
for the filter still send traffic straight out.

Out of scope:

- Local names and the user's own suffix DNS rules (`local-names`), including Tailscale
  split-DNS import and home-tunnel answers.
- Per-website DNS exceptions, DNS blocking list management beyond choosing a filter,
  DNS-over-QUIC or DNSCrypt, and a custom blocklist editor.
- Per-profile filters: the filter and its scopes are global to the app setup.
- Changing a provider's own blocking setting from here; provider native blocking stays
  on the provider page and route override.
- A separate bottom tab or screen outside the VPN page flow.

## Technical decisions

- Data model: extend the sealed `VpnSetup` with a global `filter` record copied from
  Unbraid's `Filter`: `id` (`null` for None, one of `adguard`, `adguard-family`,
  `cloudflare-security`, `cloudflare-family`, `nextdns`, `quad9`, or `own`), `value`
  (NextDNS profile ID or own server URL/IPv4), `routes: Boolean = false`,
  `direct: Boolean = false`, `directApps: Boolean = false`, and `apps: Map<String,
  Boolean>` mapping a package name to `true` (Through taildots) or `false` (Outside
  taildots) overriding `directApps`. Helper semantics: `through(pkg) = server() != null
  && (apps[pkg] ?: directApps)`. The filter lives in `VpnStore` only; no Room table,
  preference, log, notification or saved state.
- Built-in filters: define the fixed Unbraid list with display name, blocking
  description, plain IPv4 address, TLS hostname and defaults:
  AdGuard DNS (`94.140.14.14`, `dns.adguard-dns.com`, "Ads and trackers"), AdGuard DNS
  Family (`94.140.14.15`, `family.adguard-dns.com`, "Ads, trackers and adult sites"),
  Cloudflare 1.1.1.2 (`1.1.1.2`, `security.cloudflare-dns.com`, "Malware"), Cloudflare
  1.1.1.3 (`1.1.1.3`, `family.cloudflare-dns.com`, "Malware and adult sites"), NextDNS
  (`45.90.28.0`, `dns.nextdns.io`, profile path `/<profile>`, Android Private DNS name
  `<profile>.dns.nextdns.io`) and Quad9 (`9.9.9.9`, `dns.quad9.net`, "Malware"). The
  list is alphabetical except None first; no filter is preselected or suggested.
  Addresses are used directly with their TLS names so resolving a filter never needs a
  lookup to find it.
- NextDNS and own server validation: a NextDNS profile is 1-32 ASCII alphanumerics
  (`[A-Za-z0-9]{1,32}`); invalid input is rejected before saving. An own server accepts
  `https://host[:port]/path` (DNS over HTTPS, default port 443 and path `/dns-query`),
  `tls://host[:port]` (DNS over TLS, default port 853, no path), or a plain IPv4 address
  (plain port 53). Host may be an IPv4 address or a valid DNS name of at most 253
  characters; ports must be 1-65535; malformed URLs, other schemes, IPv6 values and
  paths on `tls://` are rejected. A plain IPv4 own server keeps a **not encrypted**
  note; HTTPS/TLS values never echo query tokens into logs. Input dialogs are prefilled
  from the saved value only when the matching filter is already selected.
- Filter selection behavior: choosing a filter when `id` was previously `null` also sets
  `routes = true` so it works immediately; changing between filters keeps the existing
  scope choices; choosing None keeps the stored scope toggles and app overrides but
  applies nothing. The NextDNS and own-server dialogs save the value and select the
  filter in one command only after validation. A filter with no matching scope shows
  "not applied" in its summary instead of silently doing nothing.
- Scope and compiler behavior:
  - `routes = true` with a usable filter: each active VPN route asks the filter inside
    that route's own tunnel for names it carries, replacing the route's DNS (including
    OpenVPN pushed DNS and route-local resolvers) and replacing provider-native
    blocking on that route. Provider page switches and route-level overrides stay saved
    and show "Off while filter is on for VPN routes"; turning the filter off or the
    scope off restores the previous choices without rewriting them. OpenVPN routes use
    the filter the same way instead of their pushed DNS.
  - `direct = true`: only when the profile's default route is Direct, names from apps
    following that Direct default use the filter instead of the phone's DNS; their
    traffic still goes out Direct. When the default route is not Direct it is shown as
    not applying, not as an error.
  - `directApps` and per-app overrides: apps explicitly assigned Direct are normally
    left outside the VPN by Android. With `directApps = true` or a per-app `true`
    override, a Direct app passes through the VPN interface but is routed straight out
    (`direct` outbound) and its lookups use the filter, as Unbraid's `through` does; an
    explicit `false` override keeps that app outside the VPN even when the global choice
    is Through. Apps that follow a Direct default stay inside the engine's Direct path
    and are governed by `direct`. With the filter off or without a usable server, no
    app is pulled inside for the filter.
  - Lookup and connection precedence: blocked websites are refused before lookup;
    future local-name rules answer their names first; tailnet suffixes use Tailscale's
    DNS; website routes choose the outbound first and then resolve on that outbound's
    DNS (the filter when that outbound is a filtered VPN route, Direct when it goes out
    directly); the filter applies to everything else in its scope. Website Direct rules
    are looked up with the filter when Direct traffic is being filtered (Direct default
    filtered or at least one Direct app through for the filter).
  - Provider DNS replacement must cover the whole route tunnel so no query leaks to the
    provider's resolver or the phone's resolver; a route whose provider requires a
    specific resolver for connect-only traffic still uses that only for its own
    handshake, never for user lookups.
- Reaching the filter: for a VPN route, queries go out through that route's tunnel to
  the filter's address; for Direct traffic and through-Direct apps, queries go out the
  Direct connection. If an own-server hostname needs resolving, it is resolved through
  the same path that carries the query, never through a different route or the phone's
  DNS. A filter address inside the Tailscale tailnet or an active route's range is
  reached through the matching tunnel when one is configured; if no tunnel covers it,
  that scope cannot use the filter and fails closed with a readable reason. IPv4 only,
  matching the engine's IPv4-only app routing.
- Fail-closed behavior: an unusable saved filter (invalid own server value or
  unresolvable hostname at compile time, or a filter address not covered by a required
  tunnel) fails Connect or live apply with an error naming the filter and reason. Once
  connected, if the filter server does not answer, lookups in its scope are refused or
  fail with a resolver error; traffic never silently falls back to the phone's DNS,
  provider DNS or another resolver. The error state is visible in Protection and on the
  VPN page summary; Disconnect and Pause remain available.
- Private DNS hint: when an own or NextDNS filter has a known Android Private DNS name
  and Direct apps are not passing through taildots, show the hostname as guidance for
  Android's Private DNS setting; never change that setting or require it.
- Live behavior and concurrency: choosing a filter, changing scopes, NextDNS/own server
  values and app overrides are serialized with Connect, Disconnect, Pause, profile
  switching and route changes. While connected, changes apply through `vpn-slot-engine`
  live reload: success keeps the VPN on, failure keeps the previous filter and shows
  the error, and only a failed rollback enters block-all. While disconnected the filter
  persists sealed and applies on Connect.

## Surfaces, flows and states

- Protection entry: the VPN page gains a **Protection** row (in the status/settings area
  of the VPN page, opened as an in-flow screen inside the VPN page flow) whose summary
  names the selected filter and where it applies, or "Each provider's own blocking" when
  None, or "not applied" when no scope matches. No new bottom tab, no separate
  destination, bottom navigation stays hidden while in the flow.
- Filter list: radio list with **None** (each provider's own blocking, set on its page;
  Direct apps use the phone's DNS), each built-in filter with its name and what it
  blocks (NextDNS shows its profile line when selected; needs setup otherwise) and
  **Own DNS server** with its value summary or the `https://…` / `tls://…` hint.
  Selecting NextDNS or Own opens the value dialog; Save validates and selects; Cancel
  leaves the previous filter. The own server says "not encrypted" for a plain IPv4
  value and shows a private DNS hint when applicable.
- Scope controls (when a filter is selected): **VPN routes** toggle with description
  "Replaces each provider's own blocking" and the list of affected providers when any;
  **Direct traffic through taildots** toggle described as apps that follow a Direct
  default route; **Direct apps** radio group **Outside taildots** (never touch the VPN
  and use the phone's DNS) or **Through taildots** (traffic still goes straight out,
  lookups use this filter), with a note that apps passing through can see a VPN is on,
  which some banking and streaming apps refuse. Per-app exceptions open the installed
  app picker/search from `per-app-routing` limited to Direct-assigned apps with
  Through/Outside choices, and the Apps tab rows for those apps show a short "through
  for DNS filter" or "outside for DNS filter" note.
- Provider interaction: provider pages and route rows show a provider blocking switch
  as off with the reason while the filter covers VPN routes, keeping the stored choice;
  turning the filter or VPN-route scope off restores the saved switch state.
- States: None selected; filter selected and applied to one or more scopes; filter
  selected but not applied; NextDNS profile missing; own server missing/invalid/not
  encrypted; applying; apply error with rollback; filter unreachable (connected, showing
  lookup failures/error banner); block-all if rollback fails. The Protection summary and
  VPN page status card show the filter name and scopes, never NextDNS profile values,
  own-server paths or query secrets in notifications.
- Navigation: back closes value dialogs and the app picker, then returns to Protection,
  then to the VPN page and Devices; unsaved dialog input is discarded; the bottom
  navigation remains hidden in the VPN flow.

## Error and edge cases

- Invalid NextDNS profile (empty, over 32 characters, non-alphanumeric) or invalid own
  server (bad scheme, missing host, bad port, path on `tls://`, IPv6, overlong host,
  whitespace, invalid labels): inline error naming the field without echoing the value in
  logs, dialog stays open with the typed text, nothing saved and the previous filter
  stays selected.
- Filter unreachable at runtime: lookups in scope fail closed with an error; no query is
  sent to the phone DNS, the route's provider resolver or another route. The Protection
  screen shows the last error in plain words; reconnecting retries the filter. No silent
  fallback to Direct or provider DNS after a failed query.
- Own-server hostname cannot resolve through its path, filter address lies in a range no
  configured tunnel reaches, or a required Tailscale/tunnel is off: Connect or live apply
  fails closed with the filter name and reason; while disconnected the filter saves but
  Connect reports the problem; the user can change the filter or turn the scope off
  without losing other settings.
- VPN routes scope turned on while connected with routes whose providers had native
  blocking: apply replaces provider DNS/blocking with the filter live; failure rolls back
  and restores the displayed provider blocking state; a failed rollback enters block-all.
  Turning the scope off restores provider DNS/blocking exactly as saved.
- Direct scope edge cases: `direct` enabled while the default route is not Direct shows
  as not applying; changing the default to Direct later starts applying it live.
  Direct-app through/outside overrides for apps that are uninstalled, switched away from
  Direct, blocked or share a UID are ignored or shown as not applying; a direct app that
  shares a UID with an app on a VPN route cannot be left outside safely and follows the
  existing shared-UID policy, with a visible explanation. Under lockdown Android's own
  policy applies, and the Direct outside choice is explained as not bypassing it.
- Filter and app Block: a Block app's DNS is refused before the filter, whether the app
  is through or outside; Block wins over filter scope. A website Block wins over the
  filter's lookup as well and refuses the name without asking the filter.
- Filter change races: a slower provider refresh or route apply finishing after a newer
  filter change cannot overwrite the newer command; serialization with connection and
  profile commands prevents a stale compile from being applied. Rapid toggles of scopes
  coalesce to the latest state.
- Storage and recovery: corrupt sealed store follows `vpn-slot-engine` quarantine and
  confirmed reset; a failed save keeps the previous filter and shows an error. Rotation
  and process death discard open dialog text; saved filter values remain only in
  `VpnStore`.
- Secret and privacy hygiene: NextDNS profile IDs, own-server paths, query names and
  filter errors with URLs never appear in logs, notifications, exception text, Room or
  saved instance state; filters are used only for their configured scope and no DNS
  query is logged.

## Files and modules

- `android/app/src/main/kotlin/app/taildots/vpn/VpnModels.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnStore.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/Filter.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/Compiler.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnController.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnRuntime.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnState.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnApps.kt`
- `android/app/src/main/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/vpn/**`
- `android/app/src/main/kotlin/app/taildots/di/AppModule.kt`
- `android/app/src/main/res/**`
- `android/app/src/test/kotlin/app/taildots/vpn/**`
- `android/app/src/test/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/test/kotlin/app/taildots/ui/**`

## Done criteria

- [x] Filter model tests cover every built-in definition, NextDNS profile validation,
  own-server HTTPS/DoT/plain-IPv4 parsing, port/path/host/scheme rejections, plain
  "not encrypted" state, `through(pkg)` overrides and draft selection behavior
  (first-choice route enabling, None preserving scopes).
- [x] Compiler tests cover filter DNS per VPN route tunnel, replacement of provider
  DNS/blocking and restoration when off, Direct default filtering only when Direct is
  default, Direct apps outside/through and per-app overrides in package rules and
  excluded packages, website Direct lookups filtered when Direct traffic is filtered,
  fail-closed on invalid/unreachable own hostnames or uncovered filter ranges, and no
  fallback to phone/provider DNS.
- [x] Store and controller tests cover sealed persistence, live apply and rollback for
  filter selection/value/scope/app override changes, serialized changes with connection
  and profile commands, unreachable-filter errors, failed saves, paused/disconnected
  behavior and corrupt store handling.
- [x] Compose UI tests cover the Protection entry and summary, filter list with
  None/presets/NextDNS/own, value dialogs and inline validation, scope toggles, Direct
  apps radio choice and per-app exceptions, provider blocking "off while filter is on"
  state, not-applied and error states, back navigation and hidden bottom navigation.
- [x] Log, notification and saved-state review confirms no NextDNS profiles, own-server
  paths, DNS query names or filter secrets leak.
- [ ] `./scripts/test.sh` and `./scripts/build.sh` pass.
- [ ] Manual Android 13+ arm64 device test: select a public filter and an own DoH server,
  verify VPN-route DNS goes through the tunnel and provider blocking is replaced, verify
  Direct default and Direct app through/outside behavior with a real app, confirm fail-
  closed behavior when the filter server is unreachable, and check no DNS leaks.
