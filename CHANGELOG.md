# Changelog

## 0.6.0 - 2027-01-01

New in this version:

- **Clipboard page** (for axross-android-buddy 0.6.0): the computer can put a picture on the phone's clipboard
  (the switch "Let the computer set the clipboard"), and read one up to 20 MB.
- A new helper, axross-adb-clipboard: the computer reads and watches the clipboard over ADB without any window on
  the phone coming to the front.
- Tested in emulators (Android 11, 14 and 16; 8.0 with the limit below), **not yet on a real phone**.
- On Android 8.0 a picture on the clipboard may not be readable by the helper (seen with the picture the computer
  put there). Text works.

For developers: capability `clipboard.image` (`clipboard.set_image`, `clipboard.get`'s `max_image`,
`clipboard.set`'s `sensitive`), docs/PROTOCOL.md section 12, docs/ADB-CLIPBOARD.md.

## 0.5.0 - 2026-12-31

New in this version:

- **Pairing with your computer.** Phone and computer show the same number; say yes on both. After that the app and
  the computer talk through their own encrypted channel, also over a connection that is not encrypted (Bluetooth
  tethering, a hotspot, `adb tcpip`).
- **A paired phone answers only that channel.** A program that cannot do it (axross, or axross-android-buddy 0.4.x
  and older) is refused on this phone until you tap "Forget the paired computer" in the app. Without pairing,
  everything works as with 0.4.1.
- **adb relay** (new switch, off until you turn it on): the paired computer can use adb through that encrypted
  channel, with a notification and a Stop button while it runs.
- **The INTERNET permission is new.** It is used only so the relay can connect to this phone itself (127.0.0.1).
  The app talks to no server and opens no network port; the build checks look for that. Android needs this
  permission even for a connection that never leaves the phone.
- `adb tcpip` itself (port 5555) stays open and unencrypted until the phone restarts. Neither pairing nor the relay
  changes that.
- **Not yet tried on a real phone.** Pairing and the relay were tested with unit tests and test programs only.
- Android 14 and newer: the connection service is no longer ended after six hours a day.
- "Turn off" in the notice "The computer read the clipboard" now works.
- Pairing and the relay need a computer program that has them: axross-android-buddy 0.5.0 or newer.

### Details for developers

**The sealed adb relay, on the phone** (milestones 1 and 2: the protocol and the
Android glue; the computer's side is in axross-android-buddy and axross). Off until
the phone's user turns the switch "adb relay" on.

Milestone 2, the Android glue:

Fix round 3 (review of milestone 4):

- A reset of adbd that a write was told about no longer goes out as a clean end: the read
  beside it sees a plain end of file, so no `FIN` is passed on while a write runs. Section
  14 says so ("a reset is always RST"), with the script
  `a_reset_taken_by_a_write_is_rst_not_fin` in `relay.json`.
- The buffers of the socket to adbd are held (receive 64 KiB, set before the connect; send
  about the window), so that the bytes waiting
  outside the credit cannot grow to megabytes (`Pipe.limitBuffers`; section 14, "Bounds").
- Two tests that lost a race on a loaded machine wait for what they assert.

Fix round 2 (review of milestone 2):

- A session that closes between the pin check and the relay's registration no longer
  leaves a ghost relay (it held a slot and made the notice lie): `Session.attachRelay` is
  atomic against `close`, and an ended relay leaves the hub by itself.
- The fingerprint is defined in PROTOCOL.md section 13 (SHA-256 of the raw 65-byte key,
  first 12 hex, groups of four) with vectors in `protocol/fixtures/fingerprint.json`;
  SECURITY.md says it is a label that tells computers apart, not an authenticator.
- Section 14 resolves the contract's ambiguities: the bare `forgotten` of a sealed session
  that is no relay, what `RST(policy)` means (a refusal of one OPEN, never the reason), the
  `fgs_timeout` backoff (30, 120, 600 s, 3 tries), `stopped` per phone, and the three
  unpinned order pairs of `relay.enable` (cases added; `check_protocol.py` pins every pair).
- `relay/ConsentRules`: the forget, switch, notice-action and notice-visibility rules are
  plain Java with a JVM test; a failing notifications check refuses the relay instead of
  throwing.

- **INTERNET is in the manifest** - the one network permission, for the relay's one
  connect to 127.0.0.1. The manifest comment, `check_manifest.py` (now: INTERNET
  required, no other network permission), `build.sh` and `verify_release.sh` say it;
  that it stays loopback is held by `check_loopback_only.py` (sources) and
  `check_app_dex.py` (the built APK), as before. The service's special-use subtype
  names the relay and its loopback limit (`check_manifest.py` checks the words).
- **`relay.enable` and kind 0x10 are wired into `Session`**: on a sealed session
  `relay.enable` makes the relay (answered on the reader thread, the answer before the
  relay's first frame); a relay frame on any other session is a `protocol_error`;
  `sendRelay` returns once the one writer wrote the frame, so PINGs and RSTs never wait
  behind data. `hello` offers the capability `relay` only while the switch is on.
- **`relay/RelayHub`** (plain Java): the relay sessions, at most 2 for the paired
  computer (`busy`, `relay_sessions`), the switch (read at `relay.enable` and at every
  OPEN), `eng` refused and `userdebug` allowed (documented), Stop. **`WakeLockPolicy`**:
  a partial wake lock only while a relay stream is open and bytes crossed in the last
  10 minutes, always with a timeout, no Wi-Fi lock.
- **The screen's switch "adb relay"** (off by default) with the text of what turning it on
  means: adb through the secure channel, everything adb can do, port 5555 stays
  plaintext while `adb tcpip` is on, the first install is not protected by the relay.
- **The notification** while a relay runs names the paired computer (the key's
  fingerprint: the phone knows no host name), counts the adb connections, and has Stop
  (RST `shutdown` for every stream, then the relay sessions) and Turn off. The switch
  turned off, the pairing forgotten, the service stopped or timed out end the relays the
  same way; a process that is killed leaves the computer a carrier that ends at once (no
  hang): docs/PROTOCOL.md, "When the phone's side goes away".
- **Tests:** `RelaySessionTest` (a real sealed Session and a client that does what buddy
  does: capability, the order of `relay.enable`'s answers, the busy limit, Stop, the switch
  turned off, `eng`/`userdebug`/`user`, a carrier that ends, a broken frame),
  `WakeLockPolicyTest`; `RelayFlowTest.aPingIsSentEveryTenSecondsEvenWhenTrafficFlows`
  waits for the PONG before the next round; `fgs_limit_test.sh` has a relay case
  (the capability and `denied` on an unsealed session, with the switch on and off).
- **Not tested without a real phone:** the loopback connect to adbd, Doze and vendors'
  task killers, the notification and the wake lock themselves; a sealed relay held past
  Android 15's limit. docs/ARCHITECTURE.md, "The relay's lifecycle".

Fix round 1 of the review of milestone 2:

- **A session sealed before "Forget the paired computer" gets no relay** (F1): `relay.enable`
  and every OPEN check that the key the session was sealed with is still the pinned one
  (`denied`). Forgetting closes every sealed session at once, relays with RST `forgotten`.
- **Forgetting turns the relay switch off** (F2, reverses the earlier decision): the consent
  was for that computer and never carries over to the next. The screen, SECURITY.md and
  PROTOCOL.md say so.
- **No relay with notifications blocked** (F3): `relay.enable` answers `unavailable`,
  `notifications_off`, with a message buddy shows; the OPEN checks it too and a relay that
  runs when they are blocked ends with that reason. The switch screen says it.
- **Distinct end reasons** (F4): `stopped_by_user`, `switched_off`, `forgotten`,
  `fgs_timeout`, `notifications_off`, `shutdown` - the text of every stream's RST and
  `session.closing` `relay_<reason>`; section 14 and the fixtures (`end_reasons`) hold them,
  and say that buddy must NOT reconnect by itself after `stopped_by_user`, `switched_off` or
  `forgotten`.
- **The notification is dismissible on Android 14+** (F5): the docs said it was not. It is
  posted again at once (delete intent) and at every refresh while a relay runs.
- **Permission checks are allow-lists** (F6): `build.sh` and `verify_release.sh` call
  `check_manifest.py --permissions` (exactly the manifest's list), `ACCESS_LOCAL_NETWORK`
  and the other network-ish permissions fail; planted cases in `test_check_manifest.py`.
  The Android 16 local-network sentence is marked unconfirmed.
- **A flaky test fixed** (F7): `RelayBoundaryTest` waits for the OPENED frame before it
  blocks the sink.
- **Tests:** `RelayConsentTest` (F1-F4 over a real sealed Session), `test_check_manifest.py`
  (planted permissions), `test_consent_glue.py` (the glue's forget/Stop/dismiss rules, read from
  the sources: Context and notifications cannot run on the JVM); each was mutated and fails
  without its fix.
- The computer's key is shown in groups of four (`3f2a 91bc 07de`) on the pairing screen
  and in the notification. Naming the computer (a label at pairing) is left for later: the
  pairing has no name that is not the computer's own claim.

Milestone 1, the protocol and connector.

Fix round 1 of the review of milestone 1.

- **`relay/`: the relay protocol on the sealed channel** (docs/PROTOCOL.md, section
  14): frames OPEN, OPENED, DATA, CREDIT, FIN, RST, PING, PONG as inner kind 0x10
  (only inside SEALED); up to 4 streams with per-stream credit windows (16 KiB to
  1 MiB), every queue bounded by credit, control before data, FIN/RST close
  semantics (a carrier that ends without FIN aborts the sockets: never a clean
  end), PING/PONG liveness that also catches a peer that hears nothing, and
  `relay.enable`'s agreement. Shared vectors: `protocol/fixtures/relay.json`.
- **`LoopbackConnector`: the app's only socket.** One connect to 127.0.0.1, the
  host a literal, no lookup, no listening socket; `AdbGate` checks the switch, the
  port range and the rate, and that the port answers like adb (CNXN, AUTH or
  STLS) before anything is piped; the pipe's first reply is checked again.
- **CI: "no network" became "loopback only"**: `scripts/ci/check_loopback_only.py`
  (and its test) holds every class but the connector to no network API and the
  built APK to INTERNET at most; `check_manifest.py` allows INTERNET (not
  required). docs/SECURITY.md says what that means, and what the relay does not
  protect (adbd's plaintext port on a PAN, hotspot, Android 10 and older; the
  first install).
- `SecureTest` compiles again (the test's own helper was shadowed).
- **The memory bound holds against a peer that does not play fair.** A `CREDIT` may
  return only what its receiver already put on the wire (a peer that did not read its
  TCP could make the phone queue 2.6 MiB against a 64 KiB window); a DATA frame costs
  at least 256 of the credit (a 1-byte frame cost about 30 times its payload in memory)
  and the session counts what it holds; OPEN/OPENED credit is at least 256 and the
  phone never sends beyond the credit it holds.
- **An honest peer no longer ends the session after a reset.** The late frames
  tolerated after an RST are bounded by bytes (the window granted and not used), not
  by 64 frames (3000-byte frames under a 256 KiB window died at the 65th); ended
  streams are kept their 10 s.
- **adb's reconnect retries cannot lock themselves out.** The OPEN rate counts pipes
  established (10 in 10 s) and, apart and leniently, attempts (40 in 10 s); the
  refusal says when to retry. The adb check has one 5 s deadline for the whole
  accept, and looks at the shape of AUTH and STLS and refuses an echo of our own CNXN.
- **Stale "no network" texts** (store descriptions, SECURITY, RELEASING, BUILDING,
  manifest comments, release scripts) now say what is true once INTERNET lands:
  loopback only, one connect. `verify_release.sh` no longer fails the release on
  INTERNET itself. The plaintext-5555 note says that while `adb tcpip` is on any host
  that can route to the phone reaches it, on every Android version; and a local app
  that speaks adb's first word passes the adb check (a known limit, written down).
- **`check_loopback_only.py`** also catches reflection by computed name, class
  loaders, `java.lang.invoke`, child processes, media data sources, native code
  (also files, jniLibs, a native Gradle build, `lib/` in the APK), every source set
  and Kotlin files, and a fully qualified `java.net` name in the connector; its claim
  is now "a check against accidents and review slips".
- **Contract for buddy:** control characters in an RST text are exactly C0, DEL and C1;
  `relay.enable` is in the schema and the request fixtures with its errors;
  `relay.json` has 21 scripts for the stateful rules (replayed by `RelayScriptTest`
  and by `check_protocol.py`).

Fix round 2 of the review of milestone 1.

- **A flaky test fixed:** `RelayFlowTest.aPingIsSentEveryTenSecondsEvenWhenTrafficFlows`
  counted the PINGs before the writer thread had sent the last one (it failed 3 of 11
  full runs); it waits for the count now.
- **`check_loopback_only.py`** reads unicode escapes before matching (and refuses an
  escape that spells a name character), and also catches `android.system` (`Os`
  sockets, name lookup, `exec`), every class loader (`DexClassLoader`,
  `PathClassLoader`, `InMemoryDexClassLoader`, `DexFile`), socket pairs, Bluetooth,
  system services by string or constant, Wi-Fi P2P/Aware/RTT and VPN classes, URL
  literals handed to another app, and `java.nio.channels` beyond file channels.
- **New: `scripts/ci/check_app_dex.py`**, the same rule read from the built APK's
  compiled classes (`dexrefs.py`): only `LoopbackConnector` may refer to
  `Socket`/`InetAddress`/`InetSocketAddress`, no class to `java.net`, `javax.net`,
  `android.net` beyond Uri and the local sockets, `android.system`'s sockets and name
  lookup, class loaders, reflection by name, `invoke-polymorphic`, processes, network
  services by string, or URLs; run by `build.sh`, `verify_release.sh` and CI, with its
  own test against crafted dex files.
- **Contract for the Rust side (docs/PROTOCOL.md section 14):** credit batching is
  normative (CREDIT frames of at least `window / 4` of cost, one last smaller one after
  the peer's FIN; never per frame, never the length instead of the cost); the late-frame
  limit of 64 is per stream, not per session; what a live stream and an ended one are
  and that refused OPENs count; **every answer of `relay.enable`** in order (`handshake_
  required`, `bad_request`, `denied` on an unsealed session, `busy` with a reason
  `already_enabled` or `relay_sessions`, `opt_in_required` with `optin` `relay`,
  `unavailable` with reason `adbd_not_secure`), and integers 0..2147483647 are clamped
  while anything else is `bad_request`. `protocol/fixtures/relay.json` has 7 more
  scripts (both-FIN late CREDIT, batching, cost not length, per-stream late counts) and
  an `enable` section with 22 cases, replayed by the companion's tests and by
  `check_protocol.py`.
- **`AdbGate`** accepts an AUTH token of 1 to 1024 bytes (adbd's is 20 today; the
  exact size bought nothing) and still refuses an echo of our CNXN; the exact first
  words of real adbd versions are to be confirmed on real phones (M0/M7).
- **The `relay` switch** is a phone-side opt-in (`optins`, `show_optin relay`, the app's
  screen), global like the others, so buddy can map `opt_in_required` / `optin:
  "relay"`. An app cannot read `ro.adb.secure`: `Build.TYPE` is the
  only signal (only `eng` is refused; userdebug is allowed), and `OPENED.first` 3 is the truth.
- **Texts:** the app's `about` and the store text no longer claim an encrypted relay or
  that CI "holds" the rule for something this tree does not ship (no INTERNET yet);
  README, the long README, PACKAGING and the store text say that adb's port 5555 stays
  plaintext and open while `adb tcpip` is on.
- New tests from the review's probes: the late-CREDIT bound after both FINs and after a
  reset, credit in advance, four streams reset at once, and the session's total at
  exactly its bound (it kills a `>` to `>=` change).

Fixes of the review of 2026-12-14.

- **"Turn off" in "The computer read the clipboard" turns the switch off.**
  The notification's button named the switch `clipboard_read`, which the
  receiver behind it did not take: the tap did nothing and the computer
  could go on reading the clipboard. The receiver now takes every switch
  (`protocol/OptOut`, it only ever turns one off) and the notice goes with
  the switch.
- **The listening service is no dataSync service on Android 14+ any
  more** (specialUse there; a new install-time permission,
  `FOREGROUND_SERVICE_SPECIAL_USE`). Android 15+ ends a dataSync service
  after six hours in any 24 - a computer attached for a working day: the
  sessions were closed (`fgs_timeout`), and no client could connect again
  for the rest of those 24 hours (Android refused the service its
  foreground at every new start) unless the user opened the app. CI holds the
  service past a shortened limit on Android 16
  (`scripts/ci/fgs_limit_test.sh`). Android 10-13 keep dataSync.
- `clipboard.get`: a clip's URI is not opened from the phone's messages,
  contacts or call log also when its authority carries a user (`0@sms`) or
  other case (`protocol/ClipSource`). Such a clip could only ever have
  reached the computer that may read those anyway.

## 0.4.1 - 2026-12-09

### The screen stream for latency

The buddy measured up to ~770 ms from a tap to its picture. What changes
in the live view's H.264 encoder, exactly (`EncoderSettings`):

- `KEY_LATENCY` 1 (API 26+): the encoder is asked to hold at most one
  picture before it gives one out. It is a request - an encoder without the
  feature ignores it; the app's log now says the latency the encoder's
  output format reports ("screen encoder <name>: latency ...").
- `KEY_PRIORITY` 0: realtime.
- After a change the picture is repeated after 100 ms (was 250 ms): an
  encoder that keeps pictures lets the one a tap changed out sooner.
  Android's input surface repeats it up to about ten times; then a still
  screen sends nothing until it changes (the smoke test saw this on both
  emulators; docs/PROTOCOL.md said "at least four times a second" and no
  longer does).
- A safety key frame every 10 s (was 2 s; a big key frame every 2 s was a
  latency spike of its own). Key frames come on request as before - and
  while the stream waits for one (at its start, after a drop) the encoder
  is now asked again every 500 ms, so a lost request no longer freezes the
  picture until the next safety key frame.

No low-latency key (`KEY_LOW_LATENCY` is for decoders only), no B-frame
key (`KEY_MAX_B_FRAMES` 0 changes nothing: it is the default, and Codec2
sends nothing for it), no intra refresh (the stream drops to the next key
frame, which intra refresh would not give).

### The encoder's start

- The whole bring-up - the encoder made, configured, its input surface,
  started - is tried with the latency settings and, where any step fails
  (a realtime priority is refused at `start()`, not at `configure()`), once
  more with a fresh encoder without them (`EncoderBringUp`). A failed
  attempt's encoder and surface are released.
- An encoder that cannot start at all no longer uses up the user's
  capture consent: it fails before the virtual display is made, so the
  client may start the stream again without asking the user once more.
- The encoder's config (SPS/PPS) is no longer wiped when the encoder gives
  it out at once on start (the stream's state is reset before `start()`).
- A rotation whose new encoder cannot start releases the old encoder too.

### Tests

- Unit tests: the settings (exactly the keys above), the bring-up's retry
  with a fake encoder (a failure at configure, the surface or start: one
  retry with a fresh encoder without the latency keys, the failed one
  released; both failing: nothing left), the key frame asked again.
- The emulator's smoke test streams the screen for real on both Android
  levels: the screen switch turned on through the app's screen, the
  capture consent, `screen.start` (H.264, 640 px): the config and a key
  frame first, the picture repeated every 100 ms (at least 8 repeats in
  1.2 s, no gap over 350 ms), no B slices, a key frame within 1.5 s of
  `screen.keyframe` and a change of the screen, `screen.stop` said
  "client"; the encoder's reported latency is noted.

## 0.4.0 - 2026-12-09

### The ADB helpers inside the APK

- The code of the three ADB helpers - axross-adb-audio, axross-adb-mirror
  and axross-adb-display - is compiled into the companion's APK too
  (docs/HELPERS-IN-APK.md). axross-android-buddy can then run a helper
  from the installed APK (`CLASSPATH=<the APK> app_process / ...Main`, as
  the shell) after checking the APK's SHA-256 and signing certificate, and
  needs to push no jar to a phone with the companion. The app never runs
  them itself and declares nothing new: no component, no permission, no
  export (`scripts/ci/check_helpers_in_apk.py` checks the app's code never
  names a helper, the helpers name no network API, and their entry classes
  are in the APK's dex).
- The jars stay release assets, built twice from clean as before: a phone
  without the companion (or with an older one) still gets its helper
  pushed - nothing has to be installed to mirror a phone.
- The emulator's smoke test runs each helper's `Main` from the installed
  APK with the buddy's command (the APK's digest checked in the same shell
  command), and checks that a wrong digest runs nothing.
- Each helper's version is 0.4.0 (`Main.VERSION`; the buddy passes the
  version of the APK it checked).
- The release APK's build is checked deterministic: CI builds it
  (unsigned) twice - the second at another path, time zone, locale and
  umask - and compares the bytes; a release rebuilds it without the key
  and compares every entry of the signed APK with the rebuild's. (Not yet
  rebuilt on a second, different machine.)
- The helpers are checked from the compiled dex (`scripts/ci/dexrefs.py`
  reads each class's and method's bytecode): no network API in a helper
  (`java.net`, `javax.net`, `java.nio.channels`, `android.net` but the
  local sockets, the platform's HTTP stacks, `DownloadManager`, a media
  source by URL; also as strings), no process started but in mirror's
  `AppDisplay.launch` and display's `Main.startGuard`, no native code or
  class loading (but the system's own, for display's `DisplayControl`), no
  method handles or call sites, no class defined twice, no reference from
  the app's own classes to a helper; `scripts/ci/test_dexrefs.py` tests it
  on crafted dex files. A guard against accidents, not a sandbox.
- axross-adb-display takes `apk_sha256=`: run from the APK, it hashes the
  APK again right before it starts its guard from it, and says `ERROR
  companion-apk` when it differs.
- Lint: the screen-off helper's two hidden-API calls (`BlockedPrivateApi`,
  `Power.displayControl`) are suppressed with their reason - they run only
  under app_process as the shell, never in the app.

## 0.3.1 - 2026-12-05

The companion axross-android-buddy 0.2.0 needs: fixes from its four
reviews, and two requests for its Messages page. Protocol 2, revision 5
still - the new requests each have a capability (a companion 0.3.0
answers `unknown_method`, and the buddy falls back), and
`backup.restore.end` and a session's close do more, as a client of
0.3.0 expects.

### Fixes

- An interrupted SMS restore no longer leaves the companion behind as the
  default SMS app (buddy correctness F2, robustness M3). A restore ends
  with its session: when the computer goes away (unplug, Wi-Fi drop,
  quit) an approved restore ends and the phone asks its user to make
  their own messaging app the default again; a restore still waiting for
  the user's answer loses its question, so a later tap can neither
  approve it nor take the SMS role for a computer that is gone. A restore
  whose session is gone no longer makes every later restore `busy`.
  `backup.restore.end` is taken in every state but ended, on the
  restore's own session; on a waiting restore (the computer cancelled
  while the phone asks) it withdraws the question too. The states are in
  `protocol/RestoreStates` (`RestoreStatesTest`).
- A restore begun while the companion is still the default SMS app from
  an earlier, interrupted restore reports the user's own messaging app as
  `previous_default_sms_package`, not the companion (buddy confirmation
  review I1; `RestoreStatesTest.theNextRestoreKeepsTheUsersAppAsThePreviousDefault`).
- A restored SMS whose body is over 100 000 or whose address is over 256
  UTF-16 units is counted as `rejected`; the rest of its chunk is
  restored, where before the whole chunk failed with `bad_request` (buddy
  correctness L6; `RequestsTest.anOverLongRestoreItemIsRejectedAloneNotTheChunk`).
- The chat copy never serves a message older than 30 days (buddy privacy
  I2): `chats.list` and the kept count prune first and the file is
  written again, not only when a new message comes
  (`ChatStoreTest.aPageNeverServesWhatIsTooOld`).
- The chat copy keeps no one-time codes (buddy privacy I2): on Android 15
  and later nothing of a notification Android marks as sensitive; below
  that, no message with a 4-8 digit code next to a word such as code,
  OTP, PIN, TAN, password or verification (`protocol/OneTimeCodes`,
  `OneTimeCodesTest`). The switch's note says so.
- axross-adb-mirror's UHID gamepad: the right stick is Generic Desktop
  Z/Rz and the triggers Simulation Controls Brake/Accelerator, as
  scrcpy's, so Android maps them to AXIS_Z/AXIS_RZ (where games read the
  right stick) and AXIS_BRAKE/AXIS_GAS (buddy correctness I5). Only the
  usages changed: the 15-byte report is the same, so the PC side is
  unchanged (`HidTest.theGamepadsRightStickIsZRzAndItsTriggersBrakeAndGas`).
- axross-adb-mirror: late input is not done (buddy robustness M3, the
  helper's side). The new control DEADLINE (0x0E, u64 µs of the helper's
  clock, cap bit10 `CAP_DEADLINE`, always advertised) sets the deadline
  of the input that follows; past it, touch down/move, key down, text and
  scroll are dropped, a HID report becomes the device's neutral one, and
  releases and every other control go on as before. Without DEADLINE
  nothing changes; no existing packet changed (`DeadlineTest`).
- Lint: `Calls.slots` checks READ_PHONE_STATE with `checkSelfPermission`
  where lint sees it (MissingPermission at `Calls.java:77`); the check is
  the same as before.

### Messages: MMS pictures and opening a conversation

- `mms.thumbnail` (capability `mms.thumbnail`, READ_SMS): an MMS picture
  decoded sampled down on the phone, scaled so its longest side is at most
  `max_side` (64..1024, 320 by default) and sent as a JPEG with its size -
  the conversation shows pictures without fetching whole parts. Not a
  picture: `unavailable`; over 24 MiB: `too_large`.
- `thread.open` (capability `thread.open`): the conversation opened in the
  phone's default SMS app (`ACTION_VIEW` on
  `content://mms-sms/conversations/<id>`), through the accessibility
  service; with it off: `service_disabled`.
- `thread.open` acts as the phone's user: it needs the remote-control
  switch (`opt_in_required`, as `notification.open`), READ_SMS and a token
  of the input rate limit, besides the accessibility service (buddy
  confirmation review L5; `ThreadOpenTest`).
- PROTOCOL.md, the schema and the request fixtures describe both; JVM
  tests for the sizes, the URI and the parameters (ThumbsTest).


## 0.3.0 - 2026-12-05

Protocol 2, revision 5 (the Modem tab's radio state, why messages are
missing, RCS, the call log) and three ADB helpers for axross-android-buddy:
axross-adb-audio (the phone's sound), axross-adb-mirror (the ADB fast
mode's screen) and axross-adb-display (the screen off while mirrored).

### Revision 5

Protocol 2, revision 5: the radio's state for axross-android-buddy's
Modem tab. An addition a client of revision 4 can ignore; `protocol`
stays 2, no new permission.

- `telephony.info` (capability `telephony.info`, READ_PHONE_STATE): per
  active SIM the registered operator (name and MCC/MNC), the data and
  voice network types, roaming, the SIM's state and the signal (Android's
  level; LTE RSRP/RSRQ/RSSNR/RSSI, NR SS- and CSI-RSRP/RSRQ/SINR, GSM RSSI,
  WCDMA RSCP/EcNo, each null when Android has none). No cell identities
  (they need the location permission, which the companion does not ask
  for) and never the IMSI, ICCID, IMEI or a phone number.
- `hello`: `"revision": 5`. The protocol schema, a request case and the
  session fixture `telephony.json`; `RadioNamesTest`.

Why messages are missing, and RCS (buddy: "the Messages tab does not show
all messages"). Also revision 5, also ignorable by a client of revision 4:

- `messages.stats` (capability `messages.stats`, READ_SMS): counts of SMS
  by type, MMS by box and m_type, threads (Android's own `message_count`
  sum, threads with nothing readable, threads with a count of 0 - RCS on
  Google Messages), orphans, and `hidden`: what Android's provider has and
  keeps from the companion - with the reasons as flags: not the default SMS
  app (the provider's restricted views since Android 6: only sent and
  received SMS, only sent and received, downloaded MMS), the Android 14
  SIM/user filter, a work profile, the READ_SMS app-op. Counts only, never
  a text, number or name (`MessageStats`, `MessageStatsTest`).
- `threads.list`: messages whose `thread_id` names no thread (an app that
  wrote its own: the provider keeps a given one) were never listed - they
  come after the threads table's threads as threads of their own
  (`"orphan": true`). A thread whose canonical addresses can't be read (a
  vendor's provider; since Android 14 those of another user's SIM) takes
  the address of its newest message (`"recipients_from": "messages"`;
  review CM-L2).
- `messages.list`: MMS delivery and read reports (m_type 134, 136), which
  Android keeps in the MMS table, are no longer listed as empty messages;
  MMS carry `m_type`. `PagingTest` pages through SMS and MMS with ties
  (one millisecond, one second, date 0) against an evaluator of the
  selections: every message once, in order, at any page size.
- The chat copy (switch `chat_copy`, off by default; capability `chats`,
  methods `chats.list` and `chats.clear`): from the moment it is on, the
  messages Google Messages' and Samsung Messages' chat notifications show
  - RCS chats among them, which no other app can read from Google
  Messages' database - are kept on the phone for the computer: at most
  5000 and 30 days, AES-256-GCM-encrypted with a key in the Android
  keystore, in the no-backup folder, never logged; turning the switch off
  (or the app's "Delete the kept chat messages", or `chats.clear`) deletes
  them and the key (`ChatStore`, `ChatCopy`, `ChatStoreTest`).
- From the buddy review's 0.2.2 list: the notification mirror forgets what
  it kept when the last listening, authenticated session closes (CM-L1);
  an MMS text part stored in a file is decoded in its own charset (CM-L4,
  `Charsets`); Molly, Element X and Threema Work can be mirrored (MR-L5);
  the README says what the restricted views leave out (CI-1).
- **The call log**, read only, for axross-android-buddy's Backup tab:
  `calls.list` (protocol 2 revision 5, capability `calls.list`;
  docs/PROTOCOL.md). A new permission, READ_CALL_LOG, asked for in the app
  with the others and reported in `hello`'s and `status`'s `permissions`;
  without it the method answers `permission_denied`. The phone account's
  id (often the SIM's ICCID) never leaves the phone - a call carries a
  label of the answer's making and, with READ_PHONE_STATE, the SIM slot; a
  withheld number is sent empty. JVM tests: CallRowsTest; the request
  fixtures and the schema have the method.

### axross-adb-audio

- **axross-adb-audio**, the phone audio's helper for axross-android-buddy
  0.2.0 ("Phone audio here" in its live view): a small jar from
  `android/audio`, released beside the APK as
  `axross-adb-audio-<version>.jar` (built twice from clean in CI, the same
  bytes; its SHA-256 in `SHA256SUMS`). The buddy starts it over ADB with
  `app_process` as the shell, as scrcpy does - nothing is installed, the
  app is not involved. It sends the phone's sound as raw 48 kHz stereo PCM
  over a random abstract socket that only the shell (adbd) may connect to:
  on Android 13+ through playback capture (the phone plays on, apps that
  refuse capture are left out; or the phone quiet), on Android 11/12
  through the remote submix (the phone quiet). No microphone, no calls,
  nothing kept or logged. The arguments, the wire (byte vectors shared
  with the buddy) and the send queue are unit-tested on the JVM;
  docs/ADB-AUDIO.md.

### axross-adb-mirror

- **axross-adb-mirror**, the screen helper for axross-android-buddy
  0.2.0's ADB fast mode (an opt-in of its live view): a small jar from
  `android/mirror`, released beside the APK as
  `axross-adb-mirror-<version>.jar` (built twice from clean in CI, the
  same bytes; its SHA-256 in `SHA256SUMS`). The buddy starts it over ADB
  with `app_process` as the shell, as scrcpy does - nothing is installed,
  the app is not involved; it encodes the screen as H.264 and takes touch
  and keys over a random abstract socket only the shell may connect to.
  docs/ADB-MIRROR.md. (The faster companion stream of the perf-stream
  work - adaptive bit rate, a latency clock, streamed touch - is not part
  of 0.3.0; the buddy uses those only where a companion offers them.)
- axross-adb-mirror (the ADB fast mode's helper, docs/ADB-MIRROR.md)
  shows more than the main display - each only when the computer asks
  for it, and only for the session:
  - **a camera** (`source=camera`, Android 12+, as scrcpy's
    `--video-source=camera`): front, back or external, a size of its own;
    CAMERAS lists them, CAMERA switches. Android's camera indicator shows
    while it is open; the phone's camera access switch still applies;
  - **one app on a display of its own** (`source=app`, Android 10+, as
    scrcpy's `--new-display --start-app`): a virtual display with the
    flags each Android version takes, the app started there with `am
    start --display`, input routed to that display; the display and the
    app's task on it go at the session's end;
  - **HID devices** through `/dev/uhid` (as scrcpy's `--keyboard=uhid`,
    `--gamepad=uhid`): a keyboard (the phone's own layout setting, its own
    key repeat) and a gamepad, with the helper's own descriptors; removed
    at the session's end.

### axross-adb-display

- **axross-adb-display**, the phone's screen off while axross-android-buddy
  mirrors it (docs/ADB-DISPLAY.md): a small `app_process` helper, not an
  app - a release asset `axross-adb-display-<version>.jar`, built twice
  from clean and compared (`scripts/ci/build_helper.sh`), its SHA-256 in
  `SHA256SUMS`. scrcpy's way per Android version (SurfaceControl;
  DisplayControl on 14+). The display comes back when the live view ends,
  the computer quits or crashes, or the cable goes - and, should the helper
  itself die, through a guard process of its own (`setsid`, a pipe).
  JVM unit tests for its arguments, lines, ways and guard.

### The release

- One script builds every ADB helper's jar (`scripts/ci/build_helper.sh
  NAME`: its tests, two builds from clean, the same bytes; the old
  `build_<name>.sh` call it), one matrix job of the release builds them
  (each to its end: one failing helper does not cancel the others); a
  download a repository refused for its rate is tried again, a Gradle
  failure is annotated with its reason, and two builds that differ are
  shown entry by entry (`scripts/ci/helper_diff.py`); the publish job
  refuses a missing or other file - the APK and the three jars, all four
  in `SHA256SUMS`.
- `SHA256SUMS` is signed with the companion release key
  (`SHA256SUMS.sig`, `scripts/sign_release.py`, its public half in
  `security/release-keys.txt`): axross-android-buddy and axross deliver the
  companion's updates from the computer - the app keeps no internet
  permission. No release is built while no key is pinned. Its first line
  names the release, `# axross-android-companion X.Y.Z` - the only comment
  allowed; the buddy and axross refuse a companion `SHA256SUMS` without it
  (`scripts/ci/test_sign_release.py`, run by build.sh, checks the rules).

## 0.2.1 (2026-12-03)

- One tap to turn a switch on: the shell may open the app at a switch
  that is off, scrolled to it and marked ("axross-android-buddy on your
  computer asks for this switch"), with `am start -n
  .../ShellStartActivity --es show_optin <switch>` (capability
  `optins.show`; docs/PROTOCOL.md, section 11). It changes nothing: the
  user taps the switch, and the choice is kept as before. Every switch
  stays off by default. `ScreenCaptureActivity`, started while screen
  sharing is off, opens the app at that switch the same way.

## 0.2.0 (2026-12-02)

Protocol 2, revision 3: the screen and input for axross-android-buddy
(docs/PROTOCOL.md, section 11). Additions a client of revision 2 can
ignore; `protocol` stays 2. **Everything new is off** until the phone's
user turns it on in the app; there is still no network permission.

- Two switches in the app, "Share the screen with the computer" and "Let
  the computer tap, swipe and type", off by default. Nothing but a tap in
  the app sets them; turning one off stops what it allowed at once.
- The screen stream: `screen.prepare`, `screen.start`, `screen.stop`,
  `screen.keyframe`; a new frame kind MEDIA (`0x03`) on the session that
  started the stream only; H.264 (MediaCodec) or JPEG pictures; the events
  `screen.state`, `screen.format`, `screen.stats`. Android's consent dialog
  before every stream (`ScreenCaptureActivity`, started by the shell, DUMP
  like `ShellStartActivity`); a foreground service of type mediaProjection
  with its own notification and Stop. A slow client gets fewer pictures,
  never a growing delay (at most 6 queued, then dropped to the next key
  frame).
- Input through an accessibility service (`ControlService`), which only
  the user can enable in Settings: `input.tap`, `input.long_press`,
  `input.swipe`, `input.global` (back, home, recents, notifications, quick
  settings, power dialog, lock, screenshot), `input.text` into the focused
  field (a password field written into, never read). 50 requests a second
  per session. An ongoing notification with "Turn off" while it is on.
- `hello` and `status`: `"revision": 3`, `optins`, `accessibility`,
  `display`; capabilities `screen`, `screen.jpeg`, `screen.h264`, `input`;
  error codes `opt_in_required`, `service_disabled`, `consent_required`,
  `no_focus`, `gesture_failed`.
- `clipboard.set` behind a third switch ("clipboard"), shown in the service's notification while on.
- New permission: `FOREGROUND_SERVICE_MEDIA_PROJECTION` only.
- From the buddy's chaos review and review 3:
  - `input.*` may carry `not_after_ms` (from `hello`, the companion's
    clock): input arriving or waiting past it is answered `expired` and
    never done; capability `input.expiry`.
  - `hello` names the session (`session`, "<instance>:<number>");
    `sms.status`'s `not_found` lists `open_sessions` (taken before the
    look-up): "never accepted" is proven once the carrying session is
    closed, never by waiting.
  - Every switch change goes to every session as `optins.changed`; `ping`
    answers carry `optins`.
  - The clipboard's answer is decided by one compare-and-set (never
    "could not be set" for a clip set later); the SMS rate limiter runs
    on the monotonic clock.

- Revision 4, messenger apps (docs/PROTOCOL.md, section 12): three
  more switches ("Let the computer read the clipboard", "... share files
  into apps", "Show these apps' notifications on the computer" with a
  per-app list); `input.focus` and `input.text`'s `field`
  (`focus_changed`: text never lands in another field); `window.foreground`;
  `clipboard.get` through the shell-started `ClipboardReadActivity`
  (text, or an image as a blob); the notification mirror
  (`MessengerListener`: `notifications.list`, `notification.open`,
  `notification.reply`, events `notification.posted` /
  `notification.removed`), in memory only. Error codes `focus_changed`,
  `unavailable`. No new permission.
- From buddy review 4: input.focus gives a token bound to the field's
  node, app and conversation (window title, toolbar and heading texts);
  input.text and the new input.enter are refused unless it is the same;
  notification.open/reply need "control" too; clipboard.get answers
  `sensitive` for sensitive clips, reads pictures only from content
  providers on a worker within 3 s, never sends a URI as text, and each
  read shows a notification; clipboard.clear; screen.keep_awake behind a
  new "keep_awake" switch (WAKE_LOCK, per session); the mirror keeps only
  title, text and actions while a session listens, with HMAC keys;
  optins.changed sent in order; input expiry on elapsedRealtime.
- From buddy review 5: `input.check {field}` (capability `input.check`)
  checks the bound field before the computer sends an editing key by ADB;
  the conversation hash takes the chat title by its place (the topmost
  text above the field in the window's top fifth - not a "Toolbar" class
  name, which androidx and Compose toolbars don't report), normalised,
  without the subtitle ("typing…" no longer breaks a typing run), plus the
  window's and pane's titles, the field's view-id path and window;
  `input.focus` says how strong it is (`conversation`: title, window,
  none); two chats with the same title in a reused view are a stated
  limit. `clipboard.get`: each read has its own answer (a late worker
  never answers a later request), one worker at a time, the picture's
  stream closed at its deadline.
- From buddy review 6: `input.key {field, key, count}` (capability
  `input.key`): Backspace, Delete, the arrows, Home/End made in the bound
  field by the companion right after its check, in one call - no gap in
  which a key by ADB could land in another chat; held-down repeats come as
  one call with a count. `input.text`'s append inserts at the cursor. The
  title by its place takes only the field's own column (two-pane
  layouts), the first line of a merged header, a header container's
  description, and passes over known non-titles (call bar, timer, date
  chip, pinned message, app/list headers; `Messenger.notATitle`), not
  trusting a title under one ("window").
- From buddy review 7: the title rule is plain Java (`TitleRule`, tested
  by `TitleRuleTest` with WhatsApp-, Telegram- and two-pane-like
  layouts). A container's content description is only a fallback when no
  text node gives a title, never from a clickable or focusable node, a
  button or an image, nor a navigation label ("Navigate up", "Back",
  "Zurück", "Nach oben", "More options", ...), and never strong
  ("window") - WhatsApp's Up button can't become every chat's title.
  Navigation and call buttons' labels joined `notATitle`. The emulator
  smoke test annotates its failure: the failed checks or the step it
  stopped at, the last steps, the reference client's and the app's last
  lines.

## 0.1.3 (2026-11-26)

Protocol 2, revision 2: additions that a client of revision 1 (companion
0.1.2's) can ignore; `protocol` stays 2. From release review 3 of axross
0.15.186's Messages (N3-M3): `not_found` by `client_ref` was believed by
the computer's clock while the companion dropped sends by the phone's, so a
phone clock set forward made a sent message "not sent", and Send Again sent
it twice. Now the companion says what it dropped, and no clock is needed.

- `hello`: `"revision": 2`; `sends` is `{"store", "keep_ms", "next_id",
  "dropped_through"}`: `next_id` the id the next accepted send gets (read
  under the lock send ids are given out under, so every send accepted
  after the `hello` has an id at least that), `dropped_through` the highest
  send id the store ever dropped - by age, by the 5000-send cap, for any
  reason - or 0. The new capability `sms.dropped`.
- `status` has `sends` too, the same object, read at the time of the answer.
- `sms.status` by `client_ref`: `not_found` carries `"data": {"store",
  "dropped_through"}`. The client records `F` = `hello`'s `sends.next_id`
  for the session it sends over; `not_found` means "never accepted, not
  sent" exactly when the store is the same and `dropped_through < F`
  (docs/PROTOCOL.md, `sms.status`). `pending` is unchanged.
- The send store keeps `dropped_through` in `sends.json`: the running
  maximum of dropped ids, never lowered, reset only with a new store id. It
  is written before or together with the removal it counts (the cap's drop
  in the same write as the new send; an expiry's file is written first and
  the sends removed from memory only when that worked; a failed write
  keeps them, found, until a write works), so neither an answer nor a
  crash shows a send gone that it does not count. A store of 0.1.2 counts
  the highest id below its counter that it does not hold. Send ids no
  longer wrap (past 2^53 - 1, `sms.send` answers `internal`).
- Fixtures: every hello of revision 2; `not_found` by `client_ref` with its
  data; `status` with `sends`; new sessions `status_dropped_clock_jump`
  (the session's send dropped after a jump of the phone's clock:
  `dropped_through` >= F) and `status_dropped_before_session` (a refused
  send: `dropped_through` < F); a new step `phone_clock` and
  `sends.dropped_through` (protocol/README.md); the schema's `Sends`,
  `SendNotFound` and `x-error-data`. The reference client and the smoke
  test check `next_id`, `dropped_through` and the proof of "never
  accepted", also after the restart.

## 0.1.2 (2026-11-26)

Protocol 2, revision 1: additions that a client of revision 0 (axross
0.15.185/0.15.186 as released) can ignore; `protocol` stays 2. From the
release review of axross 0.15.186's Messages (N-H2, N-H3, N-M1, N-L3,
N-L4, N-L5).

- **The send store.** Every accepted send is written to the app's private
  files before any part of it is handed to Android (atomically: a
  temporary file, fsync, rename; Android's reports go to a journal, one
  fsync'd line each): client_ref, send_id, the normalized recipients with
  their parts, the time, each recipient's state - never the text. Kept for
  a day (`keep_ms` 86400000, an hour of grace), at most 5000 sends, never
  in a backup. A send that cannot be written answers `internal` and is not
  sent. So `sms.status` answers, and a `client_ref` asked for again is a
  duplicate, across restarts of the service, process deaths and reboots;
  the rate limit holds across runs too.
- `hello` says `"revision": 1` and `"sends": {"store", "keep_ms"}`: the
  store's random 128-bit id, new only when the store is new, lost or
  unreadable. New capabilities `sms.refs` and `backup.ack`.
- `sms.status` answers from the store, also for earlier runs' sends, with
  `store` and `accepted`; the new state `unknown` (a recipient still
  `sending` an hour after acceptance, from then on); and, while an
  `sms.send` with that `client_ref` is still being checked,
  `{"client_ref", "send_id": null, "recipients": [], "pending": true,
  "store"}`. A `client_ref` is registered as soon as its request is read,
  before the permission, SIM, parts and rate checks, and dropped when the
  send is refused: `not_found` by `client_ref` now means "never accepted,
  not sent" while `sends.store` is the same and the send is younger than
  `keep_ms`.
- A second `sms.send` with a `client_ref` that is still being checked waits
  for the first and gets its result (`"duplicate": true`) or the same
  error.
- `sms.sent`, `sms.failed` and `sms.delivered` carry `client_ref`. Android's
  reports reach the store through the manifest's receiver also while the
  service does not run.
- Send ids count on from a random start (1..2^31) per store and do not
  repeat across runs; PendingIntents have a data URI and request code of
  their own per store, send, recipient, part and kind, so a new run never
  gets an old FLAG_ONE_SHOT intent back.
- `backup.export` takes `window` (1..64): at most that many `backup.items`
  unacknowledged; the new method `backup.ack {export_id, seq}` acknowledges
  them. The session goes on reading and answering while the export waits.
- Tokens from the shell only: `MainActivity` (the launcher's, so any app's)
  takes no token and no `--ez listen` any more. The fallback start is the
  new `ShellStartActivity`, exported only to holders of DUMP, without a
  screen: `am start -n <package>/io.github.c0decave.axross.companion.ShellStartActivity --es token <64 hex>`.
- Fixtures: new sessions `hello_revision`, `send_events_ref`,
  `status_earlier_run`, `status_pending`, `status_not_found`,
  `send_duplicate_across_runs`, `backup_window`, `backup_ack_errors`; every
  hello of revision 1; `send` and `send_duplicate` with large send ids and
  `client_ref` in their events; `sms.status` answered from the store (a
  session's `phone.sends`, an answer's `wait_for`: protocol/README.md). The
  reference client and the smoke test check the revision, the events'
  `client_ref`, an export paced by acks, a restart of the service in a new
  process, the fallback start and that `MainActivity` takes no token.

## 0.1.1 (2026-11-26)

Protocol version 2 (docs/PROTOCOL.md). axross must speak it too: a client
of version 1 gets `unsupported_protocol`.

- The client checks the companion. axross starts the service with a token
  (`am start-foreground-service ... --es token <64 hex>`; only the shell
  may start it). The service keeps the last eight tokens in memory only.
  In `hello` the client names its token by `token_id` and sends a nonce;
  the companion answers with a nonce and an HMAC-SHA256 proof made with
  the token, and the client proves itself with the new method `auth`. So
  an app that listens on `localabstract:axross-companion` while the
  service is not running gets no message, query or backup from axross.
- New error codes `unknown_token` (the service was not given that token)
  and `auth_failed` (a wrong proof); both close the session. Every method
  but `hello` and `auth` before a successful `auth` is
  `handshake_required`. The 10 s handshake time-out covers both.
- `sms.send` takes an optional `client_ref`. A send whose `client_ref` was
  accepted within the hour is not sent again: the answer is the first
  send's result with `"duplicate": true`; it does not count against the
  rate limits and its events are not sent again. Results say
  `"duplicate": false` otherwise.
- `sms.status` takes `{"client_ref": ...}` instead of `{"send_id": ...}`;
  its result names the `client_ref`.
- `MainActivity --ez listen true --es token <64 hex>` hands the token to the
  service, for phones where the shell may not start it.
- The fixtures (protocol/) are of version 2: every session starts with
  `hello` and `auth` and gives the phone's token; new sessions
  `auth_fails`, `unknown_token`, `before_auth`, `send_duplicate`. The
  schema is `protocol/schema/protocol-v2.schema.json`. The reference client
  takes `--token`; the smoke test starts the service with a token.

Still not in it: downloading MMS while the companion is the default SMS app
(an MMS that arrives then is not received; see docs/ARCHITECTURE.md).

## 0.1.0 (2026-11-26)

The first version: axross's companion on the phone, over ADB.

- Protocol version 1 (docs/PROTOCOL.md): length-prefixed JSON frames and
  binary blob frames on the abstract socket `localabstract:axross-companion`,
  a version handshake, request ids, events; a JSON Schema and fixtures
  (protocol/) that the app's tests and axross's fake companion share.
- Only uid 2000 (shell, i.e. ADB) and 0 may connect; others are closed at once.
- A foreground service (dataSync) with the notification "axross is
  connected"; started by axross over ADB (`am start-foreground-service`,
  guarded by DUMP) and stopping itself five minutes after the last client.
- Contacts (with numbers and photos), SIM subscriptions, threads (with
  unread counts and contact names), messages of a thread (SMS and MMS, paged
  by cursor), search, one message, MMS parts and their data.
- Sending SMS: up to 10 recipients, 5000 characters, 30 parts; a choice of
  SIM; `sms.sent` / `sms.failed` / `sms.delivered` events; `sms.status`; at
  most 20 messages a minute and 100 an hour.
- `message.received` and `messages.changed` events (a content observer,
  nudged by SMS_RECEIVED), whether or not the app is the default SMS app.
- Mark read and delete - as the default SMS app only (`not_default_sms_app`
  otherwise, as Android forbids it).
- Backup: a streamed export of every SMS and MMS (with the MMS parts' data);
  a restore of SMS that the phone's user approves on the phone, as the
  default SMS app.
- No network permission; nothing exported but the launcher and what
  Android needs of an SMS app (each guarded by a system permission); no
  logging of message text, numbers or names.
- CI: the pins, the protocol's consistency, the manifest's rules, the JVM
  unit tests, the debug APK, lint, an emulator smoke test (API 34; API 26
  reported). A release workflow that signs with a key from the repository's
  secrets and drafts a release.

Not in it yet: sending MMS, restoring MMS, downloading MMS while the
companion is the default SMS app, editing contacts.
