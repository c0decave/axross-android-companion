# axross companion protocol, version 2

The protocol between axross (the desktop file manager, the **client**) and
axross-android-companion (the app on the phone, the **companion**). This
file is the definition; the app implements it, and axross's fake companion is
built from it. Machine-readable parts:

- [`protocol/schema/protocol-v2.schema.json`](../protocol/schema/protocol-v2.schema.json):
  JSON Schema (2020-12) for every envelope, every method's `params` and
  `result`, every event and the message/contact/thread objects;
- [`protocol/fixtures/`](../protocol/fixtures/): frames as bytes (hex), requests that
  must pass or fail validation with a given error, and scripted sessions
  (what the client sends, what the companion answers). The companion's JVM
  unit tests run against these fixtures, and so can the client's tests;
- [`scripts/ci/companion_client.py`](../scripts/ci/companion_client.py):
  a small reference client (Python 3, stdlib only) that the emulator smoke
  test uses.

Words: *must*, *must not*, *should*, *may* as in RFC 2119.

Version 2 (companion 0.1.1) differs from version 1 (0.1.0) in three
things: the service is given a token by the shell and both sides prove in
the handshake that they hold it (sections 4 and 9); `sms.send` takes a
`client_ref`, and a send asked for again with the same `client_ref` is not
sent again (section 7); `sms.status` can look a send up by its
`client_ref`. A companion speaks one version only: 0.1.1 to 0.2.0 speak 2.

Revision 1 of version 2 (companion 0.1.2) adds what a client of revision 0
can ignore (section 10): the companion keeps its sends on disk, so that
`sms.status` answers and a send asked for again is not sent again across
restarts of the service, process deaths and reboots; `hello` names that
store; `sms.status` says `pending` while a send is still checked; the
`sms.*` events name the `client_ref`; and `backup.export` can be paced by
the client (`window`, `backup.ack`).

Revision 2 (companion 0.1.3) adds what a client of revision 1 can ignore:
`hello` and `status` say which send id the next accepted send gets
(`next_id`) and the highest send id the store ever dropped
(`dropped_through`), and `sms.status`'s `not_found` by `client_ref` says
the latter too. With them a client can tell "never accepted" from "dropped"
without trusting any clock (section 7, `sms.status`).

Revision 3 (companion 0.2.0) adds what a client of revision 2 can ignore:
the **screen stream** (a new frame kind, MEDIA, sent only on a session that
asks for it) and **input** (taps, swipes, global actions, text) through an
accessibility service - each behind a switch on the phone that only the
phone's user can turn on, and with a notification while it is on
(section 11).

Revision 4 (companion 0.2.0) adds messenger apps on the computer (section
12). Revision 5 (companion 0.2.1) adds what a client of revision 4 can
ignore: `telephony.info`, the radio's state per active SIM - operator,
network types, roaming, the SIM's state and the signal - with
READ_PHONE_STATE only, never an identifier (section 7).

## 1. Transport

- The companion listens on the **abstract** Unix domain socket
  `axross-companion` (`LocalServerSocket("axross-companion")`), never on a
  TCP port. The client reaches it through ADB:
  `adb forward tcp:<port> localabstract:axross-companion` and a TCP
  connection to `127.0.0.1:<port>` on the computer, or adb's own stream
  service `localabstract:axross-companion`.
- **Peer check.** The companion reads the peer's credentials
  (`LocalSocket.getPeerCredentials()`) before it reads a single byte and
  accepts only **uid 2000 (shell, i.e. adbd) or uid 0 (root)**. Any other
  uid is closed at once: nothing is read, nothing is written, the log says
  only "refused uid N". Other apps on the phone therefore cannot use the
  socket.
- **The client checks the companion.** While the service does not run,
  any app may listen on the abstract name `axross-companion` itself, and
  adbd would connect the client to it. So the client gives the service a
  token when it starts it (section 9: only the shell can), and the
  companion must prove in `hello` that it holds that token (section 4).
  The client sends nothing but `hello` before that proof.
- The service that listens is started by the client over ADB
  (section 9); it stops by itself five minutes after the last client left.
- At most **4 sessions** at a time. A fifth connection gets the event
  `session.closing` with reason `too_many_sessions` and is closed.
- Byte order everywhere: big-endian.

## 2. Frames

```
+----------------+--------+---------------------------+
| length: u32 BE | kind:u8| payload (length - 1 bytes) |
+----------------+--------+---------------------------+
```

- `length` counts the kind byte and the payload: `1 <= length <= 16777216`
  (16 MiB). A receiver that reads a length of 0 or above 16 MiB, or an
  unknown kind, must treat the stream as broken: the companion sends
  `session.closing` (reason `protocol_error`) and closes.
- `kind = 0x01` **JSON**: the payload is one JSON object, UTF-8, no BOM.
  JSON frames from the client are at most **4 MiB** (`limits.max_request_json`);
  a larger one is skipped unread and answered with `too_large` and
  `"id": null`; the session goes on.
- `kind = 0x02` **BLOB chunk**: binary data (MMS parts, contact photos).
- `kind = 0x03` **MEDIA** (revision 3): one picture of the screen stream,
  sent by the companion only and only on the session that started the
  stream (section 11). A client never sends it; a companion that reads one
  treats it as an unknown kind.

```
BLOB payload:  +-------------+----------+------------------+
               | blob: u32 BE| flags: u8| data             |
               +-------------+----------+------------------+
flags bit 0 = LAST (this chunk completes the blob); other bits 0.
```

- `blob` is an id `>= 1` chosen by the **sender**; the two directions have
  separate id spaces. A blob is one or more chunks with the same id, the
  last one with `LAST` set. Senders should keep chunks at or below 1 MiB of
  data; receivers must accept any chunk that fits in a frame.
- **Blobs come first.** A blob is sent completely *before* the JSON frame
  that refers to it. A JSON value refers to a blob as
  `{"blob": <id>, "size": <bytes>, "mime": "<type>"}`; the receiver checks
  that the blob is complete and has exactly `size` bytes. The companion
  sends a blob's chunks and the JSON that refers to it back to back; a
  receiver should nevertheless accept other frames between them.
- Limits: a blob from the companion is at most 64 MiB; a blob from the
  client at most 8 MiB, and the client's completed but not yet referenced
  blobs at most 32 MiB in all (beyond that: `session.closing`,
  `protocol_error`). A blob id must not be reused while a blob with that id
  is incomplete or unreferenced. Unreferenced blobs are dropped at the end
  of a session.
- This version has no method that takes a blob from the client (MMS
  sending and MMS restore come later); the companion accepts and bounds client
  blobs already so that the framing need not change.

## 3. Messages in JSON frames

Three shapes. Unknown fields must be ignored by both sides (later minor
additions add fields, never change their meaning).

```json
{"id": 7, "method": "threads.list", "params": {"limit": 50}}
{"id": 7, "ok": true, "result": {"threads": [], "next_offset": null}}
{"id": 7, "ok": false, "error": {"code": "permission_denied", "message": "READ_SMS is not granted", "data": {"permission": "READ_SMS"}}}
{"event": "sms.sent", "data": {"send_id": 3, "index": 0, "address": "+15555215554"}}
```

- **Request**: `id` an integer `1 .. 2147483647`, unique among the
  client's requests in flight; `method` a string; `params` an object
  (optional, default `{}`).
- **Response**: exactly one per request, same `id`; `ok` true with
  `result` (an object), or false with `error` (`code`, `message`, optional
  `data`). `message` is for people and never contains message text, numbers
  or names; `code` is what a program looks at.
- **Event**: `event` and `data`, no `id`.
- Requests may be pipelined; responses come in any order. At most **8
  requests in flight** per session; the ninth is answered `busy`.
- A JSON frame that is not a JSON object, has no integer `id` or no string
  `method` is answered with `bad_request` (with `"id": null` where no id
  could be read); the session goes on.
- Integers are JSON numbers without fraction or exponent; ids of messages,
  threads, contacts, parts are 64-bit (`1 .. 2^63-1`; clients in languages
  with 53-bit numbers must parse them as 64-bit). Times are **milliseconds
  since the epoch, UTC** (MMS times, which Android keeps in seconds, are
  converted).
- JSON nesting deeper than 32 levels is `bad_request`.

## 4. Handshake

### The token

- The client makes a **token**: 32 random bytes written as 64 lowercase
  hex characters. It starts (or nudges) the service with it, over ADB
  (section 9): `am start-foreground-service ... --es token <64 hex>`.
- The service keeps the tokens it was given **in memory only** (never on
  disk, never in the log), at most **8**: a ninth drops the oldest; one
  given again counts as the newest. A malformed token (not 64 lowercase
  hex characters) is ignored. They are gone when the service stops.
- `token_id`: the first 32 hex characters of the lowercase hex SHA-256 of
  the token's 64 ASCII characters. It names the token without telling it.

### `hello` and `auth`

The client speaks first: `hello`, then `auth`, both within **10 s** of the
connection, or the companion closes it (`handshake_timeout`).

```json
{"id": 1, "method": "hello", "params": {"protocols": [2], "client": "axross", "client_version": "0.15.186",
 "client_nonce": "3dcdd07d15067a98edb7285e0077180495eee15a99a75fc773bcdf5f636a61ee",
 "token_id": "8c1b57b8b3a7a0c67ddece853a774618"}}
```

```json
{"id": 1, "ok": true, "result": {
  "protocol": 2,
  "revision": 2,
  "app": "axross-android-companion",
  "app_version": "0.1.3",
  "app_version_code": 103,
  "package": "io.github.c0decave.axross.companion",
  "android": {"sdk_int": 34, "release": "14", "manufacturer": "Google", "model": "sdk_gphone64_x86_64"},
  "capabilities": ["contacts", "contacts.photo", "threads", "messages", "messages.search", "message.mark_read", "message.delete", "sms.send", "sms.status", "mms.parts", "mms.part_data", "subscribe", "subscriptions", "backup.export", "backup.restore", "sms.refs", "backup.ack", "sms.dropped"],
  "limits": {"max_frame": 16777216, "max_request_json": 4194304, "max_blob_in": 8388608, "max_blobs_pending": 33554432, "max_blob_out": 67108864, "max_in_flight": 8, "max_recipients": 10, "max_text_chars": 5000, "max_parts": 30, "sends_per_minute": 20, "sends_per_hour": 100, "max_page": 500},
  "default_sms_app": false,
  "permissions": {"READ_SMS": true, "SEND_SMS": true, "RECEIVE_SMS": true, "READ_CONTACTS": true, "READ_PHONE_STATE": true, "POST_NOTIFICATIONS": true, "READ_CALL_LOG": false},
  "sends": {"store": "6feebacd6df89e21d7171200838883d5", "keep_ms": 86400000, "next_id": 1530497217, "dropped_through": 1530496950},
  "session": "3f9c0e1a7b2d4c55:7",
  "auth": {"companion_nonce": "<64 hex>", "proof": "<64 hex>"}
}}
```

```json
{"id": 2, "method": "auth", "params": {"proof": "<64 hex>"}}
{"id": 2, "ok": true, "result": {}}
```

- `protocols`: the versions the client speaks (non-empty, at most 16
  integers). The companion picks the highest it shares. With none in
  common it answers `unsupported_protocol` with `data.supported` (`[2]`)
  and closes - also when the rest of the `hello` is of an older version.
- `client`, `client_version`: strings of at most 64 characters, for the log
  and the notification; optional.
- `client_nonce` (required): 32 random bytes as 64 lowercase hex
  characters, new for every connection. `token_id` (required): 32 lowercase
  hex characters, the id of the client's token. Missing or malformed:
  `bad_request` with `field` `client_nonce` or `token_id` (the session goes
  on, within the 10 s).
- The companion looks the token up by `token_id`. Not there: the error
  **`unknown_token`** (no data), and it closes. The client then starts the
  service with its token again and tries once more.
- Else the result has, beside the rest, `auth`: `companion_nonce`, 32 fresh
  random bytes as 64 lowercase hex characters, and `proof`, the lowercase
  hex HMAC-SHA256 whose key is the token's 64 characters (their UTF-8 bytes,
  not the 32 bytes they spell), over the UTF-8 text

  ```
  axross-companion-2 companion <client_nonce> <companion_nonce>
  ```

  (single spaces, no newline).
- The client checks the proof, in constant time. A wrong or missing proof:
  the client closes and tells its user that something else answers on the
  companion's socket; it sends no other request.
- **`auth`** `{"proof": "<64 hex>"}`: the client's proof, HMAC-SHA256 with
  the same key over `axross-companion-2 client <companion_nonce>
  <client_nonce>`. Right: the result `{}`, and the session is open for every
  method. Wrong: the error **`auth_failed`**, and the companion closes. A
  proof that is not 64 lowercase hex characters: `bad_request` (`field`
  `proof`). `auth` before `hello`, or a second `auth`: `bad_request`
  (`field` `method`).
- Any method other than `hello` and `auth` before a successful `auth`:
  `handshake_required`, then the companion closes. A second `hello`:
  `bad_request` (`field` `method`).
- `capabilities` says what this companion implements. A method whose
  capability is missing answers `not_implemented`. `mms.send` is not in
  this version.
- `permissions` and `default_sms_app` are the state at the time of the
  answer (`status` reads them again). Absent `POST_NOTIFICATIONS` below
  Android 13 is reported as `true` (no such permission there).
- `revision` (since 0.1.2; absent means 0): the additions within version 2
  this companion has (section 10). The capabilities `sms.refs` (the send
  store below, `pending`, `client_ref` in the events), `backup.ack` and
  `sms.dropped` (revision 2: `next_id`, `dropped_through`) say the same per
  feature.
- `sends` (revision 1): the companion's **send store** (section 7,
  `sms.send`). `store` is its id, 128 random bits as 32 lowercase hex
  characters, made together with the store; `keep_ms` (86400000, a day) is
  how long a send is kept after it was accepted. The id changes only when
  the store is new, lost or unreadable: app data cleared, the app
  uninstalled and installed again, a corrupt file. It stays the same across
  runs of the service, process deaths and reboots. A client that sees
  another `store` than before must treat what it knew of earlier sends as
  unknown.
- `sends.next_id` (revision 2): the send id the **next** accepted send
  will get. The companion reads it under the same lock it gives send ids
  out under, and ids only grow, so every send accepted after this `hello`
  - in this session or any other - has an id of at least `next_id`. A
  client records it per session (section 7, `sms.status`).
- `session`: this session's name, "<instance>:<number>" (the instance is
  new with every start of the companion): `sms.status`'s `not_found` lists
  the sessions still open by it (section 6, `sms.status`).
- `sends.dropped_through` (revision 2): the highest send id the store has
  ever dropped, for any reason (older than `keep_ms` and the grace by the
  phone's clock, the 5000-send cap, ...), or `0` if it never dropped one.
  It is the running maximum (ids need not be dropped in order), kept on
  disk with the store, written before or together with the removal of the
  send it counts, and it never decreases; it goes back to `0` only together
  with a new `store` id. It is always below `next_id`.

## 5. Errors

| code | when | `data` |
|---|---|---|
| `bad_request` | malformed request, a parameter missing, of the wrong type or out of range | `field`: the parameter's name |
| `unknown_method` | no such method | |
| `handshake_required` | a request before `hello` and `auth` are done (the session is closed) | |
| `unsupported_protocol` | no common version (the session is closed) | `supported` |
| `unknown_token` | `hello`'s `token_id` names no token the service was given (the session is closed) | |
| `auth_failed` | `auth`'s proof is wrong (the session is closed) | |
| `not_implemented` | known, not in this version (`mms.send`; MMS in a restore) | |
| `permission_denied` | the runtime permission it needs is not granted | `permission` |
| `not_default_sms_app` | Android lets only the default SMS app write messages (delete, mark read, restore) | `default_sms_package` (may be null) |
| `not_found` | no such message, thread, contact, part, send (by `send_id` or `client_ref`; for `client_ref` see `sms.status`), export, restore | for `sms.status` by `client_ref` (revision 2): `store`, `dropped_through` |
| `too_many_recipients` | more than `limits.max_recipients` | `max` |
| `too_large` | a text over `max_text_chars` or more than `max_parts` parts, a frame over `max_request_json`, a part over `max_blob_out` | `max` |
| `rate_limited` | sending would exceed the send limits | `retry_after_ms` |
| `no_subscription` | `sub_id` is not an active SIM subscription | |
| `busy` | too many requests in flight; a second export or restore at a time; revision 6 (`relay.enable`, section 14): the session is a relay already, or the computer has two relay sessions | revision 6: `reason`: `already_enabled` or `relay_sessions` |
| `user_denied` | the phone's user said no (restore) | |
| `cancelled` | an export was cancelled | |
| `opt_in_required` | revision 3: the phone's switch for this is off (only the phone's user can turn it on) | `optin`: the switch's name, one of hello's `optins` (`screen`, `control`, `clipboard`, `clipboard_read`, `share`, `notifications`, `keep_awake`, `chat_copy`, and from revision 6 `relay`) |
| `service_disabled` | revision 3: input needs the accessibility service, which is not enabled in the phone's settings | `service`: `accessibility` |
| `consent_required` | revision 3: `screen.start` without the user's screen-capture consent (section 11) | |
| `no_focus` | revision 3: `input.text` while no editable field has the focus | |
| `gesture_failed` | revision 3: Android cancelled the gesture or did not do the action | |
| `unavailable` | the phone cannot do it now (no app opens the conversation, an image Android cannot decode, a call that did not start); revision 6 (`relay.enable`): adbd may not ask for authentication | revision 6: `reason`: `adbd_not_secure` |
| `denied` | section 13: a session that is not sealed asked for what needs one (the pairing with a pin held, `relay.enable`) | |
| `internal` | anything else (no details that could carry personal data); also a send that could not be written to the send store (it was not sent) | |

## 6. Objects

### Message (`kind: "sms"`)

```json
{"kind": "sms", "id": 123, "thread_id": 5, "address": "+15555215554",
 "date": 1764150000000, "date_sent": 1764149999000, "box": "inbox",
 "read": true, "seen": true, "status": "none", "body": "Hello",
 "sub_id": 1, "locked": false, "error_code": 0}
```

- `box`: `inbox`, `sent`, `draft`, `outbox`, `failed`, `queued` (Android's
  `type` 1..6), `other` for anything else.
- `status`: `none`, `complete`, `pending`, `failed` (the delivery report
  as the provider has it).
- `address` may be an empty string (drafts) or an alphanumeric sender name;
  `sub_id` is `-1` when unknown; `date_sent` is 0 when unknown.

### Message (`kind: "mms"`)

```json
{"kind": "mms", "id": 77, "thread_id": 5, "date": 1764150000000, "date_sent": 0,
 "box": "inbox", "read": false, "seen": true, "subject": null,
 "addresses": [{"address": "+15555215554", "role": "from"}],
 "text": "Look at this", "attachments": [{"part_id": 301, "mime": "image/jpeg", "name": "IMG_1.jpg"}],
 "sub_id": 1, "locked": false}
```

- `role`: `from`, `to`, `cc`, `bcc`. `text`: the `text/plain` parts joined
  by newlines (empty string if none; a part stored in a file is decoded in
  its own `chset`). `attachments`: the parts other than
  `text/plain` and `application/smil`, without their data (`mms.parts`,
  `mms.part_data`).
- `m_type` (revision 5): 128 sent, 132 received, 130 an MMS not
  downloaded yet (only the default SMS app sees those: Android's restricted
  view leaves them out). Delivery and read reports (m_type 134, 136), which
  Android keeps in the same table, are not listed (revision 5).

### Cursor

`messages.list` and `messages.search` page by a cursor, newest first. The
client treats it as opaque and passes back what `next` said:
`{"date": 1764150000000, "kind": "sms", "id": 123}`. The order is `date`
descending, then SMS before MMS at the same millisecond, then `id`
descending.

### Thread

```json
{"id": 5, "date": 1764150000000, "message_count": 12, "unread_count": 2,
 "snippet": "Hello", "read": false, "has_attachment": false, "error": false,
 "archived": false,
 "recipients": [{"address": "+15555215554", "contact_id": 42, "name": "Ada"}]}
```

`contact_id` and `name` are null when no contact matches or `READ_CONTACTS`
is not granted. `snippet` may be null.

Revision 5: when the thread's canonical addresses can't be read (a vendor's
provider; since Android 14 those of a SIM not associated with the
companion's user), the recipients are the address of the thread's newest
message and the thread has `"recipients_from": "messages"`. A thread with
`"orphan": true` is not in Android's threads table: its messages carry a
`thread_id` that names no thread (an app that wrote its own thread id -
the provider keeps a given one); `messages.list` reads it as any thread.

### Contact

```json
{"id": 42, "lookup_key": "0r1-2C...", "name": "Ada Lovelace", "starred": false,
 "has_photo": true,
 "numbers": [{"number": "+1 555-521-5554", "normalized": "+15555215554", "type": "mobile", "label": null}]}
```

`type`: `mobile`, `home`, `work`, `main`, `other`, `custom` (then `label`
is the user's text), or another of Android's names in lower case.
`normalized` may be null.

### Subscription (a SIM)

```json
{"sub_id": 1, "slot_index": 0, "display_name": "SIM 1", "carrier_name": "T-Mobile",
 "country_iso": "us", "is_default_sms": true}
```

## 7. Methods

Parameters in `[]` are optional, with their default. "Needs" names the
runtime permission; without it the answer is `permission_denied`.

### `hello`, `auth`, `ping`, `status`

- `hello` and `auth`: section 4.
- `ping` `{}` → `{"time": <ms>}`.
- `status` `{}` → `{"default_sms_app": bool, "default_sms_package": str|null,
  "permissions": {...as in hello}, "subscribed": [event names], "sessions": n,
  "sends": {"store", "keep_ms", "next_id", "dropped_through"}}`. `sends`
  (revision 2) is the send store as `hello` says it (section 4), read now.

### `subscriptions.list` (needs READ_PHONE_STATE)

`{}` → `{"subscriptions": [Subscription...], "default_sms_sub_id": int}`
(`-1` when there is no default). An empty list on a phone without a SIM.

### `telephony.info` (needs READ_PHONE_STATE; revision 5)

`{}` → the radio's state for each active SIM, as Android's TelephonyManager
gives it to an app with READ_PHONE_STATE and **no location permission**
(the companion has none and asks for none):

```json
{"subscriptions": [
   {"sub_id": 1, "slot_index": 0, "operator_name": "Telekom.de",
    "operator_numeric": "26201", "sim_state": "ready", "roaming": false,
    "data_network_type": "lte", "voice_network_type": "lte",
    "override_network_type": null,
    "signal": {"level": 3,
               "lte": {"rsrp": -96, "rsrq": -11, "rssnr": 14, "rssi": -65},
               "nr": {"ss_rsrp": -92, "ss_rsrq": -11, "ss_sinr": 17,
                      "csi_rsrp": null, "csi_rsrq": null, "csi_sinr": null},
               "gsm": null, "wcdma": null}}],
 "cells": null, "cells_reason": "no_location_permission"}
```

- `operator_name` / `operator_numeric`: the registered network
  (`getNetworkOperatorName`, `getNetworkOperator` - MCC and MNC, 5 or 6
  digits, else null); null when not registered.
- `sim_state`: `absent`, `pin_required`, `puk_required`, `network_locked`,
  `ready`, `not_ready`, `perm_disabled`, `card_io_error`,
  `card_restricted` or `unknown`.
- `data_network_type`, `voice_network_type`: `gprs`, `edge`, `umts`,
  `cdma`, `evdo_0`, `evdo_a`, `1xrtt`, `hsdpa`, `hsupa`, `hspa`, `iden`,
  `evdo_b`, `lte`, `ehrpd`, `hspap`, `gsm`, `td_scdma`, `iwlan`,
  `lte_ca`, `nr` or `unknown` (a client treats any other as `unknown`).
- `override_network_type`: reserved (5G NSA as the status bar shows it
  needs a listener); null in this revision.
- `signal`: null below Android 9. `level` is Android's 0-4; the per-RAT
  objects (Android 10+) are null when that RAT has no measurement, and a
  value Android does not have, or one outside the measurement's range, is
  null. dBm: `rsrp`, `rssi`, `ss_rsrp`, `csi_rsrp`, `rscp`; dB: `rsrq`,
  `rssnr`, `ss_rsrq`, `ss_sinr`, `csi_rsrq`, `csi_sinr`, `ecno`.
- `cells` is always null with `cells_reason` `no_location_permission`:
  cell identities (cell ids, TAC, PCI, ARFCN) need the location
  permission.
- Never in the answer: the IMSI, the ICCID, the IMEI, a phone number.

A companion before revision 5 answers `unknown_method`; a client checks
the capability `telephony.info` first.

### `messages.stats` (needs READ_SMS; revision 5)

`{}` → counts of the phone's message store and of what the companion may
read of it, and why the rest is not readable - **counts only**, never a
text, number or name (capability `messages.stats`):

```json
{"android": {"sdk_int": 35, "release": "15"},
 "default_sms_app": false, "default_sms_package": "com.google.android.apps.messaging",
 "restricted": true, "sub_filter": true,
 "profile": {"managed": false, "profiles": 1}, "read_sms_op": "allow",
 "threads": {"total": 120, "message_count_sum": 5400, "count_zero": 31, "empty": 31,
             "none_readable": 2, "partly_readable": 4, "archived": 3, "no_recipients": 0},
 "sms": {"total": 5100, "by_type": {"1": 3000, "2": 2100}, "sub_ids": {"1": 5000, "-1": 100},
         "date_zero": 0, "no_thread": 0},
 "mms": {"total": 260, "listed": 250, "by_box": {"1": 180, "2": 80},
         "by_type": {"128": 80, "132": 170, "134": 10}, "sub_ids": {"1": 260},
         "date_zero": 0, "no_thread": 0},
 "orphans": {"threads": 0, "messages": 0}, "hidden": 50,
 "vendor": {"deleted": null, "hidden": null}, "canonical_addresses": 140,
 "chat_copy": {"on": false, "kept": 0, "listening": true}}
```

- `restricted`: the companion is not the default SMS app (Android 6+:
  `ProviderUtil.isAccessRestricted`): Android's provider gives it the views
  `sms_restricted` (SMS of `type` 1 and 2 only) and `pdu_restricted` (MMS
  of `msg_box` 1 and 2 whose `m_type` is not 130): drafts, the outbox,
  failed and queued messages and MMS not downloaded yet are never listed.
- `sub_filter`: Android 14+ (`ProviderUtil.getSelectionBySubIds`): every
  app's queries of SMS, MMS and canonical addresses are limited to the SIMs
  associated with its user (and, outside a work profile, `sub_id` -1, the
  restored ones). The threads table is not.
- `profile.managed`: the companion runs in a work profile (Android 11+,
  else null); `profiles`: how many profiles its user has.
- `read_sms_op`: the READ_SMS app-op; `ignore` means Android answers the
  companion's queries with empty lists and no error.
- `threads.message_count_sum`: Android's own count of every thread's
  messages (SMS other than drafts, MMS of m_type 128/130/132 outside the
  drafts box) of the whole store; `count_zero`: threads whose count is 0;
  `empty`: count 0 and nothing readable (on a phone whose SMS app is
  Google Messages: most likely RCS chats, which are not in Android's store
  at all); `none_readable` / `partly_readable`: threads with counted
  messages of which none / only some can be read; `no_recipients`: threads
  whose canonical addresses could not be read.
- `sms.by_type`, `mms.by_box`, `mms.by_type`, `*.sub_ids`: counts of the
  rows the companion could read, by the provider's value.
- `orphans`: readable messages whose `thread_id` is null, 0 or not in the
  threads table (`threads.list` lists the latter as threads of their own).
- `hidden`: `message_count_sum` minus what the same rule counts of the rows
  read - the messages the provider has and keeps from the companion
  (restricted views, other SIMs' or profiles' rows). Never below 0.
- `vendor`: SMS a vendor's own `deleted`/`hidden` column marks (null: the
  provider has no such column).
- `chat_copy`: the kept chat copy (section 12): its switch, how many
  messages it keeps, and whether notification access is given.

### `chats.list`, `chats.clear` (the switch `chat_copy`; revision 5)

- `chats.list` `{[limit: 500] (1..1000), [before: 0]}` → `{"messages":
  [ChatMessage...], "next": id|null, "kept": n, "keep_days": 30, "max":
  5000, "listening": bool}`: the kept chat copy, newest kept first, the
  ids below `before` (0: from the newest); `next` is the last one's id
  while older ones remain.
- `chats.clear` `{}` → `{}`: deletes the copy and its key.

A ChatMessage is `{"id", "app", "conversation": "<32 hex>", "title",
"sender": str|null, "text", "when", "group"}`: `app` the SMS app,
`conversation` an HMAC naming the chat (stable while the copy lives),
`title` its title as the notification shows it, `sender` the sender's name
as shown (null: the phone's own user), `when` the message's time (ms).
Both answer `opt_in_required` (`"optin": "chat_copy"`) while the switch is
off. Section 12, "The chat copy".

### `contacts.list` (needs READ_CONTACTS)

`{[offset: 0], [limit: 500]}` (`limit` 1..1000) → `{"contacts": [Contact...],
"total": n, "next_offset": int|null}`, sorted by name. Contacts without a
phone number are included (`numbers: []`).

### `contacts.photo` (needs READ_CONTACTS)

`{contact_id, [size: "thumb"]}` (`"thumb"` or `"full"`) → a blob, then
`{"contact_id": 42, "photo": {"blob": 1, "size": 5120, "mime": "image/jpeg"}}`.
No photo: `not_found`.

### `calls.list` (needs READ_CALL_LOG; revision 5)

Capability `calls.list`. `{[offset: 0], [limit: 500]}` (`limit` 1..500) →
`{"calls": [Call...], "total": n, "next_offset": int|null}`, newest first
(by `date`, then `id`). Read only: nothing in the call log is changed.

```json
{"id": 7, "number": "+15555215554", "name": "Ada Lovelace", "type": "incoming",
 "date": 1764150000000, "duration": 65, "presentation": "allowed",
 "sim_slot": 0, "account": "a1", "video": false}
```

- `type`: `incoming`, `outgoing`, `missed`, `voicemail`, `rejected`,
  `blocked`, `answered_externally`, or `other`.
- `number` is an empty string unless `presentation` is `allowed` (a
  withheld or unknown caller); `name` is the name the call log cached for
  the number, or null.
- `date` in milliseconds, `duration` in seconds.
- The phone account's own id (on many phones a SIM's ICCID) is **never
  sent**: `account` is `a1`, `a2`, ... - the accounts in the order the log
  first names them, the same label on every page; null when the call has
  none. `sim_slot` (0 for the first slot) where the account names an active
  subscription and READ_PHONE_STATE is granted, else null.
- `video`: the call carried video (`FEATURES_VIDEO`).

### `threads.list` (needs READ_SMS)

`{[offset: 0], [limit: 200]}` (`limit` 1..1000) → `{"threads": [Thread...],
"next_offset": int|null}`, newest first.

### `messages.list` (needs READ_SMS)

`{thread_id, [limit: 100], [before: Cursor]}` (`limit` 1..500) →
`{"messages": [Message...], "next": Cursor|null}`, newest first; `next` is
null on the last page.

### `messages.search` (needs READ_SMS)

`{query, [thread_id], [limit: 100], [before: Cursor]}` (`query` 1..200
characters; `limit` 1..200) → as `messages.list`. A substring search in SMS
bodies and MMS text parts (SQLite `LIKE`: case-insensitive for ASCII only).

### `message.get` (needs READ_SMS)

`{kind, id}` → `{"message": Message}` or `not_found`.

### `message.mark_read` (needs READ_SMS; default SMS app)

`{kind, id, [read: true]}` or `{thread_id, [read: true]}` →
`{"updated": n}`. Android ignores writes to the SMS store from any app but
the default SMS app; the companion therefore answers `not_default_sms_app`
unless it is the default.

### `message.delete` (needs READ_SMS; default SMS app)

`{kind, id}` or `{thread_id}` → `{"deleted": n}`; `not_default_sms_app`
unless the companion is the default SMS app. The client asks its user
first; the companion does not ask again.

### `sms.send` (needs SEND_SMS)

```json
{"id": 9, "method": "sms.send", "params": {"recipients": ["+15555215554"], "text": "Hi", "sub_id": 1, "delivery_report": true,
 "client_ref": "6f1c2a4e-9b0d-4c7e-8a35-2d1f0e9b7c41"}}
```

- `recipients`: 1..**10** strings (`limits.max_recipients`), each at most
  64 characters. Spaces, `-`, `(`, `)`, `.` and `/` are removed; what is
  left must be `+` (optional) and 3..20 digits. Duplicates (after that) are
  `bad_request`. More than 10: `too_many_recipients`.
- `text`: 1..**5000** UTF-16 code units, no NUL, no unpaired surrogates; it
  is split by Android (`SmsManager.divideMessage`) and must give at most
  **30** parts per recipient (`too_large` otherwise).
- `sub_id`: optional; an active subscription's id (`no_subscription`
  otherwise); absent or `-1`: the phone's default for SMS.
- `delivery_report`: optional, default `true`.
- `client_ref`: optional; the client's name for this send, 1..64
  characters of `A-Z`, `a-z`, `0-9`, `_` and `-` (malformed: `bad_request`,
  `field` `client_ref`). axross sends one with every send (a UUID).
- **The send store** (revision 1). Every send the companion *accepts* is
  written to its send store, in the app's private files, **before** any
  part of it is handed to Android: its `client_ref`, `send_id`, the
  normalized recipients with their index and parts, the time of acceptance
  and each recipient's state and reason - never the text. The write is
  atomic (a temporary file, fsync, rename; the reports that follow go to a
  journal, fsync'd line by line). If it fails, the answer is `internal` and
  nothing is sent. The store is never in a backup and never moved to
  another device. A send is kept for `keep_ms` (a day) after acceptance and
  dropped at the latest an hour after that (the grace guards against a
  phone clock that is set forward a little), by the phone's clock; at most
  5000 sends are kept, the oldest dropped first (the rate limit allows 2400
  a day). Every send dropped, for whatever reason, is counted in
  `dropped_through` (revision 2; section 4) in the same atomic write that
  removes it; until that write has worked the send stays (and is found).
- **A send asked for again.** A `sms.send` whose `client_ref` is in the
  send store (accepted within `keep_ms`, from any session, in any run of
  the service) is **not sent again**: the answer is the stored send's
  result, with `"duplicate": true`. It does not count against the rate
  limits, and the first send's events are not sent again (the client asks
  `sms.status`). The parameters of the second request are checked, but not
  compared with the first's. A send that was refused (`rate_limited`,
  `no_subscription`, ...) was not accepted: its `client_ref` may come
  again.
- **While a send is checked** (revision 1). As soon as an `sms.send` with
  a `client_ref` has been read and its parameters have passed the checks
  above, the companion registers that `client_ref` (in memory) as being
  checked - before the permission, the SIM, the division into parts and
  the rate limit are looked at. `sms.status` then says `pending`. A second
  `sms.send` with the same `client_ref` meanwhile waits for the first: it
  is answered after the first, with the first's result and `"duplicate":
  true`, or with the same error the first got. A refused send's
  registration is dropped when its error is answered.
- **Rate limit** (all sessions together, counted per recipient): at most
  **20** messages in any 60 s and **100** in any hour; the sends of the
  store count, so the limit holds across runs of the service. A request that would
  go over is refused whole with `rate_limited` and `retry_after_ms`.
  Android has its own limit too (by default about 30 SMS in 30 minutes per
  app) and then asks the phone's user; that shows as a late `sms.sent` or
  as `sms.failed` with `reason: "limit_exceeded"`.

Result: `{"send_id": 3, "recipients": [{"index": 0, "address": "+15555215554", "parts": 1}], "client_ref": "6f1c...", "duplicate": false}`
(the addresses as normalized; `client_ref` only when the request had one).
`send_id`s do not repeat across runs of the service: the store keeps a
counter, started at a random value in 1..2^31 when the store was made and
written with every accepted send; ids only grow (each accepted send gets
the counter's value, `hello`'s `sends.next_id`, and the counter goes up by
one) and stay below 2^53 - they never wrap (past the last one, `sms.send`
answers `internal`). Then, **to this session only** (for a
duplicate: none; a session that has gone gets none - the reports still go
into the store), per recipient:

- `sms.sent` `{send_id, index, address, [client_ref]}` when every part was
  handed to the network;
- `sms.failed` `{send_id, index, address, reason, result_code,
  [client_ref]}` when a part could not be: `reason` one of
  `generic_failure`, `radio_off`, `null_pdu`, `no_service`,
  `limit_exceeded`, `short_code_not_allowed`, `short_code_never_allowed`,
  `fdn_check_failure`, `other`; `result_code` Android's number;
- `sms.delivered` `{send_id, index, address, status, [client_ref]}` when
  the delivery reports of all parts are in (`status`: `complete`,
  `pending`, `failed`); only with `delivery_report` and only if the network
  sends reports.

`client_ref` (revision 1) is in each when the send had one.

When the companion is not the default SMS app, Android itself stores sent
messages in the "sent" box; when it is, the companion stores them.

### `sms.status`

`{send_id}` or `{client_ref}` (exactly one: both is `bad_request` with
`field` `client_ref`, neither `bad_request` with `field` `send_id`) →

```json
{"send_id": 3, "recipients": [{"index": 0, "address": "+15555215554", "state": "sent", "reason": null}],
 "client_ref": "6f1c...", "store": "6feebacd6df89e21d7171200838883d5", "accepted": 1764150000000}
```

(`client_ref` when the send had one). The answer comes from the send store
(revision 1; `sms.send`), so it is there also for a send of an earlier run
of the service: after a restart, a process death, a reboot. `store` is the
store's id (as in `hello`), `accepted` the time the send was accepted (the
phone's clock, ms). `state` is one of `sending`, `sent`, `failed`,
`delivered`, `delivery_failed`, `unknown`; `reason` is set for `failed` (the
values of `sms.failed`). Android's reports reach the store also while the
service does not run (a receiver in the app's manifest takes them).

- **`unknown`** (revision 1): the send was handed to Android, but its
  outcome was never recorded and will not be. The rule: a recipient that
  is still `sending` **one hour** after acceptance is `unknown` from then
  on, and a report that Android gives later is ignored (so the answer does
  not change once it said `unknown`). It happens when the process died
  between the store's write and Android taking the send, or when Android
  never reported. A client should treat it as "may have been sent".
- **`pending`** (revision 1): while an `sms.send` with that `client_ref` is
  still being checked (`sms.send`, "While a send is checked"), the answer
  is

  ```json
  {"client_ref": "6f1c...", "send_id": null, "recipients": [], "pending": true, "store": "6feebacd6df89e21d7171200838883d5"}
  ```

  and the client asks again a little later (or waits for the `sms.send`'s
  answer).
- **`not_found`**: by `send_id`, no such send in the store. By
  `client_ref`, the store has no send with it: it was never accepted
  (refused, or it never arrived), **or** it was accepted and has been
  dropped since. Revision 2 tells them apart without a clock: the error's
  `data` is

  ```json
  {"code": "not_found", "message": "...", "data": {"store": "6feebacd6df89e21d7171200838883d5", "dropped_through": 1530496950, "open_sessions": ["3f9c0e1a7b2d4c55:7"]}}
  ```

  `store` and `dropped_through` as in `hello` (section 4), read after the
  look-up (as `dropped_through` only grows, it counts every send that was
  gone by then).

  **The client's rule** (revision 2). For each session the client records
  `F` = that session's `hello` `sends.next_id`. Every send accepted from
  that session has an id ≥ `F` (the companion reads `next_id` under the
  lock it allocates ids under, and ids only grow), so such a send is
  either still in the store (and found) or counted in `dropped_through`.
  Hence a `not_found` for a `client_ref` sent over a session with `F`
  means **"never accepted", "not sent"** exactly when

  - `data.store` is the `sends.store` of that session's `hello`, and
  - `data.dropped_through < F`, and
  - the session that carried the request is closed: its name (`hello`'s
    `session`, "<instance>:<number>") is not in `data.open_sessions`.

  `open_sessions` lists the sessions whose reader still runs, taken
  before the store is asked. A request is noted ("checking") when its
  session reads it, so once that session's reader has ended nothing of it
  can still arrive - while it runs, a request may still be on its way (a
  stalled transport, a connection the client already gave up), and the
  client must keep saying "unknown". A client never proves "not sent" by
  waiting (buddy chaos BUG-08). A companion that does not send
  `open_sessions` (or `session`) proves nothing.

  Otherwise (`dropped_through ≥ F`: something of that session's sends or
  after them may have been dropped; another `store`: the store was lost)
  the client must say "unknown" ("may have been sent") rather than "not
  sent", and must not send it again without asking. No clock is involved:
  a phone clock set forward by days makes the store drop sends early, and
  `dropped_through` shows it.

  `pending` (above) is still answered while that `client_ref` is checked:
  it is not `not_found`.

  With a companion of revision 1 (no `data`): "not sent" only while the
  store is the same and the send is younger than `keep_ms` - which depends
  on the phone's clock, so a careful client says "unknown" there too. With
  revision 0 (which forgot its sends when its service stopped): "unknown".

### `mms.parts` (needs READ_SMS)

`{id}` (the MMS id) → `{"message_id": 77, "parts": [{"part_id": 301, "mime": "image/jpeg", "name": "IMG_1.jpg", "content_id": "<img1>", "charset": 106, "text": null, "has_data": true}]}`.
`text` is the part's text for `text/plain` and `application/smil`, else null.

### `mms.part_data` (needs READ_SMS)

`{part_id}` → a blob, then `{"part_id": 301, "data": {"blob": 2, "size": 48211, "mime": "image/jpeg"}}`.
Over 64 MiB: `too_large`.

### `mms.thumbnail` (needs READ_SMS; revision 5, companion 0.3.1)

`{part_id, [max_side: 320]}` (`max_side` 64..1024) → a blob, then
`{"part_id": 301, "width": 320, "height": 240, "data": {"blob": 2, "size": 18342, "mime": "image/jpeg"}}`.
The part's picture decoded on the phone (sampled down: the full picture is
never held), scaled so its longest side is at most `max_side` - never
larger than it is, the aspect kept - and encoded as a JPEG (quality 82). A
part that is not a picture (`image/jpeg`, `png`, `gif`, `webp`, `bmp`,
`heic`, `heif`), or one Android can't decode: `unavailable`; a part over
24 MiB: `too_large`; no such part: `not_found`. For the whole part, use
`mms.part_data`. A companion 0.3.0 answers `unknown_method`: a client
checks the capability `mms.thumbnail` first.

### `thread.open` (revision 5, companion 0.3.1)

`{thread_id}` → `{"thread_id": 5}`: the conversation opened in the
phone's default SMS app (`ACTION_VIEW` on
`content://mms-sms/conversations/<thread_id>`), on the phone's screen. It
acts as the phone's user, so it needs, checked in this order: the switch
`control` (remote control; `opt_in_required` `{"optin": "control"}`, as
`notification.open`), READ_SMS (`permission_denied`), the companion's
accessibility service, which Android lets start an activity from the
background (`service_disabled`), and a token of the session's input rate
limit (`rate_limited` with `retry_after_ms`, the `input.*` budget). No app
that opens it, or Android refusing: `unavailable`. Nothing is read or changed; the SMS app shows what it
shows. A companion 0.3.0 answers `unknown_method`: a client checks the
capability `thread.open` first (a client may open it over ADB instead:
`am start -a android.intent.action.VIEW -d content://mms-sms/conversations/<id>`).

### `mms.send`

Not in this version (`not_implemented`). Building an M-Send.req PDU and
handing it to `SmsManager.sendMultimediaMessage` is planned; the request
will take its attachments as client blobs (section 2).

### `subscribe`, `unsubscribe`

`{events: ["message.received", "messages.changed"]}` → `{"events": [...now subscribed...]}`.
`unsubscribe` with `[events]` (default: all). Unknown event names are
`bad_request`.

### `backup.export` (needs READ_SMS)

`{[thread_id], [include_mms: true], [include_mms_data: true], [window]}` →
`{"export_id": 1, "sms_count": n, "mms_count": m}`, then the events, in
order:

- `backup.items` `{export_id, seq, items: [Message...]}` (`seq` from 0; at
  most 500 SMS or 20 MMS an event). With `include_mms_data`, every MMS item
  has `parts` (as in `mms.parts`) and each part with data has
  `"data": {"blob", "size", "mime"}`, its blob sent before the event;
- `backup.done` `{export_id, sms, mms, blobs}` at the end, or
  `backup.failed` `{export_id, code}` (`cancelled`, `permission_denied`,
  `internal`).

One export at a time per session (`busy`). `backup.cancel` `{export_id}` →
`{}` (its answer comes before the `backup.failed` it causes; `not_found`
unless it is the session's running export). The data are streamed as they
are read: a slow client slows the export, nothing piles up on the phone.

**Flow control** (revision 1). With `window` (an integer 1..64; out of
range: `bad_request`, `field` `window`), at most `window` `backup.items`
events are *outstanding* - sent, but not yet acknowledged; `backup.done`
and `backup.failed` are not counted. The client acknowledges with

- `backup.ack` `{export_id, seq}` → `{}`: every `backup.items` of that
  export up to and including `seq`. An ack of a `seq` acknowledged before
  changes nothing. A `seq` above the last one sent: `bad_request` (`field`
  `seq`); an `export_id` that is not the session's export: `not_found`.
  The answer comes before the events the ack lets go. The session's last
  export stays known until its next export or the end of the session, so
  acks that come after `backup.done` are answered `{}`.

While the export waits for acks, the session goes on reading and answering
every other request (the export waits on its own thread); it waits as long
as the session is open, and `backup.cancel` ends it. Without `window`, the
export does not wait for acks (as in revision 0).

**The backup file** (what axross writes; the companion only streams): JSON
Lines, UTF-8. Line 1:
`{"format": "axross-sms-backup", "version": 1, "created": <ms>, "device": {...hello's android...}, "app_version": "0.1.3"}`;
then one Message object per line, exactly as `backup.items` carries them,
MMS part data base64 in `"data": {"base64": "...", "mime": "..."}` instead
of a blob reference. Files with mode 0600.

### `backup.restore.begin`, `.chunk`, `.end` (needs READ_SMS; default SMS app; asks)

1. `backup.restore.begin` `{sms_count, [source]}` (`sms_count`
   1..1000000; `source` at most 100 characters, shown to the phone's user,
   e.g. a file name) → `{"restore_id": 1, "state": "waiting_for_user"}`.
   The companion shows a notification "axross wants to restore N messages";
   tapping it opens a screen with *Restore* and *Cancel*, and *Restore*
   first asks Android to make the companion the default SMS app if it is
   not. Then the event
   `backup.restore.state` `{restore_id, state}` with `state` one of
   `approved`, `denied`, `not_default_sms_app` (the user kept the other
   app), `expired` (no answer within 5 minutes).
2. `backup.restore.chunk` `{restore_id, items: [Message...]}` (at most 500
   items; only `kind: "sms"` - MMS items are counted as `rejected` in
   this version) → `{"inserted": n, "skipped": n, "rejected": n}`. `skipped`:
   already on the phone (same address, date, box and body). Only after
   `approved`, and only while the companion is still the default
   (`not_default_sms_app` otherwise).
3. `backup.restore.end` `{restore_id}` → `{"inserted": n, "skipped": n,
   "rejected": n, "previous_default_sms_package": str|null}`. The companion
   then shows a notification asking the user to make their own messaging
   app the default again (Android does not let an app give the role back by
   itself), when the restore was `approved` and the companion is still the
   default. Since 0.3.1 `end` is taken in every state but ended, on the
   session that began the restore only (`not_found` otherwise, and for a
   second `end`): `waiting_for_user` (the client cancelled or gave up while
   the phone asks: the question's notification is withdrawn, a later tap on
   it takes nothing), `approved`, `denied`, `not_default_sms_app`,
   `expired`. A client sends it after any error, cancel or timeout once
   `begin` succeeded.

One restore at a time on the phone (`busy`). A restore belongs to its
session: when that session closes the restore ends as if it had sent `end`
(an `approved` one asks the user to give the default SMS app back, a
waiting one's question is withdrawn and the SMS role is no longer asked
for it), and a restore whose session is gone never makes a new `begin`
`busy` (0.3.1; before, an interrupted restore stayed `busy` until the
companion's process ended).

A chunk item the companion does not restore (`body` over 100 000 UTF-16
units, `address` over 256 - since 0.3.1 -, an unknown `box`, an MMS) is
counted in `rejected`; the chunk itself is still answered with its counts.
A malformed item (not an object, no `date`, a field of the wrong type)
fails the chunk with `bad_request`.

## 8. Events

| event | to | data |
|---|---|---|
| `message.received` | sessions subscribed to it | `{"message": Message}` - a new message in the inbox, as stored |
| `messages.changed` | sessions subscribed to it | `{}` - something in the SMS/MMS store changed (at most one a second) |
| `sms.sent`, `sms.failed`, `sms.delivered` | the session that sent, while it is open | see `sms.send` (with `client_ref` since revision 1) |
| `backup.items`, `backup.done`, `backup.failed` | the exporting session | see `backup.export` (paced by `backup.ack` with `window`) |
| `backup.restore.state` | the restoring session | see restore |
| `screen.state` | every authenticated session | revision 3: `{"state", "reason"}`, the state `ready`, `denied` or `stopped` (section 11) |
| `screen.format`, `screen.stats` | the stream's session | revision 3: see section 11 |
| `session.closing` | one session | `{"reason": "..."}` - the last frame before the companion closes |

`session.closing` reasons: `service_stopping`, `fgs_timeout` (Android 15+
ended the service's daily time: companions up to 0.4.1, whose service was
of the type dataSync - six hours in any 24), `protocol_error`, `slow_reader` (the client
did not read for 60 s while frames waited), `too_many_sessions`,
`handshake_timeout` (no successful `auth` within 10 s of the connection).

`message.received` comes from a content observer on the SMS/MMS store
(started by `SMS_RECEIVED` too), so it works whether or not the companion
is the default SMS app; it reports messages that arrived while the session
was subscribed, each once.

## 9. Install and start (what axross does over ADB)

| step | command |
|---|---|
| install | `adb install -r axross-android-companion-<v>.apk` (checksum checked first; an install by ADB allows SMS permissions to be granted) |
| grant | `adb shell pm grant io.github.c0decave.axross.companion android.permission.<P>` for READ_SMS, SEND_SMS, RECEIVE_SMS, READ_CONTACTS, READ_PHONE_STATE, POST_NOTIFICATIONS (13+) |
| start | `adb shell am start-foreground-service -n io.github.c0decave.axross.companion/io.github.c0decave.axross.companion.CompanionService --es token <64 hex>` (Android 8+); the service is exported only to holders of `android.permission.DUMP`, which the shell has and apps do not. Also when it runs already: the start gives it the token (section 4) |
| connect | `adb forward tcp:0 localabstract:axross-companion`, then TCP to the port adb printed |
| start, fallback | `adb shell am start -n io.github.c0decave.axross.companion/io.github.c0decave.axross.companion.ShellStartActivity --es token <64 hex>`, where Android refuses the service's start from the shell (below) |
| open the app | `adb shell am start -n io.github.c0decave.axross.companion/.MainActivity` (when a grant failed: the user grants there; the screen takes no token) |
| open a switch | `adb shell am start -n io.github.c0decave.axross.companion/io.github.c0decave.axross.companion.ShellStartActivity --es show_optin control` (capability `optins.show`): the app opens at that switch, marked, for the user to tap; nothing is changed (section 11) |

Debug builds (CI) are `io.github.c0decave.axross.companion.debug` and
listen on the same socket name; install one or the other. Their classes keep
the release's names, so the component is
`io.github.c0decave.axross.companion.debug/io.github.c0decave.axross.companion.CompanionService`.

Where Android refuses the service's start from the shell, `am start -n
<package>/io.github.c0decave.axross.companion.ShellStartActivity --es token
<64 hex>` starts it (since 0.1.2): an activity without a screen, not in the
launcher, that hands the token to the service and finishes at once (start
it without `-W`: it never draws, and `am start -W` may then wait for ever
on older Android versions). Like
the service it is exported only to holders of `android.permission.DUMP` -
the shell, not apps - so no app can give the service tokens of its own and
push the client's token out. `MainActivity`, the launcher's screen, which
any app may start, takes no token and no `--ez listen` any more (0.1.1's
`--ez listen true --es token` there is gone); its button starts the service
without a token.

Which permissions need the phone's user (see docs/INSTALL.md, "Permissions"):
all six can be granted by `pm grant` when the app was installed by ADB;
some vendor systems (e.g. MIUI's "USB debugging (security settings)")
refuse `pm grant`, and then the user grants them in the app. Becoming the
default SMS app (restore, delete, mark read) always needs the user's tap on
the phone.

## 10. Versioning

`protocol` is an integer. Additions that old clients can ignore (new
fields, new methods, new events, new error codes, new capabilities) keep
the version; anything else raises it. Version 2 raised it because the
handshake changed (a version-1 client cannot open a session with a
version-2 companion: it gets `unsupported_protocol`). A client should treat an unknown
error code as `internal`, an unknown `box`/`status`/`reason` as `other`, and
an unknown send `state` as `unknown`.

Additions within a version are counted by `hello`'s `revision` (absent: 0)
and named by capabilities.

**Revision 1 (companion 0.1.2)**, within version 2:

- `hello`: `"revision": 1`, `"sends": {"store", "keep_ms"}`, the
  capabilities `sms.refs` and `backup.ack` (section 4);
- the send store: accepted sends written to disk before they are sent,
  kept for `keep_ms` (a day, not an hour as in revision 0), across runs of
  the service; `sms.send` with a known `client_ref` is a duplicate also
  after a restart, and one with a `client_ref` that is still being checked
  waits for it; `send_id`s do not repeat across runs; the rate limit holds
  across runs (section 7, `sms.send`);
- `sms.status`: from the store, with `store` and `accepted`; the state
  `unknown`; `pending` for a `client_ref` still being checked; `not_found`
  by `client_ref` means "not sent" while `store` is unchanged and the send
  is younger than `keep_ms` (section 7, `sms.status`);
- `sms.sent`, `sms.failed`, `sms.delivered` carry `client_ref`;
- `backup.export`'s `window` and the method `backup.ack`;
- outside the protocol: `ShellStartActivity` for the start with a token;
  `MainActivity` takes no token (section 9).

A client of revision 0 sees only fields and capabilities it ignores; the
one change it may notice is that sends are remembered for a day and across
restarts, so a `client_ref` it sends again after an hour is still a
duplicate.

**Revision 2 (companion 0.1.3)**, within version 2:

- `hello`: `"revision": 2`; `sends` gains `next_id` (the id the next
  accepted send gets) and `dropped_through` (the highest send id the store
  ever dropped, for any reason, or 0), so it is `{"store", "keep_ms",
  "next_id", "dropped_through"}`; the capability `sms.dropped` (section 4);
- the send store keeps `dropped_through` on disk, written before or with
  each removal, never lowered, reset only with a new store id; send ids
  only grow and never wrap (section 7, `sms.send`);
- `status`: `sends`, the same object as `hello`'s, read at the time of the
  answer (section 7);
- `sms.status` by `client_ref`: `not_found` carries `data` `{"store",
  "dropped_through"}`; it means "never accepted" exactly when the store is
  unchanged and `dropped_through` is below the `next_id` of the `hello` of
  the session the send went over - no clock involved (section 7,
  `sms.status`). `pending` is unchanged.

Everything else is as in revision 1. A client of revision 1 sees only
fields and a capability it ignores.

**Revision 3 (companion 0.2.0)**, within version 2:

- `hello` and `status`: `"revision": 3`, `optins` (`{"screen", "control",
  "clipboard"}`: the phone's switches), `accessibility` (`{"enabled"}`) and
  `display` (`{"width", "height", "density", "rotation"}`); the
  capabilities `screen`, `screen.jpeg`, `screen.h264`, `input` and
  `clipboard.set`;
- the frame kind MEDIA (`0x03`), from the companion only, only on a
  session that called `screen.start`;
- the methods `screen.prepare`, `screen.start`, `screen.stop`,
  `screen.keyframe`, `input.tap`, `input.long_press`, `input.swipe`,
  `input.global`, `input.text`, `clipboard.set`; the events `screen.state`, `screen.format`,
  `screen.stats`; the error codes `opt_in_required`, `service_disabled`,
  `consent_required`, `no_focus`, `gesture_failed` (section 11);
- outside the protocol: `ScreenCaptureActivity` (DUMP, like
  `ShellStartActivity`) asks the user for the screen-capture consent; the
  app's switches; the accessibility service `ControlService`.

A client of revision 2 sees only fields and capabilities it ignores and
never gets a MEDIA frame (it never calls `screen.start`).

**Revision 4 (companion 0.2.0)**, within version 2: messenger apps on the
computer (section 12) - `input.focus` and `input.text`'s `field`,
`window.foreground`, `clipboard.get`, the notification mirror
(`notifications.list`, `notification.open`, `notification.reply`, the
events `notification.posted` and `notification.removed`), the switches
`clipboard_read`, `share` and `notifications` in `optins`, the error codes
`focus_changed` and `unavailable`, and the capabilities `input.focus`,
`clipboard.get`, `window.foreground`, `share` and `notifications` (and,
from buddy review 4, `input.enter`, `clipboard.clear`, `keep_awake` with
the methods `input.enter`, `clipboard.clear`, `screen.keep_awake` and the
switch `keep_awake`; from buddy review 5, `input.check` with the method
`input.check` and `input.focus`'s `conversation`; from buddy review 6,
`input.key` with the method `input.key`; and, outside the protocol,
`optins.show`: ShellStartActivity's `--es show_optin <switch>` opens the
app at a switch for the user to tap, section 11). A
client checks the capability before it uses one: a companion of revision
3 has none of them, and the client falls back (section 12).

**Revision 5 (companion 0.3.0)**, within version 2: the method
`telephony.info` (section 7) and its capability `telephony.info`;
`hello`'s `"revision": 5`. It needs READ_PHONE_STATE (which the
companion already asks for) and no switch: it reads the radio's state,
changes nothing, and gives no identifier. Also: the method
`messages.stats` (capability `messages.stats`, READ_SMS, counts only);
threads of orphaned messages in `threads.list` (`"orphan": true`) and
`"recipients_from"`; the MMS field `m_type`, and MMS delivery and read
reports no longer listed as messages; the switch `chat_copy` in `optins`
with the methods `chats.list` and `chats.clear` (capability `chats`;
section 12). A client of revision 4 sees only capabilities, fields, a
switch and threads it can ignore (an orphan thread reads as any thread).

**Companion 0.3.1**, within revision 5: the methods `mms.thumbnail` (an
MMS picture made small on the phone) and `thread.open` (the conversation
opened in the default SMS app), each with its capability of the same name;
`hello`'s `"revision"` stays 5. A client checks the capabilities: a
companion 0.3.0 has neither and answers `unknown_method`.

## 11. Screen and input (revision 3)

### Opt-ins

Everything in this section is **off** until the phone's user turns it on
in the app, each part with a switch of its own:

- `screen` - "Share the screen with the computer";
- `control` - "Let the computer tap, swipe and type";
- `clipboard` - "Let the computer set the clipboard";
- later revisions add `clipboard_read`, `share`, `notifications`, `keep_awake` (4), `chat_copy` (5) and
  `relay` (6, section 14: "adb relay"; global like the others).

No method, intent or extra changes a switch (`show_optin`, below, only
shows one); `hello` and `status` report
them as `optins`, and so does every `ping` answer. Every change is sent at
once to every authenticated session, subscribed or not, as the event
`optins.changed` (data: the `optins` object). A client that steers the
phone by other means too (key events over `adb shell input`, which the
companion never sees) must stop when `control` goes off: it should read
the switch (`status`, `ping`, or the event) before each batch of such
input. The switches are the phone user's consent, shown on the
phone - not a boundary against the computer the phone is connected to: an
ADB shell can open the app and tap them as a finger can (docs/SECURITY.md). Turning one off stops what it allowed at once (the stream ends
with `screen.state` `stopped`, reason `opt_out`). On top of the switches
come Android's own consents: its screen-capture dialog before **every**
stream, and the accessibility service, which only the user can enable in
Settings → Accessibility (a client must never write
`enabled_accessibility_services` over ADB). While a stream runs, the
companion shows an ongoing notification with **Stop**; while `control` is
on and the service enabled, one with **Turn off**.

Every method of this section answers `opt_in_required` (with `data.optin`)
while its switch is off: `screen.*` needs `screen`, `input.*` `control`,
`clipboard.set` `clipboard`. While `clipboard` is on, the service's
notification says so.

### Opening a switch for the user

A client whose request was refused for a switch that is off may open that
switch on the phone, so that the user turns it on with one tap (capability
`optins.show`):

```
adb shell am start -n <package>/io.github.c0decave.axross.companion.ShellStartActivity --es show_optin <switch>
```

`<switch>` is one of the names in `optins` (`screen`, `control`,
`clipboard`, `clipboard_read`, `share`, `notifications`, `keep_awake`),
exactly. The app's screen opens scrolled to that switch, marked, with a
line saying that the computer asks for it. **Nothing is changed**: the
switch stays as it is until the user taps it, and the user's choice is
kept as every switch's is. When the user turns it on, every session gets
`optins.changed` at once; the client then lets the user repeat what was
refused - it never sends the refused request again by itself. Any other
value shows nothing; without a token (`--es token`) the activity starts
no service either. Like the token, the extra is taken only from the shell
(the activity is guarded by DUMP); `MainActivity`, which any app may
start, still takes nothing from its intent - the switch to mark is handed
over inside the app, for 10 s, once. `ScreenCaptureActivity`, started
while `screen` is off, opens the app at the `screen` switch the same way.
A companion without `optins.show` ignores the extra (and starts the
service without a token, as for a plain start): a client then tells the
user where the switch is instead.

### The screen stream

1. `screen.prepare` `{}` → `{"consent": "granted"|"needed"}`. With
   `needed` the client starts the consent screen over ADB:
   `adb shell am start -n <package>/io.github.c0decave.axross.companion.ScreenCaptureActivity`
   (exported only to DUMP holders - the shell - like `ShellStartActivity`;
   it takes nothing from its intent). Android shows its own dialog; the
   answer comes as the event `screen.state` to every authenticated session:
   `{"state": "ready"}`, or `{"state": "denied", "reason": "user"|"opt_in_required"|"unavailable"}`.
2. `screen.start` `{[codec: "h264"|"jpeg" = "h264"], [max_size: 0 or
   320..4096 = 1280], [bit_rate: 250000..32000000 = 4000000], [max_fps:
   1..60 = 30], [quality: 10..95 = 70]}` → `{"stream": <id>}`. The session
   that sends it **becomes the stream's session**: MEDIA frames go to it
   only. A client therefore opens a connection of its own for the stream
   (`hello` and `auth` as always), so that pictures never wait in front of
   other answers. Without a consent (or with one already used: one
   consent is one stream) the answer is `consent_required`; with a stream
   running, `busy`. `max_size` is the longer side in pixels (0: the
   display's own size); both sides are made even.
3. Before the first picture and after every change of size or rotation the
   stream's session gets `screen.format` `{"stream", "codec", "width",
   "height", "rotation"}` (rotation in degrees: 0, 90, 180, 270); every two
   seconds `screen.stats` `{"stream", "sent", "dropped", "kbps"}`.
4. `screen.keyframe` `{}` asks the encoder for a sync frame; `screen.stop`
   `{}` ends the stream **and** the projection (the next stream asks the
   user again) - only the asking session's own stream: with another
   session's stream running the answer is `busy`. The stream also ends
   when its session closes, when the user taps Stop or turns the switch
   off, when Android ends the projection, and when a new consent replaces
   the old one - each time with `screen.state` `{"state": "stopped",
   "reason": "client"|"session_closed"|"user"|"opt_out"|"system"|"encoder"|"service_stopped"|"replaced"}`.
   A consent not used for a stream within 60 s is given back
   (`"reason": "consent_expired"`).

MEDIA frames:

```
MEDIA payload: +-------------+---------+----------+---------------+------+
               | stream u32  | type u8 | flags u8 | pts_us u64    | data |
               +-------------+---------+----------+---------------+------+
type 1: H.264 codec config (SPS and PPS, Annex B)
type 2: H.264 access unit (Annex B)
type 3: a JPEG picture (always a key frame)
flags bit 0 = KEY: decodes on its own (an H.264 sync frame; every JPEG)
```

- H.264 comes from MediaCodec (`video/avc`); a config frame is sent before
  the first key frame and again before the key frame after any drop.
  `pts_us` is the encoder's presentation time in microseconds. After a
  change the picture is repeated every 100 ms - Android repeats it up to
  about ten times, then a still screen sends nothing until it changes
  (`screen.stats` still comes every two seconds).
- JPEG pictures come from an ImageReader at most `max_fps` a second, only
  when the screen changed.
- **Backpressure, never delay.** At most 6 MEDIA frames (8 MiB) wait for a
  session's writer; a picture beyond that is dropped, the encoder is asked
  for a key frame, and every H.264 picture until it is dropped too - so a
  slow client sees fewer pictures, never older ones. A client that reads
  nothing for 60 s is closed (`slow_reader`). A client should keep only
  the newest decoded picture as well.

### Input

Needs `control` and the accessibility service (`service_disabled`
otherwise). At most 50 input requests a second per session
(`rate_limited`, `retry_after_ms`). Coordinates are display pixels of the
current rotation (`display` in `hello`/`status`, or the stream's
`screen.format` scaled back); each 0..100000, and every point inside the
display as it is when the request comes (`bad_request`, field `point` or
`points`, otherwise).

- `input.tap` `{point: [x, y]}` → `{}` once Android has played it;
- `input.long_press` `{point: [x, y], [duration_ms: 400..10000 = 600]}`;
- `input.swipe` `{points: [[x, y], ...] (2..64), [duration_ms: 1..10000 = 300]}`;
- `input.global` `{action}`: `back`, `home`, `recents`, `notifications`,
  `quick_settings`, `power_dialog`, `lock_screen`, `screenshot` (the last
  two need Android 9; `not_implemented` below);
- `input.text` `{text (1..10000 UTF-16 units, no NUL, no unpaired
  surrogate), [mode: "set"|"append" = "set"]}`: into the field that has the
  input focus (`no_focus` without one). A password field is written into,
  never read (`append` there is `bad_request`, field `mode`).

Every `input.*` request may carry `not_after_ms` (an integer ≥ 0): the
time after `hello` (on the companion's clock, from when it read `hello`)
past which the input must not be done. Input that arrives, or waits in the
queue, past it is answered `expired` and nothing is done - a client whose
link stalled is never surprised by its taps landing seconds later. A
companion that checks it says so with the capability `input.expiry`; a
client counts from just before it sent `hello`, so the link's constant
delay cancels out and only a stall counts.

A gesture Android cancels answers `gesture_failed`. Key events other than
the global actions are not possible through accessibility: a client sends
them with `adb shell input keyevent`.

### Clipboard

`clipboard.set` `{text (1..100000 UTF-16 units, no NUL, no unpaired
surrogate)}` → `{}` once the phone's clipboard holds it (at most 2 a second
per session: `rate_limited`, `retry_after_ms`) (marked sensitive on
Android 13+, so the system's preview hides it). A client pastes it with
`adb shell input keyevent 279` (KEYCODE_PASTE) or lets the user paste.
Reading the clipboard is not in revision 3: Android 10+ lets only the app
in front read it.

### Not in revision 3 (planned)

Reading the screen's UI tree (`ui.tree`, its own switch `read`), the
event `clipboard.changed` and the CA certificate list (`certs.list`) are
designed in axross-android-buddy's SPEC (section 5) and come in a later
revision; their capabilities are not in `hello` until then. Reading the
clipboard came in revision 4 (`clipboard.get`, section 12).

## 12. Messenger apps (revision 4)

What a computer needs to use messenger apps (WhatsApp, Signal, Telegram,
Threema, Element, the SMS app) running on the phone. Each part is behind
a switch of its own, off until the phone's user turns it on in the app:

- `clipboard_read` - "Let the computer read the clipboard";
- `share` - "Let the computer share files into apps" (the computer shares
  through the shell: the switch is its consent, the computer checks it);
- `notifications` - "Show these apps' notifications on the computer", only
  for the apps the user ticks in the app, and only with notification
  access given to the companion in Settings;
- `chat_copy` (revision 5) - "Keep a copy of new chat messages for the
  computer": the SMS apps' chat notifications (RCS chats among them) kept,
  encrypted, for `chats.list` (below, "The chat copy").

`control` still gates input (`input.focus` too), `screen` the app in front
(`window.foreground`).

### Typing into the focused field

- `input.focus` `{}` → `{"field": "<32 hex>" | null, "package",
  "password", "multiline", "conversation"}`: the focused editable field, by
  a random token - never its text; `"field": null` when no editable field
  has the focus. The companion keeps, for the token, the field's node (its
  window and source node), its app and a hash of the conversation around
  it: the chat's title - the topmost text in the top fifth of the window,
  above the field and over the field's own column (a two-pane layout's
  list header beside it does not count), its first line only, from a
  node's text (found by its place: androidx and Compose toolbars report
  no "Toolbar" class), normalised (NFC, no zero-width or direction marks,
  white space collapsed). Only when no text node gives a title, a header
  container's content description may (an app that draws its header's
  text itself), cut at its first ", " (a subtitle after it) - never from
  a clickable or focusable node, a button or an image, nor a navigation
  label ("Navigate up", "Back", "Zurück", "Nach oben", "More options",
  ...); a title from a description is never strong: `conversation` is
  then `"window"`. A subtitle below
  it ("online", "typing…") is not part of it. Texts known not to be a
  title - a call bar ("tap to return to call"), a timer, a date chip, a
  pinned message's label, an app's or a list's own header, a navigation
  or call button's label, in English and German - are passed over; when one tops the band, the title found below
  it is not trusted. Also the window's and the pane's titles, the view-id
  path from the window's root to the field, and the window.
  `conversation` says how strong that is: `"title"` (a text node's title,
  trusted), `"window"` (only the window's or a pane's title, a title
  under a known non-title, or one from a description), `"none"`. The rule
  is `protocol/TitleRule.java` (tested without a phone,
  `TitleRuleTest`). Limits: two chats with the
  same title shown in the same reused view hash the same (accessibility
  shows nothing else that tells them apart); a bar or header in another
  language the list does not know may be taken for the title; a header
  that merges title and subtitle on one line still changes with the
  subtitle (the run then breaks, safely). Not verified on every app and
  layout. Needs the accessibility service (`service_disabled` otherwise).
- `input.text` takes `field` (the token) besides `text` and `mode`: unless
  the focused field is that same node, in the same app and conversation,
  nothing is typed and the answer is `focus_changed`. `input.enter`
  `{field}` → `{}` performs the field's IME action (Enter: send) under the
  same check (Android 11+, `not_implemented` before). `input.check`
  `{field}` → `{}` (capability `input.check`) only makes the check:
  `focus_changed` when the field (or its chat) no longer has the focus - a
  client asks it right before an editing key (Backspace, an arrow) it
  sends by ADB, which the companion cannot check itself. `input.key`
  `{field, key: "backspace"|"delete"|"left"|"right"|"up"|"down"|"home"|"end",
  count (1..64, default 1)}` → `{}` (capability `input.key`) makes the
  edit itself, right after the same check, in one call: Backspace/Delete
  take a character (or the selection) away by a set of the text, the
  arrows move the cursor (up/down by a line), Home/End to the field's
  start/end. Not in a password field (`bad_request`). `input.text`'s
  `append` inserts at the cursor (over a selection) and leaves the cursor
  after the text; with no cursor known, at the end. A client takes the
  token once, when typing starts, and sends every piece of that typing -
  and its Enter - with it: when the phone moves to another chat, another
  dialog or app, the companion refuses, and the client stops that typing.
  The check is as good as what accessibility tells apart: the same view
  reused for another chat whose title the app does not expose cannot be
  told apart. With `not_after_ms` (section 11) text is never typed late
  either. Text is set through accessibility: no keyboard, no autocorrect,
  any Unicode (emoji, CJK, right-to-left, line breaks in a multi-line
  field). A password field takes `mode: "set"` only.
- `clipboard.clear` `{}` → `{}` (the `clipboard` switch): empties the
  clipboard, for a client that pasted through it.

### The app in front

`window.foreground` `{}` → `{"package"}`: the app whose window is active
(`""` when not known). A client uses it to explain a black picture: an
app that protects its windows (FLAG_SECURE - Signal's screen security,
Telegram's secret chats, WhatsApp's view-once media) shows black to every
screen capture. The companion never works around that, and a client must
not either.

### Reading the clipboard

`clipboard.get` `{}` → `{"kind": "none"}`, `{"kind": "sensitive"}` (the
clip is marked sensitive - `EXTRA_IS_SENSITIVE`, a password manager's
copy: its content is never sent), `{"kind": "text", "text"}` (at most
100000 UTF-16 units) or `{"kind": "image", "image": {"blob", "size",
"mime"}}` with the picture as a blob. A picture is read only from an
app's `content://` provider (never the companion's own, SMS, MMS,
contacts or call log), within 3 s and at most 8 MiB; otherwise the answer
is `none` (never the URI as text). Each read is said on the phone by a
notification with Turn off. Android 10+ lets only the
app in front read the clipboard: the call waits up to 5 s while the client
starts `ClipboardReadActivity` from the shell (`am start -n
<package>/io.github.c0decave.axross.companion.ClipboardReadActivity`;
exported to DUMP only, as `ShellStartActivity`); it reads the clip once it
has the focus and finishes. Not read in time (the phone locked, the start
refused): `unavailable`. One read at a time (`busy`), and none while an
earlier read still waits for a slow app's provider (`busy`): each read
has its own answer, so a late one never answers a later request; a
picture's stream is closed at its 3 s deadline.

### The Clipboard page (capability `clipboard.image`)

Additive; `hello`'s `"revision"` stays 5. A client uses these only when the
capability is there; without it `clipboard.set` and `clipboard.get` are as
above and no picture can be set.

- `clipboard.set` takes `sensitive` (boolean, default true): false leaves
  the text unmarked (a text the user sends is not a password by itself).
- `clipboard.get` takes `max_image` (0..20971520): the largest picture
  wanted, instead of 8 MiB. With it, a larger picture answers
  `{"kind": "too_large", "what": "image"}` instead of `none`. A text cut at
  100000 units has `"truncated": true`.
- `clipboard.set_image` `{"parts": [{"blob", "size"}, ...] (1..3), "mime":
  "image/png"|"image/jpeg"|"image/gif"|"image/webp"}` → `{}` (the
  `clipboard` switch; counted with `clipboard.set`: `rate_limited`). The
  client sends the picture first as blobs (section 2; each at most
  `max_blob_in`), in all at most 20 MiB (`too_large`); the bytes must begin
  as their type does (`bad_request`, field `mime`). The companion keeps it
  as the one file of its own content provider (`<package>.clipimage`, not
  exported: the app that pastes is granted that one address by Android) and
  puts its address on the clipboard. The file goes with the next
  `clipboard.set_image`, `clipboard.set`, `clipboard.clear`, or when the
  switch is turned off.

Reading and watching without the app in front, for a computer that is the
phone's ADB shell, is axross-adb-clipboard ([ADB-CLIPBOARD.md](ADB-CLIPBOARD.md)).

### The notification mirror

- `notifications.list` `{}` → `{"notifications": [Notification, ...]}`;
- the events `notification.posted` (a Notification) and
  `notification.removed` (`{"key"}`), for sessions that subscribed to
  them;
- `notification.open` `{key}` → `{}`: the app's own action for it (the
  chat), as a tap on the notification;
- `notification.reply` `{key, text (1..4000)}` → `{}`: the text into the
  notification's own quick reply (RemoteInput), where the app offers one
  (`unavailable` otherwise).

Opening and answering act as the phone's user: they need the `control`
switch as well (`opt_in_required` with `"optin": "control"` otherwise).
With control off the mirror only shows.

A Notification is `{"key": "<32 hex>", "package", "title", "text",
"when", "can_reply"}`: the title and text as Android gives them to a
notification listener (cut to 200 and 2000 characters), nothing else. The
key is an HMAC under a key random per run of the companion (the
notification's own key can carry a phone number). The companion keeps
only these fields and the two actions, only while a session is subscribed
to `notification.posted`, at most 200, in memory; writes none, logs none;
forgets an app's when it is unticked and all when the switch goes off.

### The chat copy (revision 5)

Google Messages keeps RCS chats ("Chat" messages) in its own database,
which no other app can read; Android's SMS/MMS store never has them. What
any app with notification access sees of them is their notifications. The
switch `chat_copy` ("Keep a copy of new chat messages for the computer",
off by default) keeps, **from the moment it is on**, the messages of the
SMS apps' chat notifications (Google Messages, Samsung Messages; only
notifications in Android's MessagingStyle, never group summaries): each
message's conversation, title, sender name (or none: the phone's user),
text (cut to 4000) and time. They are kept whether a computer is
connected or not, de-duplicated (a notification repeats its recent
messages), at most 5000 and 30 days (since 0.3.1 also pruned whenever the
copy is read: `chats.list` never serves an older one), encrypted
(AES-256-GCM, a key in the Android keystore) in the app's no-backup
folder, never logged. One-time codes are not kept (0.3.1): on Android 15
and later no message of a notification Android marks as sensitive, below
that no message that looks like one (a 4-8 digit code together with a
word such as code, OTP, PIN or password; docs/SECURITY.md). Turning
the switch off deletes them and the key; so do the app's button and
`chats.clear`. It needs notification access, as the mirror does, but not
the `notifications` switch or a ticked app. Messages from before the
switch went on, and messages whose notification the app did not show
(a chat open on the phone), are not in it. Both SMS and RCS messages of
those apps are kept: a client shows them as what they are, a copy of the
notifications, next to the conversations it reads from the store.

### Keeping the screen on

`screen.keep_awake` `{on: true|false}` → `{}` (the switch `keep_awake`,
"Keep the screen on while the computer controls it", off by default):
the screen stays on while the asking session lives - a wake lock released
when it asks, when its session ends (an unplug, the computer's program
gone) or after 10 minutes without a renewal, and at once when the switch
goes off. No system setting is changed. Without notification access:
`service_disabled` (`"service": "notifications"`); a key no longer kept:
`not_found`.

## 13. Authenticated channel (additive; capability `auth.key`)

Why: the token (section 4) crosses the adb connection in the clear when the
connection is plaintext (`adb tcpip`, any `ip:port` that is not Wireless
debugging's TLS): `am startservice --es token` is read by anyone on the path,
so the HMAC handshake proves only that a peer saw the token. Two long-term
keys prove more, and an encrypted channel hides the rest. Everything here is
additive: a companion without a key, and a client with no pin, behave as
before. Written from buddy's `crates/buddy-companion/src/secure.rs`; the
vector in `protocol/fixtures/secure.json` is computed by both.

- **Keys.** The phone's: an ECDSA P-256 key in the Android Keystore (never
  leaves it; Ed25519 is allowed where the Keystore has it, named in `alg`).
  The computer's: ECDSA P-256, one per installation. Raw public keys are the
  65-byte uncompressed point (hex in JSON); signatures are DER, SHA-256.
- **The fingerprint** (what the phone shows for a key, and what buddy must show for the same key).
  `display = group4(lowercase_hex(SHA-256(key))[0:12])`: SHA-256 over the **raw public key
  bytes** (the 65-byte uncompressed point, the bytes the hex in the JSON stands for, not the
  hex text, not a DER wrapper, no alg prefix), the **first 12 lowercase hex characters**
  (6 bytes, 48 bits), written in **three groups of four separated by one space**, e.g.
  `59ef 1a5a 00f3`. The pairing screen and the relay's notice show the same string. The
  vectors (key bytes to display string) are in `protocol/fixtures/fingerprint.json`, read
  by both sides. **It is a label, not an authenticator**: 48 bits tell a handful of
  computers apart (the phone has one pinned key, so it never has to choose), but a key
  whose first 48 bits equal a chosen value costs about 2^48 hashes (GPU-hours), so nobody
  may be asked to compare it as a check. The pairing is authenticated by the SAS number
  and the transcript it commits to, which a man in the middle cannot make equal; the screen
  asks to compare the two numbers only.
- **hello** (result) adds `identity: {alg, pub}` and the capability
  `auth.key`. Only a claim until a session proves it.
- **Pairing** (once; safe on any transport, because the two numbers cannot
  be made equal by something between the two: the computer commits to its
  nonce before it learns the phone's, and reveals it after). All on an
  authenticated (section 4) session:
  1. `pair.begin {buddy_alg, buddy_pub, commit}` (`commit`: 32 bytes, hex,
     `SHA-256(parts("axross-companion-commit-1", buddy_alg, buddy_pub,
     buddy_nonce, context))`, `context` = hello's `client_nonce` then
     `companion_nonce`, as text bytes) -> `{alg, pub, nonce}` (the companion's
     key and its own nonce, 32 random bytes hex). Nothing is shown yet. With a
     pin held, only on a sealed session (`denied`: forget the pairing on the
     phone first).
  2. `pair.reveal {nonce}` (the computer's nonce, hex) -> `{}`. The phone
     checks it against `commit` (`bad_commit` ends the pairing) and only
     then notifies its user. The number both screens show is
     `SAS = SHA-256(parts("axross-companion-sas-2", buddy_alg, buddy_pub,
     companion_alg, companion_pub, buddy_nonce, companion_nonce, context,
     commit))`, first four bytes as a big-endian u32, modulo 10^6, as
     "ddd ddd"; `parts` is each item as a u32 big-endian length and its bytes.
  3. The user compares the numbers, says yes on the computer, and says yes on
     the phone (Pair this computer: They match).
  4. `pair.confirm {}` -> `{paired: true}` once the phone's user said yes
     (`denied` for a no or silence; 120 s); the phone keeps `buddy_pub`, the
     computer keeps `pub`. `pair.cancel {}` ends it. Only the session that
     began a pairing can reveal, confirm or cancel it. One pairing at a time;
     three in a row that did not end in two yes - a no, silence, a cancel, a
     `bad_commit` - lock the phone's door for ten minutes (`busy`): a relay
     that begins and cancels unseen is stopped by the third. `pair.forget {}`
     works only on a sealed session; the phone's own screen has a "Forget the
     paired computer" button (the way out when the computer's key is lost).
     Either way the phone **closes every sealed session at once** (after the answer of
     `pair.forget`), with `session.closing` `reason` `forgotten` (the relays: section
     14), and turns the adb relay's switch off. A session that is not sealed stays
     (a pairing may run in it).
     The phone's own "No" ends the pairing at once (the computer's later
     `pair.confirm` is answered `denied`) and counts as a failed one; the
     failed count starts again after a pairing that worked, after the lockout,
     and when the oldest counted failure is ten minutes old. `pair.begin` over a
     pin is taken on a sealed session only (the computer re-pairs over its
     authenticated exchange); an anyone-with-the-token session holding the pairing
     for two minutes, three times in a row, locks pairing out for ten minutes -
     a denial of the pairing (not of the paired channel) that anyone who saw the
     token in a plaintext ADB can cause; accepted by the design, the phone's
     user sees nothing to confirm.
- **Every session** with a pin: after `auth`, the client sends
  `secure.begin {client_eph, challenge, buddy_alg, buddy_pub, sig}`:
  an ephemeral ECDH P-256 point (65 bytes), 32 random bytes, and a signature
  with its key over `buddy_message`. `buddy_message` is
  `parts("axross-companion-ake-1", "buddy", client_nonce, companion_nonce,
  client_eph, "", challenge, buddy_alg, buddy_pub, companion_alg,
  companion_pub, hello_hash)` (the nonces are hello's and auth's 64-character
  strings, as their UTF-8 bytes; `hello_hash` is SHA-256 of the payload of the
  companion's `hello` answer exactly as it was sent: a relay that edits the
  hello - strips `auth.key`, changes the key it names - breaks both
  signatures). The companion answers only when `buddy_pub` is the key
  it pinned (`unknown_buddy` closes the session) and the signature checks
  (`auth_failed`): `{companion_eph, sig}` with `sig` over `companion_message`
  (the same with role "companion" and `companion_eph` filled in). The client
  checks `sig` against the key it pinned.
- **Keys of the channel.** `shared` is the ECDH x coordinate; `prk =
  HMAC-SHA256(key = SHA-256(companion_message), shared)`; the client-to-
  companion key is `HMAC(prk, "axross c2s" 0x01)`, the other direction's
  `HMAC(prk, "axross s2c" 0x01)`.
- **Frames from then on** (the answer to `secure.begin` is the last in the
  clear): kind 4, SEALED. Its payload is AES-256-GCM (12-byte nonce: four
  zero bytes and the direction's frame counter as a u64 big-endian, from 0;
  additional data: the byte 4) of the inner frame (its kind byte and its
  payload); the tag follows the ciphertext. A frame in the clear, one that
  does not authenticate, a replayed or reordered one ends the session.
- **No downgrade.** A client that holds a pin for a phone asks the phone
  for the exchange whatever its hello says it offers, and does not talk to a
  companion that does not answer it or does not prove that key. A phone that
  holds a pin serves no session that is not sealed (`denied`), `secure.begin`
  and the pairing methods apart. Without a pin, nothing changes - and the
  client says the connection is readable.
- Not covered yet: the ADB fast-mode helper and the views' helpers, which use
  sockets of their own.

## 14. The sealed adb relay (additive; capability `relay`; revision 6)

Why: adb over the network (`adb tcpip`, any `ip:port`) is plaintext. The relay
carries one TCP connection of the computer's adb server through the sealed
channel (section 13) to the phone's own adbd, which the companion reaches on
the phone's loopback. All of adb (shell, sync, forward, install) then runs inside
the seal. The relay is a byte pipe: adb multiplexes its own services inside the
connection, the relay re-implements none of them. The sealed channel is the
**carrier**; the connection it carries is the **relay transport**. Written for
buddy's relay (Rust); the vectors in `protocol/fixtures/relay.json` are read by
both sides, and `scripts/ci/check_protocol.py` decodes them with a reader of its own.

### Where it lives

- A relay session is an ordinary companion session that did `hello`, `auth` and
  `secure.begin` (sealed: **no relay on an unsealed session**) and then
  `relay.enable {ver, silence_ms, window}` (JSON, sealed) -> `{ok, ver, max_streams,
  frame_max, silence_ms, window}`.
  - `ver` is 1. `silence_ms` (default 10000) is clamped to 10000..120000, `window`
    (default 262144) to 16384..1048576: the answer states what was agreed, and both sides
    use it. The caller picks the window by the link: about half a second of its speed
    (64 KiB at 1 Mbit/s). **`silence_ms` and `window` are integers 0..2147483647; those
    are clamped, never an error. Anything else (below 0, above 2147483647, a fraction, a
    string, a boolean) is `bad_request` with the parameter's name as `field`**, as is a
    missing or other `ver`.
  - **Every answer, in the order the first matching rule applies** (the cases are in
    `protocol/fixtures/relay.json`, `enable`, read by both sides):
    1. before `hello` and `auth` are done: `handshake_required` (the session is closed);
    2. a parameter that is wrong, as above: `bad_request` (`field`);
    3. the session is not sealed: `denied` (section 13: no relay on an unsealed session). Also
       `denied`: **the session was sealed with a key that is not the pinned one any more** (the
       pairing was forgotten, or another computer paired since). The phone asks this at
       `relay.enable` and again at every OPEN (a new OPEN of such a session is refused with
       `RST(policy)`, which does not say why: see "What `RST(policy)` means"); forgetting the pairing also closes the session at once (below);
    4. this session did `relay.enable` already: `busy`, `data: {"reason": "already_enabled"}`
       (nothing changes: the first agreement stands);
    5. the phone's switch "adb relay" is off: `opt_in_required`, `data: {"optin": "relay"}`.
       The switch is **global**, like the other switches (hello's and `status`'s `optins`
       list it as `relay`, `optins.changed` carries it, `ShellStartActivity`'s
       `show_optin relay` shows it); only the phone's user turns it on. A relay session
       still needs a sealed session, which needs the pairing of one computer.
       **Forgetting the paired computer turns the switch off**: the consent was for that
       computer and never carries over to the next one (`optins.changed` says so);
    6. adbd may not ask for authentication: `unavailable`, `data: {"reason":
       "adbd_not_secure"}`. An app cannot read `ro.adb.secure` (no API, and the loopback
       rule forbids reflection): **the only signal it has is `Build.TYPE`**. An `eng` build is
       refused; `user` and `userdebug` are allowed (LineageOS and many custom ROMs ship
       `userdebug`, and a rooted phone must keep working). **On a `userdebug` build adbd may
       be configured without authentication and the companion cannot tell**; the adb check
       of an OPEN still runs. `OPENED.first == 3` (CNXN: adbd answered
       without asking for authentication) is the truth, read from adbd itself: the
       computer must refuse or warn loudly on it**, whatever this check said;
    7. notifications are blocked on the phone (the app's notifications are off, or, on
       Android 13+, `POST_NOTIFICATIONS` is not granted, or the "connection" channel is
       blocked): `unavailable`, `data: {"reason": "notifications_off"}`, message
       "notifications are off on the phone; the relay needs its notice and Stop button". The
       notice (what runs, and Stop) is the phone's statement of the relay; without it the relay
       is not offered. buddy shows the message and asks the user to turn notifications on;
    8. the computer already has two other relay sessions open (a reconnect overlaps the old
       session's last moments, so one is expected; a third is not): `busy`, `data:
       {"reason": "relay_sessions"}`. A connection beyond the companion's
       `MAX_SESSIONS` is refused before any request (the socket is closed), so
       `relay.enable` has no error for it.
    The order is pinned for **every** adjacent pair of rules by a fixture case in which both
    fail (`relay.json`, `enable`; the state keys `pin_current` and `notifications` are state
    of the PHONE: a reader of the fixtures takes the `state` map by key name, accepts keys it
    does not know, and compares only `expect`, `field` and `data`). A client that checks the
    rules in another order passes the fixtures only by luck: it must not.
    The request and the answer are in the schema (`relay.enable`) and in
    `protocol/fixtures/requests.json` (the parameter checks).
- After `relay.enable` the session also accepts inner kind **0x10 RELAY**, only inside
  SEALED (kind 4). Before it, on an unsealed session, or in the clear, kind 0x10 is a
  broken stream (`protocol_error`). On a relay session no JSON method but `ping` and
  `relay.*` is served (one job per session; anything else, `subscribe` included, is
  answered `denied`). A relay session counts as one of the
  `MAX_SESSIONS`.
- The phone reads the two conditions of rules 5 and 7 again at **every OPEN** (the switch and
  the notifications; a new OPEN while one is off is refused with `RST(policy)`) and a relay that
  runs when the notifications are blocked **ends** (reason `notifications_off`, below).

### Relay frames

The payload of an inner frame of kind 0x10: `type u8 | sid u16 | body`, big-endian. The
whole payload is at most 3 + 16384 bytes.

| type | name | body | direction |
|---|---|---|---|
| 1 | `OPEN` | `port u16, flags u8, credit u32` (7 bytes; `flags` 0) | computer to phone |
| 2 | `OPENED` | `first u8, credit u32` (5 bytes; `first`: 1 = STLS, 2 = AUTH, 3 = CNXN) | phone to computer |
| 3 | `DATA` | 1 to 16384 bytes | both |
| 4 | `CREDIT` | `n u32` (n >= 1) | both |
| 5 | `FIN` | none | both |
| 6 | `RST` | `code u8, text` (text 0 to 120 bytes of UTF-8, no control characters, see below) | both |
| 7 | `PING` | `token u64`, `sid` 0 | both |
| 8 | `PONG` | `token u64`, `sid` 0 | both |

`sid` is 0 for PING and PONG and 1 to 65535 for the others. A stream's id is chosen by
the computer, **strictly increasing, and never used twice in a session** (so no late frame
of an ended stream can meet a new one); after 65535 opens the computer starts a new
session. At most 4 streams live at once (`max_streams`); **a stream is live from its OPEN until
this side has sent or received an RST for it, or has both sent and received FIN and written
everything received** (the phone counts a stream it is connecting, one it is opening and
one that is open; one it refused with `RST(policy)` was never live). The computer counts the
same way and keeps the fifth OPEN until one has ended. `OPEN.port` is not 0; the
`credit` of OPEN and of OPENED is **256 or more** (the least a frame costs, below) and at
most `window`.

`RST` text: strictly valid UTF-8 (no overlong form, no surrogate, nothing above U+10FFFF,
no cut character) of at most 120 bytes. **Control characters** are exactly U+0000 to
U+001F, U+007F, and U+0080 to U+009F (the C0 set, DEL and the C1 set): a text with one is
a `protocol_error`. (Rust's `char::is_control` is the same set.) U+00A0 and everything
else is allowed. An encoder replaces each control character by a space and cuts a
longer text before the character that does not fit; the fixtures `rst_text_*` hold the
edges.

`RST` codes: 1 `refused` (connect to adbd failed), 2 `timeout`, 3 `not_adb`, 4 `policy`
(the switch, the port range, the rate, the stream limit), 5 `adbd_closed`, 6 `reset` (a
socket error on either leg), 7 `shutdown` (the app is stopping), 8 `protocol`, 9
`internal`. The text is for the user; it never holds data.

### Streams and flow control

- **Open.** The computer sends `OPEN{port, credit}`; `credit` is the bytes the phone may
  send before it gets more (its receive window, at most `window`). The phone checks the
  request (below), connects, and answers `OPENED{first, credit}` (its own window) or
  `RST`. `first` is what adbd said first, read from the phone's own side: STLS for
  Wireless debugging's TLS port, AUTH for `adb tcpip`, CNXN for a build that needs no
  authentication. A sender sends no DATA before OPENED.
- **Credit.** Per stream and direction a sender may have at most as much **cost** in
  flight as the receiver granted. **A DATA frame costs `max(len, 256)`**, on both sides
  (so a frame of one byte costs 256: a frame is memory, not only payload). The sender
  sends DATA only while it holds credit for the frame, at most 16384 bytes a frame and
  at most the credit; **below 256 of credit it stops reading its socket** (TCP
  backpressure reaches the adb server or adbd), and it never reads more than it can
  send, so it never sends beyond the credit it holds (an OPEN with credit 256 lets one
  frame of up to 256 bytes go, then it waits). The receiver puts DATA into a queue that
  the grant bounds, writes it to its socket, and gives credit back (`CREDIT`, the cost
  of what was written) **only after the socket write has completed**. A slow adbd therefore
  slows the sender and nothing grows. The reader of the sealed channel never waits for a
  socket.
- **Credit batching (normative, both sides).** A side returns credit for a stream in
  `CREDIT` frames of **at least `window / 4` of cost each, where `window` is the one agreed
  in `relay.enable`** (4096 for the smallest window, 16384): it sends a CREDIT when the
  cost written and not yet returned has reached `window / 4`, and then returns all of it
  in that one frame. The one exception is a single **last** CREDIT for the rest, which may
  be smaller, sent once the peer's FIN has been received and everything received has been
  written. A side never returns credit per written frame, never for the length instead of
  the cost (a peer that returns 24 for a 24-byte frame that cost 256 leaks 232 of the
  sender's credit until the stall timer ends the stream), and never in advance. The batching
  is what keeps the number of CREDIT frames that can still be in flight when a stream is
  reset far below the late-frame limit (below): at most `window / (window / 4) = 4` plus the
  last one. `fixtures/relay.json` has the scripts (`credit_returned_in_quarters_of_the_window_
  small_frames`, `credit_batches_count_cost_not_length`, `credit_returned_as_length_instead_
  of_cost_stalls_the_sender`).
- **Credit may only return what was sent.** A `CREDIT` is valid only up to the cost of
  the DATA frames that its receiver has **already handed to the carrier** and not yet
  had returned; more is a `protocol_error` (the credit would describe bytes that were
  never sent, and a peer that does not read could use it to make the sender queue
  without bound). Credit is never given in advance and never above the grant.
- **Bounds.** A stream holds at most one window of cost in each direction; a side holds
  at most `4 * window * 2` of cost, whatever the peer or the sockets do, and counts it
  itself (a queue past that bound, which the credit rules make unreachable, is a
  `protocol_error` too). Because a frame costs at least 256, the memory behind a window
  of 1 MiB is at most about 1.2 MiB (4096 small frames and their objects), not 30 times
  that. **The kernel's buffers of the sockets at both ends are outside the credit** and would grow
  to megabytes on a busy loopback connection: each side holds the send buffer of its
  adbd or adb-server socket to about the agreed window and the receive buffer to 64 KiB (the
  size of one loopback segment; set **before** the handshake: shrinking it on an established
  connection takes back window already offered, and the connection can stall). Control frames (PING, PONG, CREDIT, FIN, RST, OPEN, OPENED) are sent before DATA, and a
  frame in flight is never preempted: a PING waits for at most one 16 KiB frame.
  Every control item is a flag or a counter per stream (credit is coalesced), never a
  queue that grows.
- **Credit overflow.** `DATA` beyond the credit given (cost counted as above), a `CREDIT`
  beyond what was sent (above), an `OPEN`/`OPENED` credit above `window` or below 256:
  `protocol_error`.

### Closing

| Event | Action |
|---|---|
| the adb server (or adbd) ends its side cleanly (read EOF) | send `FIN`; keep reading the peer until its `FIN` |
| `FIN` received | after the data before it was written, shut down the socket's output; if FIN was also sent, the stream is done |
| a socket error or reset on either leg | `RST(reset)`, drop the queues, abort the socket (the other end sees a reset), **whichever operation is told of it** (below) |
| the carrier or the session ends without a FIN or RST for a stream | every socket is **aborted**, never closed cleanly: a clean end exists only as a sealed `FIN` |
| half-closed for 10 s with no data in either direction | `RST(timeout)` |
| data waits for credit longer than `max(30 s, 3 * silence_ms)` while PONGs still arrive, or a socket write takes that long | `RST(timeout)` |
| OPEN without OPENED (or RST) in 10 s | `RST(timeout)` |
| the app stops, the user taps Stop | `RST(shutdown)` on every stream (its text says why, see "Why the phone ended the relay"), then the session closes |

**A reset is always `RST(reset)`, never `FIN`, whichever side of the implementation sees
it first.** An OS reports a socket's error **once**, to the call that asks first: when a
write (or a shutdown) takes the reset, a read running beside it returns a plain end of
file, and may return it before the write has even reported its error. A side therefore
**must not pass on an end of file as `FIN` until it knows that no other call took the
socket's error**: it lets a write that is running finish first (bounded by the stall
rule), or asks the socket whether the connection is gone. If the write failed, the stream
ends with `RST(reset)` and no `FIN` was sent. Script:
`a_reset_taken_by_a_write_is_rst_not_fin`.

After a side sends `RST`, frames of that stream that were already in flight are tolerated,
within bounds, **in bytes**: DATA up to the credit it had granted and not yet seen used
(by cost: an honest peer may have a whole window of small frames in flight, and the
window can be 1 MiB), CREDIT up to what it had sent and not had returned, one FIN, one
OPENED, and at most 64 frames that are not DATA; for 10 s; the peer's `RST` ends it at
once. **The limit of 64 is per stream, not per session** (two streams reset at once may each
still receive 64); the byte limits are per stream too. After both FINs (nothing owed, no RST)
only CREDIT may still arrive, for what was sent and not returned, under the same 64 and the
same bytes. The stream is kept the whole 10 s: **a peer that opens more than 256 streams in
10 s, refused OPENs included, is a `protocol_error`** (no honest one does). Every OPEN counts:
a stream the phone answered with `RST(policy)` at once is an ended stream for this count from
that moment. A frame for a stream that was never opened,
or that the peer ended (its RST, or both FINs and nothing owed), or after the 10 s, is a
`protocol_error`.

### When the phone's side goes away

What the computer sees, by what happened on the phone (the app's lifecycle is in
docs/ARCHITECTURE.md, "The relay's lifecycle"). In no row does a stream hang, and in no row
does a stream end *cleanly* (FIN) that did not:

| On the phone | What the computer sees |
|---|---|
| Stop in the notification, the switch turned off, the paired computer forgotten, notifications blocked, the service stopped in an orderly way (the user, `fgs_timeout`) | `RST(shutdown)` for every stream **with the reason as its text**, then `session.closing` with `reason` `relay_<reason>`, then the carrier's end. The reasons are told apart (next section). The computer says "the phone stopped the relay" and why |
| the app's process is killed (low memory, Force stop, a vendor's task killer, a crash) | no frame at all, but the carrier's adb stream closes at once (adbd sees the phone-side socket go): EOF without FIN or RST. Every stream is a reset toward the adb server (`transport_ended`); the loopback sockets to adbd close with the process, so adbd drops the inner transport too. No data in flight is reported as done |
| the app is alive but frozen or cut off (Doze, a cached-app freezer, the carrier stuck) | nothing arrives: the computer's PING goes unanswered, two misses end the session (`dead_peer`): about 22 s with the default `silence_ms` of 10 s. A phone that cannot write to a stuck carrier closes it after 60 s (the session's slow-reader rule) |
| the computer's relay frames break a rule | `session.closing` `protocol_error`, every stream reset |
| a limit: more than 2 relay sessions for the paired computer | `relay.enable` answers `busy`, `data.reason` `relay_sessions`; nothing else changes |

### Why the phone ended the relay

The phone says why in two places, the same word in both: the **text** of the `RST(shutdown)`
of every stream, and the `session.closing` event's `reason`, which is `relay_` plus the word.
Fixtures: `protocol/fixtures/relay.json`, `end_reasons`.

| reason | what happened on the phone | the computer may start the relay again by itself |
|---|---|---|
| `stopped_by_user` | the user tapped **Stop** in the notice (the switch stays on) | **no** |
| `switched_off` | the user turned the switch off (the screen's, or the notice's Turn off) | **no** |
| `forgotten` | the paired computer was forgotten: by the user on the phone, **or by the computer itself (`pair.forget`: the answer goes first, then the close, `forgotten` all the same)**; buddy must not say "the user forgot it on the phone". The switch goes off with it. Every other sealed session of that computer also closes (below) | **no** |
| `fgs_timeout` | Android ended the foreground service's time | yes, **with the backoff below** (never faster; at most 3 tries in a row) |
| `notifications_off` | notifications were blocked while the relay ran (it needs its notice and Stop) | no use: `relay.enable` answers `unavailable`, `notifications_off`, until the user turns them on |
| `shutdown` | any other orderly end (the service stops) | yes |

**buddy must NOT reconnect the relay by itself after `stopped_by_user`, `switched_off` or `forgotten`:
the user said "not now" or "not this computer" on the phone. It brings the relay up again only when the
user acts again on the computer** (asks for adb through the phone, or starts the relay by hand).
"Acts again" is a new command of the user on the computer (asking for adb through the phone again, starting the relay by hand), never a timer and never an adb server's own reconnect: the computer keeps a state `stopped` per phone, set by these three reasons and cleared by such a command. An automatic retry after Stop would make Stop a pause of a few seconds. This rule is normative for
every client. An unknown reason (a newer phone) is treated as `shutdown`.

#### The same word on a session that is not a relay

Forgetting closes **every sealed session**, not only the relays. A relay session says
`session.closing` `reason` `relay_forgotten` (with `RST(shutdown, "forgotten")` on its
streams); **a sealed session that is not a relay (a control session) says the bare
`forgotten`** (no `relay_` prefix, no streams). Both mean the same and a client treats both as
`forgotten`: no automatic reconnect, no relay until the user acts. The fixtures list it
(`relay.json`, `end_reasons`, `closing_non_relay`). A session that is not sealed is not closed
(a pairing may be running in it).

#### What `RST(policy)` means

`RST(policy)` (code 4) is the phone's **refusal of that one OPEN**. It says nothing else:

- It is sent for the OPEN's own checks: the switch is off, the session's pairing is gone
  (`pin_current`), notifications are blocked, the port is outside 1024-65535 or kept out, the
  OPEN rate, the stream limit (`max_streams`). **Which one is not told** (the text is for
  a human, may change, and is never parsed, with one exception: a text of the form `retry in N s`
  is waited out, see Limits).
- It never ends the session or the relay by itself. When the relay does end (switch turned
  off, pairing forgotten, notifications off) the phone sends `RST(shutdown)` and
  `session.closing` with the reason, and **that** is where the computer reads why.
- So the computer treats `RST(policy)` as "refused, this connection not made", waits at
  least 2 s before the next OPEN (Limits), **concludes nothing about the switch** (not "the
  switch is off", not "the pairing is gone"), and does not loop: after three `RST(policy)` in a
  row for which no `session.closing` followed, it tells the user "the phone refuses
  connections" and waits for the user. To find out whether the switch is on, it looks at
  `optins` (`status`, `optins.changed`), never at the text.
- Fixture: `relay.json`, `end_reasons`, `rst_policy`.

#### The backoff after `fgs_timeout`

Android can end a foreground service's time (`fgs_timeout`) and then refuses to start it
again for the rest of its window (hours: ARCHITECTURE.md, "Foreground service type"). The
companion's service type has no such limit on Android 14+ and so this is rare; the rule is
still normative, because an endless restart loop would drain the phone and the user's patience:

- The computer **may** start the service and the relay again by itself, **after 30 s, then
  after 120 s, then after 600 s** (a fixed schedule, no jitter needed), **at most 3 tries in a
  row**. A try has failed when the service start is refused (or `relay.enable` answers
  `unavailable`), or the relay ends with `fgs_timeout` again within 60 s of its `relay.enable`.
- After the third failed try it **stops trying by itself**, tells the user why ("Android limits
  the phone's service for now"), and acts again only when the user does (a new command). Such a
  command is **never delayed** by the backoff and starts the schedule again.
- The count and the schedule start again after a relay that stayed up for 10 minutes.
- The computer reports `unavailable` for the waiting time and does not hang the user's adb
  command: a command during the backoff is a user's command.

Fixture: `relay.json`, `end_reasons`, `fgs_timeout_backoff`.

### After the phone's side went away

The relay is never restarted by the phone: `START_NOT_STICKY`, no boot receiver. After a row
above that allows it, the computer starts the service again (`am start-foreground-service` over
its carrier, with a fresh token), opens a new session, does `secure.begin` and `relay.enable`
again, and opens new streams; a stream is never resumed. If the switch was turned off,
`relay.enable` answers `opt_in_required` and the computer opens the screen at the switch
(`show_optin relay`). Stop leaves the switch on, so that the user's next request on the
computer works at once; it ends only what runs now, which is why the computer must not
restart it by itself (above). "Turn off" is the user's "not again".

### The notification on the phone

While a relay runs the service's notification names the paired computer (the key's
fingerprint in groups of four, `3f2a 91bc 07de`: the phone knows no name), counts the open
adb connections, and has **Stop** and **Turn off**. On Android 14+ the user **can swipe a
foreground service's notification away**; the relay then **keeps running**, and the phone
**posts the notification again at once** (its delete intent) and at every refresh (30 s), so
the notice and Stop stay reachable. The foreground-service manager (Android 13+) can also stop
the app. A relay that would run without a visible notice does not exist: see rule 7 and
`notifications_off`.

### Liveness

Any valid sealed frame received is life. After `silence_ms` with nothing received a side
sends `PING{token}`; `pong_timeout` is `silence_ms * 3 / 5`; **two unanswered PINGs end the
session** (a new PING, with a new token, goes out at the first miss). Because a peer
that hears us is only proved by its answers, a PING also goes out at least every 10 s
whatever arrives: a peer whose data keeps coming but that does not hear us is dead after
two unanswered PINGs, too. Only a PONG with the token of an outstanding PING resets the
count; an unsolicited PONG is ignored. A received PING is answered at once (the pending
answers are bounded: only the newest 8 are kept). `silence_ms` is the one from
`relay.enable`, for both sides. When the session is dead every loopback socket is
aborted and the carrier closed.

### Limits

| | |
|---|---|
| data per frame (`frame_max`) | 16384 |
| streams (`max_streams`) | 4; at most 2 relay sessions per paired computer (a second during a reconnect, a third is `busy`); see below why 4 is enough |
| least cost of a DATA frame, least OPEN/OPENED credit | 256 |
| window | 16384 to 1048576 per stream and direction |
| `silence_ms` | 10000 to 120000 |
| OPEN rate | 10 pipes established per 10 s, and 40 attempts per 10 s of any kind (RST `policy`, text "retry in N s") |
| connect to adbd, probe included | 5 s in all (one deadline for both connects and the probe) |

**What counts toward the OPEN rate.** Only a pipe that was established counts against
the 10 (a refused connect, a port that is not adb, a timeout do not), and every attempt
that reaches the connector counts against the 40, so adb's own retries cannot lock
themselves out: while adbd restarts (`adb tcpip`, `adb root`, an update) the adb server
tries to connect again about once a second (an assumption from adb's source, **to be confirmed against it and on real phones in M0/M7**; with 10 established pipes per 10 s a loop that connects and is dropped each second has no margin) for as long as it keeps the transport, each try
one OPEN that is refused for 1 to 30 s, well under 40 in 10 s. Policy refusals made
before the connector (the switch, the port, the stream limit) cost nothing. The computer
should not make it worse: on a refused OPEN it waits at least 2 s before forwarding the
next one for that adb server, and a `policy` text that says "retry in N s" is waited out.

**Why 4 streams are enough.** adb opens **one** TCP connection per transport to the
computer's adb server's device and runs everything (shell, sync, forward, install, jobs)
inside it: the relay sees 0 OPENs per command, 1 stream in normal use, and 2 while a
reconnect overlaps the old connection's last moments (the old one is still counted until
both FINs or an RST were seen). A third and a fourth are slack for a second adb server
(another user's) and for the moment when the computer considers a stream finished before
the phone has applied its last shutdown; at the fifth OPEN the phone answers
`RST(policy)` and the session goes on, and the computer retries once after the oldest
stream's end. If a use that needs many connections appears, `max_streams` is a field of
the `relay.enable` answer and can grow without a protocol change.

**Ids.** A stream id is used once (u16): after 65535 OPENs the computer starts a new
relay session (`relay.enable` again on a new sealed session, no new pairing and no new
SAS), which takes 36 hours of nonstop churn at the rate above.

A `protocol_error` ends the session: a frame that does not decode (wrong length, reserved
flags, unknown type or code, DATA of 0 or more than 16384 bytes, a stream id of 0 where
one is needed or a non-zero one on PING/PONG), an unknown stream id, OPEN with an id that
is not above the last, DATA without credit or after FIN, a second FIN, credit overflow,
a CREDIT beyond what was sent, a text with a control character, OPENED to the phone or
OPEN to the computer, a frame in the wrong state. The reason is
`protocol_error`, every socket is aborted, and the carrier closed.

### What the phone does with an OPEN (the loopback connector)

The only network socket the companion ever opens is **one TCP connect to 127.0.0.1**, to the port
the computer names, after the checks below. It opens no listening network socket, no other address,
no other protocol, does no name lookup, and the code that does it is one class
(`relay/LoopbackConnector`); `scripts/ci/check_loopback_only.py` fails the build when any
other class touches the network.

1. The phone's switch "adb relay" is on for the paired computer, else `RST(policy)`.
2. The port is 1024 to 65535 and not one the companion keeps out, else `RST(policy)`.
3. The rate (above), else `RST(policy)`.
4. The **adb probe**: connect to 127.0.0.1:port, send an adb `CNXN` (version
   0x01000001, max data 4096, the banner `host::`), read the 24-byte reply header and
   close. The header must be little-endian `command, arg0, arg1, data_length, data_check,
   magic` with `command` one of `CNXN`, `AUTH`, `STLS` (the ASCII words as u32), `magic`
   the complement of `command` and `data_length` at most 1 MiB; the payload is not read.
   It must also look like what adbd says: an `AUTH` is a token request (`arg0` 1 and a
   payload of **1 to 1024 bytes**: adbd's token is 20 bytes today, a squatter writes 20 as
   easily, and a different size must not refuse a real adbd), an `STLS` has no payload, and
   our own `CNXN` read back (an echo) is refused. **The exact first words of real adbd
   versions (an authorized key may still get `AUTH` first; Wireless debugging `STLS`; a
   build without authentication a `CNXN` with a banner) are from memory of AOSP and are to
   be confirmed on real phones in M0/M7**; the rules above are shaped to accept them all. Nothing else is adb: `RST(not_adb)`. The whole accept (the first connect, the
   probe's reads, the second connect) has **one deadline of 5 s**, not one per step; no
   reply in time is `not_adb`, a connect that takes too long `timeout`; a refused
   connection is `RST(refused)`.
5. A second connect makes the pipe. Its first 24 bytes from adbd are checked as in 4
   before any is forwarded (the port could have been taken over between the two connects):
   else `RST(not_adb)`.

**What the check does not prove.** The probe looks at the shape of adb's first word; it
cannot show that adbd answered. An app on the phone that listens on a port from 1024
up and writes such a header passes it (the phone cannot tell it from adbd; a port that
only the squatter serves, or `adb tcpip`'s restart window, are the cases), and the
computer would then talk to it, and for an AUTH sign its token with the computer's key
(a signature oracle for adbd's authentication). The check limits what a stolen pairing
can reach (it is not a proxy to any local service), not who answers; a phone with such
an app is a compromised phone. The computer lowers the risk: it prefers Wireless
debugging's random TLS port to 5555, and after `adb tcpip` it checks over the carrier
that the port answers (the relay's `OPENED.first` of a known adbd) before it names it to
anyone else - **which shows that something adb-shaped answers, not who: a squatter answers
too.** The real mitigation is Wireless debugging's TLS port. The companion cannot read `service.adb.tcp.port` or compare the port with
the one the computer saw (no API for an app), so it does not claim to.

### Notes

- **What is plaintext.** The relay protects what crosses the carrier. It does not make
  adbd's own network listener private, and it does not close it. **While `adb tcpip` is
  on (port 5555, until the phone reboots) adbd listens on every interface, on every
  Android version: any host that can route to the phone can reach it**, the ordinary
  Wi-Fi LAN included. It needs the computer's adb key and the user's approval prompt (a
  LAN host can raise that prompt again and again), but it is not encrypted. Wireless
  debugging's port is TLS. Only the carrier's traffic is protected. The first install and
  start of the companion over an unprotected adb connection cannot be protected either:
  only a cable (USB), or an install on the phone itself, is trusted.
- **For the computer's implementation.** `fixtures/relay.json` holds the frames and the
  stateful rules as scripts (credit, ids, limits, late frames, ping): a codec and a
  state machine that pass them agree with the phone. The relay session is quiet when no
  adb traffic flows: there is one PING at least every 10 s, so no timeout of the session
  around it may be shorter than that. A phone that Android puts in Doze may restrict even
  loopback connects of a background app: the app's foreground service is what the relay
  needs, and a connect that fails then is a `refused`.
- **Logging.** Data, ports beyond debug level, and tokens are never logged; counters only
  (bytes, frames, round-trip time).
- **Network permission.** The relay is why the app may hold INTERNET, for 127.0.0.1 only,
  as above.
- **Reasons the session reports** (the mux's, in the log and as `relay_<reason>` in
  `session.closing` where the phone can still send it): `protocol_error`, `dead_peer`,
  `transport_ended`, `sink_failed`, `shutdown`.
- **The capability.** `hello` lists `relay` only while the phone's switch "relay" is on and
  the phone has its key (`auth.key`); `optins.relay` says the switch's state either way.
  A computer that finds `optins.relay` but no capability asks the user to turn the switch on.
