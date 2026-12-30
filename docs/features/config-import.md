---
feature: config-import
release: v0.4.0
status: In progress
---

# Config import

## Purpose and out of scope

Import proxy server configs as routes in the shared route catalog from share links, QR codes
and subscription URLs. Supported protocols are VLESS, Trojan, VMess, Hysteria2 and AnyTLS,
compiled to sing-box outbounds and used through the same profile, default-route, per-app
and later website/per-route rules as every other route.

- **Share link**: paste a `vless://`, `trojan://`, `vmess://`, `hysteria2://`/`hy2://` or
  `anytls://` link and save it as a route after validation.
- **QR code**: read the same links from a photo taken with the system camera app or an
  image picked from the gallery; no in-app camera preview, no camera permission and no
  Play services.
- **Subscription URL**: add an HTTPS URL that returns Base64 or plain newline-separated
  share links, or a sing-box JSON outbound list, keep it as a stored source group, refresh
  it manually or when connecting, and choose which of its servers become routes.

Out of scope:

- VPN provider accounts, provider server catalogs and provider transports
  (`vpn-providers`).
- WireGuard, OpenVPN and Shadowsocks configs and on-phone SOCKS5 proxies (v0.3.0).
- Live in-app camera scanning, generating QR codes, Clash/other subscription formats,
  Trojan-go or other non-sing-box protocols, and updating server configs from a remote
  controller other than the user's subscription URL.
- Importing configs into a provider account, provider subscription management, or
  uploading a subscription's contents anywhere.
- Website routes, app blocking, DNS filters, local names, Via chains, profiles, backup,
  widgets, stats and speed tests (later v0.4.0 features). Config secrets are included in
  backup only when the backup feature defines it.

## Technical decisions

- Parser and model placement: put pure-Kotlin share-link, subscription and QR payload
  parsing in `app.taildots.vpn.config` with GPL-3.0 attribution where adapted from
  Unbraid conventions. Parsing performs no network lookups, runs off the main thread,
  caps a single link at 8 KiB and a config text at 64 KiB, strips a UTF-8 BOM, tolerates
  standard and URL-safe Base64 without padding, rejects malformed `%` escapes and reports
  the offending field or query key without echoing link contents, credentials, UUIDs or
  query values.
- Supported protocols: VLESS (UUID, flow `xtls-rprx-vision` when present, TLS/Reality),
  Trojan (password, TLS/Reality), VMess (Base64 JSON and URI forms, alterId only 0,
  security AES-128-GCM/ChaCha20-Poly1305/auto/none), Hysteria2 (`hysteria2://` and
  `hy2://`, password or auth query, optional obfs, up/down and port hopping when sing-box
  supports them) and AnyTLS (password, TLS). Map the sing-box fields: server, port,
  TLS with SNI/server name, ALPN, certificate pinning when present, uTLS fingerprint,
  Reality public key and short id, WebSocket path and headers, gRPC service name,
  HTTPUpgrade, HTTP/2, QUIC where the protocol supports it, early data and supported
  multiplex fields. Reject unknown protocol schemes, missing required fields, invalid
  ports, invalid UUIDs, invalid Base64 and unsupported or malformed query options with a
  readable message; cosmetic parameters such as remarks may set the default name.
- Compilation: every imported config compiles to a sing-box outbound validated with
  libbox before saving or applying, using the same tag rules and route DNS behavior as
  `own-vpn-proxies` (route DNS through the route's tunnel, `9.9.9.9` fallback when no
  config DNS is given). Only routes referenced by the active profile compile; an
  unavailable imported route that is unreferenced does not block Connect. Referencing
  one while disconnected enters block-all with the route error on Connect; referencing it
  while connected fails live apply and rolls back.
- Secrets and storage: link text, config JSON, credentials, UUIDs, passwords, obfs
  settings, subscription URLs and entry fingerprints live only in the Keystore-sealed
  `VpnStore`; no secret enters Room, preferences, logs, notifications, semantics, saved
  instance state or error text. Fields are masked in forms. URL paths and query strings
  are treated as secrets and never logged. Route rows show only the protocol badge,
  sanitized name, non-secret host/port summary and an insecure-TLS warning when
  applicable.
- Naming and identity: prefilled route name comes from the link fragment/remarks and is
  sanitized (control and bidi characters removed, trimmed, grapheme-safe shortened to
  128 characters, falling back to `<protocol> · <host>`), then made unique among route
  names under the shared 1-24 character display-name rule. Duplicate imports of the same
  link are detected by fingerprint; saving offers to update the existing route instead
  of creating a duplicate.
- QR reading: add `com.google.zxing:core:3.5.3` (Apache-2.0) for offline QR decoding only.
  Use the system camera app through `ActivityResultContracts.TakePicture` with a cache
  file exposed by the existing FileProvider authority, and the photo picker for gallery
  images; declare no camera permission and use no Play services. Delete the temporary
  capture after decoding, clean abandoned captures on start, cap decoded payloads at the
  link limit, and accept only supported share links or HTTPS subscription URLs from a QR
  code with a readable rejection otherwise.
- Subscription source: a stored group has a stable id, editable name, sealed HTTPS URL,
  last updated time, last error, optional HTTP ETag/Last-Modified validators and the
  cached parsed entries (each with a stable sealed fingerprint, protocol, non-secret
  label and sealed config). Only `https://` URLs are accepted; `http://`, other schemes
  and malformed URLs are rejected with an explanation. Fetch directly from the phone
  with a 2 MiB response cap, at most 5 redirects that stay on HTTPS, a timeout, no
  background polling, and no logging of URL or body. Supported bodies are Base64 or
  plain newline-separated share links, or sing-box JSON (`outbounds` array or a single
  outbound object) limited to the five supported protocols. A body that fetches but
  parses partially shows valid entries and per-line reject counts without echoing lines.
- Refresh behavior: fetch manually on **Refresh** and when connecting if the cached list
  is missing or older than 24 hours; a fresh failed refresh keeps the last successful
  list and shows the error and age. Entries match across refreshes by stable fingerprint
  so existing routes keep their ids, names and all profile/app/website references;
  changed configs update in place, new entries appear unselected in the subscription's
  picker list, and removed entries mark their routes unavailable with a
  no-longer-in-subscription reason instead of deleting them. An update that would enable
  insecure TLS or change a protocol in a way that needs confirmation is held with an
  explicit review state until the user confirms; the previous working config stays.
- Route editing: a saved imported route can be renamed and its config replaced in place
  from a new link or QR code, keeping its id and references. Replacement validates and
  compiles first, confirms when the new config needs insecure-TLS confirmation, and while
  connected applies live with rollback; failure keeps the old config and secret. The old
  secret is overwritten and removed from storage on success. Removing a route follows
  the shared reference rule, including subscription-backed routes.
- Insecure TLS: configs that disable certificate verification (`allowInsecure`,
  `insecure=1`, `skip-cert-verify`) are accepted only after a warning dialog naming the
  weakness and an explicit **Import anyway** confirmation; cancel stores nothing. A
  confirmed route keeps a persistent insecure-TLS warning in its row and settings, and
  every config replacement or subscription update that would turn it on asks again.
- Subscription entry selection: adding a subscription does not create routes
  automatically. The subscription page lists its entries with protocol badge, sanitized
  label and selection state; **Add selected** creates routes for the chosen entries as a
  single live-apply command, and **Refresh** updates existing routes in place. Removing a
  subscription source follows the reference rule for its routes and deletes its sealed
  URL and cache after confirmation; unreferenced routes can be removed with it.
- Live behavior and concurrency: import, replacement, subscription refresh, subscription
  removal and route changes are serialized with Connect, Disconnect, Pause and profile
  commands; stale fetch results never overwrite newer changes. While connected, a route
  change follows the `vpn-slot-engine` live apply and rollback policy and enters
  block-all only if rollback also fails. Fail-closed errors name the route and reason
  without config content.

## Surfaces, flows and states

- Entry points: the VPN page Routes tab **Add route** chooser gains **Config link / QR**
  and **Subscription URL** beside the existing route types. A **Subscriptions** row in the
  Routes tab lists stored subscription sources with entry counts and last refresh state.
  All import screens and sheets open inside the VPN page flow; no new bottom tab or
  navigation destination, bottom navigation stays hidden, and back closes the active
  sheet then returns to the VPN page.
- Config link / QR flow: a paste field for the link, **Scan QR** with **Take photo** and
  **Choose picture**, a name field prefilled from the link, inline validation, an
  insecure-TLS confirmation dialog when needed, and **Save**. QR scan states are
  loading, decoded, unsupported content, unreadable image and cancelled; QR decode
  errors never echo the QR payload. Saving returns to the Routes tab with the new route
  row or an error banner.
- Imported route row: protocol badge (`VLESS`, `Trojan`, `VMess`, `Hy2`, `AnyTLS`),
  sanitized name, host/port summary, insecure-TLS badge when applicable, unavailable
  badge and one-line reason when stale, and a settings icon opening a dialog to rename,
  **Replace config** (link or QR) and **Remove**. Default selection stays in the status
  card's **Default route** chooser, not on route rows.
- Subscription flow: enter HTTPS URL and name, save; the app fetches and validates, shows
  a loading state, then opens the subscription page with the entry list and errors for
  rejected lines when partial. The subscription page shows name, last updated time,
  refresh state, per-entry selection and **Add selected**, **Refresh** and **Remove
  subscription**; empty subscriptions, fetch errors with cached list, all-lines-invalid
  and quota/size errors have explicit states. Refreshing from the page or connecting
  updates labels in place.
- Route states: available, unavailable with reason (subscription entry removed, held
  update needs confirmation, invalid after refresh), insecure warning, applying, rollback
  and blocked banner shared with the VPN page. Subscription states: never fetched,
  cached, refreshing, refresh failed, entry changes pending review.
- Error surfaces are inline in the active sheet or an error banner naming the route or
  subscription; notifications and VPN status summaries never include config secrets,
  URLs, hosts or queries.

## Error and edge cases

- Unsupported scheme, malformed link or Base64, missing required field, invalid UUID,
  invalid port, unsupported query option or config over the size cap: inline error
  naming the field without echoing values, nothing saved. QR payload over the cap or not
  a supported link or HTTPS subscription URL is rejected with a readable message.
- Insecure TLS confirmation cancelled: nothing saved and the previous route/config stays.
  A subscription refresh or config replacement that would enable insecure TLS waits in
  review; Connect with that route waits or fails closed with the review reason, never
  silently applying the insecure config.
- Subscription URL rejected: non-HTTPS, malformed, login/redirect loop, more than 5
  redirects, redirect leaving HTTPS, response over 2 MiB, timeout or wrong content type
  show a readable error and keep the previous cached list; no request body or URL is
  logged. Partial parse shows valid entries with a count of rejected lines.
- Refresh races: a slow refresh finishing after a newer manual refresh, sign-out-style
  removal, route edit or profile switch is discarded; removed entries never delete
  referenced routes and leave them unavailable with the reason. A route removed while a
  subscription refresh is fetching stays removed.
- Config replacement: invalid new config, failed compile, live apply failure or cancelled
  confirmation leaves the old config, route id and references untouched. Replacing a
  route while its subscription entry was removed updates it and clears the unavailable
  state if the new config validates.
- Reference and removal rules: removing a route referenced by a profile default, app
  assignment or future website rule is refused with referencing names; removing a
  subscription source checks all its routes and refuses while any are referenced, then
  removes unreferenced routes and the sealed source together.
- In-use or queued operations: removing, replacing or refreshing while connected is
  serialized with connection commands and follows rollback/block-all; a failed rollback
  enters block-all and Disconnect/Pause remain available. Disconnect during a fetch
  cancels or discards it without changing the stored list.
- Storage corruption: corrupt or truncated sealed store follows `vpn-slot-engine`
  quarantine and confirmed reset; a stored route or cached subscription entry that no
  longer parses marks that entry unavailable with a readable reason and never crashes or
  overwrites silently. Expired or missing route configs remain visible and removable.
- Back, rotation and process death: back closes sheets in order; unsaved links, QR
  payloads, config text and subscription forms stay out of saved instance state and are
  discarded on cancellation. The camera capture file is cleaned after decode or when
  abandoned; a restored camera launch result is handled once and never reused across
  routes.
- Secret hygiene: config text, UUIDs, passwords, subscription URLs, response bodies and
  QR payloads are absent from logs, exception text, notifications, Room, semantics and
  saved state; errors name fields and line numbers only.

## Files and modules

- `android/app/src/main/kotlin/app/taildots/vpn/config/**`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnModels.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnStore.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnController.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnRuntime.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/Compiler.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnEngine.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/LibboxVpnEngine.kt`
- `android/app/src/main/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/vpn/**`
- `android/app/src/main/kotlin/app/taildots/di/AppModule.kt`
- `android/app/src/main/AndroidManifest.xml`
- `android/app/src/main/res/xml/**`
- `android/app/src/main/res/**`
- `android/app/build.gradle.kts`
- `android/gradle/libs.versions.toml`
- `android/app/proguard-rules.pro`
- `android/app/src/test/kotlin/app/taildots/vpn/**`
- `android/app/src/test/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/test/kotlin/app/taildots/ui/**`

## Done criteria

- [ ] Parser tests cover valid VLESS, Trojan, VMess (JSON and URI), Hysteria2/hy2 and
  AnyTLS links with TLS/Reality, WebSocket, gRPC, HTTPUpgrade, HTTP/2, QUIC, uTLS,
  SNI/ALPN, flow, early data and mux fields; every rejected malformed, oversized,
  unknown-option, invalid-UUID, invalid-port and unsupported-scheme case; name
  sanitization and no link contents or secrets in errors.
- [ ] Subscription tests cover Base64, plain link list and sing-box JSON parsing, HTTPS-only
  enforcement, redirect limit and HTTPS retention, size cap, timeout/network failure,
  partial parse counts, cached-list retention on failure, stable fingerprint matching,
  in-place updates, removed entries marked unavailable, new entries unselected and no
  secrets in errors or logs.
- [ ] Compiler tests cover sing-box outbound generation and libbox validation for all
  five protocols and supported transports, route DNS through tunnel, insecure-TLS
  confirmation gating, referenced versus unreferenced unavailable routes and multi-route
  active configs.
- [ ] Store and controller tests cover sealed storage of links, configs, subscription
  URLs and caches; add/replace/rename/remove live reload and rollback; duplicate
  detection; reference refusal for routes and subscriptions; serialized refresh/edit/
  connect commands; stale fetch discard; and `VpnStore` corruption handling.
- [ ] QR tests cover photo and picture decode paths, unsupported payloads, oversized
  payloads, abandoned capture cleanup and no camera permission in the manifest.
- [ ] Compose UI tests cover the Add route chooser entries, link/QR form and scan states,
  insecure-TLS dialog, imported route row badges/edit dialog, subscription add/list/
  refresh/selection/removal states, review-pending state, error banner, back navigation
  and hidden bottom navigation; no secret text appears in semantics or saved state.
- [ ] Log, notification and saved-state review confirms no config text, UUIDs, passwords,
  subscription URLs, response bodies or QR payloads leak.
- [ ] `./scripts/test.sh` and `./scripts/build.sh` pass.
- [ ] Manual Android 13+ arm64 device test: import a real VLESS Reality link, a Trojan
  link and an Hysteria2 link by paste and by QR photo/picture, add a subscription URL
  with several servers and refresh it, verify traffic exits through each route, verify
  insecure-TLS warning and confirmation, replace a route's config live, confirm removed
  subscription entries become unavailable, and check no traffic leaks.
