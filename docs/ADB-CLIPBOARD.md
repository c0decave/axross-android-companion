# axross-adb-clipboard: the phone's clipboard for the computer

A small Java program, not an app: axross-android-buddy pushes it to the
phone for as long as its Clipboard page needs it and runs it with
`app_process` under the shell's rights (or runs it from the installed
companion's APK, [HELPERS-IN-APK.md](HELPERS-IN-APK.md)). It reads the
clipboard - text or a picture - without any app coming to the front, says
when it changes, and sets text. It cannot set a picture (a picture on the
clipboard is a `content://` address some provider must serve): that is the
companion's `clipboard.set_image` ([PROTOCOL.md](PROTOCOL.md)).

The module is `android/clipboard`; its release jar is
`axross-adb-clipboard-<version>.jar` (one entry, `classes.dex`), built
reproducibly by `scripts/ci/build_clipboard.sh`. The design and the threat
cases are in axross-android-buddy's docs/CLIPBOARD.md.

## Why it can

Android 10+ lets only the app in front, the keyboard, and holders of
`READ_CLIPBOARD_IN_BACKGROUND` read the clipboard; the shell is one. The
helper uses the public `ClipboardManager` on a context whose package is
`com.android.shell`, so the service's signatures (which change from
Android version to version) stay Android's own business. A picture's
address is opened as the shell's `content` command does it
(`getContentProviderExternal`, then `openFile`), the hidden calls'
arguments filled by their types (`HiddenArgs`, unit-tested).

Android 8-16. Only the owner's clipboard (user 0). Not tried on a phone
for this text: the versions' behaviour is from Android's sources and
documentation, the parts in plain Java are unit-tested, and CI runs the
built jar in an emulator (Android 11, 14 and 16 must pass, 8.0 is
reported; `scripts/ci/clipboard_helper_test.py`).

**Known limit on Android 8.0:** a picture on the clipboard may not be
readable: the picture the companion itself put there answered
`CLIP <stamp> unreadable` in CI's emulator (API 26). Text, watching, the
sensitive mark and setting work there. The cause is not known; 8.1, 9 and
10 are not tried.

## Start

```
CLASSPATH=/data/local/tmp/axross-adb-clipboard-<16 hex>.jar app_process / \
    io.github.c0decave.axross.clipboard.Main version=<v> cleanup=<the jar's path>
```

through adbd's `exec:` service. It checks its arguments (as
axross-adb-display does), deletes its jar and prints
`@C READY 1 <sdk>`, or `@C ERROR args`, `@C ERROR version <its own>`,
`@C ERROR android <sdk>`, `@C ERROR clipboard <exception class>`.
It ends when its stdin ends.

## Lines

Every line the helper writes starts with `@C ` (anything else on the
stream is the platform's and is passed over). Stdin, one command a line:

| Sent | Answer |
|---|---|
| `get` | one `CLIP` answer |
| `get reveal <stamp>` | the same, but a sensitive clip's content is given if its stamp is `<stamp>` |
| `settext <n>` then `n` bytes of UTF-8 | `OK set` or `ERROR set <class>`; `n` at most 400 000 bytes and 100 000 UTF-16 units |
| `settext-secret <n>` | the same, marked sensitive |
| `watch on`, `watch off` | `OK watch` |
| `quit` | `BYE`, exit |

While watching, `EVENT changed` follows a change (at most one every
200 ms); the content is only sent on `get`.

`CLIP` answers (`<stamp>`: the clip's own timestamp, 0 without one):

| Line | |
|---|---|
| `CLIP <stamp> none` | empty |
| `CLIP <stamp> sensitive` | marked sensitive: nothing of it |
| `CLIP <stamp> text <also> <n>`, then `n` bytes of UTF-8 | `<also>`: `-` or `html`, `uri`, `more` with `,`: what else the clip holds and is not sent |
| `CLIP <stamp> image <mime> <n>`, then `n` bytes | a picture as its app gives it |
| `CLIP <stamp> other <what>` | `files`, `uri`, `intent` or `refused`: named only |
| `CLIP <stamp> toobig text` / `image` | over 1 MiB of text or 20 MiB of picture |
| `CLIP <stamp> unreadable` | a picture that could not be read (the app's provider) |

## Limits and security

- A picture is read only from a `content://` provider that is not
  messages, contacts, call log, voicemail, telephony or the companion's
  own (but for the companion's clipboard picture); only `image/png`,
  `jpeg`, `gif`, `webp` with the matching first bytes; 20 MiB; 3 s.
- No socket, no file, nothing logged; exception class names only.
- It runs only while the computer's page asks for it.
