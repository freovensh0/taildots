---
feature: vpn-providers
release: v0.4.0
status: In progress
---

# VPN providers

## Purpose and out of scope

Add VPN provider sign-ins, server catalogs and provider-specific connection options to the
VPN page built by v0.3.0. Users sign in with provider accounts they already have, pick a
server or let taildots pick a low-load one, and add the resulting connection as a route in
the shared route catalog where default selection, per-app routing and later website routes
use it like any other route.

- **NordVPN**: username and password sign-in with NordLynx (WireGuard), OpenVPN UDP/TCP,
  Double VPN and Onion over VPN servers.
- **Mullvad**: account-number sign-in with WireGuard, Shadowsocks disguise and the
  provider's multi-hop relays.
- **PIA**: username and password sign-in with WireGuard and OpenVPN servers.
- **IVPN**: account-number sign-in with WireGuard, V2Ray disguise, Kyber
  quantum-safe session keys and the provider's own multi-hop.
- **AirVPN**: API-key sign-in with WireGuard and OpenVPN, including Automatic protocol
  selection that falls back to OpenVPN TCP, and one-config-per-location import when no
  API key is used.
- **ExpressVPN**: activation-code sign-in with its WireGuard/OpenVPN locations.
- **Surfshark**: one-time WireGuard key sign-in with the account's server list.
- **Windscribe**: single WireGuard config import with the account's server list.
- **Proton VPN**: WireGuard config import (Free plan included), Proton account sign-in
  with password and 2FA code, and an optional third-party server list that is off by
  default.

Out of scope:

- Subscription URLs, remote config fetching, QR scanning and VLESS, Trojan, VMess,
  Hysteria2 or AnyTLS links (`config-import`).
- Generic DNS filters, per-website routes, app blocking, local names and Via chains
  (later v0.4.0 features); provider-native blocking switches are in scope here.
- Provider-run apps, provider server lists as separate local servers, or importing own
  WireGuard, OpenVPN, Shadowsocks and SOCKS5 configs (v0.3.0).
- NetBird, WireGuard providers outside the list above, and provider APIs used for
  anything other than the connection itself.
- Background catalog polling, push notifications from providers, provider loyalty or
  account management, and managing the account's other devices beyond releasing this
  phone's own device slot.

## Technical decisions

- Adapted provider stack: port Unbraid's `Provider` interface, `Http`, `Catalog`,
  `KeyProvider`, `Limits`, `Models` and the per-provider objects into
  `app.taildots.vpn.provider` with GPL-3.0 attribution. Keep pure Kotlin HTTP with
  `HttpURLConnection` and `kotlinx.serialization`; no new dependency. Every network call
  runs off the main thread, caps response bodies at 8 MiB, retries one transient DNS
  failure, never quotes parsed input in errors and never logs credentials, tokens, keys,
  configs or endpoints.
- Accounts and options: provider sessions (tokens, opaque account blobs, device ids,
  WireGuard keys, captured configs) and provider options (MTU, junk packets, disguise,
  entry, port, key rotation, blocking switch, Proton third-party list) live only in the
  Keystore-sealed `VpnStore`. They never enter Room, preferences, saved instance state,
  notifications, logs or backups. Password and code fields are masked and never
  saveable. A corrupt store keeps the `vpn-slot-engine` quarantine and confirmed-reset
  behavior.
- Sign-in: each provider exposes its own fields and help text, matching Unbraid exactly:
  NordVPN username/password; Mullvad account number; PIA username/password; IVPN account
  number; AirVPN API key; ExpressVPN activation code; Surfshark WireGuard key; Windscribe
  WireGuard config; Proton email/password with an optional 2FA code. Challenges (2FA or
  captcha) pause the form, ask for the requested field with the challenge image or text
  when present, and resubmit the same sign-in with hidden keep values. When every device
  slot is taken, explain how many are in use and offer to sign out the account's other
  devices only after explicit confirmation, then retry. Credentials are checked with the
  provider before an account is stored.
- Provider pages: a signed-in provider page shows the account name, plan and expiry when
  the provider reports them, this phone's device name and slot, connections or devices
  in use against the provider's limit when known, key setup status after a fresh sign-in,
  key rotation and quantum-safe key state (IVPN/Proton where supported), provider help
  links, and its settings: MTU (Default 1280, 1320, 1360, 1380, 1400 or 1420), junk
  packets (off by default; five random 30-100 byte packets before each handshake), entry
  address, WireGuard port or Automatic, disguise mode (off, V2Ray or Shadowsocks when the
  provider offers it), key rotation interval (1, 3, 7, 14 or 30 days, or Never),
  provider-native blocking switch where the provider has one, and the Proton third-party
  server list toggle. Advanced settings sit under their own expander.
- Server selection: each provider route chooses a location (country/city, provider
  region id) and optionally a pinned server. Without a pin, connecting picks the best
  server for the location, preferring the provider's published load only when the
  provider publishes real load data; providers without load never show lowest-load claims
  or 0%. The picker lists countries and cities from the cached catalog, supports search
  and shows up to 20 servers best first for a manual pin, with protocol choices the
  provider offers (for example NordLynx, OpenVPN UDP/TCP, Double VPN, Onion over VPN;
  AirVPN Automatic, WireGuard or OpenVPN TCP). Pinned servers are stored by stable host;
  if a refreshed catalog no longer offers a pinned server the route fails with a
  no-longer-offered message instead of using an older copy. One-key providers keep their
  last server across reconnects.
- Catalog refresh: fetch the country/city/server list on sign-in, on manual **Refresh**
  and when connecting if the cached list is missing or stale for that provider; there is
  no background polling. The last successful list is cached sealed for offline use; a
  failed refresh keeps the cached list and shows the error and age. Server verification
  rules follow Unbraid: Proton servers imported from a config are checked against that
  trusted config, and saved tunnels for providers that require trusted keys are rechecked
  before reuse. The third-party gluetun server list for Proton is off by default, shows
  its source and age, and warns before enabling.
- Failover and rotation: if a server does not come up, try the server's other advertised
  ports and entry addresses in order, then, for unpinned automatic selections, try
  another server that matches the same location and protocol; pinned servers and
  imported configs keep their server and never switch silently. Failure of every
  candidate produces a readable route error and the existing fail-closed policy. AirVPN
  Automatic uses WireGuard first and switches that route to OpenVPN TCP for the current
  network session when every WireGuard port fails; it resets when the network changes or
  the VPN restarts and is never used together with a Via. Key rotation runs when
  connecting and on an explicit action, follows the chosen interval (Unbraid defaults:
  IVPN asks for a fresh quantum-safe key when its key is a week old, Proton and others
  per provider), saves each completed step through the sealed store, and waits for the
  provider's key-setup period before treating a fresh key as live.
- Provider-native blocking: where the provider offers its own blocking (for example
  IVPN AntiTracker lists or another provider's threat/ad blocking), the provider page has
  its switch and each route can override it. It compiles to the provider's in-tunnel
  blocking resolver; providers without a switch show a one-line explanation pointing to
  the general DNS filter feature instead of a fake toggle.
- Routes and compiler: signing in does not add routes. Adding a provider route creates a
  shared-catalog route entry with a stable id, a unique 1-24 character name, the
  provider, location, optional pinned server, protocol choice and non-secret summary
  (provider badge, server or location, type). Provider account blobs stay shared by
  reference and are never copied into route entries. The compiler emits the matching
  sing-box outbound per route (WireGuard with resolved keys, endpoint, MTU, junk and
  disguise settings; OpenVPN profile for providers that use it; native multi-hop hops;
  provider blocking DNS where enabled) and reports provider limits before apply. Only
  routes referenced by the active profile's default or app assignments compile;
  unreferenced unavailable routes stay visible and removable.
- Limits and revocation: check known provider connection or device limits against the
  active profile's routes before connecting or applying a live change; over-limit apply
  fails with the provider, limit and in-use count instead of dropping or moving routes.
  After a tunnel dies, ask the provider whether this phone's session was revoked; a
  confirmed revocation signs the account out locally, marks its routes unavailable with
  a clear reason, and follows the existing live apply rollback or fail-closed policy. A
  revoked or unreadable check that is not confirmed keeps the route state and shows the
  connection error.
- Sign-out and removal: signing out first releases this phone's device slot or session
  at the provider best-effort and reports if that failed while still forgetting the
  account locally. Before removing the account's routes, check profile default, app,
  website and other references; if any exist, refuse with the referencing profile/route
  names until they are cleared. Confirmed sign-out deletes the sealed account blob and
  its routes; while connected it follows the same live apply and rollback rules as route
  changes. A later sign-in to the same provider never reuses a released slot silently
  and protects a newer session when an older one signs out.
- Live behavior and concurrency: provider sign-in, refresh, option changes, route add or
  remove, key rotation and sign-out are serialized with Connect, Disconnect, Pause and
  profile commands. While connected, changes validate and apply with live reload and
  rollback, entering block-all only if rollback also fails. Applying a provider route
  whose account is missing or whose server cannot resolve fails closed and names the
  provider and reason. No provider secret appears in notifications, VPN page summaries
  or errors.

## Surfaces, flows and states

- VPN page access: the existing VPN page gains a **Providers & servers** row in the Routes
  tab (and the status card when no provider is set up) that opens an in-flow provider
  screen inside the VPN page flow; no new bottom tab or navigation destination, and the
  bottom navigation stays hidden throughout, as with the app selector.
- Provider list: signed-in providers with logo/initial, name, account label, status
  (Signed in, Refreshing, Expired, Signed out) and route count; **Add connection** opens
  the provider chooser listing all supported providers with a short description and its
  sign-in hint. Tapping a signed-in provider opens its page; a row menu offers Refresh
  and Sign out.
- Sign-in form: provider-specific fields (masked where secret; file fields for Windscribe
  and Proton configs; paste and file options), inline validation, network error with
  retry, challenge step (code or captcha), slots-full confirmation, cancel and back that
  discard input without saving. Success returns to the provider page and starts the
  first catalog refresh.
- Provider page: account/plan/device/limit summary, settings sections and expanders,
  **Refresh** with last-updated time and cached-list notice, **Protect** switch where
  available, Proton third-party toggle, **Sign out**, and **Add route**. The page shows a
  loading state while provider facts load, a key-setup notice after fresh sign-in and
  readable errors when a fact or refresh fails without hiding cached values.
- Add route flow: keep or edit the route name prefilled from the chosen location/server,
  choose location (country/city) and Automatic or a pinned server from the picker,
  choose a protocol when the provider offers more than one, then **Save**. The new route
  appears in the Routes tab with its provider badge, location or server, pin marker,
  unavailable badge and reason when applicable, and a settings icon that edits its name,
  location, pin, protocol and route-level blocking override with live apply and rollback;
  **Remove** follows the shared reference rule.
- Server picker: search by country, city or server name; location rows show country and
  city; a location opens its server list with load when the provider publishes real
  load, latency or quality facts when available, pin action, protocol choice and an
  Automatic option at the top. Empty, loading, search-no-match and refresh-error states
  are explicit.
- Provider states: signed out, signing in, challenge required, slots full, signed in and
  refreshing, signed in with cached catalog, refresh failed, key rotating, key setup
  pending, expired or revoked, over limit, route unavailable, sign-out in progress, error.
  Applied-while-connected changes show applying then success or an error banner naming
  the provider and reason, staying connected on rollback and entering **Blocked** only if
  rollback fails.
- Errors never include passwords, tokens, keys, config contents or provider response
  bodies. Provider names and non-secret endpoints are the most specific details shown in
  route rows, status text, notifications and the VPN page summary.

## Error and edge cases

- Wrong credentials, expired account, rejected activation code or malformed API key:
  inline sign-in error from the provider, stay on the form, nothing stored. A 429 means
  too many attempts with a wait-and-retry message. Network failure and server 5xx show a
  retryable error without losing the typed non-secret state.
- Challenge cancelled or unanswered: no account stored, form restored; wrong code shows
  the provider error and asks again where the provider allows retries. A captcha image
  that fails to load offers text or retry without leaking the rest of the sign-in data.
- Slots full: explain the in-use limit and offered device release; cancel stores nothing
  and does not touch the account's other devices; confirm releases them and retries once.
- Missing or unreadable provider reply or malformed JSON: fixed error without echoing the
  body; cached catalog and saved routes remain. Oversized reply rejected at the 8 MiB cap.
- Sign-out while connected with referencing routes: refuse with the names of references
  and keep the account and connection; after references are cleared, sign out applies
  live and rolls back on failure. If the provider cannot be reached during sign-out, the
  account is still removed locally and the failure to release the device slot is
  reported; a later sign-in never ends up sharing another session silently.
- Pinned server removed from the refreshed catalog, provider protocol disabled for that
  server, disguise unsupported by the chosen server, key insufficient for the chosen
  protocol: the route is marked unavailable with a readable reason, never silently
  re-pointed; reconnect while disconnected enters block-all if referenced, live apply
  rolls back.
- All candidate ports, entries and servers fail, or WireGuard fails everywhere on an
  Automatic AirVPN route: try OpenVPN TCP where allowed, report the route error when
  every fallback fails, and keep fail-closed behavior. Junk packets, MTU extremes,
  disguise or entry choices that the server rejects surface as a connection error that
  names the setting to change.
- Key rotation fails or is interrupted: the previous working key stays until a complete
  new key is saved; a fresh key during the provider setup window shows a short
  "finishing setup" state and retries before reporting failure. A revoked session
  detected after a tunnel dies explains the sign-in again path and never reuses old keys.
- Provider limit reached when connecting or applying: fail before starting the extra
  tunnel, list the provider, its limit and current use, and keep the previous working
  config. An account plan downgrade that disables servers or protocols marks affected
  routes unavailable after refresh.
- Proton third-party list enabled without warning confirmation: reject enabling until
  the warning is accepted; a failed fetch keeps the previous source and shows the error;
  Secure Core and Tor servers are never listed through the account sign-in path. Proton
  config files whose server does not match the imported file are rejected with a clear
  message.
- Corrupt sealed store: follow `vpn-slot-engine` quarantine and confirmed reset; never
  overwrite provider accounts automatically. Corrupt or truncated cached account/catalog
  data marks the provider unavailable with a sign-in-again action and stores nothing new.
- Back and rotation: back closes the provider sheet, then the provider list, then returns
  to the VPN page; unsaved forms and secrets are discarded and never written to saved
  instance state. Rotation during an active sign-in or refresh keeps the in-flight
  operation bound to its form state or cancels it without partial storage.
- Secret hygiene: provider secrets and response bodies are absent from logs, exception
  text, notifications, semantics, saved state, Room and backup; no provider endpoint or
  account label enters a notification.

## Files and modules

- `android/app/src/main/kotlin/app/taildots/vpn/provider/**`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnModels.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnStore.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnController.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnRuntime.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnState.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/Compiler.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnEngine.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/LibboxVpnEngine.kt`
- `android/app/src/main/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/vpn/**`
- `android/app/src/main/kotlin/app/taildots/di/AppModule.kt`
- `android/app/src/main/AndroidManifest.xml`
- `android/app/src/main/res/**`
- `android/app/build.gradle.kts`
- `android/app/src/test/kotlin/app/taildots/vpn/**`
- `android/app/src/test/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/test/kotlin/app/taildots/ui/**`

## Done criteria

- [x] Sign-in and catalog tests with fake HTTP cover every provider's fields,
  successful sign-in and catalog parsing, wrong credentials, 429, network and parse
  failures, challenges (code and captcha), slots-full confirm/cancel, Proton config
  matching and third-party list warning, and no secret or response body in errors or
  logs.
- [ ] Provider model tests cover server selection (auto load when published, no fake load
  for providers without it, manual pin, search, protocol choice), pinned-server removed,
  one-key reconnect behavior, port/entry failover, AirVPN Automatic fallback and reset,
  Proton trusted-config verification, and key rotation including setup-window handling.
- [ ] Compiler tests cover sing-box output for each provider and transport (NordLynx,
  OpenVPN UDP/TCP, Double VPN, Onion over VPN; Mullvad WireGuard, Shadowsocks disguise
  and native hop; PIA; IVPN WireGuard, V2Ray, Kyber and native hop; AirVPN WireGuard,
  OpenVPN and Automatic; ExpressVPN; Surfshark; Windscribe; Proton), junk packets, MTU
  bounds, provider blocking resolver and per-route override, and referenced versus
  unreferenced unavailable routes.
- [ ] Store and controller tests cover sealed provider account and option storage, no
  secrets in Room/backups/saved state, catalog refresh on sign-in/manual/connect and
  offline cache, live apply and rollback for options/routes/sign-out, limit enforcement,
  revoked-session handling, sign-out reference refusal, device-slot release failure,
  and serialized rapid commands.
- [ ] Compose UI tests cover the Providers & servers entry, provider chooser, every
  sign-in form, challenge and slots-full dialogs, provider page loading/error/settings,
  server picker loading/empty/search/pin/protocol states, Add route and route edit
  dialogs, error banner, back navigation and hidden bottom navigation; no secret text
  appears in semantics or saved state.
- [ ] Log, notification and saved-state review confirms no provider credentials, tokens,
  keys, configs, endpoints or response bodies leak.
- [ ] `./scripts/test.sh` and `./scripts/build.sh` pass.
- [ ] Manual Android 13+ arm64 device test: sign in to a real provider account, refresh
  its catalog, pick an automatic and a pinned server, add a route, verify traffic exits
  through it, test Double VPN/Onion, IVPN V2Ray/Kyber, Mullvad Shadowsocks disguise and
  AirVPN Automatic fallback where accounts exist, confirm provider blocking, verify
  limits, sign out and confirm routes/device slot cleanup, and check no traffic leaks.
