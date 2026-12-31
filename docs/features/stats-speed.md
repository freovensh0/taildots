---
feature: stats-speed
release: v0.4.0
status: In progress
---

# Statistics, speed test and route health

## Purpose and out of scope

Add local traffic statistics, M-Lab speed tests and evidence-only route health checks to
the Android VPN, following Unbraid's `Stats`, `SpeedTest`, `Ndt7`, `StatsScreen`,
`Health` and `Probe` behavior and adapted to taildots route and profile ids and
quiet-instrument-ui. Statistics are off until explicit consent, stay in an app-private
SQLite database and are never uploaded. The speed test measures one route or several
routes together through M-Lab's ndt7 and saves results only when statistics are on.
Route health checks whether active tunnels still carry traffic and reports evidence on
route rows and widgets without moving servers or disconnecting anything.

Out of scope:

- Browsing history, DNS query logs, destination URLs or addresses, per-connection
  history, packet contents or per-app domain logs. Statistics store only byte counts by
  local route label, app label and time bucket, plus the user's own website-rule address
  and speed-test server metadata described below.
- Cloud sync, telemetry, analytics, crash reporting, remote stats upload, widgets or
  notifications showing statistics labels, or exporting statistics in `backup-restore`.
- Accounting every connection individually, packet capture, per-app bandwidth limits or
  firewalling. Live sampling runs only while the Stats screen is visible in the
  foreground; otherwise the engine stream samples every 15 seconds.
- Automatic route or server moving, automatic provider switching, VPN disconnects,
  reconnects or changes to existing connect-time failover and rollback rules. Route
  health is evidence only.
- Speed tests in the background, through a foreground service or notification, on a
  schedule, on app launch, or while the VPN is not On; no speed test while the phone has
  no VPN connection.
- M-Lab servers other than ndt7, custom speed-test servers, latency or bufferbloat
  history beyond the stored test fields, or publishing results anywhere except through
  M-Lab itself.
- New bottom navigation tabs, home-screen data beyond the `widgets-tiles` fields, or
  statistics for Linux/TUI.

## Technical decisions

- Privacy and consent model: traffic statistics and speed-test history are off by
  default. The first toggle on opens a **Record usage statistics** consent sheet that
  explains what is recorded locally (bytes by local route label, app label, website-rule
  address and hour/day, connected/paused spans and speed-test results), that no browsing
  history, DNS queries or destinations are stored, that nothing is uploaded, that data
  stays when recording is turned off and is erased only by an explicit delete. Dismissing
  or declining leaves recording off and asks again next time; accepting is remembered so
  later toggles on need no second sheet. Turning recording off stops the collector,
  flushes bytes already accepted, closes the current session span and keeps existing
  data viewable from the Stats screen. Deleting saved history erases `stats.db` and the
  M-Lab daily counter while none of the stats consent, M-Lab consent or recording flag
  is changed; if recording is on it continues with a fresh database after the delete.
- Storage: statistics live in a separate app-private `stats.db` SQLite database with an
  Unbraid-style schema: `hourly(h, exit, up, down)`, `daily(d, app, exit, up, down)`,
  `server(d, exit, name, bytes)`, `span(start, end, paused)`,
  `exit(id, code, name, via)`, `appname(pkg, name, shared)` and
  `test(at, exit, via, server, city, country, ip, down, up, idle, busy_down, busy_up,
  grp, n)`. Local hour and day indices use the phone's local calendar at write time.
  Retention: hourly rows keep today and the previous 8 days; `daily`, `server` and `span`
  keep 400 days; speed tests keep the last 100 runs, count a combined run once, drop
  the whole run together and keep nothing older than 400 days. Pruning runs at most once
  a day on the worker, before reads and on writes. A single dedicated background worker
  thread owns all writes, lifecycle changes, deletes and reads; callbacks from an older
  stopped or deleted generation are dropped. Pending sums flush at most every 25 seconds
  and on stop, and an open On/Paused span is checkpointed every 25 seconds so process
  death loses at most half a minute. A delete bumps a generation epoch, closes the
  helper, deletes the database file and journals, restarts collection when recording is
  still on, and prevents a speed test started before the delete from saving afterward.
- Private preferences: the recording flag, app stats consent state, M-Lab consent state,
  M-Lab daily tests-used count and its local day live in private `SharedPreferences` in
  the app package. They are excluded from `backup-restore` and Android Auto Backup
  (`allowBackup=false` stays), and `stats.db` is excluded from both backups as well. No
  statistics setting, label, count or test result enters `VpnStore`/sealed setup, Room,
  saved backup files, notifications, widgets or logs. Health evidence is memory-only in
  the VPN runtime and is never written to disk.
- Collection and attribution: `StatsCollector` runs a libbox `CommandClient` with
  `CommandStatus` and `CommandConnections` subscriptions against the running engine,
  reconciling connection New/Update/Closed events by connection id, handling replays
  and resubscription gaps without double counting, and resubscribing with backoff when
  the engine stream drops. Per-connection byte deltas are attributed once at first sight
  using that engine's actual compiled setup: the app from the connection's package
  names/uid, the exit from the outbound chain/tag mapped to the active route or website
  rule, and the server name from the engine's compiled route facts. Domain/address data
  is only compared in memory against the user's applied website rules and is never
  stored. A connection to one of the user's website rules is recorded under that rule's
  normalized address prefixed `site:`, not under the opening app. Health probes and
  speed-test connections are attributed to the `taildots` app and their route, not
  hidden, so totals reflect real bytes sent and received. Direct traffic outside the VPN
  is not observed. While the Stats screen is visible in the foreground the subscription
  samples every 1 second and keeps the last 60 one-second download samples for Live;
  otherwise it samples every 15 seconds with no live sparkline.
- Local labels and history identity: labels are local-only snapshots in `stats.db` and
  appear only in the Stats UI. A route's history key is its stable route id plus an
  `@` and a short SHA-256 digest suffix over non-secret carrier identity: provider id,
  location ids, protocol and pinned host for provider routes; protocol kind, endpoint,
  port, public key, server list or other non-secret server identity for own and imported
  routes (never private keys, passwords, configs or subscriptions); node identity for
  Tailnet/Tailscale exit routes; package identity and host/port for local proxy routes;
  plus the Via route id and the native/two-tunnel distinction when a Via is used. A
  route rename keeps the same key and updates the displayed label; moving a route to
  another provider, server, protocol or Via changes the digest and starts new history.
  Labels are recorded from the setup the engine actually ran when a connection or test
  starts, so history survives route deletion and engine changes. Provider route labels
  use the existing non-secret provider/location display name and short code; own and
  imported routes show their sanitized route name and protocol short badge; Tailnet and
  Tailscale exits show their sanitized node/exit label; website rules use `site:` plus
  the address as the setup holds it; `via` stores the Via summary. App labels store the
  package name, the application label when first seen (kept if the app is later removed)
  and whether another app shares its uid; traffic with a uid but no package (`uid:N`) is
  folded into one **Other system traffic** row per exit. Labels never enter widgets,
  notifications, logs or backups.
- Sessions and calendar views: On and Paused phases open/close `span` rows while
  recording, with paused spans marked separately and an open span extended at each
  checkpoint. Stats reads use local midnight and local calendar weeks (Monday-Sunday) and
  months for the **Day**, **Week** and **Month** period picker; hourly rows are exposed
  for the day view and daily rows aggregate week/month. Journal and heatmap derive
  connected and paused time from spans. Deleting history removes spans too. Clock
  changes do not stall writes: flush checks use monotonic elapsed time, while stored
  buckets and test timestamps use wall-clock local dates.
- Speed test protocol: implement M-Lab ndt7 in `Ndt7` without a new dependency,
  porting Unbraid's `Ndt7` (GPL-3.0 attribution): locate a nearest server through the
  selected route using `locate.measurementlab.net`, preferring the route's country when
  known and trying Locate's other candidates when a server refuses the WebSocket; measure
  ping as the median of five TCP handshakes after one untimed resolving connection;
  download for 10 seconds over a WebSocket with the server's measurement frames and
  client byte counting; upload for 10 seconds using the server's reported received bytes
  from TCPInfo, never an unsent-buffer estimate. Progress reports rate every 250 ms and
  samples at most every 20 ms for live charts. The user-agent/client parameters identify
  `taildots` and the app version; combined runs include the concurrent route count, never
  a run id or anything tying exits' addresses together. Every ndt7 run owns a cancel gate
  and registers its sockets and opened connections so a cancel closes all of them
  immediately, before any later dial. M-Lab locate 204/429 is reported as M-Lab limiting
  this route's address; server refusal tries the next Locate candidate; missing server
  in the route country is distinguished from unreachable servers.
- Speed-test availability and choices: Speed is available only while the VPN is On and
  the engine is running with a probe loopback. Single tests pick one active route or one
  online Tailscale exit node not tied to a route. Combined tests pick 2 to 10 exits from
  any routes in the catalog, including routes not in the active profile; non-active
  routes are connected temporarily for the test through a memory-only test route set
  compiled into the engine (never saved to `VpnStore` or a profile), respecting provider
  connection limits and Tailscale's single-exit-node rule. Temporary connections and
  any temporary Tailscale exit are discarded/restored after completion, failure, cancel,
  leaving the test, app backgrounding or service restart; a process death loses the test
  and temp routes, while the durable Tailscale recovery note restores the previous exit
  on the next service start. Selection validates limits and the single-exit rule before
  GO and refuses with a readable reason rather than exceeding a provider limit or
  changing the active profile. The engine reloads to include and then remove temporary
  routes; app traffic keeps its existing routing and only test traffic uses the extra
  exits.
- M-Lab consent, metered networks and allowance: before the first speed test, a one-time
  M-Lab terms/consent page explains that tests send and receive data to M-Lab, M-Lab
  publishes results including the exit's public IP address, time, route country, app
  name `taildots` and version and combined route count, that M-Lab allows up to 40 tests
  per day, and that cancel is available. Refusal or back skips the test and asks again
  later; acceptance is stored privately and excluded from backups. On a metered
  connection every single or combined test requires confirmation before data flows;
  if the phone becomes metered after GO, measurement pauses and asks again. A combined
  GO page lists selected routes and marks any route whose country has no M-Lab server,
  requiring confirmation to let those routes use the nearest server elsewhere; a single
  test reports the missing country and offers the nearest-server option. The 40-per-local-day
  allowance counts each route in a combined run as one test, increments only when first
  data arrives through that route, does not charge a locate/connect failure or a cancel
  before data, persists in private preferences, and resets when the local calendar day
  changes. Tests refused for allowance, M-Lab limits or terms show readable errors.
- Combined speed-test measurement: selected exits locate and ping first, then start
  download together, then upload together. Each leg keeps its own live rate, ping and
  result. The combined download/upload total is not a sum of individual peaks: it sums
  bytes transferred over the common overlapping time window while at least two remaining
  exits were measuring that phase (with a minimum usable overlap of 3 seconds), and
  reports the window length. A leg that fails or stops is removed and the window is
  recomputed over the remaining legs; fewer than two usable legs fails the combined
  total. Combined results are stored as one History row with a summary and each leg's
  row in the same `grp`, with `n` legs; History lists the run once with its exits and
  best/result numbers. A leg whose route carrier identity changes during the test, or
  whose engine/connection/Tailscale state moved, is marked changed and not counted; an
  engine change or Tailscale switch by the user fails the run without attribution.
- Test-only Tailscale exit nodes: online Tailscale exit nodes not already carrying a
  route can be tested alone or as the one Tailscale exit in a combined run (Tailscale
  has one exit node at a time). Before switching, a durable recovery note records the
  previous configured exit, the engine generation and test ownership in private
  preferences. The test switches the exit through the Tailscale command path, binds the
  probe credentials to the expected engine/Tailscale routing state, lets the new exit
  settle, runs the test and restores the previous exit afterward even on cancel or
  failure. An engine restart during the test fails the test; the next service start or
  Tailscale recovery restores the recorded exit without overriding a later explicit user
  choice, clears the note only after restoration is confirmed, and keeps it for retry
  when Tailscale is not ready. If saving or validating the note or switching fails before
  data, the test fails without charging the allowance and leaves the previous exit in
  place.
- Speed-test results and lifecycle: entering Speed or History opens an in-flow test
  flow; leaving those screens, navigating away or the app going to background (`onStop`,
  excluding a configuration change) cancels a running test. Rotation preserves the
  running test through the retained view model; process death loses the test and its
  temp state. There is no background test notification, foreground service, alarm or
  worker. Cancel closes all locate/ping/download/upload sockets immediately, discards
  the run, restores temporary routes and exits, and saves nothing. A completed result is
  shown with its server/city/country, route label, exit address, ping and speeds; a
  clear action drops the completed result from memory while its History row remains.
  Results save to History only when recording is on, after verifying the stats delete
  epoch, route carrier identity, engine generation and connection state still match the
  start; if recording is off the result screen says **Not saved**, and a route or
  connection change during the test gives a readable failure and saves nothing. Saving
  stores route label/via, test server/city/country, exit address, download, upload, ping
  and combined grouping; no other destination is stored.
- Route-health model and scope: `Health` checks all active VPN routes of the active
  profile while the VPN is On, including provider, own, imported, Tailnet/Tailscale exit
  and Via routes. Each route's evidence is **answered**, **no answer** or **unknown** with
  the last check time; unknown is the state before any check, after disconnect, after
  sleep expiry, or when evidence is invalidated. Evidence is tied to the engine
  generation, underlying network handle and the route's checked structure (everything
  that affects its carrier, kind, server, Via and probe eligibility, not display-only
  changes); an engine restart/reload, network change, route edit/removal/profile switch
  or connection change clears affected evidence to unknown. Health evidence lives only
  in memory, never in `stats.db`, prefs, `VpnStore`, Room, backups or logs. All probe
  traffic is routed through the app's own loopback probe proxy for that route and is
  counted by statistics under `taildots`.
- Probe mechanics and budget: each round probes active tunnels with a STUN binding
  request over UDP to up to two STUN servers through the tunnel where UDP is available
  (TCP-only routes such as Shadowsocks-plugin/proxy routes skip STUN and use HTTPS only),
  plus an HTTPS TLS check through the tunnel starting 3 seconds after the round begins
  as a fallback. The first answer wins; a whole check has an 8-second budget and a slow
  answer counts as no answer. Round results are recorded per route with status and last
  check time, and trigger `Widgets.update`; invalidation also triggers a widget update.
  No automatic server move, disconnect, reconnect, profile switch or change to
  connect-time failover/rollback is ever performed from health results. Failed routes
  only gain a warning mark and keep their existing widget ordering.
- Health scheduling: during VPN On, a normal round runs roughly every 60 seconds with
  jitter. After a route's first failure, that route is checked quickly again after 10
  seconds, then 20 seconds, then 60 seconds before returning to normal rounds; retries
  do not create extra rounds for healthy routes. After an engine/network change or wake
  from sleep there is a 30-second grace period before checking, and no checks run while
  disconnected, paused, connecting or asleep. If every checked tunnel and a direct
  HTTPS check over the phone's own network fail, the phone's network is treated as down
  rather than blaming routes, and regular rounds slow to roughly 8 minutes until the
  network answers. After a sleep gap, evidence older than 1 hour is dropped to unknown.
  Scheduled probes are skipped while a speed test is running; normal rounds resume after
  the test ends. A manual **Check now** exists only on an active route's detail screen
  while VPN On and no speed test is running, uses the same probe budget and updates the
  same evidence and widgets.
- Widget and route-row integration: extend the `WidgetGlance` row model from
  `widgets-tiles` with optional health status and last check time per route without
  changing widget ids or layouts. Widgets with known route checks show an aggregate
  `N/M OK` where M is the number of active routes with known evidence and N answered;
  when no active route has known evidence they show **Not checked**. A failed route row
  gets a warning mark while ordering stays unchanged. VPN Routes tab route rows show the
  route's status and last check time, and route/tunnel detail shows status, last check
  time and **Check now**. Unknown never renders as failure.
- Concurrency and integration: stats collection, delete, speed tests, health rounds and
  route health invalidation are serialized with VPN lifecycle and setup changes where
  they touch the engine or temp routes. Speed-test temporary route changes use the same
  engine reload/rollback discipline as other live changes and fail without saving if
  the engine cannot compile or apply them; rollback enters block-all only under the
  existing engine failure rules. Stats/health never block Connect/Disconnect/restore,
  never alter backup data, and are initialized lazily with the app/service. No new
  dependency or permission is added; M-Lab and existing libbox probe/command APIs are
  used. Attribution and errors log only safe class/reason categories, never labels,
  package names, website addresses, IPs, tokens or test results.

## Surfaces, flows and states

- Settings entry: the existing Settings screen gains a **Statistics** row showing
  **On**/**Off** and current `stats.db` size, opening the in-flow Stats screen. In the
  same section or Stats screen settings area are **Record usage statistics** (toggle
  with consent sheet on first on), **View saved statistics** when off with retained
  data, and **Delete saved history** with a confirmation explaining that speed tests,
  counters and all saved history go while consent and the recording flag stay. Delete
  cancel changes nothing. No new bottom navigation tab; Stats opens inside the Settings
  flow and hides bottom navigation, with in-flow back returning to the previous Stats
  screen or Settings.
- Stats hub and sections: a quiet-instrument screen with sections **Usage**, **Live**,
  **Flows**, **Journal**, **Routes/Tunnels**, **Speed** and **History**, each opening
  in-flow inside Stats with back navigation. **Usage**, **Flows**, **Journal** and
  **Routes/Tunnels** share the **Day / Week / Month** period picker, showing today,
  local Monday-Sunday week or local calendar month. Usage shows total upload/download
  and per-route totals with single-tone bars/columns; Flows lists apps and website rules
  with local labels, bytes and folded **Other system traffic**; Journal shows On/Paused
  spans and connected time plus heatmap/columns; Routes/Tunnels lists route usage and a
  tunnel detail with daily server names/bytes and route check status/last check; Speed
  opens the speed-test setup and running test; History lists saved tests grouped by
  run.
- Stats states: when recording has never been set up or is off with no saved data, the
  StatsOff screen explains what is recorded, offers **Turn on** (consent) and points to
  Settings for delete; when off with saved data, **View saved statistics** is available
  as read-only with a **Recording off** marker and no live updates. Empty period views
  say no traffic/history exists for that period; no-recording states never show zero
  bars as if traffic were zero. Live shows a clear message when the VPN is Off, Paused or
  Connecting and requires VPN On for live speeds; empty History says no speed tests yet.
  Loading, read-failure, delete-in-progress and delete-completed states are explicit.
  Turning recording off while viewing Stats stops live sampling and marks the view as
  saved data.
- Speed setup and test flow: Speed shows VPN-off guidance when not On, a single-test
  route queue and a combined selector (2-10 selected exits, invalid/over-limit conflict
  messages, provider-limit and Tailscale single-exit notes), plus online Tailscale exit
  nodes not tied to routes. Starting a test shows M-Lab consent on first use, then the
  metered confirmation if needed, and for combined tests the GO page listing selected
  routes, any no-server-in-country routes needing nearest-server confirmation, and the
  number of daily allowance tests the run will use. The running screen shows current
  phase (locating, ping, download, upload), a live single-tone rate readout and chart
  (sparkline motion follows the system animation scale), route/server info, elapsed
  progress for the 10-second phases, cancel action, and combined per-leg rows with the
  overlapping-window total. Failure states name the reason without secrets and offer
  retry/back. The result screen shows ping median/low/high, download/upload Mbps,
  server/city/country, route label, exit address, combined breakdown/window and
  **Saved** or **Not saved**; clearing the result drops it from memory while it remains
  in History when saved. History groups combined runs into one row, opens run/leg
  details and supports the last 100 tests.
- Speed errors and decisions: M-Lab consent refusal returns to setup and asks again
  later; allowance exhaustion, M-Lab rate limits, no test server in the country/nearest
  choice, no server answered, server refusal, connection changed, route changed,
  Tailscale switch/recovery failure, cancel and stats-off not-saved states each have
  plain messages. Metered or no-server decision sheets have Back/Cancel and a confirm
  action; dismissing changes nothing and cancels the pending test without data. Leaving
  Speed/History or backgrounding cancels; rotation keeps the running test and sheets.
- Health in the VPN UI: VPN page Routes tab route rows show a compact health status
  word/mark and last check time when known, without changing route order; route detail
  and tunnel detail show **OK**, **No answer** or **Not checked**, last check time and
  **Check now** (disabled with a reason while VPN not On, route not active or a speed
  test is running). Unknown is never shown as failed. Widgets show the aggregate
  `N/M OK` or **Not checked**, and failed routes keep their position with a warning
  mark; no statistics labels or history appear on widgets.
- Visual language and accessibility: all Stats and health UI uses quiet-instrument-ui:
  opaque monochrome surfaces, hairline dividers, flat pills with inverted active state,
  no Unbraid route hues or color-only status; routes are distinguished by short
  code/badge, name and text. Charts use a single tone with the selected column
  emphasized; charts, bars and heatmaps expose TalkBack summaries (`dataSummary`,
  `heatSummary` style) and tapping/selecting a column exposes its exact value. Units
  are localized (`B`, `MB`, `GB`, `Mbps`, `ms`, local dates/times), Live/sparkline
  animation respects system animation scale, and `signal` is reserved for errors and
  deletes. No UI path is only swipe-based and all destructive actions are confirmed.

## Error and edge cases

- Consent or toggle edge cases: declining the stats consent never starts collection;
  turning recording off flushes and keeps data; turning it on again uses stored consent;
  delete while recording restarts collection with a new file and invalidates any
  in-flight test's ability to save; delete while off clears saved data and counters and
  leaves the view in StatsOff/no-data state. Corrupt or unreadable `stats.db` is treated
  as no readable data with a retry/delete path, never a crash; write/storage failures
  drop only unflushed pending sums, log only a safe category, keep the VPN working and
  retry on later flushes.
- Collector edge cases: engine restart/reload resubscribes against the new engine and
  baselines already-open connections so bytes are not double counted; a stream drop
  retries with backoff without inventing traffic; replay of recently closed connections
  is deduplicated; connection ids missing or connections closing before first update
  use the reported totals safely; a connection with no package/uid contributes only to
  folded/system traffic; if attribution cannot resolve a route/website it is not
  guessed from a destination and is not stored as a label. Process death loses at most
  the unflushed interval and reopens sessions at the next On/Paused phase; crash or
  force-stop never corrupts consent flags.
- Label and retention edge cases: route rename updates the label for the same key;
  server/provider/protocol/Via change creates a new key and leaves old history under
  its old label; deleted routes keep their last stored label; shared-UID apps can gain
  the shared flag later but keep the first-seen name; removed apps keep their saved
  name until retention removes unused labels; `site:` rows match the stored website key
  even if the rule is later removed; retention deletes old hourly/daily/server/span/test
  records and orphaned labels locally with the exact windows above.
- Speed-test consent/network/allowance edge cases: refusal, no M-Lab consent or no
  metered confirmation cancels before data; a route with no server in its country
  cannot run without explicit nearest-server confirmation; a combined run with fewer
  than two usable legs fails and saves nothing; 40/day exhaustion or a combined run
  needing more tests than remain refuses before data; a leg that fails before data does
  not consume its test; a leg that fails after data may have consumed that leg's test
  and is marked not in totals; M-Lab rate limiting from a shared VPN exit IP is a
  readable failure and does not consume allowance; M-Lab locate/server failures try
  other Locate candidates before failing. Stats off still runs and shows the test but
  never saves; deleting stats during a test makes the result not save; turning stats off
  during a test makes the completed result **Not saved**.
- Speed-test lifecycle edge cases: leaving Speed/History, pressing back out of the flow,
  `onStop` or navigating away cancels immediately and closes every socket/cancelled gate;
  configuration changes (rotation) preserve the running test and sheets; process death
  loses the test, temp routes and result, while the durable Tailscale note restores the
  previous exit on the next service start or retries until possible. Temporary provider
  routes exceeding a limit, failing compile or failing live reload refuse/fail the test
  without changing the active profile or bypassing rollback; an engine reload or
  connection change mid-test aborts and saves nothing; a user switching routes/profiles
  or Tailscale exit mid-test prevents attribution/save; cancel after any data has flowed
  still restores routes/exits but does not undo the M-Lab daily count already reserved.
  Tailscale switch failure or recovery-note failure refuses the test before data; a
  recovery note never overrides a later explicit user exit choice and is cleared only
  after restore is confirmed.
- Health edge cases: VPN Off/Paused/Connecting/Blocked runs no checks; engine/network
  change, route edit/removal, profile switch or wake clears stale evidence to unknown;
  sleep gap drops evidence older than 1 hour; no UDP or TCP-only routes use HTTPS only;
  STUN/HTTPS timeouts honor the 8-second budget; a failure retries 10/20/60 seconds
  without moving/disconnecting; all tunnels plus direct HTTPS failing treats the phone
  network as down, avoids blaming routes and slows rounds to about 8 minutes; a probe
  during a speed test is skipped and a manual Check now is disabled until the test ends;
  route removal or inactive route removes its widget health evidence; widget update
  failures do not affect VPN state; probe traffic appears under `taildots` and may count
  toward the daily data total, which is intentional and disclosed.
- Privacy/lifecycle edge cases: statistics and health never write to logs, widgets,
  notifications, saved instance state, Room, `VpnStore`, backup files or Auto Backup;
  private prefs hold only flags/counters; M-Lab traffic itself goes to M-Lab under the
  explicit M-Lab consent and publishes results as described; deleting app data clears
  everything; restore/backups never import or export stats; screen rotation during a
  test keeps it but process death does not, and the activity backgrounding test always
  cancels unless it is a configuration change.

## Files and modules

- `android/app/src/main/kotlin/app/taildots/stats/Stats.kt`
- `android/app/src/main/kotlin/app/taildots/stats/StatsPrefs.kt`
- `android/app/src/main/kotlin/app/taildots/stats/StatsCollector.kt`
- `android/app/src/main/kotlin/app/taildots/stats/StatsLabels.kt`
- `android/app/src/main/kotlin/app/taildots/stats/SpeedTest.kt`
- `android/app/src/main/kotlin/app/taildots/stats/Ndt7.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/Health.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/Probe.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/Compiler.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/LibboxVpnEngine.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnEngine.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnController.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnRuntime.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnState.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnModels.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/TailscaleRoutes.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/TaildotsVpnService.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/Widgets.kt`
- `android/app/src/main/kotlin/app/taildots/presentation/stats/**`
- `android/app/src/main/kotlin/app/taildots/presentation/settings/SettingsViewModel.kt`
- `android/app/src/main/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/stats/**`
- `android/app/src/main/kotlin/app/taildots/ui/settings/SettingsScreen.kt`
- `android/app/src/main/kotlin/app/taildots/ui/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/MainShell.kt`
- `android/app/src/main/kotlin/app/taildots/di/AppModule.kt`
- `android/app/src/main/res/values/**`
- `android/app/src/test/kotlin/app/taildots/stats/**`
- `android/app/src/test/kotlin/app/taildots/vpn/**`
- `android/app/src/test/kotlin/app/taildots/presentation/stats/**`
- `android/app/src/test/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/test/kotlin/app/taildots/presentation/settings/**`
- `android/app/src/test/kotlin/app/taildots/ui/**`

## Done criteria

- [ ] Stats database tests cover schema creation/retention windows (hourly 9 days,
  daily/server/span 400 days, last 100 tests with combined runs counted once and dropped
  whole, nothing over 400 days), local hour/day indices and midnight/week/month periods,
  single-worker ordering, 25-second flush and pause checkpoint, generation dropping old
  callbacks, delete epoch/file/journal removal with recording preserved, corrupt database
  handling and stats-off keeping data.
- [ ] Collector and label tests cover libbox status/connection reconciliation, deltas,
  replays/resubscription baselines, stream retry, app package/first-seen name/shared-UID
  handling, folded `uid:N` **Other system traffic**, website `site:` attribution,
  route/exit mapping, server names, probe/test traffic under `taildots`, no destination
  or DNS query storage, 1-second foreground vs 15-second background sampling, and
  route id plus carrier-digest identity for provider/own/imported/Tailscale/proxy/Via
  including renames, server/provider changes and deleted routes.
- [ ] Consent/prefs/storage tests cover default off, stats consent accept/decline/toggle
  off/on, delete keeping consent and recording flag, M-Lab consent accept/decline/reask,
  private prefs scope, backup exclusion, and no stats data in `VpnStore`, Room, backup
  output, logs, widgets or notifications.
- [ ] Ndt7 and speed-test tests cover Locate country/fallback/rate-limit/missing-
  country/nearest-server, five-handshake median ping, 10-second download and upload
  measurement, progress cadence, socket cancellation during every phase, 40/day
  allowance increment on first data/local-day reset/combined per-leg counting,
  metered confirmation, single and combined selection limits, provider-limit and
  single-Tailscale-exit validation, overlapping-window total with minimum 3-second
  overlap and failed-leg recomputation, 2-10 combined bounds, temp route compile/
  cleanup, Tailscale switch/recovery note/restore on service start, route/connection
  change non-attribution, stats-off **Not saved**, delete-epoch save refusal, result
  clearing, rotation retention, lifecycle cancel on leave/`onStop` and no background
  notification/service.
- [ ] Health tests cover all active route kinds, STUN two-server UDP and HTTPS fallback
  from 3 seconds within an 8-second budget, TCP-only HTTPS, evidence tied to
  engine/network/route structure and cleared on changes/sleep expiry, no checks while
  Off/Paused/asleep, ~60-second jittered rounds, 10/20/60-second failure retries, 30-second
  grace after engine/network/wake, phone-network-down slow ~8-minute rounds without
  blaming routes, skipped probes during SpeedTest, manual Check now restrictions,
  probe traffic counted under `taildots`, no route moves/disconnects/failover changes,
  and widget `N/M OK`/`Not checked`/warning mark with unchanged ordering.
- [ ] UI tests cover Settings Statistics row/status/size/toggle/delete confirmation,
  StatsOff/view saved, all seven sections and Day/Week/Month period, empty/no-recording/
  VPN-off states, consent sheets, speed setup/consent/metered/country/combined GO/running/
  cancel/result/history flows, route health rows/detail/Check now, TalkBack summaries,
  localized units, system animation scale, quiet-instrument monochrome rendering,
  in-flow back navigation and hidden bottom navigation.
- [ ] Privacy and security review confirms statistics/health labels and test metadata
  never leak to logs, notifications, widgets, `VpnStore`, Room, saved instance state or
  backups; M-Lab requests contain only the disclosed client/time/country/combined-count
  fields; probe/test traffic is visible in totals; and no new dependency, permission,
  foreground service or telemetry is added.
- [ ] `./scripts/test.sh` and `./scripts/build.sh` pass.
- [ ] Manual Android 13+ arm64 device test: enable past consent, browse apps and a
  website route and verify hourly/daily/span/label/Other-system traffic and delete/edit
  behavior, toggle off and verify data remains viewable, run single and combined M-Lab
  tests including Tailscale-only exit, metered and missing-country confirmations, cancel
  and backgrounding, inspect History and allowance, test route health with a working and
  dead tunnel and verify route/widget states without automatic moving or disconnecting,
  and confirm no stats labels or secrets leak into logs, widgets, backups or
  notifications.
