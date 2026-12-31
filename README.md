# taildots

taildots is a privacy-first, zero-telemetry device ecosystem for my devices on an existing
Tailscale tailnet. It sends text, images and files between Linux and Android, optionally
auto-syncs the text clipboard, and adds a built-in remote shell for working on another PC.
Later releases bring full Unbraid parity to Android so Tailscale and VPN/proxy routes can
run together in Android's single VPN slot.

## Status

v0.1.0 implementation is in place and verified on a phone and Linux host; its features
stay In progress until the remaining manual checks are ticked. v0.2.0 (remote shell,
`taildots shell`/`taildots exec` and the Android Terminal tab) is implemented and verified
on a phone and Linux host. v0.3.0 is in progress: the `vpn-slot-engine` foundation
(Keystore-sealed VPN profiles, libbox/sing-box engine, fail-closed block-all, timed
pause/resume, notifications and the VPN page), `tailscale-routes` (Tailnet and
Tailscale exit node routes through the existing signed-in embedded node, live apply and
rollback) and `own-vpn-proxies` (WireGuard, OpenVPN, Shadowsocks and phone SOCKS5 proxy
routes on the same shared route catalog, live apply and rollback, fail-closed block-all
and companion-app isolation) and `per-app-routing` (per-app assignments to Direct or any
route with signing-identity pins, shared-UID handling, lockdown explanations and bulk
selection from the VPN page Apps section) are implemented and covered by automated tests;
their manual device verification is pending. Go and Android automated tests pass through
`./scripts/test.sh`, and `./scripts/build.sh` produces the Linux binary and Android debug
APK.

## Usage

Linux:

```bash
taildots up
taildots login
taildots
taildots send phone --text "hello"
taildots send laptop --file ./notes.md
taildots inbox
taildots shell phone
taildots shell requests
taildots shell approve REQUEST_ID
taildots exec phone -- uname -a
taildots exec phone --json -- ls -la /tmp
```

Android (Android 13 or newer, arm64): download the latest commit-suffixed debug APK from the
[`debug-latest` prerelease](https://github.com/freovensh0/taildots/releases/tag/debug-latest).
Install it, sign in to the existing tailnet with the browser or an auth key, pair devices,
then send from the Send tab or the Android share sheet. The Terminal tab opens a shell on
a paired shell-granted Linux device and lists incoming shell approvals; approving a paired
device remembers it until its shell access is revoked.

The VPN page opens from the **VPN** pill button in the status card on the Devices screen once signed in.
Its Routes section adds **Tailnet** and **Tailscale exit node** routes through the existing
signed-in embedded node without a second login, plus **WireGuard** (single-peer full-tunnel
`.conf` file or paste), **OpenVPN** (inline-certificate client `.ovpn` with login), 
**Shadowsocks** (`ss://` link or manual server details with optional `obfs-local` or
`v2ray-plugin`), and **Phone SOCKS5 proxy** (an installed loopback proxy app kept outside
the VPN with a per-run authenticated local bridge).
The VPN page also has **Providers & servers** for NordVPN, Mullvad, PIA, IVPN, AirVPN,
ExpressVPN, Surfshark, Windscribe and Proton VPN config accounts, with cached country and
city lists, server pinning, provider options and provider routes in the shared route
catalog.
The VPN page Routes tab also imports **Config link / QR** routes (VLESS, Trojan, VMess,
Hysteria2 and AnyTLS) and HTTPS **Subscription URL** sources, with offline QR decoding
from photos and gallery images, cached subscription refreshes and insecure-TLS review.
The VPN page **Websites** tab routes or blocks domains with wildcard and subdomain rules,
bulk hosts-list import with preview and Undo, and public-suffix warnings.
The VPN page route rows also offer **Via** proxy chains through another catalog route.
Opt-in local usage **Statistics**, speed tests and memory-only route health are available from Settings.
Home-screen VPN status widgets, Quick Settings tiles and dynamic profile shortcuts mirror the VPN state.
Settings also backs up and restores the VPN setup with passphrase-encrypted `.taildots` files.
The VPN page Profiles dialog also offers **Switch by itself** network profile rules.
The VPN page **Protection** screen selects a global DNS filter with route and Direct scopes and manages strict **Local names** DNS suffix rules.
The VPN page **Apps** section summarizes assignments and opens an in-flow app selector with
icons, names, search, system-app toggle, bulk selection and per-app choices (**Follow
default**, **Direct** or any route). Signing identities are pinned locally and stale or
missing assignments fail closed. Each `debug-latest` release also includes a `.sha256`
checksum file. The APK is signed
with a stable debug key so later debug builds install over earlier ones. The prerelease
is a test build from the latest master commit and is not a versioned v0.1.0 release.

## Development

```bash
./scripts/test.sh
./scripts/build.sh
```

Android APKs are built on GitHub through the `Android debug build` workflow in
`.github/workflows/android-debug.yml`. Pushes to `master`, pull requests and manual
dispatches build and test the project; non-pull-request runs also upload the debug APK to
the `debug-latest` prerelease.

Full plan and decisions: [`docs/plan.md`](docs/plan.md). Agent rules: [`AGENTS.md`](AGENTS.md).

## Version

Current version: `0.1.0`. Test builds never create a versioned release tag; v0.1.0
releases are explicitly requested after manual verification and tagged `v0.1.0`.
