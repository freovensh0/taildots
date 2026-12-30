---
feature: website-routes
release: v0.4.0
status: In progress
---

# Website routes

## Purpose and out of scope

Add per-website routing and blocking to profiles: assign a website (domain and its
subdomains) to any catalog route, to **Direct**, or to **Block**. A website rule wins over
the owning app's route for apps that go through the VPN, sits on top of the existing
`per-app-routing` assignments, and is managed from a new **Websites** tab in the VPN page.

- Single website entry with validation and conflict-aware replacement.
- Bulk import by pasted list or text file, with preview, confirmation and Undo.
- Up to 5,000 websites per profile.
- Website **Block** refuses lookups and connections for the matching names without
  sending traffic to any route or the normal network.

Out of scope:

- App **Block** and local-network rules (`app-blocking`); DNS filters and per-route DNS
  (`dns-filters`); local names (`local-names`); Via chains (`proxy-chains`).
- Rules that match by IP address, CIDR, port, URL path, query or SNI-free traffic;
  regex rules and third-party blocklist subscriptions.
- Website rules for proxy (phone SOCKS5) routes: those routes cannot be used for website
  routes.
- Applying website rules to apps assigned to **Direct**, which Android keeps outside the
  VPN; the future DNS filter feature may cover Direct traffic separately.
- Editing a saved route's destination from here; route management stays in Routes and the
  Default route chooser.
- A separate bottom tab, screen outside the VPN page flow, widget or tile.

## Technical decisions

- Data model: each `VpnProfile` gains `sites: Map<String, String>` mapping a normalized
  website key to `DIRECT`, `BLOCK` or a catalog route id. A missing key means no website
  rule. Rules belong to one profile: switching profiles applies the target profile's
  rules, new profiles start empty, duplicating a profile copies its rules and deleting a
  profile removes them. A profile accepts at most 5,000 website entries; the count is
  shown in the Websites tab and adding past the limit is refused before any change.
- Name normalization and storage: accept typed or pasted names with optional
  `http://`/`https://`, path, query, fragment and port, strip those, lowercase, trim,
  convert international names to ASCII punycode with `java.net.IDN`, strip a leading
  `www.` unless the remaining name is one label or a shared ending, and store keys of two
  or more valid DNS labels with inner hyphens only. Reject IP addresses, CIDR ranges,
  single labels, names with invalid characters, `localhost` and non-`home.arpa` `.arpa`
  names with readable messages. A leading `*.` is stored as `*.example.com` and matches
  only subdomains; a bare `example.com` matches the name and all subdomains. Public
  suffixes are recognized from a bundled ICANN Public Suffix List resource and a
  single suffix-only entry (`com`, `co.uk`, `*.kawasaki.jp`) triggers a warning naming
  the ending and requires explicit confirmation before it is saved; if the bundled list
  is missing or damaged, no new suffix-only entry is accepted.
- Matching and precedence: matching is case-insensitive suffix matching on normalized
  keys, with the most specific rule winning (`sub.example.com` beats `example.com`, and
  `*.example.com` does not match `example.com`). Re-adding an existing key replaces its
  assignment rather than creating a duplicate. **Block** rules apply before lookup and
  connection rules; a blocked name under a routed website or a routed name under a
  blocked website follows the most specific rule. Website rules win over the owning app's
  route for apps that connect through the VPN. Names the phone's own DNS handling already
  answers locally or through an earlier rule (the Tailscale/tailnet suffix, the future
  local-names and DNS-filter rules, local network bypass when enabled) keep their earlier
  answer and show the website row as not applied with a readable reason. Apps on
  **Direct** stay outside the VPN and are not affected.
- Fake-IP DNS and compiler: extend `Compiler` with a fake-IP DNS pool in
  `198.18.0.0/15` (eight blocks as in Unbraid's compiler), handing out synthetic addresses
  for names so a connection carries the domain to routing rules and resolves it on the
  route the app really uses. A reload keeps the mapping for the active engine; stale
  synthetic addresses from an old table are not reused and rule tables are regenerated on
  every compile. Compile website rules before app package rules with exact-domain and
  suffix matches, `action: reject` for Block, `outbound: direct` for Website Direct and
  the route's tag for a route assignment; domain lookups for Block are refused without
  leaking queries, and route/Direct lookups use the assigned route's DNS behavior.
  Website rules that name a route that is missing, unavailable or a proxy (SOCKS5) route
  do not fall back to Direct or the default: the reference is reported as unavailable
  with its reason and referencing it fails closed (Connect enters block-all, live apply
  rolls back). Only routes referenced by the active profile's default, app assignments
  or website rules compile.
- Route references and removal: removing a route referenced by any website rule is
  refused with the referencing website names or count, as with app assignments; the user
  changes those rules first. A website rule referencing a removed route stays visible and
  unavailable rather than switching to Direct. The existing reference checks extend to
  website rules for routes, sync and profile operations.
- Bulk import: accept pasted text or a file picked with the Storage Access Framework
  `OpenDocument`, capped at 256 KiB, with one website per line; ignore blank lines and
  `#` comments; accept hosts-file lines (`0.0.0.0 domain`, `127.0.0.1 domain` and `::`
  forms) taking only the domain; accept duplicate lines by deduplicating. Show a preview
  before saving with counts of valid new entries, entries that will change an existing
  rule, unchanged duplicates, rejected lines with reasons, shared-suffix warnings and the
  resulting total against the 5,000 limit. Saving adds every valid entry as **Block** in
  one command; entries over the limit or lines the user does not confirm are refused or
  skipped as shown in the preview, and nothing is applied until the user confirms. After
  saving, an **Undo** action stays available for a few seconds and restores the previous
  website map in one live-apply command; starting another edit, leaving the flow or the
  timeout ending commits the new list.
- Live behavior and concurrency: single add/edit/delete, bulk import, Undo, profile
  switching and route changes are serialized with Connect, Disconnect, Pause and profile
  commands. While connected, applying uses `vpn-slot-engine` live reload: success keeps
  the VPN on, failure keeps the previous rule set and shows the error, and only a failed
  rollback enters block-all. While disconnected, changes persist in `VpnStore` and apply
  on the next Connect. No route or website change writes secrets to Room, logs,
  notifications or saved instance state.
- Storage: website rules live inside the sealed `VpnSetup` in `VpnStore` with the rest of
  the profile; no new storage file or table. A corrupt or truncated store follows the
  existing quarantine and confirmed-reset behavior; a saved website key that no longer
  passes normalization stays visible and removable but does not silently disappear.
- Profile and route integration: the Websites tab and compiler read rules from the active
  profile; switching profiles applies the new profile's rules live with rollback. Future
  dns-filters/local-names/link features must keep website precedence explicit and report
  shadowed website rules as not applied rather than silently overriding them.

## Surfaces, flows and states

- VPN page segments: the existing **Routes | Apps** PillToggle row gains a **Websites**
  segment. The Websites tab shows a count of rules and applied rules, a search field when
  the list grows, an **Add website** pill and an **Import list** action. Rows show the
  normalized website name (wildcard included), current assignment badge (route name,
  Direct or Block), an unavailable/not-applied badge with a one-line reason when
  relevant, and a settings icon opening the rule assignment sheet with route/Direct/Block
  choices, a remove action, and a note of subdomain matching.
- Add website flow: enter or paste one website, see the normalized name or inline
  validation error, choose route, Direct or Block, and save. Shared-suffix entries show
  the warning confirmation before saving. Existing entries open with their current
  assignment and replace it on save; cancel leaves the rule unchanged.
- Bulk import flow: choose **Paste list** or **Choose file**; after reading, show the
  preview card with new/changed/duplicate/rejected counts, shared-suffix warnings and an
  over-limit message when the total would exceed 5,000. Confirm applies Block to the
  accepted entries and returns to the Websites tab with an **Undo** action; cancel
  returns without changes. Reading failures or oversized files show an error and keep
  the list unchanged.
- Assignment sheet states: loading routes, no routes available (still offers Direct and
  Block), selected, saving, applying, rollback error banner; a removed/unavailable route
  option stays visible with its reason so the user can move the rule off it.
- Website rule states: applied, not applied with reason (Tailscale/tailnet suffix,
  earlier DNS/local rule, local network bypass), unavailable route, blocked, direct,
  saved with shared suffix. Empty state explains adding a website or importing a list;
  search no-match and loading states are explicit.
- Bulk import states: reading, preview, applying, applied with Undo, undo in progress,
  error. The preview never echoes rejected line contents beyond the normalized attempt
  and reason.
- Live feedback: connected edits show applying on the active sheet and then success;
  rollback shows the error and keeps the previous rules; block-all shows the existing
  banner with Disconnect and Pause available. Website names may appear in the VPN page
  summary only as counts, never in notifications or logs.
- Navigation: the Websites segment lives inside the existing VPN page flow; no new
  bottom tab, no separate destination, bottom navigation stays hidden, and back closes
  open sheets before returning to the VPN page and then Devices.

## Error and edge cases

- Invalid website input (no dot, IP address, CIDR, single label, invalid label, bad IDN,
  `localhost`, `.arpa` outside `home.arpa`, overlong name, malformed wildcard): inline
  error naming the reason, nothing saved. Shared suffix without confirmation: warning
  remains and saving is blocked until confirmed; cancel saves nothing.
- Duplicate or conflicting rules: re-adding an existing key replaces its rule with the
  new choice; a more specific existing rule under a newly added broader domain remains
  and is shown as winning in the preview and row reasons. Removing a broad rule never
  removes narrower rules.
- Limit reached: adding a website when the profile already holds 5,000 is refused with
  the limit; a bulk import that would exceed the limit is refused whole or requires the
  user to trim the list as shown in the preview, never partially applied silently.
- Bulk import parse problems: empty input, unreadable file, oversized file, binary or
  non-UTF-8 content and lines with invalid names are reported in the preview with counts
  and reasons; valid lines still follow the preview confirmation. A cancelled or failed
  read leaves all rules unchanged.
- Undo races: Undo is available only until the next edit, flow exit or timeout; a stale
  Undo after the map changed does nothing and reports that the change can no longer be
  undone. An Undo while connected uses the same live apply and rollback policy.
- Precedence conflicts: a website route shadowed by the tailnet suffix, an earlier DNS
  rule or local network bypass shows not-applied with the reason and does not trigger
  Connect failure unless the rule is actually unbuildable; a Block rule always applies.
  A website rule referencing a missing, unavailable or proxy route marks the rule
  unavailable, fails Connect into block-all when referenced while disconnected, and rolls
  back a live apply with the error naming the website or count.
- Route removal and profile operations: removing a route referenced by a website rule is
  refused with the referencing websites; switching to a profile whose website rules
  reference missing routes fails closed with a readable error; duplicating/deleting a
  profile preserves or removes website rules accordingly, and an empty new profile has
  none.
- Fake-IP and DNS edge cases: a name looked up while covered by a website rule that is
  later removed or blocked must not reuse a stale synthetic address; a reboot, engine
  restart or reload starts a fresh table. DNS lookups from apps on Direct that bypass the
  VPN are untouched. A blocked website's DNS lookup is rejected before any route, and a
  connection to a remembered IP address is still refused while the name is blocked when
  the connection carries the domain.
- Live apply, serialization and failure: rapid edits, imports, profile switches and
  connection commands never let an older compile overwrite a newer command; a failed
  live apply keeps the previous rules, and a failed rollback enters block-all with
  Disconnect and Pause still available. A failed write to the sealed store keeps the
  previous in-memory and stored rules and shows an error.
- Storage and rotation: corrupt sealed store follows the existing quarantine/reset
  contract; unsaved input, bulk text, previews and Undo state stay out of saved instance
  state. Rotation or process death discards unsaved website forms; completed rules remain
  in `VpnStore`.

## Files and modules

- `android/app/src/main/kotlin/app/taildots/vpn/VpnModels.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnStore.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/Compiler.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnController.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnRuntime.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnState.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnApps.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/Sites.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/FakePool.kt`
- `android/app/src/main/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/vpn/**`
- `android/app/src/main/kotlin/app/taildots/di/AppModule.kt`
- `android/app/src/main/res/raw/shared_suffixes.txt`
- `android/app/src/main/res/**`
- `android/app/build.gradle.kts`
- `android/app/src/test/kotlin/app/taildots/vpn/**`
- `android/app/src/test/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/test/kotlin/app/taildots/ui/**`

## Done criteria

- [ ] Website normalization tests cover URL/path/port stripping, lowercasing, IDN
  punycode, `www.` rules, wildcard keys, IP/CIDR/single-label/localhost/`.arpa`/invalid
  label rejections and shared-suffix detection with the bundled list, including missing
  or damaged list behavior.
- [ ] Rule tests cover most-specific matching, bare-domain subdomain coverage, wildcard
  semantics, overwrite on re-add, shadowed-rule reasons, reference refusal on route
  removal, profile copy/switch/delete behavior and the 5,000 limit.
- [ ] Compiler tests cover fake-IP pool generation and fresh-table behavior, Block
  rejection at DNS and connection, website Direct and route outbounds ahead of app
  rules, most-specific precedence, unavailable/missing/proxy route references failing
  closed, tailnet/DNS/local-rule shadowing, and referenced versus unreferenced route
  compilation.
- [ ] Bulk import tests cover hosts-file and plain list parsing, comments and duplicates,
  preview counts, shared-suffix warnings, limit overflow, size cap and read failures,
  single-command apply and Undo timeout/race behavior.
- [ ] Store and controller tests cover sealed persistence in `VpnStore`, live apply and
  rollback for single edit/bulk import/Undo/profile switch, serialized commands, failed
  writes and corrupt store handling.
- [ ] Compose UI tests cover the Websites segment, add/edit assignment sheet, route
  loading/empty/unavailable states, search, bulk import preview and Undo, error banner,
  back navigation and hidden bottom navigation.
- [ ] Log and notification review confirms no website content, lookup secrets or fake-IP
  tables leak; `VpnStore` remains the only home for saved rules.
- [ ] `./scripts/test.sh` and `./scripts/build.sh` pass.
- [ ] Manual Android 13+ arm64 device test: assign real websites to a WireGuard route,
  Direct and Block in apps with VPN routes, verify a website route beats the app route,
  verify subdomains/wildcards and most-specific rules, import a hosts list with preview
  and Undo, verify Block refuses traffic, check profiles switch rules and no traffic
  leaks.
