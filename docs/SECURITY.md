# Security

Messages and contacts are personal data. The companion's rules, and where
each is enforced.

## Who can talk to it

- **Network: loopback only.** The app opens no listening network socket (its abstract local
  socket, below, is not one) and talks to no
  server. The one exception is the sealed adb relay (docs/PROTOCOL.md, section
  14): when a paired computer asks for it, and the user's switch for it is on, the
  companion makes **one TCP connect to 127.0.0.1** (the phone's own adbd), after
  checking that the port speaks adb. That is why the app asks for INTERNET, and for nothing else of the network: no network state, no Wi-Fi
  state, no storage. Android does not let an app hold INTERNET for one address, so
  the limit is kept by the code and by CI, as a check against accidents and review
  slips and not as a proof: `scripts/ci/check_loopback_only.py` fails the build when
  any class but `relay/LoopbackConnector` names a network API (`java.net`,
  `javax.net`, an HTTP client, a WebView, a connectivity or Wi-Fi manager, ...) or
  reaches one without naming it (reflection by computed name, a class loader, a
  child process, a media player's URL source, native code), when that class does
  more than one connect, uses any address but the bytes 127.0.0.1 or looks up a
  name, and when the built APK asks for a network permission but INTERNET or holds
  native libraries; the manifest check (`scripts/ci/check_manifest.py`) keeps the
  rest of the list exact. What does not rest on a pattern: the manifest, and review
  of the one connector. A second check reads the built APK, not the sources
  (`scripts/ci/check_app_dex.py`, with the dex reader of `scripts/ci/dexrefs.py`):
  no class but the connector refers to java.net, javax.net, a socket channel,
  android.net beyond Uri and the local sockets, android.system's sockets and name
  lookup, a class loader, reflection by name, invoke-polymorphic, a process, a
  network system service by string or a URL, so a name hidden from the source check
  (a unicode escape, a computed class name) still shows. Neither is a proof: a class
  name built at run time is in no string.
  The manifest asks for INTERNET (and `check_manifest.py` and `verify_release.sh` fail
  when it is missing or any other network permission appears): the permission cannot
  say "loopback", the two checks above are what does.
- **The relay is off until the phone's user turns it on.** One switch, "adb relay", in
  the app's screen (default off; no request, intent or extra turns it on, the shell's
  `show_optin relay` only opens the screen at it). The screen says what it means before
  it is touched: the paired computer can use adb on this phone, which is a shell,
  files, installing and removing apps; the relay's connection goes through the secure
  channel between the computer and the app; adbd's own port 5555 stays plaintext while
  `adb tcpip` is on. `hello` offers the capability `relay` only while the switch is on;
  `relay.enable` with it off answers `opt_in_required` (`optin: "relay"`); the switch is
  also read at every OPEN, so turning it off refuses new connections at once and ends
  the running ones (RST `shutdown` whose text is the reason, then `session.closing` with
  `relay_switched_off`; Stop, Turn off, forgetting, a timeout and blocked notifications each
  have their own reason, docs/PROTOCOL.md section 14, and the computer must not reconnect by
  itself after Stop, Turn off or forgetting). **Forgetting the paired computer turns the
  switch off** and closes every session sealed with its key at once (reason `forgotten`);
  the switch never carries over to the next computer, and a session sealed before the forget
  gets no relay (`denied`, also checked at every OPEN).
- **While a relay runs the phone says so.** The service's notification names the paired computer by the key's fingerprint
  (the phone knows no host name; **the fingerprint is a label**: 48 bits tell a few computers apart, they authenticate nothing, and the pairing's SAS does that: PROTOCOL.md section 13), counts the adb connections open, and has **Stop** (every
  connection ends with RST `shutdown`, then the relay sessions; the switch stays on) and
  **Turn off** (the switch). At most two relay sessions exist for the paired computer
  (`busy`, reason `relay_sessions`): a reconnect overlaps the old session's last moments,
  nothing more. The notification **can be swiped away on Android 14+**; the relay then keeps
  running and the notification is posted again at once (and every 30 s), so the notice and
  Stop stay reachable. With notifications blocked (or the app's connection channel) the relay
  is refused (`unavailable`, `notifications_off`) and one that runs ends: it never runs
  unseen.
- **Builds.** `relay.enable` is refused (`unavailable`, `adbd_not_secure`) only on an
  `eng` build. An app cannot read `ro.adb.secure`; a `userdebug` phone may run adbd
  without authentication, the companion cannot tell and says so in the document and the
  screen; the computer must treat `OPENED.first` 3 (CNXN) as "no authentication" and
  refuse or warn.
- **The first install.** The relay's channel cannot protect the install that puts the
  companion on the phone, nor the first start over an unprotected adb connection: trust
  only a cable (USB) or an install on the phone itself.
- **What the relay does not protect.** adbd's own listener is **plaintext and not
  closed by the relay**. While `adb tcpip` is on (port 5555, until the phone reboots),
  adbd listens on every interface, on every Android version: any host that can route
  to the phone, the ordinary Wi-Fi LAN included, can reach it. It needs the computer's
  adb key and the user's approval prompt on the phone (a host on the LAN can make that
  prompt appear again and again), but what crosses it is not encrypted. The relay
  carries the computer's traffic through the sealed channel; it does not close that
  port, and the user decides to (`adb usb`, or a reboot). Wireless debugging's port
  is TLS. The first install and start of the companion over an unprotected adb
  connection cannot be protected by anything on that connection: only a cable (USB),
  or an install on the phone itself, is trusted.
- **What the adb check does not prove.** The check before a pipe is made reads the
  shape of adb's first word (CNXN, AUTH as a token request, STLS) and refuses our own
  header read back; it cannot prove that adbd answered. An app on the same phone that
  listens on a port from 1024 up and writes such a header passes it, and the computer
  would then talk to that app (for an AUTH, it would sign the app's token: a signature
  oracle for adbd's authentication, so the app could ask adbd for what the computer's
  key may do). The gate limits what a stolen buddy key can reach (not a proxy to any
  local service); it does not say who answers. A phone with such an app is a
  compromised phone, as the design says. What lowers the risk: the computer names the
  Wireless debugging port (random, TLS) rather than 5555 where it can, and after
  `adb tcpip` checks over the carrier that the port answers before it names it - which proves that something adb-shaped answers, not who (a squatter answers too); the real mitigation is Wireless debugging's TLS port. On a `userdebug` build adbd may run without authentication and the companion cannot tell (only `eng` is refused, `unavailable`); `OPENED.first` 3 is the truth and the computer must refuse or warn on it. The exact first words of real adbd versions are confirmed on real phones before the relay ships.
- **Updates come from the computer.** The companion never fetches an
  update: axross-android-buddy and axross download a release on the
  computer, check `SHA256SUMS.sig` (Ed25519, the companion release key
  pinned in `security/release-keys.txt` and in the buddy and axross), then
  the file's SHA-256 in `SHA256SUMS`, and install it over ADB; Android
  itself only accepts an APK signed with the same APK signing key. The
  release key never reaches CI (docs/RELEASING.md, "Releasing").
- **An abstract local socket**, `axross-companion`: no TCP port, nothing on
  the network. A computer reaches it only through ADB (`adb forward ...
  localabstract:axross-companion`), i.e. with USB debugging on and the
  computer's key accepted on the phone.
- **The peer's uid** (`LocalSocket.getPeerCredentials()`) is read before a
  byte is read or written: only 2000 (shell - adbd) and 0 (root) are served
  (`PeerPolicy`, unit-tested). Any other uid - every app on the phone - is
  closed at once and logged as "refused a connection from uid N", without
  data. A failing credentials check refuses too.
- **The client checks the companion** (protocol 2). While the service is
  not running, any app could listen on the abstract name itself. axross
  therefore starts the service with a token (`--es token`, 32 random
  bytes); only the shell can give one, as the service is guarded by DUMP.
  In `hello` the companion proves that it holds the token (HMAC-SHA256
  over the client's and its own nonce); axross sends nothing else before
  it has checked that proof, and proves itself with `auth` (a wrong proof
  closes the session). The tokens are kept in memory only (at most 8, gone
  when the service stops), never logged, compared in constant time
  (`Tokens`, unit-tested). Only the shell can hand the service a token:
  directly, or through ShellStartActivity, which is guarded by DUMP as the
  service is. MainActivity, the launcher's and so reachable by any app,
  takes no token since 0.1.2 (0.1.1's took one, which let an app push the
  client's token out with tokens of its own).
- At most 4 sessions; the handshake (`hello` and `auth`) must be done
  within 10 s.

## The screen and input (revision 3)

- **Off by default, switched on the phone.** Three switches in the app
  (`OptIns`): "screen", "control" and "clipboard". They live in the app's
  private preferences; no protocol method, intent or extra changes them.
  Off stops the stream / refuses input at once.
- **What the switches are, and what they are not.** They are the phone
  user's consent, shown on the phone - not a boundary against the computer
  the phone is connected to over ADB. Whoever holds that ADB connection can
  open the app (`am start`) and tap the switches with `input tap`, tap
  "Start now" in Android's capture dialog the same way, and, once
  "control" is on, flip the other switches through the accessibility
  service. ADB itself is the boundary: only a computer the user allowed
  (Android's "Allow USB debugging?" with its key) gets this far, and such
  a computer can do all of this without the companion too (`screencap`,
  `input`). axross-android-buddy never taps a switch or a consent itself
  and never writes `enabled_accessibility_services`. The switches ignore
  taps while another window covers them (`setFilterTouchesWhenObscured`),
  so an app on the phone can't trick the user into one (tapjacking).
- **Opening a switch is not setting it.** The shell may open the app at a
  switch that is off (`ShellStartActivity --es show_optin <switch>`,
  DUMP-guarded like the token): the screen scrolls to it and marks it,
  and the user taps it - or not. That code path calls no setter, clicks
  nothing and writes no preference (`ShowOptInTest` reads the sources:
  only MainActivity's switch listeners, on a change by the user, and the
  notifications' "Turn off" call `OptIns.set`). Only an exact switch name
  is shown; MainActivity, open to every app, still takes nothing from its
  intent, so no app can open it at a switch with the "the computer asks"
  line to talk the user into it.
- **Android's consents on top.** The screen needs Android's capture dialog
  before every stream (one consent, one stream; `ScreenCaptureActivity` is
  guarded by DUMP like `ShellStartActivity` and takes nothing from its
  intent). A consent not used for a stream within a minute is given back;
  a new consent ends the old stream and projection first, and each
  projection's end acts on that projection only. Input needs the accessibility service, which only the user can
  enable in Settings; axross-android-buddy never writes that setting.
- **Visible while on.** The stream's foreground service shows a
  notification with Stop; while "control" is on and the service enabled, a
  notification with "Turn off".
- **Only the authenticated session.** Pictures go to the one session that
  started the stream (after hello, auth and the peer check), never to
  another app; still no network permission of its own (INTERNET is the relay's loopback connect, above). The accessibility service
  listens to no events and reads no screen content; it looks only at the
  focused input field to write into it, and never reads a password field.
- **Bounded.** At most 6 pictures (8 MiB) queued per session, then dropped;
  50 input requests a second per session, 2 `clipboard.set`; gestures at
  most 10 s, 64 points, every point inside the display; `screen.stop` stops
  only the asking session's own stream.

## The ADB fast mode's helper (axross-adb-mirror)

Not the app: a helper the computer starts with `app_process` as the
shell, which bypasses every switch and consent above (the companion's
switches, Android's screen-capture dialog, the accessibility service) -
so axross-android-buddy starts it only on its user's explicit choice,
after a notice, and never on its own. It accepts one client of uid 0 or
2000 on an abstract socket with a random name, deletes its own jar at its
start, logs nothing about the screen or input (stdout: READY/ERROR only;
stderr: short "what failed" lines with a class name, never a message),
and exits when the connection ends. Its virtual display is not a secure
one: windows with FLAG_SECURE stay black, as in the companion's stream.
The jar is built reproducibly in CI; buddy checks its pinned SHA-256
before every push and again on the phone. Details:
[ADB-MIRROR.md](ADB-MIRROR.md).

## Messenger apps (revision 4)

- **Three more switches, off by default:** "clipboard_read" (the computer
  may read the clipboard), "share" (it may share files into apps) and
  "notifications" (messenger notifications are mirrored). Like revision
  3's they are the phone user's consent, not a boundary against the ADB
  computer, and ignore taps through an overlay.
- **Typing goes only where it began.** `input.focus` gives a random token
  for the focused field; the companion keeps the field's node, app and a
  hash of its conversation (the chat title above the field, without its
  subtitle; the window's and pane's titles; the field's view-id path and
  window). `input.text`, `input.enter` and `input.check` with that token
  are refused (`focus_changed`) unless the focused field is that same node
  in the same app and conversation - so text and Enter don't go into
  another field, dialog, app or (where the app shows its title) another
  chat. Editing keys are made by the companion itself after the same
  check (`input.key`), in one call. **Limits:** two chats with the same
  title (two contacts named "Mama") shown in the same reused view can't be
  told apart, nor chats in an app that shows no title (`conversation`
  says "window" or "none"); the title is found by its place, and a bar or
  header the companion does not recognise as no title (another language,
  an unusual layout) may be taken for it. A header container's content
  description (cut at its first ", ") is used only when no text gives a
  title, never from a button, an image, a clickable node or a navigation
  label such as "Navigate up" - and never as a strong title ("window").
  The field's text is never sent; a password field is only ever set, never
  read.
- **Seeing is not doing.** Opening or answering a mirrored notification
  acts as the user: it needs the "control" switch too.
- **Sensitive clips stay.** A clip marked sensitive (`EXTRA_IS_SENSITIVE`)
  is answered `sensitive`, its content never sent; each read is said by a
  notification; pictures only from apps' content providers, read on a
  worker within 3 s.
- **The screen kept on only on its switch** ("keep_awake", off by
  default): a wake lock per computer session, gone with the session (an
  unplug or a crash on the computer included) - no system setting is
  changed. This is the only use of `WAKE_LOCK`.
- **The clipboard is read only when asked, only in front.**
  `ClipboardReadActivity` (DUMP-guarded, translucent, no screen) reads it
  once, only while a `clipboard.get` waits and the switch is on, and
  finishes; nothing of it is kept.
- **Screen security is respected.** An app's FLAG_SECURE windows are black
  to the capture; `window.foreground` only says which app is in front so
  the computer can explain it. Nothing works around it.
- **The chat copy (revision 5) is opt-in and encrypted.** Only with the
  switch "Keep a copy of new chat messages" on (off by default) and
  notification access given: the MessagingStyle messages of Google
  Messages' and Samsung Messages' notifications (conversation title,
  sender name or "self", text cut to 4000, time) are kept in
  `no_backup/chat_copy.bin`, AES-256-GCM under a key generated in the
  Android keystore (alias `axross-chat-copy`, never exported); at most
  5000 messages, none older than 30 days (pruned whenever the copy is
  read or served, and the file rewritten, not only when a new message
  comes: 0.3.1); written atomically on the copy's own thread, never
  logged. One-time codes are not kept (0.3.1): on Android 15 and later no
  message of a notification Android marks as sensitive
  (`Ranking#hasSensitiveContent`); below that, or when the ranking can't
  be read, no message whose text has a 4-8 digit code (or two groups of
  3-4 digits) together with a word such as code, OTP, PIN, TAN, password,
  verification or Bestätigung (`protocol/OneTimeCodes`). It is a
  heuristic: an unusual code message may still be kept. Conversations are named to the
  computer by an HMAC under a random key kept inside the encrypted file.
  Turning the switch off, the app's "Delete the kept chat messages" and
  `chats.clear` delete the file and the key. `chats.list` needs the
  switch on. Only messages posted after the switch went on are kept.
- **The notification mirror is narrow.** Only with notification access
  given by the user in Settings, the switch on, and only for the apps the
  user ticks in the app; only title and text as Android gives them to a
  listener, cut to 200/2000 characters; at most 200 held in memory, never
  written, never logged, kept only while a computer session listens,
  forgotten per app when unticked and all when the switch goes off. Keys
  are HMACs under a per-run random key (a notification's own key can carry
  a phone number). Only title, text and the two actions are kept, never
  the whole notification. Open and quick reply use the app's own
  PendingIntents, and need "control" too.

## The phone audio's helper (axross-adb-audio)

Not part of the app: a separate jar (`android/audio`), started by
axross-android-buddy over ADB with `app_process` as the shell, only when
its user turns "Phone audio here" on - [ADB-AUDIO.md](ADB-AUDIO.md). It
captures what the phone plays (Android 13+: playback capture; Android
11/12: the remote submix) and sends raw PCM to the one client it takes on
a random abstract socket (uid 0 or 2000 only). With the phone playing on
(Android 13+), Android leaves out apps that refuse capture; with the phone
quiet, and on Android 11/12, Android routes all of the phone's sound to
the computer - the buddy says so where that is chosen. No microphone
source, no calls (voice communication is not among the usages), nothing
written or logged; stderr carries only "what failed" lines. The jar is
built reproducibly in CI and pinned by SHA-256 in the buddy, checked
before every push and again on the phone.

## What is exported

| Component | Exported | Guarded by | Why |
|---|---|---|---|
| MainActivity | yes | - | the launcher; takes nothing from its intent (no token) |
| CompanionService | yes | `android.permission.DUMP` | started by the shell (`am start-foreground-service --es token ...`); apps do not hold DUMP |
| ShellStartActivity | yes | `android.permission.DUMP` | the shell's fallback start with a token (`am start ... --es token ...`), and `--es show_optin <switch>`, which opens the app at a switch for the user to tap (changes nothing); no intent filter, not in the launcher, no screen |
| SmsDeliverReceiver | yes | `BROADCAST_SMS` | required of a default SMS app; only the system sends it |
| MmsDeliverReceiver | yes | `BROADCAST_WAP_PUSH` | the same |
| RespondService | yes | `SEND_RESPOND_VIA_MESSAGE` | the same; drops every request |
| ComposeActivity | yes | - | required of a default SMS app (SENDTO); shows a text, reads nothing, sends nothing |
| ScreenCaptureActivity | yes | `android.permission.DUMP` | revision 3: Android's screen-capture consent, started by the shell; takes nothing from its intent |
| ControlService | yes | `android.permission.BIND_ACCESSIBILITY_SERVICE` | revision 3: the accessibility service; only the system binds it, once the user enabled it |
| ClipboardReadActivity | yes | `android.permission.DUMP` | revision 4: reads the clipboard for a waiting `clipboard.get` (only the app in front may); started by the shell; takes nothing from its intent |
| MessengerListener | yes | `android.permission.BIND_NOTIFICATION_LISTENER_SERVICE` | revision 4: the notification mirror; only the system binds it, once the user gave notification access |
| ScreenService | no | | revision 3: the stream's foreground service (mediaProjection) |
| OptOutReceiver | no | | revision 3: "Turn off" in the app's own notifications |
| RestoreActivity | no | | opened from the app's own notification |
| SmsStatusReceiver | no | | the app's own PendingIntents (in the manifest: they reach the send store also while the service does not run) |

`SMS_RECEIVED` is registered at run time, with `BROADCAST_SMS` as the
sender's permission, and only nudges a re-read of the store.

## Sending

- Only `sms.send` of a connected, authenticated session sends. No intent, no
  activity, no service sends anything for another app (ComposeActivity and
  RespondService exist because Android requires them of an SMS app; they
  send nothing).
- Checked before anything: 1..10 recipients (`too_many_recipients` above),
  each an optional `+` and 3..20 digits after removing spaces and `-().\/`,
  no duplicates; text 1..5000 UTF-16 units, no NUL, no unpaired surrogate,
  at most 30 parts; `sub_id` an active subscription.
- Rate limit, all sessions together, counted per recipient: 20 in any 60 s,
  100 in any hour (`RateLimiter`, unit-tested); the sends in the send store
  count, so a restart of the service does not reset it. Android's own limit
  (about 30 SMS in 30 minutes) asks the phone's user beyond that.
- Every accepted send is written to the send store before it is handed to
  Android; a send that cannot be written is not sent (`internal`). A send
  asked for again with a `client_ref` the store has (a day, across runs of
  the service) is answered with the first send's result and not sent again
  (nor counted); one asked for while the first is still checked waits for
  it (`SendStore`, `SendTracker`, unit-tested).
- Writes to the message store (delete, mark read, restore) only as the
  default SMS app, which only the user can make it; a restore also asks the
  user on the phone first.

## Input

Every request goes through `Requests.parse` (unit-tested against
`protocol/fixtures/requests.json`): types, ranges, lengths, enums; ids are
positive 64-bit integers; frames at most 16 MiB, a request at most 4 MiB,
JSON at most 32 levels deep and strict (no duplicate keys); client blobs at
most 8 MiB each and 32 MiB pending. Provider queries take values as
arguments, never spliced into SQL (the exceptions are id lists the provider
itself returned).

## Logs and data

- The log (tag `axross-companion`) holds fixed texts, method names, counts,
  error codes and uids - never message text, numbers, names, tokens,
  nonces, proofs, client_refs or anything else read from a request (`L`). Error messages sent to the client do not carry them
  either; an unexpected exception is answered "internal" without its
  message. The smoke test checks the app's log lines for the number, the
  text it sent and its tokens.
- The app keeps one file of its own (since 0.1.2): the **send store**,
  `no_backup/sends.json` and `no_backup/sends.journal` in its private
  storage. It holds, for each SMS the companion sent in the last day (at
  most 5000), the client_ref, the send id, the recipients' numbers (as
  normalized), the number of parts, the time and each recipient's state -
  **never the text** - and three things of the store itself: its random
  id, the next send id and the highest send id it dropped. A send is dropped a day (plus an hour) after it was
  accepted. Nothing is backed up or moved to another device
  (`allowBackup="false"`, `no_backup/`, data extraction rules that exclude
  everything); clearing the app's data or uninstalling it deletes the
  store. The text of a send is held in memory only while the companion,
  as the default SMS app, still has to store the sent message itself. The
  tokens are kept in memory while the service runs.

## axross-adb-clipboard (the computer's Clipboard page)

Run over ADB as the shell, which may read the clipboard anyway: it asks no
companion switch (the switches guard what the companion does). No socket, no
file, nothing logged; it sends a clip only when asked, a clip marked
sensitive only when the computer names that one clip, and never opens a
clip's address into messages, contacts, call log or the companion's private
providers ([ADB-CLIPBOARD.md](ADB-CLIPBOARD.md)). The companion's own
addition is one content provider, not exported, that serves the picture the
computer put on the clipboard. That picture stays in the app's cache until
the computer sets another clip or clears it, the clipboard switch is turned
off, or the app's service starts again - also if the phone's user has
copied something else meanwhile.

## axross-adb-display (the screen off while mirrored)

A helper run with `app_process` as the shell, not part of the app
(docs/ADB-DISPLAY.md). It opens no socket, reads and writes no file but
its own jar (deleted at once), and takes commands only on the stdin adbd
gives the computer that started it. It can turn the phone's panel off and
on - which the shell can do anyway - and nothing else. A guard process
turns the display back on when the helper ends in any way while the
display is off.
