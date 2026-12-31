# taildots — Plan

## Vision

taildots is a privacy-first, zero-telemetry personal device ecosystem over an existing
Tailscale tailnet. It moves text, images, files and clipboard content quickly between
terminal-first devices, later provides a built-in remote shell for working on another PC
(including agents), and on Android eventually replaces Unbraid with a GPL-3.0 VPN/proxy
coexistence app while keeping full Unbraid feature parity. It is built for personal use but
developed as a public GPL-3.0 repository.

## Scope

### In scope

- Linux and Android first; Windows second; macOS optional.
- Existing tailnet only; every install is its own embedded tsnet node.
- Send to device for text, images and files; optional text clipboard auto-sync.
- Built-in remote shell and `taildots exec` for agents on another PC (v0.2.0).
- Full Unbraid parity on Android (v0.3.0 and v0.4.0), derived from Unbraid and sing-box
  under GPL-3.0.
- quiet-instrument-ui surfaces, akici-uygulama patterns on Android, zero telemetry.

### Out of scope

- Cloud relay, accounts, analytics, crash reporting, update checks and any telemetry.
- iOS, desktop GUI and browser dashboard.
- Folder sync, clipboard history and extra encryption beyond the tailnet and paired tokens.

## Roadmap

| Release | Theme | Features | Status |
| --- | --- | --- | --- |
| v0.1.0 | Tailnet link | Tailnet core; Send to device; Optional clipboard auto-sync; Linux CLI and TUI; Android app foundation | In progress |
| v0.2.0 | Remote shell | Built-in remote shell server and access approvals; `taildots shell` TUI client; `taildots exec` for agents; Android terminal client | Done |
| v0.3.0 | Android VPN base | Unbraid-derived VPN slot engine; Tailscale/Headscale and exit nodes; own WireGuard/OpenVPN/Shadowsocks configs and SOCKS5 proxy; per-app routing | In progress |
| v0.4.0 | Android parity | VPN provider sign-ins; per-website routes, blocking, DNS filters, local names, chains/Via; profiles, backup/restore, widgets/tiles, stats and speed tests | Planned |
| v0.5.0 | Windows | Windows daemon, CLI/TUI, clipboard and send/receive integration | Planned |
| v0.6.0 | macOS (optional) | macOS daemon and CLI/TUI support | Planned |

### Release details

#### v0.1.0 — Tailnet link

- [tailnet-core](features/tailnet-core.md)
- [send-to-device](features/send-to-device.md)
- [clipboard-sync](features/clipboard-sync.md)
- [linux-cli-tui](features/linux-cli-tui.md)
- [android-app](features/android-app.md)

#### v0.2.0 — Remote shell

- [remote-shell](features/remote-shell.md)
- [shell-client](features/shell-client.md)
- [android-terminal](features/android-terminal.md)

#### v0.3.0 — Android VPN base

- [vpn-slot-engine](features/vpn-slot-engine.md) (Done)
- [tailscale-routes](features/tailscale-routes.md) (Done)
- [own-vpn-proxies](features/own-vpn-proxies.md) (Done)
- [per-app-routing](features/per-app-routing.md) (Done)

#### v0.4.0 — Android parity

- [vpn-providers](features/vpn-providers.md) (In progress)
- [config-import](features/config-import.md) (In progress)
- [website-routes](features/website-routes.md) (In progress)
- [app-blocking](features/app-blocking.md) (In progress)
- [dns-filters](features/dns-filters.md) (In progress)
- [local-names](features/local-names.md) (In progress)
- [proxy-chains](features/proxy-chains.md) (In progress)
- [network-profiles](features/network-profiles.md) (In progress)
- [backup-restore](features/backup-restore.md) (In progress)
- [widgets-tiles](features/widgets-tiles.md) (In progress)
- [stats-speed](features/stats-speed.md) (In progress)

Feature docs for later releases are written when each release's plan is opened.

## Candidate features (not scheduled)

- Desktop GUI.
- iOS support.
- Browser dashboard.

## Versioning and release policy

- Version lives in `VERSION`.
- Bump once when all features of the release are Done and tests pass; not per commit.
- Versioned releases only get a `vX.Y.Z` tag and release when the user explicitly asks.
- Debug test builds are published only as a clearly labeled rolling prerelease
  (`debug-latest`) so the app can be tried on a device; they never use a `vX.Y.Z` tag or
  versioned release.
- Gates: `python3 scripts/check_plan.py --finish <slug>` and
  `python3 scripts/check_plan.py --release vX.Y.Z`.
