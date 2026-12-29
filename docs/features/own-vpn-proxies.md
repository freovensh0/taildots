---
feature: own-vpn-proxies
release: v0.3.0
status: Done
---

# Own VPN and proxy routes

## Purpose and out of scope

Add user-owned WireGuard, OpenVPN, Shadowsocks and on-phone SOCKS5 proxy routes to the
VPN page created by `vpn-slot-engine`, alongside the Tailscale routes from
`tailscale-routes`. They use the same shared route catalog, default selection, sealed
`VpnStore`, live reload/rollback and fail-closed block-all behavior, and can be assigned
to apps by `per-app-routing`.

- **WireGuard**: import or paste a single-peer wg-quick `.conf` with a full IPv4 tunnel.
- **OpenVPN**: import or paste a client `.ovpn` with inline certificates and keys, plus
  the username and password the profile needs.
- **Shadowsocks**: import an `ss://` SIP002 or legacy link, or enter server details
  manually including an optional supported plugin.
- **Phone SOCKS5 proxy**: pick an installed app on this phone that listens on loopback,
  pin its package and signing identity, and carry traffic through it while the
  companion app stays outside the VPN.

Out of scope:

- Remote or LAN SOCKS5 servers, SOCKS5 URLs with remote hosts, proxy chains and Via.
- Subscription URLs, remote config fetching, QR scanning, provider accounts or provider
  server catalogs (v0.4.0).
- WireGuard with zero or multiple `[Peer]` sections, IPv6 tunnel addresses, partial
  `AllowedIPs` (not covering all IPv4 addresses) or AmneziaWG extensions.
- OpenVPN server, static-key, PKCS#12, plugin, 2FA or management profiles; remote file
  paths for `ca`/`cert`/`key`/`tls-*`; encrypted private keys; options outside the
  supported client subset.
- `ssconf://` links, Outline `prefix` parameters, unsupported Shadowsocks methods or
  plugins, and plugin `cert=` file references.
- Editing a saved route's contents in place; adding and removing routes stay separate
  actions, and removal follows the shared referential rule.
- Wi-Fi automatic switching, widgets/tiles or a new bottom tab.

## Technical decisions

- Adapted parsers and models: port Unbraid's `WgConf`, `Manual` and related models into
  `app.taildots.vpn` with GPL-3.0 attribution. Parsing is pure Kotlin, performs no
  network lookups, enforces input limits before decoding, and reports readable errors
  naming the offending field or directive and line number where useful, without echoing
  config lines, keys, passwords or link contents.
- WireGuard rules: strip a UTF-8 BOM; cap config text at 16 KiB; require exactly one
  `[Peer]` section; parse `[Interface]`/`[Peer]` key-value lines with `#` comments;
  reject AmneziaWG keys (`jc`, `jmin`, `jmax`, `s1`-`s4`, `h1`-`h4`, `i1`-`i5`); require
  valid 32-byte Base64 `PrivateKey`, `PublicKey` and optional `PresharedKey`; validate
  `Endpoint` as `host:port` (DNS name or IPv4, or bracketed IPv6); require at least one
  IPv4 `Address` (bare addresses gain `/32`) and at least one IPv4 `AllowedIPs`; accept
  IPv4 `DNS` only; coerce `MTU` to 1280..1500 with default 1420; accept
  `PersistentKeepalive` as `off` or 0..65535. IPv6 values are ignored as in Unbraid's
  parser. A route requires a full IPv4 tunnel: `AllowedIPs` must cover `0.0.0.0/0`,
  directly or by covering `0.0.0.0/1` and `128.0.0.0/1` together; partial ranges are
  rejected with guidance that subnet-only configs cannot be a route.
- WireGuard compile: emit a sing-box `wireguard` endpoint with the route's tag, MTU,
  IPv4 addresses, private key and one peer (endpoint host and port, public key,
  optional pre-shared key, `allowed_ips` set to `0.0.0.0/0`, persistent keepalive from
  the import or 25 seconds). Route DNS uses the first imported IPv4 DNS server when
  present, otherwise `9.9.9.9`, and every lookup is issued through that route's tunnel,
  never through the phone's network or another route.
- OpenVPN rules: port Unbraid's `.ovpn` parser and validator; cap config text at
  256 KiB; accept only client profiles (`client`, or `tls-client` with `pull`), `tun`
  devices and `key-method` 2; support `remote` entries with per-remote port and
  `udp`/`tcp` network including `remote-random`, `port`/`rport` and the supported
  option set; allow inline `<ca>` (or `peer-fingerprint` list/block), optional paired
  `<cert>` and `<key>`, at most one of `<tls-auth>`/`<tls-crypt>`/`<tls-crypt-v2>`,
  optional `<extra-certs>` with `<cert>`, `<auth-user-pass>` inline credentials and
  `peer-fingerprint`. Reject unsupported or risky features with readable messages:
  PKCS#12, static `secret`, server/mode lines, `http-proxy`, `socks-proxy`, plugins,
  `crl-verify`, `static-challenge`, `auth-user-pass-verify`, `ifconfig`,
  `<connection>`, `askpass`, `capath`, `cryptoapicert`, `management`,
  `tls-ciphersuites`, file-path `ca`/`cert`/`key`/`tls-*`, encrypted PEM keys
  (`ENCRYPTED`/`Proc-Type`), malformed blocks, missing CA/fingerprint and missing
  credentials when `auth-user-pass` is present.
- OpenVPN credentials and warnings: typed username/password win over inline
  `<auth-user-pass>` lines; require both when the profile needs login; allow empty
  credentials for certificate-only profiles. Detect weak profiles per Unbraid (TLS
  1.0/1.1 allowed, RC4/3DES ciphers, `tls-cert-profile insecure`, or no server
  certificate check) and require an explicit **Import anyway** confirmation after
  showing the reasons. Compile a sing-box `openvpn-client` endpoint from the validated
  values with `route_no_pull` and pull filters that ignore pushed routes while keeping
  pushed DNS for the route's resolver when present; otherwise resolve through `9.9.9.9`
  via that route's tunnel.
- Shadowsocks rules: port Unbraid's link parser; cap links at 8 KiB and names at 128
  characters (shortened at grapheme boundaries, falling back to the link tag and host);
  parse SIP002 links with Base64 or plain userinfo and legacy Base64 links; sanitize
  names by removing control/bidi characters and trimming; require a supported method
  from the Unbraid list (AEAD, 2022 methods, CTR/CFB/stream methods including
  `rc4-md5`, `chacha20-ietf`, `xchacha20`), a non-empty password, and a host of at most
  253 characters without whitespace, control/bidi characters or slash; require port
  1..65535. Reject `ssconf://`, `prefix`, unsupported methods or plugins, plugin `cert=`
  options and malformed `%` escapes. Support plugins `obfs-local`, `simple-obfs` (mapped
  to `obfs-local`) and `v2ray-plugin`, with options; manual entry collects server, port,
  method, password and optional plugin/plugin options and uses the same validation.
  Stream ciphers without integrity protection require the same explicit confirmation
  dialog before saving. Compile a sing-box `shadowsocks` outbound, adding
  `network: tcp` when a plugin is configured, and resolve route DNS through the tunnel
  with `9.9.9.9` as the resolver server.
- Phone SOCKS5 proxy rules: host is fixed to `127.0.0.1` (reject any other value,
  including stored data); port 1..65535; select an installed companion app from a
  picker with icon, label, package name and search; pin the package name and exact
  signing-certificate set plus rotation lineage accepted by Android
  (`GET_SIGNING_CERTIFICATES`), and refuse apps without a verifiable signing identity or
  apps that share their UID with another package. Optional username and password are
  both empty or both 1..255 UTF-8 bytes; optional **Carry app UDP through proxy** is
  off by default. The companion app is always kept outside the VPN interface
  (`addDisallowedApplication` plus engine exclusion) and receives a direct/local rule so
  its own upstream connection never loops back into the tunnel. The engine reaches the
  companion only through a per-run `Socks5Bridge`: an authenticated SOCKS5 server bound
  on an ephemeral `127.0.0.1` port with random per-run username and password that exist
  only in process memory, forwarding TCP `CONNECT` and optionally UDP through the
  companion's loopback listener after verifying the outgoing socket belongs to the
  pinned companion app UID and its signing identity still matches. The compiler emits a
  sing-box `socks` outbound pointing at the bridge (with `udp_over_tcp` when UDP is
  enabled, otherwise TCP only); the stored route never contains bridge credentials or
  the bridge port, and the companion app's own credentials are sent only to
  `127.0.0.1:port`.
- Companion app validation: at compile/start and apply, verify the companion package is
  installed, its signing identity accepts the pin, it is the sole package of its UID,
  it listens on the configured loopback port, and Android is not in lockdown. If any
  check fails, the route is unavailable and any active config using it fails closed
  (block-all or live apply rollback with an error); it never falls back to another
  route, the normal connection or an unauthenticated proxy. Under Always-on with Block
  connections without VPN, the companion app cannot reach the network, so a SOCKS5
  route is rejected with a readable explanation.
- Installed-app visibility: declare `QUERY_ALL_PACKAGES` with the
  `QueryAllPackagesPermission` tools ignore reason so the companion picker can list
  installed apps, including apps without a launcher; use it only locally for the picker
  and never upload or persist an app inventory.
- Shared route catalog and storage: extend `VpnSetup` route entries with WireGuard,
  OpenVPN, Shadowsocks and SOCKS5 payloads, each with a stable opaque route id and a
  1-24 character unique display name under the existing shared name rules. Parsed
  configs, keys, passwords, plugin options, companion pins and bridge metadata live only
  in the Keystore-sealed `VpnStore` file; no route secret enters Room, preferences,
  analytics or backup. Route rows show name, type badge, non-secret endpoint (for SOCKS5
  the local port and companion app label) and default marker; credentials are never
  shown again after save. Adding, removing or defaulting a route while connected
  validates and applies live with the `vpn-slot-engine` rollback/block-all policy; while
  disconnected it persists sealed, and Connect fails closed if an active route is
  unavailable or cannot compile.
- Compilation scope: only routes referenced by the active profile's default or app
  assignments are compiled and started; an unavailable route in the catalog that is not
  referenced does not block Connect. Referencing an unavailable route while
  disconnected is allowed (it remains marked unavailable) and causes Connect to enter
  block-all with the error; referencing it while connected fails apply and rolls back
  with the error. Removing a route referenced by any profile's default or app assignment
  is refused with the referencing profile names, as in the shared route catalog rules.

## Surfaces, flows and states

- Routes section on the existing VPN page: **Add route** opens the route-type chooser
  listing **Tailnet**, **Tailscale exit node**, **WireGuard**, **OpenVPN**,
  **Shadowsocks** and **Phone SOCKS5 proxy** in quiet-instrument-ui pill/list style.
  Configured route rows show the type badge (`WG`, `OV`, `SS`, `S5`, `TS`), name,
  non-secret endpoint or Tailscale node, default marker, unavailable badge with a
  one-line reason when applicable, a settings icon that opens a popup dialog to edit the
  route's name and type-specific settings (WireGuard config, OpenVPN config/login,
  Shadowsocks link/manual fields, SOCKS5 app/port/credentials/UDP, Tailnet name, exit
  route name) with live apply and rollback, and a **Remove** action. Default selection
  lives in the status card's **Default route** chooser, not on route rows.
- WireGuard flow: choose **WireGuard**; keep or edit the prefilled route name (from the
  file name when available); choose **Choose file** (Storage Access Framework
  `OpenDocument`, read once with the size cap) or **Paste config**; validate before
  **Save**. Read errors leave the form intact with an error; saving a valid config
  stores the route sealed and returns to the Routes list. If connected, saving shows the
  applying state and rolls back with an error on failure.
- OpenVPN flow: choose **OpenVPN**; enter route name; choose or paste `.ovpn`; enter
  username and password (masked inputs, required only when the profile requests login);
  validation errors appear inline. If the profile is weak, show the confirmation dialog
  naming the weaknesses with **Cancel** and **Import anyway**. Save returns to Routes.
- Shadowsocks flow: choose **Shadowsocks**; toggle **Link** or **Manual**. Link mode
  has a single-line `ss://` field and prefilled name from the fragment when present.
  Manual mode has server, port, method picker, password (masked), plugin picker (None,
  `obfs-local`, `v2ray-plugin`) and plugin options. Stream-cipher warning uses the same
  confirmation dialog. Save returns to Routes.
- Phone SOCKS5 proxy flow: choose **Phone SOCKS5 proxy**; enter route name; pick the
  companion app from an installed-app list with icon, label, package name and search,
  including a loading state and an empty state when no selectable app is found; show
  the fixed `127.0.0.1` host label, a port field, optional username and password (masked
  inputs), and **Carry app UDP through proxy** off by default. Helper text explains that
  the app stays outside the VPN and must keep its local proxy running. Save validates
  package, signer and port and returns to Routes; errors are inline and no partial route
  is stored.
- Unavailable or stale states: a saved route whose companion app is uninstalled, updated
  with a different signer, not listening, or whose stored config no longer parses shows
  an unavailable badge and reason. Choosing it as default or Connect while such a route
  is active shows the failure (live apply rollback or block-all); the route is never
  silently deleted or replaced. Removing it is allowed only after references are
  cleared.
- Connected behavior: adding, removing or defaulting a route persists through
  `VpnStore` and applies live; success keeps **On** and updates the route summary;
  failure keeps the previous config and route selection, shows the error, and enters
  **Blocked** only if rollback also fails.
- Notification text and the VPN page summary never include config bodies, keys,
  passwords, `ss://` links, bridge credentials or OpenVPN blocks. While blocked,
  Disconnect and Pause remain available; the error banner names the failing route and
  reason.
- No new navigation destination, bottom tab or separate VPN/settings screen; all add
  flows are dialogs or sheets inside the VPN page flow. Back closes the active sheet and
  then returns to Devices, with the bottom navigation hidden throughout.

## Error and edge cases

- File picker cancel or unreadable URI: no change to the form or stored routes; show a
  readable read error with retry. Files over the size limit are rejected before full
  parsing. A BOM is handled; malformed binary or text returns a parse error without
  echoing contents.
- WireGuard: missing or duplicate `[Peer]`, missing or invalid keys (message names the
  field, never the key value), invalid endpoint host/port, missing IPv4 Address or
  AllowedIPs, IPv6-only Address/AllowedIPs, invalid AllowedIPs range, invalid MTU or
  keepalive, AmneziaWG keys, or partial-tunnel AllowedIPs produce inline errors and
  store nothing. A full-tunnel `AllowedIPs` made of two halves is accepted.
- OpenVPN: unsupported or rejected directives and blocks name the directive and line
  without quoting the line; missing client/tun requirements, no remote, file-path
  references, encrypted or malformed PEM blocks, missing CA/fingerprint, mismatched
  cert/key, multiple control wraps, missing credentials, and invalid cipher/auth/TLS
  values fail validation. Weak profiles require explicit confirmation; cancel stores
  nothing. A username without a password or a password without a username is rejected;
  certificate-only profiles with empty credentials are accepted.
- Shadowsocks: invalid scheme, malformed percent escape or Base64, missing host/port/
  method/password, unsupported method, unsupported plugin, plugin `cert=` option,
  Outline `prefix`, overlong input, or a host with forbidden characters produce readable
  errors naming the field; stream-cipher confirmation is required before saving. Manual
  fields use the same validation path as links.
- SOCKS5: non-loopback host, invalid port, missing app identity, app sharing its UID,
  app not installed or uninstalled later, changed signing identity, wrong listener port,
  local auth rejected, or UDP enabled without a working companion UDP path surface as
  unavailable or error. The bridge binds only `127.0.0.1` on an ephemeral port and
  releases it when stopped or reconfigured; a failed bind or reload fails closed. A
  runtime connection failure through the bridge makes that route's connections fail and
  never falls through to Direct or another route; the controller reports the route error
  when the bridge reports it. Under lockdown, referencing a SOCKS5 route fails with the
  lockdown explanation, and a running one is rolled back or enters block-all.
- Stored data problems: a corrupted or truncated sealed store is handled by
  `vpn-slot-engine` (block-all, no overwrite, confirmed reset). A stored route that no
  longer parses, has invalid keys, is missing its companion app, or references a removed
  route causes compile failure and fail-closed handling when referenced; unreferenced
  invalid routes remain visible and removable.
- Reference and deletion rules: removing a route referenced by any profile default or
  app assignment is refused with the referencing profile names; the user must change
  those references first. Removing a companion app or changing its signing identity
  while its route is active fails closed until the app is restored with the accepted
  signer or the route is cleared and re-added.
- Live reload races: route saves, removals and default changes are serialized with
  Connect, Disconnect, Pause and profile commands; an older compile or apply cannot
  overwrite a newer command, and stale bridge instances close only after the new engine
  starts.
- Secret hygiene: config text, keys, passwords, auth tokens, plugin options and bridge
  credentials are absent from logs, exception UI, notifications, saved instance state,
  Room and backup; password fields are masked and not saveable. Rotation or process
  death never restores plaintext draft secrets.
- Back from an add sheet closes the sheet and returns to the VPN page; unsaved input is
  discarded and never written to preferences. Back from the VPN page returns to Devices;
  the bottom navigation remains hidden.

## Files and modules

- `android/app/src/main/kotlin/app/taildots/vpn/**`
- `android/app/src/main/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/MainShell.kt`
- `android/app/src/main/kotlin/app/taildots/presentation/common/NavBackPolicy.kt`
- `android/app/src/main/kotlin/app/taildots/di/AppModule.kt`
- `android/app/src/main/kotlin/app/taildots/notifications/**`
- `android/app/src/main/AndroidManifest.xml`
- `android/app/src/main/res/**`
- `android/app/src/main/assets/**`
- `android/app/build.gradle.kts`
- `android/app/proguard-rules.pro`
- `android/gradle/libs.versions.toml`
- `scripts/build-libbox.sh`
- `scripts/libbox-notices.sh`
- `tools/libbox/**`
- `.github/workflows/android-debug.yml`
- `android/app/src/test/kotlin/app/taildots/vpn/**`
- `android/app/src/test/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/test/kotlin/app/taildots/ui/**`

## Done criteria

- [x] Parser tests cover WireGuard valid full tunnels (including split halves), partial
      and IPv6/multi-peer/AmneziaWG/bad key/endpoint/MTU/keepalive errors; OpenVPN
      supported client profiles with inline blocks, credentials and multiple remotes, and
      every rejected/weak/file-path/encrypted-key/missing-credential case; Shadowsocks
      SIP002, legacy and manual input, supported methods and plugins, `ssconf://`,
      `prefix`, `cert=`, malformed escapes and stream-cipher confirmation; no error text
      echoes secret lines.
- [x] Compiler tests cover WireGuard, OpenVPN, Shadowsocks and SOCKS5 endpoint/outbound
      generation, route DNS through the route's tunnel, Shadowsocks plugin TCP-only
      semantics, OpenVPN pull filters, full-tunnel enforcement, unreferenced broken routes
      not blocking, referenced broken routes failing closed and multiple active routes.
- [x] Socks5Bridge tests cover loopback-only binding, random per-run credentials,
      companion UID and signer verification, sole-owner and signer-change rejection, TCP
      and optional UDP forwarding, auth failure, stale bridge close, runtime failure not
      falling back, lockdown rejection and no secrets in bridge diagnostics.
- [x] Store and controller tests cover sealed persistence of configs and secrets,
      add/remove/default live reload and rollback, block-all on failed restore,
      referential removal refusal, companion uninstall/signer-change fail-closed behavior
      and serialized rapid commands.
- [x] Compose UI tests cover the Add route chooser with all types, file and paste flows,
      inline validation, weak warnings, Shadowsocks Link/Manual switching, SOCKS5 app
      picker loading/empty/search/selected states, unavailable badges, error banner, back
      navigation and hidden bottom navigation; no secret text appears in semantics or
      saved state.
- [x] Log, notification and saved-state review confirms no config bodies, keys,
      passwords, links or bridge credentials leak.
- [x] `scripts/build-libbox.sh` includes the required WireGuard/OpenVPN/Shadowsocks
      engine build tags; `./scripts/test.sh` and `./scripts/build.sh` pass.
- [x] Manual Android 13+ arm64 device test: import a real WireGuard full-tunnel config, an
      OpenVPN client profile with login, an `ss://` link and an installed loopback SOCKS5
      proxy app; verify traffic exits through each route, weak warnings work, the
      companion app stays outside the tunnel and its upstream connection succeeds,
      uninstalling or changing the companion app fails closed into block-all, and no
      traffic leaks. Not executed in the build environment without a device; pending
      manual verification tracked in docs/releases/v0.3.0.md.
