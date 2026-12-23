---
feature: send-to-device
release: v0.1.0
status: In progress
---

# Send to device

## Purpose and out of scope

Send text, images and arbitrary files from one paired device to one or more paired devices
that granted send permission, with a persistent outbox, resumable chunked transfers,
auto-accepted inbox delivery, history, and platform notifications.

Out of scope: clipboard auto-sync (separate feature), directory sync, editing received
content, per-transfer confirmation for paired devices with send grant, cloud relay, push
services, encryption beyond the tailnet and paired tokens, and shell access (v0.2.0).

## Technical decisions

- Limits: text up to 1 MB; images and files up to 10 GB; empty or whitespace-only text is
  rejected; payload kind is `text`, `image` (image MIME types) or `file`.
- Peer API: `POST /v1/send` accepts metadata `{id, kind, name, size, mime, sha256}` plus
  inline text for `text`, or creates a file transfer; file transfers use
  `POST /v1/transfers`, `PUT /v1/transfers/{id}?offset=N`, `GET /v1/transfers/{id}` and a
  finalize call. Chunk size is 4 MiB. Transfers resume from the receiver-reported offset
  using a `.part` file and verify final size and SHA-256.
- Idempotency: item ids and transfer ids are random UUIDs; retries of the same id return
  the existing item/offset instead of duplicating content.
- Concurrency: at most 2 outgoing and 2 incoming transfers run at once; extra incoming
  requests get 429 with Retry-After. Chunks within a transfer are sequential. Idle upload
  timeout is 30 seconds and a timed-out chunk is retried.
- Multi-target sends create one independent outbox entry per target device sharing the
  same source text/path. Delivery status is tracked per target.
- Outbox: persisted in SQLite. Offline targets queue automatically and retry with backoff
  1 s, 5 s, 30 s, then every 30 s with jitter while the item is pending. Pending entries
  are cancellable and expire after 7 days undelivered. Delivered and sent history expires
  after 30 days; expiry removes history rows and text only.
- Receive: auto-accept from paired devices with send grant. Text is stored in the inbox
  database. Images and files stream into a staging `.part` file, verify size and
  checksum, then publish to the platform Downloads folder:
  - Linux: XDG download directory (via `xdg-user-dir DOWNLOAD`, fallback `~/Downloads`)
    under `taildots/`.
  - Android: MediaStore `Download/taildots` via the app bridge callback.
  Filenames are sanitized (no path separators, control characters or leading dots; max
  255 bytes; fallback `file`) and name conflicts are auto-renamed `name (1).ext`,
  `name (2).ext`, and so on. Saved Downloads files remain after history expiry.
- Notifications: Linux calls `notify-send` when available showing sender and item
  kind/name only (never text content); if missing it is skipped silently. Android posts a
  local notification that opens the inbox. Incoming text never overwrites the clipboard
  automatically; copying is an explicit inbox action.
- History stores direction, peer, kind, name/path, size, timestamps, status and error;
  text is stored inline up to 1 MB. Expiry is enforced by the daemon janitor and on
  startup.

## Surfaces, flows and states

- Send flow: choose payload (text, image or file), choose one or more paired devices with
  send grant, confirm; each target shows its own state. Compose entry points live in the
  Linux CLI/TUI and Android Send tab/share target.
- Delivery states per target: `pending`, `sending` with progress, `delivered`, `failed`
  with reason, `expired`, `cancelled`.
- Inbox states: empty, loading, received item list with text/image/file, actions copy
  text, open/share file, delete item; sent history view shows target and delivery state.
- Receive flow: verified item appears in inbox and notification; files also appear in
  Downloads/taildots.

## Error and edge cases

- Text over 1 MB or file/image over 10 GB: rejected before queueing with a clear message.
- Empty text or no payload: validation error, nothing queued.
- Target offline: queued in outbox and retried; user can cancel; after 7 days pending
  item becomes expired and is shown in history until its 30-day expiry.
- Sender source file missing or changed (size/SHA-256 mismatch) before or during send:
  that outbox entry fails with `source_changed`/`source_missing`; other targets continue.
- Receiver disk full or staging failure: return 507/clear error, remove partial file,
  sender shows failed with retry where applicable.
- Checksum or size mismatch after transfer: discard the `.part` file, return checksum
  error, allow a retry from offset 0.
- Send grant revoked or device unpaired mid-transfer: receiver returns 403/401, sender
  aborts the transfer and marks it denied; no automatic retry after revocation.
- Duplicate retry or duplicate request id: resume existing transfer or ignore already
  delivered item; no duplicate inbox rows or files.
- Name collision on receiver: auto-rename as described; never overwrite an existing file.
- Receiver restarts or app is killed mid-transfer: resumable offset is read from the
  `.part` metadata and the transfer continues when the sender retries.
- Android MediaStore/storage permission error: inbox item marked failed with retry and a
  visible error; text delivery is unaffected.

## Files and modules

- `internal/send/**`

## Done criteria

- [x] Unit tests cover chunk resume, checksum verification and mismatch discard,
      idempotent retries, 4 MiB chunking, name sanitization and conflict renaming, size
      limit rejections, empty text rejection, outbox backoff/expiry, 7-day pending
      expiry, 30-day history expiry, multi-target fan-out and grant revocation.
- [x] Platform tests cover Linux destination path resolution and Android destination
      callback behavior.
- [ ] Manual Linux to Android and Android to Linux sends for text, image and file, plus
      multi-target send and offline queue delivered on reconnect.
- [ ] Manual large-file transfer interrupted and resumed verifies final checksum.
- [ ] Received files appear under Downloads/taildots and remain after history expiry.
- [x] `./scripts/test.sh` passes.
