---
feature: backup-restore
release: v0.4.0
status: In progress
---

# Backup and restore

## Purpose and out of scope

Back up the VPN setup to a passphrase-encrypted file the user chooses through Android's
file picker and restore it on this phone or another Android phone. A backup carries the
route catalog, profiles and their app/website assignments, signing pins, local network
blocking, DNS filter, local-name rules, Via chains and network-profile rules; own-server
keys, imported configs and subscription sources are included only when the user turns
on **Include server keys and passwords**. Restore validates the whole setup first, shows
what changes and what gets weaker, and replaces the setup atomically with live apply and
rollback while connected. The feature lives in the existing Settings screen and follows
Unbraid's `Backup`, `Scrypt` and backup sheet behavior.

Out of scope:

- Cloud sync, automatic scheduled backups, cloud storage APIs, share-sheet export or
  cross-app backup transport (Unbraid backups are not readable; only `.taildots` files
  are accepted).
- Android Auto Backup or device-to-device transfer; `allowBackup=false` stays and
  backups happen only through the explicit encrypted file flow.
- Merging two setups beyond the optional **Keep my current setup** profile; no profile,
  route or rule-level merge UI.
- Backing up provider sign-ins or provider options, Tailscale sign-in or its read-only
  split-DNS copy, statistics or consent, speed-test results, network-profile selection
  state, cached data, UI drafts or app inventories.
- Importing plaintext JSON/ZIP or editing the encrypted file outside the app.
- Passphrase recovery, password hints, biometric unlock, or a second factor for backups.

## Technical decisions

- File format: define our own binary envelope copied from Unbraid's `Backup` layout with
  magic `TAILDOTS-BACKUP\n` (ASCII, 16 bytes), format byte `1`, KDF byte `1` (scrypt),
  one byte each for `log2 N`, `r`, `p`, 16-byte random salt, 12-byte random nonce,
  16-byte check value, 4-byte big-endian ciphertext length, AES-256-GCM ciphertext with
  tag, and a 32-byte SHA-256 over every preceding byte. Default KDF parameters are
  scrypt `N = 2^16`, `r = 8`, `p = 2` (64 MiB and two passes). Parsing accepts only
  parameters in Unbraid's safety range (`logN` 10-20, `r` 1-16, `p` 1-4, memory at most
  128 MiB and work at most twice the default) so a hostile file cannot exhaust the
  phone. The header bytes are the AEAD additional data. The passphrase is normalized to
  NFC and encoded as UTF-8; scrypt produces 64 bytes, the first 32 bytes are the AES key
  and the last 32 key an HMAC-SHA256 whose first 16 bytes are the check, so a wrong
  passphrase is distinguished from a damaged file.
- Plaintext contents: compact UTF-8 JSON with `format = 1`, app version (sanitized to a
  short version string before showing, ignored if malformed), creation time in epoch
  milliseconds, `keys` (whether server keys were included) and `setup`. The setup keeps
  its own schema version and per-feature fields; newer content formats or newer setup
  versions are refused with an update message instead of being partially read.
- File limits and validation: reading a backup caps the file at 8 MiB plus one byte, so
  a larger file is refused before the passphrase is asked (`Too large`). Backup size is
  checked while sealing and after reading back, before the save picker writes anything.
  Restore validates every part of the setup with the same rules each feature saves with:
  route ids/names and protocol configs, non-empty config values, profile names and the
  20-profile limit, app package/signer pin shapes, route references for default/app/
  website/DNS/local-name/Via targets, `blockLan`, the DNS filter id/value/scopes and app
  overrides, up to 32 local-name rules, the 5,000 website limit per profile and profile
  changes, network-profile `onNet`/`perWifi`/`onWifi` including verbatim Wi-Fi names and
  the 64-name limit, subscription sources and route entries, and the app-choice cap of
  5,000 used by the preview. A field from a file is never echoed raw in a reason; names
  pass through the existing sanitizers (control and bidi characters removed, shortened)
  and Wi-Fi names are never included in an error.
- Included state: routes (provider entries keep provider, location, protocol and
  non-secret display selections; own WireGuard/OpenVPN/Shadowsocks/SOCKS5 and imported
  config routes keep their config only under `keys`; local proxy routes keep companion
  package and identity), subscriptions (URL, validators, cached entries and route
  fingerprints only under `keys`; omitted entirely when `keys` is false), profiles with
  default route, app assignments, signing pins, `blockLan` and website rules, global DNS
  filter and scopes, user local-name rules and `tailnetDns` toggle, `via`/`viaNative`
  chains, and `onNet`/`perWifi`/`onWifi` rules. Provider options, provider sessions,
  cached provider catalogs, Tailscale credentials/auth key/control server, the read-only
  tailnet split-DNS copy, statistics and consent, notification state, Pause markers,
  network-profile selection/Not switched state and UI drafts are always excluded. This
  feature is the backup exception deferred to by `config-import` and `own-vpn-proxies`:
  route secrets enter only the encrypted file and only when the user chooses keys on.
- Provider fields in a backup: provider routes are saved as references, never as
  provider tunnel servers, keys or provider option values. A backup cannot choose a
  provider's server address or blocking resolvers; after restore the route resolves
  through the signed-in provider on this phone, and a provider with no session on the
  restore target shows **Sign in required** until the user signs in. Provider sign-ins
  and options already on the restore phone stay as they are; those from the backup phone
  are not transferred.
- Keys toggle: **Include server keys and passwords** is off by default and disabled with
  an explanation when the setup has no secrets to include. When on, it includes own
  WireGuard private/pre-shared keys, OpenVPN config and credentials, Shadowsocks
  password and plugin options, SOCKS5 credentials (and confirmation-required state),
  imported config secrets and subscription URLs/caches. When off, those secrets are
  stripped: each affected route stays in the catalog as a **Config needed** placeholder
  with its id, name and non-secret identity fields (endpoint, port, method, protocol,
  non-secret summary), references remain valid, and the route fails closed until its
  config is replaced through the route's existing edit/replace flow. Subscription
  sources are omitted entirely when keys are off, leaving their routes as Config needed
  placeholders. Tailnet routes stay as references and need Tailscale sign-in on the
  restore target.
- Passphrase rules: masked fields with no reveal action; the passphrase is entered
  twice when backing up and must match. At least 8 visible grapheme clusters are
  required. A strength estimator ported from Unbraid (`Backup.strength`) shows a hint
  while typing; when keys are included and the setup holds secrets, the passphrase must
  reach the **hard** rating or saving is disabled with an explanation. The passphrase is
  never stored, logged, copied to the clipboard or kept in saved instance state. Passphrase, derived keys, plaintext bytes and read buffers are cleared from memory
  after sealing/opening, on cancel and on failure.
- Security around the flow: while any backup or restore sheet is open with a passphrase,
  opened setup or file bytes, the window uses `FLAG_SECURE` (as Unbraid's
  `SecureFlagPolicy.SecureOn`) and clears it on close so screenshots and recent-app
  previews cannot capture the passphrase or opened setup. No backup file is copied into
  app storage, temp files or logs; only the user-selected SAF URI stream is read or
  written. Cryptographic work runs off the main thread (`Dispatchers.Default`) with a
  visible busy state; low-memory failures show a readable message instead of crashing.
- Backup flow: Settings section **VPN backup and restore** opens an in-flow bottom
  sheet. Back up shows what the file holds and leaves out, the Wi-Fi rule count note
  ("Includes the profiles of N Wi-Fi networks, by name") without names, the keys switch
  with its explanation, passphrase fields, strength hint, the irrecoverable-passphrase
  notice and **Save backup**. Sealing happens before the save picker with the suggested
  name `taildots-backup-YYYY-MM-DD-HHmm.taildots` (`CreateDocument`,
  `application/octet-stream`). The picker result is written only to a new or empty file;
  a non-empty target is refused with a message and the user is asked to choose another
  file. Cancel writes nothing. The saved file is not read back from disk, but the
  plaintext was validated by a read-back before sealing so an unrestorable backup is
  refused while the setup can still be fixed.
- Restore flow: **Restore VPN settings** opens the open picker (`OpenDocument`), reads at
  most 8 MiB plus one byte and prechecks before asking for a passphrase (too large, not a
  taildots backup, damaged/incomplete, newer format, SHA-256 mismatch). A file that
  passes precheck opens the passphrase step; a wrong passphrase shows a retryable error
  without exposing whether the ciphertext or passphrase failed beyond the check value.
  After decryption and validation, the confirm sheet shows the saved date and sanitized
  app version, counts (routes, app choices, websites, profiles, own servers), whether
  existing setup is replaced, provider sign-in requirements, missing-key placeholders,
  app install/signer mismatches, shared-suffix website rules, weak-security servers,
  Tailscale/local-name notes, and **Keep my current setup** when the existing setup is
  not untouched. Restore stays disabled until required warnings are accepted. Confirming
  applies the restore atomically; closing or cancelling changes nothing.
- Restore preview details:
  - Counts never list Wi-Fi names. Providers with signed-out routes are named ("Routes on
    NordVPN stay blocked until you sign in") and Tailscale routes are noted as needing
    sign-in only on a phone without it. Missing-key routes show how many own servers need
    their config added again and that their apps stay offline until then; names are
    summarized without secrets.
  - App matches: installed packages whose saved signer pin still accepts the installed
    app keep their assignment; assignments for packages not installed stay saved and
    inactive, shown as **Not installed** after restore, and reactivate on reinstall with
    an accepted signer. Installed packages whose signer no longer matches are counted as
    stale before restore and make the affected profile fail closed with **Review** after
    restore, matching `per-app-routing`. The preview states the counts without listing
    package inventories in logs or notifications.
  - Weak security: own-server routes whose config the importers would warn about (weak
    OpenVPN settings, Shadowsocks ciphers, insecure TLS configs) that are not already
    accepted with the same config on this phone require the **Accept weak security to
    restore** switch before Restore is enabled; the caption names the servers sanitized
    and explains that someone between the phone and the server may read or change
    traffic. This applies even when the backup's phone accepted it.
  - Shared-suffix websites: suffix-only rules such as a public ending or shared suffix
    identified by the bundled public suffix list are counted and named sanitized; restore
    requires a separate **Accept website rules for shared endings** switch before Restore
    is enabled, consistent with `website-routes`. They are kept after acceptance, never
    silently dropped.
  - Local proxies: restored SOCKS5 routes always start unconfirmed
    (`needsConfirmation = true`) and with UDP forwarding off regardless of backup
    settings, because a listener on another phone or after reinstall cannot be trusted;
    the user confirms the listener again on this phone. A missing companion app or signer
    mismatch keeps the route fail-closed per `own-vpn-proxies`.
  - Via and DNS/local-name consistency: restoring keeps `via`/`viaNative` chains and
    refuses setups whose Via, local-name, website, app or profile references do not
    resolve; restored local-name rules referencing a missing tunnel route are invalid,
    and tailnet split-DNS is not restored from the file.
- Restore commit and live behavior: restore is serialized with Connect, Disconnect,
  Pause, profile switches, route/app/website/DNS/local-name/Via/network-profile edits and
  other restores. The preview is tied to the setup version it was computed against; if
  the setup changed while the sheet was open, confirming refuses and asks the user to
  review the updated preview. While connected, the restored setup is validated and
  applied live with the existing `vpn-slot-engine` rollback; failure keeps the current
  setup and runtime and shows an error, and a failed rollback enters block-all. The
  preview notes that a connected restore reconnects and apps may be offline for a few
  seconds; if the restored active profile references a Config needed, signed-out provider
  or otherwise uncompilable route, the connected apply fails and rolls back with a
  readable reason, while a disconnected restore saves the setup and Connect fails closed
  until the route is fixed (or another profile is selected). While disconnected the
  restored setup is written sealed and applies on the next Connect.
- Keep my current setup: shown when the existing setup has profiles/routes beyond an
  untouched fresh setup and defaults to on when it fits. It keeps the current profile in
  use as a profile named `Before restore` (or the first free numbered name) with its
  routes and own servers merged into the restored catalog; name collisions on routes or
  servers get new unique names, existing references and profile assignments are remapped
  to keep the current setup usable, and the kept profile uses the current active profile
  contents. It is unavailable with an explanation when the combined profile count would
  exceed 20, when combined routes/own servers or size would exceed the backup file
  limit, or when the merged setup fails validation. The restored profiles are still the
  backup's profiles; current profiles other than the kept one are replaced. Turning the
  switch off replaces everything.
- Post-restore state changes: the active profile becomes the backup's active profile
  (after keeping the current setup as an extra profile it stays selectable; the active
  profile is the backup's active profile unless it is missing, in which case validation
  refuses the backup). `tailnetDns` and user local-name rules are restored, the read-only
  tailnet split-DNS copy is cleared and re-read from the control server when signed in,
  with its confirmation state reset. Network-profile hand picks, pending decisions, the
  Not switched card and the Wi-Fi reader cache are cleared; restored rules are
  re-evaluated after the network settles. Provider signals/revocation state and Dns
  filter runtime caches are reset. The VPN on/off state stays as it is; restore never
  connects or disconnects on its own, aside from live-applying while connected.
- Result and errors: on success the sheet shows **Done** with a summary (settings
  restored, profiles/routes count, and any Config needed routes still to fix). On
  failure it shows **Not done** with a readable reason and confirms nothing changed. File
  and crypto errors use concrete messages (not a backup, too large, damaged or incomplete,
  newer version needs an update, wrong passphrase, out of memory, couldn't read file,
  couldn't write file); validation failures explain what is invalid without echoing
  secrets, SSIDs or raw file text. A failed save picker/write leaves the setup unchanged
  and the target file as untouched as Android allows.
- Privacy and logging: passphrases, derived keys, plaintext JSON, backup bytes, server
  secrets, UUIDs, subscription URLs, Wi-Fi names, BSSIDs and package inventories never
  appear in logs, notifications, Room, preferences, saved instance state, semantics or
  crash text. The sealed `VpnStore` and the user-chosen encrypted file are the only places
  the backup data and secrets live; opened setup memory is discarded after the sheet
  closes. No analytics, telemetry or auto-upload is added.

## Surfaces, flows and states

- Settings section: the existing Settings screen gains a **VPN backup and restore**
  section with two rows, **Back up VPN settings** and **Restore VPN settings**, each with
  a short subtitle (for example "Save an encrypted copy of your VPN setup" and "Load a
  backup file and review what it changes"). It sits in the Settings scroll flow without a
  new bottom tab or navigation destination; tapping opens a bottom sheet above the
  current screen.
- Back up sheet: title **Back up settings**; holds/leaves text; Wi-Fi count note when
  present; keys toggle and explanatory caption; masked passphrase and confirmation
  fields; strength hint; validation error; irrecoverable notice; **Save backup** button
  disabled until valid and while busy; **Cancel** disabled while busy; busy caption while
  sealing and while the save picker is open. After picking, success closes with notice or
  stays for error; cancel returns to the form with nothing written.
- Restore picker and passphrase sheet: open picker; precheck error state (Done/Not done
  or inline error with **Close**); passphrase field, **Open** button, busy caption while
  decrypting, retryable wrong-passphrase error, **Cancel**. Nothing changes until
  confirm.
- Restore confirm sheet: title **Restore this backup?**; saved date and sanitized app
  version; counts summary; replacement/keep text; sign-in and missing-key notes; app
  install/signer note; weak-security switch when needed; shared-suffix switch when
  needed; local proxy confirmation note; connected reconnect note when the VPN is on;
  **Keep my current setup** switch with kept profile name or disabled explanation;
  **Restore** disabled until all required switches are on and while busy; **Cancel**.
  Result state shows **Done** or **Not done** with summary/reason and **Close**.
- States: idle section, sheet open editing, sealing backup, save picker waiting, writing
  file, backup saved, backup error; file picked, prechecking, precheck failed, passphrase
  needed, opening/deriving key, wrong passphrase, validating, preview ready, reviewing
  changes, required acceptance missing, keep unavailable, restoring live, restoring
  disconnected, restored, restore failed, rollback failure/block-all message. Rotation
  keeps sheet step, entered fields and opened setup only in memory where safe (passphrase
  fields in memory-backed state, cleared on close/process death); process death discards
  an in-progress flow and leaves the saved setup untouched. Bottom navigation remains
  hidden; back closes the sheet after confirmation when busy, otherwise exits to
  Settings.
- Result notices: success shows settings restored and, when applicable, that extra
  config is needed for named routes and their apps stay offline until fixed, and that
  sign-in is needed for named providers. Failure notices keep the user on the confirm
  sheet or result state with the reason and no changes.

## Error and edge cases

- Wrong format or foreign backup: files without `TAILDOTS-BACKUP\n`, Unbraid backup
  files (different magic), random/plain JSON, truncated headers and SHA-256 mismatches
  are refused before any passphrase prompt with their specific reason. Newer format or
  setup version shows an update message; malformed JSON, unknown content format, invalid
  base64/field shapes and setups exceeding any feature limit are refused as invalid or
  damaged without echoing file contents.
- Passphrase mistakes: wrong passphrase is distinguished by the check value and allows
  retry without rereading the file; an empty or short passphrase, mismatched confirmation
  or weak passphrase with keys enabled cannot start sealing (inline message). A forgotten
  passphrase cannot be recovered; the file is useless without it. An out-of-memory or
  KDF failure reports the memory message and leaves everything unchanged.
- File picker and I/O: cancelling either picker writes/reads nothing and returns to the
  form or Settings. A save target that already has bytes is refused, never overwritten;
  the user may pick another file. Write failure shows "couldn't write file" and leaves
  the setup unchanged. A read failure or file removed after picking shows "couldn't read
  file"; files over 8 MiB are refused without reading the whole stream. SAF URIs are used
  only for the active operation and never retained after the sheet closes.
- Backup size and limits: if the setup is too large for the 8 MiB file (for example
  many large OpenVPN configs with keys), sealing refuses before the picker with a message
  to remove own servers or routes; keeping the current setup is disabled when the merged
  setup would not fit or would exceed 20 profiles. A restore that adds the kept profile
  still revalidates the merged result before applying.
- Validation failures: missing route references, duplicate ids/names, invalid WireGuard/
  OpenVPN/Shadowsocks/SOCKS5/imported configs, bad signer pins, invalid website names or
  routes, invalid DNS filter/server, invalid local-name rules, invalid Via chain, invalid
  Wi-Fi names, missing `onNet`/`onWifi` profiles, active profile missing, provider routes
  with no matching provider or unsupported protocol/fields, subscriptions without HTTPS
  URLs, and app-choice/package issues are all refused with a sanitized reason; nothing is
  partially applied. Shared-suffix website rules are accepted only after the separate
  confirmation and remain saved as rules.
- Keys-off restore: Config needed routes keep their references and metadata, are inactive
  for unreferenced use, and fail closed if referenced by the active profile. Re-entering
  config through the route editor restores the same route id/name and its references; a
  replacement that changes protocol or would enable insecure TLS follows the normal
  replacement confirmations and live apply/rollback. Subscription sources omitted from a
  keys-off backup are not resurrected by route replacement; the user re-adds the
  subscription manually. SOCKS5 routes restored without keys still need config and a
  fresh listener confirmation; SOCKS5 routes restored with keys keep credentials but
  still require listener confirmation and start with UDP off.
- Provider and Tailscale availability: restoring routes for providers not signed in or
  not configured on this phone leaves them visible with **Sign in required** and does not
  sign accounts in or out. Existing sessions and provider options on the restore phone
  stay untouched. Tailscale routes on a phone without sign-in stay unavailable until the
  user signs in; tailnet split-DNS copy is re-read only after sign-in. A backup that
  references a provider option not supported by this app version fails validation with a
  readable reason rather than guessing defaults.
- Keep-current failure and concurrency: if the current setup changes while confirm is
  open, confirming refuses and recomputes the preview; no stale restore overwrites a
  newer edit or profile switch. If keeping fails due to limits after the preview was
  computed, the sheet updates the disabled reason and does not restore. A restore while
  another restore/backup write is in progress is serialized or refused as busy.
- Connected restore failures: live apply validation failure, engine start failure or
  superseded command rolls back to the previous setup/runtime and keeps stored settings;
  a rollback failure enters block-all with Disconnect and Pause available. Restoring a
  setup whose active profile references Config needed or signed-out routes behaves as
  above (rollback while connected; block-all on next Connect while disconnected).
- State resets and rules: restore clears network-profile hand picks, pending decisions
  and Not switched notices; restored `onNet`/`perWifi`/`onWifi` rules are validated and
  applied after the network settles. The Wi-Fi reader cache is dropped. Restoring a
  backup with `perWifi` true but location permission absent on this phone keeps named
  rules stored but inactive with the normal permission explanation.
- Rotation, process death and lifecycle: rotating the sheet keeps progress and fields in
  memory (never writes passphrase/plaintext to saved instance state or disk); process
  death discards the open flow, clears any picker result and leaves setup unchanged. The
  secure flag is cleared when the sheet closes or the activity is recreated without an
  open secure sheet. Back while sealing/opening is disabled; back after a completed
  result closes the sheet.
- Storage and corruption: `VpnStore` keeps atomic sealed writes and existing quarantine/
  confirmed reset on corrupt data; a failed save during restore leaves the previous
  stored setup and rolls back the live change when connected. Backup never reads or
  writes provider account files, Tailscale Go store, Room database or stats files.

## Files and modules

- `android/app/src/main/kotlin/app/taildots/vpn/Backup.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/BackupScrypt.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnModels.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnStore.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnController.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnRuntime.kt`
- `android/app/src/main/kotlin/app/taildots/vpn/VpnState.kt`
- `android/app/src/main/kotlin/app/taildots/presentation/settings/SettingsViewModel.kt`
- `android/app/src/main/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/settings/SettingsScreen.kt`
- `android/app/src/main/kotlin/app/taildots/ui/settings/BackupSheet.kt`
- `android/app/src/main/kotlin/app/taildots/ui/vpn/**`
- `android/app/src/main/kotlin/app/taildots/ui/MainShell.kt`
- `android/app/src/main/kotlin/app/taildots/di/AppModule.kt`
- `android/app/src/test/kotlin/app/taildots/vpn/**`
- `android/app/src/test/kotlin/app/taildots/presentation/settings/**`
- `android/app/src/test/kotlin/app/taildots/presentation/vpn/**`
- `android/app/src/test/kotlin/app/taildots/ui/**`

## Done criteria

- [x] Crypto and envelope tests cover scrypt vectors and parameter limits, seal/open
  round-trip, wrong passphrase versus damaged distinction, header AAD, salt/nonce
  randomness, SHA-256 and precheck errors (foreign/Unbraid magic, truncated, too large,
  newer format/setup, invalid contents), and clearing of sensitive buffers.
- [x] Backup model tests cover included/excluded state, keys toggle stripping and
  Config needed placeholders, subscription omission without keys, provider reference
  serialization without accounts or options, Wi-Fi name count only, size limit and
  validation on read-back, passphrase rules and strength requirement, and format version
  checks.
- [x] Restore model tests cover validation of every feature schema/reference/limit,
  Keep my current setup merge with name collisions and profile limit/size failure,
  shared-suffix website rejection and acceptance, weak-security acceptance, app
  install/signer matching counts, SOCKS5 confirmation reset and UDP off, provider/tailnet
  notes, state resets (auto-switch, tailnet DNS copy) and preview/CAS concurrency.
- [x] Controller tests cover connected live apply success, failure rollback, rollback
  failure block-all, disconnected save/apply-next-connect, serialization with commands
  and edits, atomic store write and restore state resets.
- [x] UI tests cover Settings section and backup sheet validation/strength/keys toggle,
  SAF cancel/new-file refusal/error states, restore precheck/passphrase retry, confirm
  counts and required switches, keep switch enabled/disabled explanation, connected
  notice, result states, rotation/process-death handling, hidden bottom navigation and
  correct back behavior.
- [x] Log, notification, saved-state and file review confirms no passphrase, key,
  plaintext, backup bytes, server secret, subscription URL, Wi-Fi name or package
  inventory leaks outside the secure sheet, sealed store and user-chosen backup file;
  `FLAG_SECURE` is active during secure sheets and cleared on close.
- [ ] `./scripts/test.sh` and `./scripts/build.sh` pass.
- [ ] Manual Android 13+ arm64 device test: create a backup with and without keys,
  restore it on the same phone and a second phone, verify wrong passphrase and damaged/
  foreign/oversized files, verify live restore while connected and rollback behavior,
  test Keep my current setup, weak-security/shared-suffix confirmations, Config needed
  re-entry, subscription omission without keys, app install/signer mismatches and no
  secret leaks in logs or screen previews.
