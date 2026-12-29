# AGENTS.md

## Project

taildots — privacy-first personal device ecosystem over an existing Tailscale tailnet: send text, images and files, optional clipboard sync, and later remote shell plus full Unbraid parity on Android. Stack: Go 1.24+ core (embedded tsnet, HTTP/JSON, SQLite), Kotlin and Jetpack Compose Android app (Android 13+, arm64), Bubble Tea TUI on Linux, GPL-3.0.

Read `docs/plan.md` before any work. Written docs are English; talk to the user in the
language they use.

## Commands

- Test: `./scripts/test.sh`
- Build: `./scripts/build.sh`
- libbox AAR: `./scripts/build-libbox.sh` (pinned sing-box v1.14.7 arm64 plus the
  taildots Go bridge in one gomobile bind; writes checksum and `assets/notices.txt`); CI
  builds it before tests and APK assembly. The app loads this single AAR so only one Go
  runtime exists in the process.
- Gate check: `python3 scripts/check_plan.py`
- Android debug APK: GitHub Actions `Android debug build` workflow; pushes to `master`,
  pull requests and manual dispatches run tests and build the debug APK. Non-pull-request
  runs upload it to the `debug-latest` prerelease for device testing.

## Layout

- `cmd/taildots/` — Linux CLI and TUI binary entry point.
- `internal/` — Go core packages (`tailnet`, `pair`, `api`, `daemon`, `store`, `protocol`, `config`, `send`, `clipboard`, `shell`, `shellclient`, `cli`, `tui`, `androidbridge`, `notify`).
- `android/app/src/main/kotlin/app/taildots/vpn/` — Keystore-sealed `VpnStore`, compiler, libbox
  adapter, `VpnRuntime`, `VpnController` and `TaildotsVpnService`; `presentation/vpn/` and
  `ui/vpn/` hold the VPN page state and UI.
- `android/app/libs/libbox.aar.sha256` — committed SHA-256 of the pinned libbox AAR built by
  `scripts/build-libbox.sh`; Gradle verifies it and `assets/notices.txt` before assembly.
- `bridge/` — gomobile-bindable facade that exposes the Go core to the Android app; it
  is bound into `libbox.aar` alongside libbox so both share one Go runtime.
- `android/` — Kotlin and Jetpack Compose app (`app.taildots`) and its Gradle project.
- `scripts/` — plan gate and test/build/AAR tooling.
- `.github/workflows/` — GitHub Actions debug APK build and prerelease publishing.
- `docs/plan.md` — roadmap, scope and release policy.
- `docs/features/` — approved feature decisions for each release.
- `docs/releases/` — release notes per version.
- `VERSION` — single version file in `X.Y.Z` form.

## Conventions

- All UI surfaces, including the Linux TUI, follow the quiet-instrument-ui skill.
- The Android app follows akici-uygulama patterns as settled in its feature docs.
- Zero telemetry: no analytics, crash reporting or update checks. Logs stay local and never
  include message content, clipboard content or tokens.
- Use subagents for independent implementation tasks when useful; approved feature docs
  remain binding.

## Plan-first workflow

- Approved decisions in `docs/features/<slug>.md` are binding. Implement only what the
  feature doc states; do not invent behavior, screens, endpoints, dependencies or config.
- Before editing, confirm the request maps to an Approved or In progress feature and that
  every file you touch is listed in its `Files and modules` section.
- If a request is not in the plan or needs a new file or decision, stop before editing and
  ask the user: do it now (plan first) or add it to the next release? The user decides.
- Never bump the version per commit or per feature. Bump `VERSION` once when every
  feature of the release is Done and tests pass.
- GitHub Actions builds Android APKs. The `debug-latest` prerelease is a rolling debug test
  build for trying the app, not a versioned release; never create `vX.Y.Z` tags for it.
- Create `vX.Y.Z` only when the user explicitly asks for that release, after
  `python3 scripts/check_plan.py --release vX.Y.Z` passes.
- When a feature is finished, update `README.md`, `docs/plan.md`, its feature doc and
  `docs/releases/vX.Y.Z.md` (and this file if commands, layout or conventions changed), then
  run `python3 scripts/check_plan.py --finish <slug>`.
- Before every commit run `python3 scripts/check_plan.py --message "<subject>"`.

## Boundaries

- Never commit build output, local env files, keystores or generated bundles. Android
  debug APKs use the stable debug keystore from the `TAILDOTS_DEBUG_KEYSTORE_BASE64`
  repository secret in GitHub Actions; local builds fall back to the default debug key.
- No emoji, no TODO or FIXME markers, no commented-out code.
- One coherent change per commit: `type(scope): imperative summary` (lowercase, max 72
  characters total, no trailing period, why in the body for non-trivial changes).
- Do not add a dependency or architectural layer unless the feature doc calls for it; if it
  is missing, stop and ask.
