# axross-android-companion

A small open-source Android app that [axross](https://github.com/c0decave/axross)
and axross-android-buddy install on a phone over ADB. It does what Android does
not let a computer do over ADB alone: **read** SMS, MMS and contacts reliably,
**send** SMS, and report new messages as they arrive.

**Status: 0.6.0** (protocol 2, revision 5). Tested on the JVM and in emulators
(Android 14 and 8.0; the clipboard helper also on 11 and 16); not yet run on a
real phone - pairing, the adb relay and the clipboard included.

## Why axross-android-companion

- **Your phone's messages on the computer**: SMS, MMS, contacts, call log and SIMs, read over ADB.
- **SMS from the computer**: 1 to 10 recipients, a chosen SIM, multipart, delivery events.
- **Never sent twice**: every send is stored before it goes out, also across restarts.
- **New messages at once**: `message.received` events, even when another app is the default SMS app.
- **Network: loopback only.** The app talks to no server and opens no listening network port (its only listener is the abstract local socket for ADB). It asks for one network permission, INTERNET, for the sealed adb relay: when the paired computer asks and **you have turned the switch "adb relay" on** (off by default), the app makes one TCP connect to the phone's own 127.0.0.1 and carries the computer's adb traffic through the secure channel between the computer and the app. CI checks the sources and the built APK for that (a check against accidents, not a proof). Nothing else leaves the phone but through ADB. **adb's own network port stays plaintext and open while `adb tcpip` is on** (port 5555, until the phone reboots, on every interface): the app cannot close it, and the relay does not either. Wireless debugging's port is TLS; USB needs no port. The relay lets the paired computer do everything adb can; install the app over the cable or on the phone itself, never over an adb link you do not trust.
- **Pairing (optional)**: compare a number on phone and computer; then an encrypted channel, and the phone answers only that computer until you forget it.
- **Only ADB can talk to it**: an abstract socket for uid 2000/0 and a token handshake on both ends.
- **Screen, input and clipboard for the computer**: each behind its own switch, off by default.
- **Messenger help**: mirrored notifications, quick reply, typing that stays in its chat (opt-in).
- **Backup and restore**: a streamed export of everything; SMS restore after the user agrees on the phone.
- **Small and auditable**: Java only, no library in the APK, signed and reproducible releases.

## Quickstart

**The usual way:** axross (Messages window) or axross-android-buddy downloads the
release on the computer, checks its signature, installs it over ADB and starts it.
Nothing to do by hand.

**By hand** (USB debugging on, `adb` and `gh` on the computer; or download from
[Releases](https://github.com/c0decave/axross-android-companion/releases)):

```sh
# the latest release: the APK and its checksums
gh release download -R c0decave/axross-android-companion -p 'axross-android-companion-*.apk' -p 'SHA256SUMS*'
sha256sum -c --ignore-missing SHA256SUMS
# install (an ADB install lets the SMS permissions be granted)
adb install -r axross-android-companion-*.apk
# grant the permissions
for p in READ_SMS SEND_SMS RECEIVE_SMS READ_CONTACTS READ_PHONE_STATE READ_CALL_LOG POST_NOTIFICATIONS; do
  adb shell pm grant io.github.c0decave.axross.companion android.permission.$p
done
# start the service with a fresh token, and forward its socket
TOKEN=$(python3 -c 'import secrets; print(secrets.token_hex(32))')
adb shell am start-foreground-service -n io.github.c0decave.axross.companion/.CompanionService --es token $TOKEN
adb forward tcp:38999 localabstract:axross-companion
# ask it something with the reference client (from a clone of this repository)
python3 -I scripts/ci/companion_client.py --port 38999 --token $TOKEN call threads.list '{"limit": 5}'
```

- The phone shows "axross is connected" while a client is attached; the service stops five minutes after the last one left.
- Check the signature too: `python3 scripts/sign_release.py verify SHA256SUMS` (needs `cryptography`).
- Where `pm grant` or the service start is refused, see [docs/INSTALL.md](docs/INSTALL.md#when-a-grant-or-the-start-is-refused).

## Safety and privacy

- **Privacy:** no message text, number or name is logged. The app keeps only a one-day send store (numbers and states, never the text) and, only if you turn it on, an encrypted chat copy. [docs/SECURITY.md](docs/SECURITY.md)
- **The switches are your consent, not a wall:** a computer you allowed over ADB can do a lot anyway. Connect only computers you trust.
- **Default SMS app:** only on your tap, only for restore, delete and mark read. Switch back afterwards: MMS arriving meanwhile are not received.

## More

- [Extended README](docs/README-full.md): an overview of features, permissions, security, ADB helpers, building, signing, releasing and CI, with links to the topic files.
- [Protocol](docs/PROTOCOL.md) (schema and fixtures in [protocol/](protocol/)), [security](docs/SECURITY.md), [architecture](docs/ARCHITECTURE.md).
- [Packaging](PACKAGING.md): building from source, F-Droid, reproducible builds.

Licence: Apache-2.0 ([LICENSE](LICENSE), [NOTICE](NOTICE)), as axross. Support and bugs:
[GitHub issues](https://github.com/c0decave/axross-android-companion/issues).
