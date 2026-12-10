# Features

What the companion does for the computer, what it can't, and the opt-in
switches. Overview: [README-full.md](README-full.md). The methods and events
in detail: [PROTOCOL.md](PROTOCOL.md).

## Contents

- [What it does](#what-it-does)
- [What Android hides](#what-android-hides)
- [Not yet](#not-yet)
- [Opt-in features](#opt-in-features)

## What it does

| | |
|---|---|
| Contacts | names, numbers (with types), photos (`contacts.list`, `contacts.photo`) |
| Call log | read only: number, name, kind, date, duration, SIM slot (`calls.list`; READ_CALL_LOG) |
| SIMs | the active subscriptions; which one is the default for SMS |
| Conversations | threads with contact names, last message, unread count; a thread's SMS and MMS, newest first, paged; search; one message. Messages whose thread_id names no thread are threads of their own (`"orphan": true`) |
| MMS | the parts of a message and their data (pictures, audio, text, vCards) |
| Sending | SMS to 1..10 recipients, on a chosen SIM, multipart; events `sms.sent`, `sms.failed`, `sms.delivered` |
| Send store | each send kept for a day (numbers and states, no text): `sms.status` answers, and a send asked for again is not sent twice, also after a restart of the service or the phone |
| New messages | `message.received` (and `messages.changed`) while axross is subscribed, also when another app is the default SMS app |
| Mark read, delete | only as the default SMS app (Android ignores other apps' writes); `not_default_sms_app` otherwise |
| Backup | export of everything, streamed (optionally paced by the client's acks); restore of SMS as the default SMS app, after the user agreed on the phone |
| What can't be read | `messages.stats` (revision 5): counts only, [below](#what-android-hides) |

## What Android hides

From a non-default SMS app, since Android 6. `messages.stats` counts it: SMS
by type, MMS by box and type, threads, orphans, and how many messages the
provider keeps back.

- Only sent and received SMS; only sent and received, downloaded MMS.
- Never drafts, the outbox, failed or queued messages, or MMS not downloaded yet.
- Since Android 14: only the SIMs of the companion's own user/profile.
- RCS chats are not in Android's store at all (Google Messages keeps them in
  its own database). The [chat copy](#opt-in-features) keeps new ones from
  their notifications.

## Not yet

- Sending MMS (`mms.send` answers `not_implemented`).
- Restoring MMS.
- Downloading MMS while the companion is the default SMS app.
- Editing contacts.

## Opt-in features

Each switch is in the app, **off by default**, turned on only by the phone's
user. Details: [PROTOCOL.md](PROTOCOL.md) sections 11 and 12.

| Switch | What the computer gets | Also needs |
|---|---|---|
| `screen` | the screen as H.264 (MediaCodec) or JPEG, up to 60 pictures a second; the app in front (`window.foreground`) | Android's capture dialog before every stream |
| `control` | taps, long presses, swipes, global actions (back, home, recents ...), text into the focused field | the accessibility service, enabled by the user in Settings |
| `clipboard` | setting the clipboard (`clipboard.set`) | - |
| `clipboard_read` | reading the clipboard (`clipboard.get`); sensitive clips are never sent | - |
| `share` | sharing files into apps (the computer shares through the shell) | - |
| `notifications` | the notifications of the messenger apps the user ticks (WhatsApp, Signal, Telegram, Threema, Element, the SMS apps); open and quick reply | notification access; `control` for open and reply |
| `chat_copy` | "Keep a copy of new chat messages": Google Messages' and Samsung Messages' chat notifications (RCS among them) kept, encrypted, for `chats.list` | notification access |
| `keep_awake` | the screen kept on while a computer session asks for it | - |

- **Typing into messengers** goes only into the field and chat where it began
  (`input.focus` token; `focus_changed` otherwise).
- **FLAG_SECURE windows** stay black; nothing works around that.
- **The shell can open the app at a switch** (`ShellStartActivity --es
  show_optin <switch>`), marked for the user to tap; that changes nothing.
