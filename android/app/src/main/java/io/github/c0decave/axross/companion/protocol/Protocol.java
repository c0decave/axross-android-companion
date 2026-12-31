package io.github.c0decave.axross.companion.protocol;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** The constants of docs/PROTOCOL.md. */
public final class Protocol {
    public static final int VERSION = 2;
    /**
     * Additions within the version that old clients can ignore: 1 (companion
     * 0.1.2) - hello's "revision" and "sends", the send store across runs,
     * "pending" in sms.status, client_ref in the sms.* events, backup.ack;
     * 2 (companion 0.1.3) - "next_id" and "dropped_through" in hello's and
     * status's "sends" and in sms.status's not_found, the capability
     * sms.dropped; 3 (companion 0.2.0) - the screen stream (MEDIA frames,
     * screen.*), input through the accessibility service (input.*), hello's
     * "optins", "accessibility" and "display", and the capabilities screen,
     * screen.jpeg, screen.h264, input and clipboard.set; 4 (companion
     * 0.2.0) - for messenger apps: input.focus and input.text's "field",
     * clipboard.get, window.foreground, the notification mirror
     * (notifications.list, notification.open, notification.reply and the
     * events notification.posted / notification.removed), the switches
     * clipboard_read, share and notifications, and their capabilities; 5
     * (companion 0.3.0) - telephony.info, the radio's state per SIM
     * (READ_PHONE_STATE only: no cell identities), and its capability;
     * messages.stats (counts of the message store and of what the provider
     * keeps from the companion), threads of orphaned messages in
     * threads.list, MMS "m_type"; the switch chat_copy with chats.list and
     * chats.clear, and the capabilities messages.stats and chats;
     * within revision 5 (companion 0.3.1) - mms.thumbnail (an MMS picture
     * made small on the phone) and thread.open (the conversation opened in
     * the default SMS app, through the accessibility service), each with
     * its capability: a client checks them, a companion 0.3.0 has neither.
     */
    public static final int REVISION = 5;
    public static final List<Long> SUPPORTED = Collections.singletonList(2L);

    /** The abstract socket's name (localabstract:axross-companion). */
    public static final String SOCKET_NAME = "axross-companion";
    public static final String APP = "axross-android-companion";

    /** The uids that may connect: root and shell (adbd). */
    public static final int UID_ROOT = 0;
    public static final int UID_SHELL = 2000;

    public static final int MAX_SESSIONS = 4;
    public static final int MAX_IN_FLIGHT = 8;
    public static final int MAX_REQUEST_JSON = 4 * 1024 * 1024;
    public static final int MAX_BLOB_IN = 8 * 1024 * 1024;
    public static final int MAX_BLOBS_PENDING = 32 * 1024 * 1024;
    public static final int MAX_BLOB_OUT = 64 * 1024 * 1024;
    public static final int MAX_PAGE = 500;
    public static final int SENDS_PER_MINUTE = 20;
    public static final int SENDS_PER_HOUR = 100;
    /** From the connection to a successful auth (hello and auth). */
    public static final long HANDSHAKE_TIMEOUT_MS = 10_000;
    public static final long SLOW_READER_MS = 60_000;

    /** What this version implements (mms.send is not in it). */
    public static final List<String> CAPABILITIES = Collections.unmodifiableList(Arrays.asList(
            "contacts", "contacts.photo", "threads", "messages", "messages.search",
            "message.mark_read", "message.delete", "sms.send", "sms.status", "mms.parts",
            "mms.part_data", "subscribe", "subscriptions", "backup.export", "backup.restore",
            "sms.refs", "backup.ack", "sms.dropped",
            // revision 3: each needs its switch on the phone (hello's "optins")
            "screen", "screen.jpeg", "screen.h264", "input", "clipboard.set",
            // input's "not_after_ms" is checked (buddy chaos BUG-15)
            "input.expiry",
            // revision 4: messenger apps, each behind its switch
            "input.focus", "clipboard.get", "window.foreground", "share", "notifications",
            // (buddy review 4: Enter in the bound field, clearing the
            // clipboard, keeping the screen on for a session)
            "input.enter", "clipboard.clear", "keep_awake", "input.check",
            // (buddy review 6: an editing key made here, after the check)
            "input.key",
            // (the shell may open the app at a switch for the user to tap:
            // ShellStartActivity's show_optin - it only shows, never sets)
            "optins.show",
            // revision 5: the radio's state (READ_PHONE_STATE, no switch)
            "telephony.info",
            // revision 5: what the message store has and what of it can be
            // read (counts only); the kept copy of the SMS apps' chats
            "messages.stats", "chats",
            // revision 5: the call log, read only - needs READ_CALL_LOG
            "calls.list",
            // revision 5, companion 0.3.1: an MMS picture made small; a
            // conversation opened on the phone's screen
            "mms.thumbnail", "thread.open",
            // the Clipboard page: a picture set on the phone, a larger one
            // read, a set text not marked sensitive (clipboard.set_image,
            // max_image, sensitive)
            "clipboard.image"));

    /**
     * The phone-side switches of revision 3, all off until the phone's user
     * turns them on in the app (no request, intent or extra can).
     */
    public static final List<String> OPTINS = Collections.unmodifiableList(Arrays.asList(
            "screen", "control", "clipboard",
            // revision 4: reading the clipboard, sharing files into apps,
            // mirroring messenger notifications
            "clipboard_read", "share", "notifications",
            // review 4: the screen kept on while the computer controls it
            "keep_awake",
            // revision 5: the SMS apps' chat notifications kept (RCS), encrypted
            "chat_copy",
            // revision 6: the sealed adb relay (section 14); global like the others, and only the
            // phone's user can turn it on
            "relay"));

    /** The events a session can subscribe to. */
    public static final List<String> SUBSCRIBABLE = Collections.unmodifiableList(Arrays.asList(
            "message.received", "messages.changed",
            // revision 4: the notification mirror
            "notification.posted", "notification.removed"));

    /** The permissions hello and status report, by their short names. */
    public static final List<String> PERMISSIONS = Collections.unmodifiableList(Arrays.asList(
            "READ_SMS", "SEND_SMS", "RECEIVE_SMS", "READ_CONTACTS", "READ_PHONE_STATE",
            "POST_NOTIFICATIONS", "READ_CALL_LOG"));

    private Protocol() {
    }

    /**
     * hello's and status's "sends": the send store's id, how long a send is
     * kept, the id of the next accepted send and the highest id ever
     * dropped ({@link SendStore#describe}).
     */
    public static Map<String, Object> sends(SendStore store) {
        return store.describe();
    }

    public static Map<String, Object> limits() {
        return Json.obj(
                "max_frame", (long) Frame.MAX_LENGTH,
                "max_request_json", (long) MAX_REQUEST_JSON,
                "max_blob_in", (long) MAX_BLOB_IN,
                "max_blobs_pending", (long) MAX_BLOBS_PENDING,
                "max_blob_out", (long) MAX_BLOB_OUT,
                "max_in_flight", (long) MAX_IN_FLIGHT,
                "max_recipients", (long) Recipients.MAX_RECIPIENTS,
                "max_text_chars", (long) TextRules.MAX_TEXT_CHARS,
                "max_parts", (long) TextRules.MAX_PARTS,
                "sends_per_minute", (long) SENDS_PER_MINUTE,
                "sends_per_hour", (long) SENDS_PER_HOUR,
                "max_page", (long) MAX_PAGE);
    }
}
