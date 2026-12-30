---
feature: local-names
release: v0.4.0
status: In progress
---

# Local names

## Purpose and out of scope

Answer local domain names (for example `printer.lan`, `nas.home.arpa` or
`corp.example.net`) from a DNS server the user picks, reached only through a chosen
tunnel: a Tailnet route or a WireGuard route in the catalog. A name a rule covers is
answered only by that server through that tunnel and connects only through it; when the
tunnel is off or cannot carry the answer, the name is refused at once rather than
falling back to any VPN route, Direct, the DNS filter or the phone's DNS.

A second read-only section imports the tailnet's own split-DNS rules ("From your
tailnet") with a user toggle, as Unbraid does. Local names and their settings live in
the Protection flow inside the VPN page.

Out of scope:

- Editing the tailnet's split-DNS rules in taildots; they are read from the tailnet's
  control server and changed in Tailscale.
- DNS filters and their scopes (`dns-filters`), website routes (`website-routes`), app
  blocking (`app-blocking`) and chains (`proxy-chains`).
- IPv6 DNS servers, DNS-over-HTTPS/TLS servers for local rules (local rules use a plain
  IPv4 server through a tunnel), port selection other than 53, and reverse-lookup
  rule management beyond the read-only tailnet rules.
- Per-profile local-name rules: rules and the tailnet toggle are global in the setup,
  matching the global DNS filter; profiles only decide which routes and apps run.
- A separate bottom tab or screen outside the VPN page flow.

## Technical decisions

- Data model: extend the sealed `VpnSetup` with global `dnsRules: List<DnsRule>` and
  `tailnetDns: Boolean = true`. `DnsRule(names, server, viaRouteId)` stores a normalized
  suffix, an IPv4 address and the id of the catalog route carrying it. `viaRouteId`
  references either a `tailnet` catalog route or a `wireguard` catalog route; the rule
  is unavailable when that route is missing, unavailable or the wrong kind. Up to 32
  user rules are stored. The RFC-style copy of the tailnet's read-only rules is kept in
  the sealed store with its control-server identity and confirmation state, not in
  Room or preferences.
- Name normalization and refusal: copy Unbraid's `DnsRules` rules. Trim, lowercase,
  remove one trailing full stop (including ideographic and fullwidth stops), convert
  international names to ASCII punycode with `IDN.toASCII`, and accept one or more
  DNS labels of 1-63 lowercase letters, digits and inner hyphens, total at most 253
  characters; single labels such as `lan` and multi-label endings such as
  `home.arpa` or `corp.example.net` are valid. Refuse the root, `localhost` and names
  under it, names under `ts.net`, and names under `arpa` except `home.arpa` with
  readable messages. A duplicate normalized suffix is refused with "you already have a
  rule for ... edit that one" instead of creating a second rule. A public ending such
  as `com`, a generic TLD or a two-letter country ending shows a warning that every
  name ending in it will be answered by this server; the warning is informational and
  the rule can still be saved, matching Unbraid. The canonical name and server rules
  are checked again when saving so a sheet left open cannot add a duplicate past the
  32-rule limit.
- Server validation: accept only IPv4 addresses with four valid octets. Reject
  `100.100.100.100` (Tailscale's own resolver), `255.255.255.255`, `0.0.0.0/8`,
  `127.0.0.0/8` and multicast `224.0.0.0/4` with a readable message; IPv6, hostnames,
  URLs and ports are refused. Reachability check: for a `wireguard` route, the route's
  full IPv4 tunnel can carry the server; for a `tailnet` route, the server must lie in
  the tailnet's ranges known to the compiler, otherwise the sheet explains that the
  server cannot be reached through that route. If reachability cannot be checked
  because Tailscale status is not yet available, the rule saves but shows unavailable
  until the status resolves.
- Placeability and active routes: a rule's `viaRouteId` makes that route active for the
  active profile even when no default or app assignment references it; the compiler
  includes it in the compiled routes and starts it for the rule's tunnel. Tailscale
  rules reference the chosen Tailnet route the same way. Removing a route referenced by
  any local-name rule is refused with the rule's suffix names until the user edits or
  deletes those rules; a route that becomes unavailable marks the referencing rules
  unavailable with the route's reason. Rules never fall back to another route.
- Strict answer and connection path: a name matching a user rule (most specific suffix
  wins when rules nest) is answered only by that rule's server through that rule's
  route and never by the DNS filter, provider DNS, another route, Direct or the phone's
  resolver. Compile DNS rules that send matching lookups to that server through the
  route tunnel, and connection rules that send matching domain names only through the
  same tunnel; if the route cannot carry the answer, the lookup is refused (reject, no
  fallback). A connection that already carries a matching name or the address answered
  by the rule must follow the same tunnel; addresses not identified by domain keep
  normal app routing. The answer is not cached beyond the engine session in a way that
  can outlive a tunnel or config change.
- Precedence: app Block and website Block are refused before everything, including
  local names. User local-name rules run next for names they cover; their names are
  removed from the DNS filter and website-route matching so a website route for a name
  a local rule answers shows "not applied: a DNS rule answers this name". Tailnet
  suffixes (the tailnet's MagicDNS domain and `ts.net`) keep Tailscale's own handling
  and are refused for user rules. Tailnet split-DNS rules (below) run after user rules
  and before the filter and website routes; when both cover the same name the user's
  rule wins. A Block rule for a website always applies even under a local-name suffix.
- Tailnet split-DNS import: extend the Go core and the Android bridge with a read-only
  tailnet DNS settings/DNS-config fetch from the signed-in tsnet node's control
  server, returning the tailnet's split-DNS routes (name suffix and resolvers) and
  MagicDNS domain, without logging them. Store the last successful copy sealed with the
  control-server identity and a confirmation flag. Refresh it when Tailscale is
  running and the control server matches, on demand and after sign-in/profile changes;
  no background polling. If the control server changed, discard the old copy until a
  new one is fetched. When the sign-in is in doubt, show the re-sign-in notice and
  refuse all tailnet-rule names until a Running tailnet reports the rules again, never
  falling back to another resolver. Tailnet rules for names answered by Tailscale's own
  lookup (the tailnet MagicDNS domain, `ts.net`) and auto-generated reverse rules with
  no resolvers are skipped; an admin's explicit reverse lookup is refused without a
  usable tunnel; a damaged or unusable rule refuses its names rather than passing them
  on. When tailnet rules are copied, a tailnet rule for an ending covered by a user
  rule is left out; a narrow user rule does not hide a broader tailnet rule for other
  names.
- Tailnet toggle: with Tailscale configured on this phone, a **Use your tailnet's
  rules** switch (default on) controls whether the tailnet's read-only rules apply; the
  sub line says they are set by the tailnet's admin, read here and changed in
  Tailscale, and turns off with a reason while Tailscale reach is off. Tailnet rules
  are listed read-only with their state and reason; only user rules are editable.
- Live behavior and serialization: adding, editing, deleting a user rule, toggling
  tailnet rules and refreshing a tailnet copy are serialized with Connect, Disconnect,
  Pause, profile switching, route changes, DNS filter and website changes. While
  connected, changes apply via `vpn-slot-engine` live reload: success keeps the VPN on,
  failure keeps the previous rules and shows the error naming the rule or route, and
  only a failed rollback enters block-all. While disconnected, rules persist sealed and
  apply on Connect.

## Surfaces, flows and states

- Protection entry: the existing Protection screen from `dns-filters` gains a **Local
  names** row whose summary shows counts such as "2 of yours · 1 from your tailnet ·
  1 not working", or "None yet", plus the hub line ("N local names") when any apply.
  Tapping it opens the Local names screen inside the VPN page flow; no new bottom tab,
  no separate destination, bottom navigation stays hidden.
- Local names screen: **Your rules** section with rows for each rule showing the
  suffix, its state line (`Applied`, `Applied when taildots is on`, waiting for a
  tunnel, unavailable with the route or reachability reason), and a chevron opening
  the edit sheet. **Add names** opens the add sheet when fewer than 32 rules and a
  tunnel is available; at the limit show "You can keep up to 32." A no-tunnel state says
  to set up a Tailscale/Tailnet route or a WireGuard route first and offers a path to
  the Routes tab; no user rule can be added until one exists. **From your tailnet**
  appears when Tailscale is set up on the phone: the **Use your tailnet's rules**
  switch with its read-only explanation, the summary of read-only rules and how many
  are used, empty text ("Your tailnet hasn't set any." or "Not read from Tailscale
  yet."), a re-sign-in notice when the sign-in is in doubt, and read-only rows with
  their answered/refused state. The tailnet section is hidden when Tailscale is not set
  up.
- Add/edit sheet: name-ending field (hint `lan` or `home.arpa`), server IPv4 field,
  tunnel picker listing eligible Tailnet and WireGuard routes with their names, inline
  validation for the name (canonical/refused/duplicate) and server (invalid/not reached
  through the picked tunnel), the public-ending warning under the name field when
  applicable, Save and Cancel, and in edit mode a Delete action. Deleting a rule shows a
  takeover note when a broader user rule or a tailnet rule will later answer its names,
  computed the same way the compiler selects rules; deleting the last rule leaves the
  section empty. Save closes the sheet and returns to the list, applying live when
  connected.
- Rule states: applied; applied when taildots is on (VPN off/paused); waiting for
  Tailscale to run; tunnel route missing/unavailable; server not reached through the
  picked tunnel; tailnet copy unconfirmed; tailnet rule skipped/refused; not applied
  because a more specific rule covers it; public-ending warning on the row only when
  configured. Errors during live apply show an error banner naming the rule suffix and
  reason, never a secret server URL (only the IPv4 server may appear in the rule's own
  edit sheet).
- Navigation: back from the edit sheet returns to Local names, back returns to
  Protection, then to the VPN page and Devices; unsaved input is discarded; no
  schedules or notifications are created from this screen.

## Error and edge cases

- Invalid name (empty, root/dot, invalid label, leading/trailing hyphen, over 253
  characters, non-IDN letters, `localhost` under it, `ts.net` under it, `.arpa` outside
  `home.arpa`): inline red error naming the reason, sheet stays open, nothing saved.
  Public-ending warning appears under the field and never blocks Save.
- Duplicate suffix, a rule added from another surface while the sheet was open, or a
  rule past the 32 limit: Save is refused with the specific explanation and the saved
  rules stay unchanged. Editing a rule preserves its slot and cannot duplicate another
  rule's suffix.
- Invalid server (non-IPv4, leading zeros/octet over 255, hostname, URL with port,
  IPv6) or server reachable only through another tunnel: inline error, nothing saved;
  the tunnel picker explains which routes can carry a server. If the picked route is
  removed or becomes unavailable while the sheet is open, Save refuses with the
  updated reason.
- Strict refusal when a tunnel is off or cannot answer: the rule's names fail
  immediately with a resolver error. There is no fallback to the phone's DNS, the DNS
  filter, provider DNS, Direct or another VPN route, even if another route could reach
  the server. Changing the tunnel or fixing the route restores answers on the next
  lookup/apply.
- Deleting or changing the referenced route: route removal is refused while any rule
  references it, listing the suffix names; making the route unavailable marks the rule
  unavailable and fail-closed on Connect/apply. Deleting a rule does not delete the
  route; if the route is no longer referenced it can then be removed normally.
- Tailnet rules edge cases: Tailscale signed out or not configured hides or disables
  the section and never applies stale rules; control-server change discards the old
  copy and refetches; confirmation lost refuses tailnet names with the sign-in notice
  until Tailscale is Running again; an unusable tailnet resolver (IPv6, a name, an
  unparseable resolv) refuses the rule's names instead of falling through to a later
  public server or the user's filter. A user rule deleting may reveal a tailnet rule;
  the takeover note says so.
- Ordering conflicts: a website Block still refuses its names even when a local-name
  rule covers the same suffix; a website route or Direct rule for a locally answered
  name shows not applied with the reason instead of overriding answers or connections.
  A local-name rule for a `ts.net` or tailnet MagicDNS name is refused at input because
  Tailscale already answers it.
- Live apply races: a tailnet DNS refresh arriving after a newer user edit cannot
  overwrite the newer rules; rapid add/edit/delete/toggle commands are serialized, and
  an older compile never replaces a newer command. An apply failure keeps the previous
  rules and shows the error; a failed rollback enters block-all with Disconnect and
  Pause available.
- Storage and recovery: corrupt or truncated sealed store follows `vpn-slot-engine`
  quarantine and confirmed reset; a failed write keeps previous rules and shows an
  error. A stored rule whose suffix no longer canonicalizes stays visible and
  removable but is not applied; a stored rule whose server or route is bad shows
  unavailable rather than disappearing. Rotation/process death discards unsaved sheet
  text; saved rules and the read-only tailnet copy remain in `VpnStore`.
- Secret and log hygiene: local names, DNS servers, tailnet split-DNS rules and
  resolver details never appear in logs, notifications, exception text or Room; errors
  name a rule suffix only in the rule's own UI, never a DNS query name or resolver
  response.

## Files and modules

- `android/app/src/main/kotlin/app/taildots/vpn/VpnModels.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnStore.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/DnsRules.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/Compiler.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnController.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnRuntime.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnState.kt`
- `android/app/src/main/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/vpn/**`
- `android/app/src/main/kotlin/app/taildots/di/AppModule.kt`
- `android/app/src/main/res/**`
- `bridge/**`
- `internal/tailnet/**`
- `internal/androidbridge/**`
- `android/app/src/test/kotlin/app/taildots/vpn/**`
- `android/app/src/test/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/test/kotlin/app/taildots/ui/**`
- `internal/androidbridge/*_test.go`

## Done criteria

- [ ] Name/server tests cover canonicalization (lowercase, IDN punycode, trailing dots,
  single and multi-label names), every refusal (root, localhost, ts.net, arpa outside
  home.arpa, bad labels/length), public-ending warnings, duplicate refusal, 32-rule
  limit and every IPv4 server rejection (Tailscale resolver, broadcast, 0/8, 127/8,
  multicast, IPv6, hostnames, invalid octets).
- [ ] Placeability and compiler tests cover a rule activating its WireGuard or Tailnet
  route, server coverage in tailnet ranges, missing/unavailable route fail-closed,
  most-specific user-rule selection with nesting, strict reject when the tunnel cannot
  answer, no fallback to filter/provider/phone DNS, connection binding to the rule's
  tunnel, Block precedence, website-route shadowing and filter bypass for rule names.
- [ ] Tailnet import tests (Go and Kotlin) cover DNS-config fetch without logging,
  control-server identity match/discard, confirmation loss refusing names, skipped
  MagicDNS/reverse rules, explicit reverse refusal, unusable resolver refusal, user
  rule precedence over tailnet rules and the toggle off behavior.
- [ ] Store and controller tests cover sealed persistence of rules and the tailnet copy,
  live apply and rollback for add/edit/delete/toggle/refresh, route reference refusal,
  serialized commands, failed saves, corrupt store behavior and no secrets in errors or
  logs.
- [ ] Compose UI tests cover Protection entry summary, Local names sections and states,
  no-tunnel and limit states, add/edit sheet validation, public-ending warning, tunnel
  picker, delete takeover note, read-only tailnet section and sign-in notice, error
  banner, back navigation and hidden bottom navigation.
- [ ] Log, notification and saved-state review confirms no local names, DNS servers or
  tailnet split-DNS details leak outside the UI and sealed store.
- [ ] `./scripts/test.sh` and `./scripts/build.sh` pass.
- [ ] Manual Android 13+ arm64 device test on a real tailnet: add a `lan` rule through a
  Tailnet route and a WireGuard route, verify names resolve only through that server
  and traffic reaches the LAN device only through the tunnel, stop the tunnel and
  verify immediate refusal with no leak, test a tailnet split-DNS rule and its toggle,
  delete rules and routes with takeover/reference behavior.
