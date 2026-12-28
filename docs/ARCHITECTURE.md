# Architecture

## Layout

```
android/app/src/main/java/io/github/c0decave/axross/companion/
  protocol/          plain Java, no Android: the protocol (unit-tested on the JVM)
    Frame            framing: u32 BE length, kind, payload; blob chunks
    Json             a strict JSON reader/writer (no library)
    Session          one connection: handshake (hello, auth), requests,
                     answers, events, blobs, the writer thread and its queue,
                     closing
    Tokens           the tokens the shell gave (at most 8, in memory),
                     token_id, the nonces and HMAC proofs of the handshake
    Requests, Params every method's parameters, checked (the one gate)
    Recipients, TextRules   the rules of sms.send
    RateLimiter      sliding windows (minute, hour)
    PeerPolicy       uid 2000 / 0 (the credentials behind an interface)
    MessageOrder     the cursor's order and the provider selections after it
    SendStore        the accepted sends on disk (sends.json, atomic; a
                     journal of Android's reports): states, "unknown",
                     the store id, the send-id counter, keep_ms,
                     dropped_through (revision 2)
    SendTracker      over the store: client_refs being checked ("pending"),
                     duplicates (also across runs), the rate limit,
                     sms.status, the sms.* events and their session
    Exports          backup.export's one-at-a-time, cancel, window and acks
    Remote           revision 3: screen.* and input.* checked, the input
                     rate limit, the stream's size; MEDIA frames (Frame)
    Protocol, ErrorCode     constants
  CompanionService   the foreground service: LocalServerSocket, peer check, sessions, notification
  Backend            Session.Handler: what each method does on the phone
  SmsStore           the Telephony provider: threads, messages, MMS, writes
  Contacts           ContactsContract: list, photo, lookup
  Sends              the send store and tracker, once per process
  Sender, SmsStatusReceiver     SmsManager and its PendingIntents (the
                     receiver in the manifest: reports reach the store
                     also while the service does not run)
  Watcher            content observer + SMS_RECEIVED -> message.received
  Exporter           backup.export, streamed
  Restore, RestoreActivity      backup.restore.*, with the user's yes
  MainActivity       the one screen (takes no token)
  ShellStartActivity the shell's fallback start with a token (DUMP); its
                     show_optin opens the app at a switch (ShowOptIn)
  SmsDeliverReceiver, MmsDeliverReceiver, ComposeActivity, RespondService
                     what Android requires of a default SMS app
  Perms, Notes, L    permissions and the role, notifications, the log
  OptIns, OptOutReceiver   revision 3's switches ("screen", "control")
  ScreenCaptureActivity    the shell opens it: Android's capture consent
  ScreenService, ScreenStreamer   the mediaProjection service; the virtual
                     display into MediaCodec (H.264) or an ImageReader (JPEG)
  ControlService     the accessibility service: gestures, global actions,
                     text into the focused field
android/app/src/test/...   JVM unit tests, also against protocol/fixtures
android/mirror/      axross-adb-mirror (docs/ADB-MIRROR.md): the ADB fast
                     mode's helper for app_process - not part of the app.
                     Plain Java (tested on the JVM): Args, Packets, Control,
                     Pointers, SendQueue, Sizes; Android (by reflection):
                     Main, Mirror, Capture, VideoEncoder, Injector,
                     Workarounds
protocol/            schema and fixtures (shared with axross)
scripts/             check_pins.py, smoke_test.sh, ci/ (the reference client,
                     the protocol and manifest checks)
```

The split is the point: everything a client can send is handled by the
`protocol` package, which has no Android in it and is tested on the JVM -
including against the same fixtures axross's fake companion uses. The
Android classes only read and write the phone's data.

## Decisions

**Foreground service type: specialUse (Android 14+), dataSync (10-13).**
connectedDevice would describe a computer on USB best, but on Android 14+
it requires one of Bluetooth, USB device/accessory, network-state or
NFC/UWB permissions, none of which an ADB link gives (and the app wants no
network-state permission). dataSync has no prerequisite, and was the type up to
0.4.1 - but Android 15+ ends a dataSync service after six hours in any 24
(counted while the app is not in front), which a computer attached for a
working day reaches: `onTimeout` closed the sessions (`session.closing`,
reason `fgs_timeout`), and every later start was refused the foreground
("Android did not allow the foreground service now") - no client could
connect again for the rest of those 24 hours, unless the user opened the
app. CI's Android 16 emulator showed both (run 49237883791). specialUse has
no limit and no prerequisite; its subtype (the manifest's
`PROPERTY_SPECIAL_USE_FGS_SUBTYPE`) says what it is for. Android 10-13 have
no specialUse and no limit: dataSync stays there.
`scripts/ci/fgs_limit_test.sh` (CI, Android 16) shortens the limit with
Android's own knob and holds the service past it, with a second start.

**The relay's lifecycle (revision 6, docs/PROTOCOL.md section 14).** The relay adds no
service: a relay session is a session of the listening service (specialUse on Android 14+,
no time limit), and the five-minute idle stop already waits while any session is open.
Nothing here restarts by itself: `START_NOT_STICKY`, no boot receiver, no alarm; the
computer starts the service (the only starter allowed in the background on Android 12+ is the
shell's `am start-foreground-service`) and opens the relay again. What the relay adds:

- *The classes.* `relay/RelayHub` (plain Java, JVM-tested) holds the relay sessions, the
  limit of two per paired computer (the phone has one pinned key, so "per phone"), the
  switch, the pairing the session was sealed with and the notifications (all read at
  `relay.enable` and again at every OPEN) and Stop, which carries a reason (`RelayEnd`); `relay/WakeLockPolicy`
  decides the wake lock; `RelayGlue` (Android: PowerManager, the notification) only
  carries them out. `Session` knows two things: `relay.enable` (answered on the reader
  thread, like `secure.begin`, so that the relay's first frame is the next one read) and kind
  0x10, which goes to the relay's mux and never blocks (`sendRelay` returns once the
  session's one writer has written the frame, so PINGs and RSTs are not queued behind
  data).
- *The notification* is the service's own (one, ongoing, low importance): while a relay
  session exists it says "axross carries adb for the computer with key ..." and how many adb
  connections are open, "through the secure channel", with **Stop** (RST `shutdown` for every
  stream, then the relay sessions; the switch stays on) and **Turn off**. It names the key's
  fingerprint (in groups of four, `3f2a 91bc 07de`, as the pairing screen shows it) because the
  phone knows no computer name. *Dismissed:* Android 14+ lets the user swipe a foreground
  service's notification away; the relay then goes on, so the notification has a delete
  intent that posts it again at once, and it is posted again at every 30 s refresh while a
  relay runs (`RelayGlue.changed`): Stop stays reachable. *Blocked:* a relay is not offered
  with notifications (or the "connection" channel) blocked (`unavailable`,
  `notifications_off`), and one that runs when they are blocked ends with that reason (seen
  at the next OPEN, event or 30 s refresh). *Forgotten:* forgetting the paired computer turns
  the switch off and closes every sealed session at once, relays with the reason `forgotten`
  (`RelayHub.pairingForgotten`). To be confirmed on real phones: how each vendor's Android 14+
  treats the swipe.
- *The wake lock* is a PARTIAL_WAKE_LOCK (the existing WAKE_LOCK permission), taken only while
  at least one relay stream is open **and bytes crossed within the last ten minutes**, always
  with a ten-minute timeout, renewed every five while data flows, released when the last
  stream ends. An idle adb connection lets it lapse (the phone may sleep; the carrier's PINGs
  then tell the computer what became of it). No Wi-Fi lock: the loopback leg needs no radio,
  and `WifiManager` is one of the names the loopback rule keeps out of the code.
- *Doze and battery.* A foreground service is not stopped by Doze, but Doze may still restrict
  a background app's network, and loopback is not exempt on every vendor's build; vendors'
  task killers end the process whatever it holds. The computer's setup step offers the
  battery-unrestricted settings; what a killed or frozen app looks like is in PROTOCOL.md,
  "When the phone's side goes away". To be confirmed on real phones (screen off for 30
  minutes, Android 14 to 16, Samsung, Xiaomi, OnePlus).
- *Android 14, 15, 16.* Android 14: the service is started by the shell (allowed in the
  background); the relay never starts it. Android 15: specialUse has no six-hour timeout (the
  case `scripts/ci/fgs_limit_test.sh` holds); if Android calls `onTimeout` anyway, the relay
  ends like Stop does (RST `shutdown` for every stream, then the sessions). Android 16/17: a new
  local-network permission (`ACCESS_LOCAL_NETWORK`) exists; **unconfirmed** whether it is
  enforced from Android 16 or only for apps that target the next API level, and whether a
  loopback connect is affected at all - to be confirmed on a phone (the design's Q6). The
  app does not ask for it, and every CI permission check fails if it appears.
- *The service stops* (`onDestroy`, the user's force stop is the exception - nothing runs
  then): the relay's streams get RST `shutdown` on a thread of their own (the main thread
  does not wait for the frames to go out), then the sessions close.

**Started by the shell.** The service is exported with
`android:permission="android.permission.DUMP"`: the shell (and root) hold
DUMP, apps cannot (it is signature/privileged/development). Even if
something started it, only uid 2000/0 can connect. Fallback where Android
refuses the start: `am start -n .../io.github.c0decave.axross.companion.ShellStartActivity
--es token <64 hex>` starts it from an activity (translucent, finished at
once) that is guarded by DUMP as well.

**A token from the shell, a proof both ways (protocol 2).** The peer check
protects the companion from apps, but not axross from an app that listens
on the abstract name while the service is not running (adbd connects to
any listener of that name). So each start of the service carries a token
(`--es token`), which only the shell can give (DUMP); the companion proves
in `hello` that it holds it (HMAC-SHA256 over both nonces), and the client
proves the same with `auth`. The tokens stay in memory, at most eight (a
few axross windows or computers at a time), and are never logged.
0.1.1's MainActivity passed a token on too; as the launcher's activity any
app could reach it and push the client's token out with eight of its own.
Since 0.1.2 only ShellStartActivity (DUMP) does that.

**Sends by client_ref, on disk (revision 1).** A send whose answer was lost
(the link broke) must not be sent twice when axross tries again, and
axross must be able to tell "not sent" from "don't know" - also when the
service stopped in between (five minutes after the last client, or killed
by Android). So every accepted send goes into `SendStore` before a part of
it is handed to SmsManager: `no_backup/sends.json`, written whole to a
temporary file, fsync'd, renamed (a few hundred kB at most: the rate limit
allows 2400 recipients a day, the store keeps a day). Android's reports
(one PendingIntent per part and kind, with the store id, send id,
recipient and part in its data URI, and a request code unique per send,
recipient, part and kind) arrive at a receiver declared in the manifest,
so Android starts the process for them when the service is gone; each goes
into an append-only journal, one fsync'd line, replayed on the next start
(a line carries a sequence number and sends.json the last one it holds, so
a crash between the rename and the journal's removal replays nothing
twice; parts are kept as bitmasks, so a report counted twice counts once).
The store has a random id, named in `hello`: a store that was lost or
could not be read is made anew with a new id, and the client then knows
that "not_found" no longer means "not sent". The send ids count on from a
random start per store, so they do not repeat across runs. "unknown" is a
rule, not a guess: a recipient still "sending" an hour after acceptance
stays "unknown", and later reports are ignored, so an answer never changes
back.

**What was dropped, counted (revision 2).** "not_found" by `client_ref`
must not depend on a clock: the store drops sends by the phone's clock
(`keep_ms` plus the grace), the client judged the age by its own, and a
phone clock set forward made a sent message "not found", then "not sent".
So the store counts what it drops. `dropped_through`, the running maximum
of every dropped send id (by age, by the cap), is a field of sends.json:
the cap drops in the same write that adds the new send; an expiry writes
sends.json without the expired sends and with the new maximum first, and
removes them from memory only when that worked (a failed write keeps them,
found, until a write works again). So no answer and no crash shows a send
gone that `dropped_through` does not count. Send ids are given out one by
one from the counter in the same file, under the store's lock, and never
wrap; `hello` reads `next_id` under that lock - on the reader thread,
before any request of the session is read - so every send of the session
has an id at least that. The client keeps `next_id` per session: a
`not_found` with the same store and `dropped_through` below it is "never
accepted". A store written by 0.1.2 has no `dropped_through`; it is taken
as the highest id below its counter that it does not hold (ids were given
out consecutively, so every such id was dropped, or below the random
start), which may overstate it but never understates it.

The registration of a `client_ref` as "being checked" happens on the
session's reader thread, as the request is read (`Session.Handler.arrived`)
- before it is queued for a worker - so an `sms.status` that the client
sends after it can never be answered `not_found` for it. A second request
with that `client_ref` waits for the first's answer, then answers the
duplicate or the same error; a refusal ends the registration when its
error is answered.

**Exports paced by acks (revision 1).** `backup.export` with `window`
waits, on its own worker thread, until the client acknowledged enough
`backup.items`; the session's reader goes on, so a client that writes a
large backup slowly still gets its pings and other answers. Without
`window` the export is paced by the writer queue alone, as before.

**One writer thread a session, a bounded queue.** A client that stops
reading stalls no other session and no producer: live events are queued at
once (up to 96 MiB, then the session is closed as `slow_reader`); answers
and an export's events wait for the queue (16 MiB) at most 60 s.

**Blobs before the JSON that refers to them**, in both directions: the
receiver always has the bytes when it reads the reference.

**No library.** Not even AndroidX: the app uses the framework's classes
only, so the APK holds this repository's code and nothing else.

**Default SMS app components.** Delete, mark read and restore need the role,
so the app declares what Android requires of a role holder. It stores
incoming SMS while it holds the role, but an MMS that arrives meanwhile is
not received: the carrier's notification (WAP push) reaches only the
default app, and the companion only logs it and reminds the user to give
the role back.

Storing that notification (an M-Notification.ind) in the MMS provider, as
AOSP Messaging does with auto-retrieve off, so that the user's own app
could download it later, was looked at for 0.1.1 and left out. Android has
no public API for it: the companion would parse the carrier's binary PDU
itself (WSP-encoded headers, untrusted input), and write rows (`pdu` with
`m_type` 130, `addr`, the thread) whose meaning each messaging app reads its
own way - Google Messages keeps its own database and is not known to offer
a download for such a row. None of it can be tested in the emulator, and a
wrong row in the user's message store is worse than the reminder. The
time as the default SMS app stays short instead (restore, delete, mark
read), and the screens say that MMS are not received meanwhile.

### Versions

| What | Version | Why |
|---|---|---|
| Android Gradle Plugin | 8.13.2 | supports compileSdk 36; the 8.13 line axross-amp-android uses, its latest patch |
| Gradle | 8.14.6 | what AGP 8.13 was made for (8.14.7/8.14.8 younger than two weeks) |
| JDK | 17 | what AGP 8 runs on |
| compileSdk / targetSdk | 36 | the current platform |
| minSdk | 26 | startForegroundService, notification channels, adaptive icons |
| JUnit | 4.13.2 | tests only |

**The ADB fast mode is a separate program (companion 0.3.0).** The
helper in `android/mirror` runs as the shell, not in the app: it needs no
consent dialog and no accessibility service, and for that reason it is
never started by the companion and never by the buddy on its own
(docs/ADB-MIRROR.md, "Security model"). It is a Gradle application module
only to get a dex; the release jar is made from that dex by
`scripts/ci/helper_jar.py` so that it is byte-for-byte reproducible
(`scripts/ci/build_mirror.sh` builds it twice and compares).

## CI

The workflows only set up and call scripts: the build job's work is in
`scripts/ci/build.sh` (with `scripts/ci/build_mirror.sh`), the smoke test's in `scripts/smoke_test.sh`, the
release's check of the signed APK in `scripts/ci/verify_release.sh`
(changing those needs no change of `.github/`). They write what matters as
annotations (lint's findings, the app's log and the telephony side of the
smoke test, the signer, the APK's checksum, the dependency checksums until
they are committed), which `gh api repos/OWNER/REPO/check-runs/JOB/annotations`
reads where logs and artifacts are out of reach.

## Supply chain

- **Actions**: pinned by commit SHA with a version comment
  (`scripts/check_pins.py`).
- **Gradle build**: exact plugin and dependency versions, the known
  repositories only, no library in the app (also `check_pins.py`).
- **Gradle's dependencies** (AGP and its tree, aapt2, lint, JUnit): verified
  by SHA-256, `android/gradle/verification-metadata.xml` (Gradle refuses
  any artifact not in it, or with another checksum). It was written by CI
  run 45801479769 for the tests, the debug and release APK and lint (287
  components, 496 files) and reviewed: only Google's Maven and Maven Central
  artifacts of the AGP 8.13.2 tree; 22 of them, sampled, downloaded again
  and their SHA-256 compared - all equal. To change a version: delete the
  file, push, take the new one from the build job's annotations
  (`verification-metadata i/n`, xz + base64; scripts/ci/build.sh), review,
  commit.
- **Tools in CI**: the JDK (setup-java, Temurin), Gradle (Gradle's action),
  the SDK and emulator images (the runner's image, the emulator runner) -
  trusted as distributed, as in axross-amp-android.
