package io.github.c0decave.axross.companion;

import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.util.DisplayMetrics;
import android.view.Display;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import io.github.c0decave.axross.companion.protocol.ErrorCode;
import io.github.c0decave.axross.companion.protocol.Json;
import io.github.c0decave.axross.companion.protocol.MessageOrder;
import io.github.c0decave.axross.companion.protocol.Protocol;
import io.github.c0decave.axross.companion.protocol.Remote;
import io.github.c0decave.axross.companion.protocol.RequestException;
import io.github.c0decave.axross.companion.protocol.Requests;
import io.github.c0decave.axross.companion.protocol.SendTracker;
import io.github.c0decave.axross.companion.protocol.Session;
import io.github.c0decave.axross.companion.protocol.Thumbs;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;

/**
 * The phone's side of the protocol: what each request does once
 * {@link Requests#parse} has checked it (docs/PROTOCOL.md, section 7).
 */
final class Backend implements Session.Handler {
    private final CompanionService service;
    private final Contacts contacts;
    private final Calls calls;
    private final SmsStore store;
    private final Sender sender;
    private final Watcher watcher;
    private final Exporter exporter;
    private final Restore restore;
    /** Revision 3: each session's input rate limit. */
    private final ConcurrentHashMap<Long, Remote.InputLimiter> inputLimits = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Remote.InputLimiter> clipboardLimits = new ConcurrentHashMap<>();

    Backend(CompanionService service) {
        this.service = service;
        this.contacts = new Contacts(service);
        this.calls = new Calls(service);
        this.store = new SmsStore(service, contacts);
        this.sender = new Sender(service);
        this.watcher = new Watcher(service, this);
        this.exporter = new Exporter(service, store);
        this.restore = new Restore(service, this);
    }

    void start() {
        watcher.start();
    }

    void stop() {
        watcher.stop();
    }

    SmsStore store() {
        return store;
    }

    Sender sender() {
        return sender;
    }

    Restore restore() {
        return restore;
    }

    ScheduledExecutorService timers() {
        return service.timers();
    }

    /** Whether a session (by its number) is still open. */
    boolean sessionOpen(long number) {
        for (Session s : service.sessions()) {
            if (s.number == number) {
                return true;
            }
        }
        return false;
    }

    /** An event for one session (by its number), if it is still there. */
    void toSession(long number, String event, Map<String, Object> data) {
        for (Session s : service.sessions()) {
            if (s.number == number) {
                s.event(event, data);
                return;
            }
        }
    }

    /** An event for every authenticated session, subscribed or not. */
    void toAll(String event, Map<String, Object> data) {
        for (Session s : service.sessions()) {
            if (s.authenticated()) {
                s.event(event, data);
            }
        }
    }

    /** The sealed adb relay (revision 6, section 14). */
    @Override
    public io.github.c0decave.axross.companion.relay.RelayHub relay() {
        RelayGlue r = service.relay();
        return r == null ? null : r.hub();
    }

    /** ping's answer carries the switches (buddy review 3, N3-M1). */
    @Override
    public Map<String, Object> pingState(Session session) {
        return Json.obj("optins", OptIns.state(service));
    }

    /** An event for every session subscribed to it. */
    void broadcast(String event, Map<String, Object> data) {
        for (Session s : service.sessions()) {
            if (s.authenticated() && s.subscribedTo(event)) {
                s.event(event, data);
            }
        }
    }

    /** An authenticated session is subscribed to the event (as broadcast sends it: review CM-L1). */
    boolean anySubscribed(String event) {
        List<boolean[]> sessions = new ArrayList<>();
        for (Session s : service.sessions()) {
            sessions.add(new boolean[] {s.authenticated(), s.subscribedTo(event)});
        }
        return io.github.c0decave.axross.companion.protocol.Messenger.anyListening(sessions);
    }

    @Override
    public Map<String, Object> hello(Session session, Requests.Hello hello) {
        L.i("session " + session.number + ": hello from a client");
        return Json.obj(
                "revision", (long) Protocol.REVISION,
                "app", Protocol.APP,
                "app_version", BuildConfig.VERSION_NAME,
                "app_version_code", (long) BuildConfig.VERSION_CODE,
                "package", service.getPackageName(),
                "android", Json.obj("sdk_int", (long) Build.VERSION.SDK_INT, "release", Build.VERSION.RELEASE,
                        "manufacturer", Build.MANUFACTURER, "model", Build.MODEL),
                "capabilities", new ArrayList<Object>(Protocol.CAPABILITIES),
                "limits", Protocol.limits(),
                "default_sms_app", Perms.isDefaultSmsApp(service),
                "permissions", Perms.state(service),
                "sends", Protocol.sends(Sends.get(service).store),
                "optins", OptIns.state(service),
                "accessibility", Json.obj("enabled", ControlService.get() != null),
                "display", display());
    }

    /** The default display's size (in its current rotation), density, rotation. */
    /** The default display's size now (its rotation); {0, 0} when unknown. */
    private int[] displaySize() {
        DisplayManager dm = service.getSystemService(DisplayManager.class);
        Display d = dm == null ? null : dm.getDisplay(Display.DEFAULT_DISPLAY);
        if (d == null) {
            return new int[] {0, 0};
        }
        Point size = new Point();
        d.getRealSize(size);
        return new int[] {size.x, size.y};
    }

    private Map<String, Object> display() {
        DisplayManager dm = service.getSystemService(DisplayManager.class);
        Display d = dm == null ? null : dm.getDisplay(Display.DEFAULT_DISPLAY);
        if (d == null) {
            return Json.obj();
        }
        Point size = new Point();
        d.getRealSize(size);
        DisplayMetrics m = new DisplayMetrics();
        d.getRealMetrics(m);
        return Json.obj("width", (long) size.x, "height", (long) size.y, "density", (long) m.densityDpi,
                "rotation", (long) (d.getRotation() * 90));
    }

    /** sms.send's client_ref is "checking" from the moment the request is read. */
    @Override
    public void arrived(Session session, Session.Call call) {
        if ("sms.send".equals(call.method)) {
            sender.arrived(call, (Requests.SmsSend) call.value);
        }
    }

    /** The notification names the client once it has proved itself. */
    @Override
    public void authenticated(Session session) {
        timers().execute(service::updateNotification);
    }

    @Override
    public void closed(Session session) {
        ScreenService.sessionClosed(session);
        inputLimits.remove(session.number);
        keepAwake(session, false);
        clipboardLimits.remove(session.number);
        exporter.closed(session);
        // (buddy 0.2.0 reviews F2/M3: a restore ends with its session - the
        // default SMS app asked back, a question still shown withdrawn)
        restore.closed(session);
        service.sessionClosed(session);
        // (review CM-L1, 012-privacy I2) what was mirrored for a computer is
        // not kept for the next one: the last listening session gone, the
        // mirror forgets (sessionClosed removed this one first)
        if (!anySubscribed("notification.posted")) {
            MessengerListener.forgetAll();
        }
    }

    @Override
    public void handle(Session session, Session.Call call) throws Exception {
        Object v = call.value;
        switch (call.method) {
            case "status":
                call.ok(Json.obj("default_sms_app", Perms.isDefaultSmsApp(service),
                        "default_sms_package", Perms.defaultSmsPackage(service),
                        "permissions", Perms.state(service),
                        "subscribed", session.subscriptions(),
                        "sessions", (long) service.sessions().size(),
                        "sends", Protocol.sends(Sends.get(service).store),
                        "optins", OptIns.state(service),
                        "accessibility", Json.obj("enabled", ControlService.get() != null),
                        "display", display()));
                return;
            case "subscriptions.list":
                call.ok(subscriptions());
                return;
            case "telephony.info":
                // revision 5: the radio's state, READ_PHONE_STATE only
                call.ok(Radio.info(service));
                return;
            case "messages.stats":
                // revision 5: what the phone has and what the companion may
                // read of it - counts only
                Perms.require(service, "READ_SMS");
                call.ok(store.stats(statsContext()));
                return;
            case "chats.list": {
                // revision 5: the kept copy of the SMS apps' chats (RCS)
                requireChatCopy();
                Requests.ChatsList p = (Requests.ChatsList) v;
                Map<String, Object> page = ChatCopy.page(service, p.limit, p.before);
                page.put("listening", MessengerListener.connected());
                call.ok(page);
                return;
            }
            case "chats.clear":
                requireChatCopy();
                ChatCopy.clear(service);
                call.ok(Json.obj());
                return;
            case "contacts.list": {
                Requests.Page p = (Requests.Page) v;
                call.ok(contacts.list(p.offset, p.limit));
                return;
            }
            case "calls.list": {
                Requests.Page p = (Requests.Page) v;
                call.ok(calls.list(p.offset, p.limit));
                return;
            }
            case "contacts.photo": {
                Requests.ContactPhoto p = (Requests.ContactPhoto) v;
                SmsStore.PartData photo = contacts.photo(p.contactId, p.full);
                call.okWithBlob(photo.data, photo.mime, "photo", Json.obj("contact_id", p.contactId));
                return;
            }
            case "threads.list": {
                Perms.require(service, "READ_SMS");
                Requests.Page p = (Requests.Page) v;
                call.ok(store.threads(p.offset, p.limit));
                return;
            }
            case "messages.list": {
                Perms.require(service, "READ_SMS");
                Requests.MessagesList m = (Requests.MessagesList) v;
                call.ok(page(store.messages(m.threadId, m.limit, m.before)));
                return;
            }
            case "messages.search": {
                Perms.require(service, "READ_SMS");
                call.ok(page(store.search((Requests.Search) v)));
                return;
            }
            case "message.get": {
                Perms.require(service, "READ_SMS");
                Requests.Target t = (Requests.Target) v;
                call.ok(Json.obj("message", store.get(t.kind, t.id)));
                return;
            }
            case "message.mark_read":
                Perms.require(service, "READ_SMS");
                call.ok(Json.obj("updated", (long) store.markRead((Requests.Target) v)));
                return;
            case "message.delete":
                Perms.require(service, "READ_SMS");
                call.ok(Json.obj("deleted", (long) store.delete((Requests.Target) v)));
                return;
            case "sms.send":
                sender.send(call, (Requests.SmsSend) v);
                return;
            case "sms.status": {
                Requests.SendQuery q = (Requests.SendQuery) v;
                SendTracker tracker = Sends.get(service).tracker;
                // (by client_ref, not_found carries the store and dropped_through)
                Map<String, Object> st = q.clientRef != null ? tracker.statusByRef(q.clientRef) : tracker.status(q.sendId);
                if (st == null) {
                    throw new RequestException(ErrorCode.NOT_FOUND, "no such send (never accepted, or older than keep_ms)");
                }
                call.ok(st);
                return;
            }
            case "mms.parts": {
                Perms.require(service, "READ_SMS");
                long id = (Long) v;
                store.get(Requests.KIND_MMS, id);
                call.ok(Json.obj("message_id", id, "parts", new ArrayList<Object>(store.parts(id))));
                return;
            }
            case "mms.part_data": {
                Perms.require(service, "READ_SMS");
                long id = (Long) v;
                SmsStore.PartData d = store.partData(id);
                call.okWithBlob(d.data, d.mime, "data", Json.obj("part_id", id));
                return;
            }
            case "mms.thumbnail": {
                // (revision 5, companion 0.3.1) the part decoded on the
                // phone, sampled down, scaled to the longest side asked
                // for and sent as a JPEG - never larger than the part
                Perms.require(service, "READ_SMS");
                Requests.Thumbnail t = (Requests.Thumbnail) v;
                SmsStore.PartData d = store.partData(t.partId);
                if (!Thumbs.picture(d.mime)) {
                    throw new RequestException(ErrorCode.UNAVAILABLE, "the part is not a picture");
                }
                if (d.data.length > Thumbs.MAX_SOURCE_BYTES) {
                    throw new RequestException(ErrorCode.TOO_LARGE, "the picture is too large to make small here");
                }
                Thumb th = Thumb.make(d.data, t.maxSide);
                call.okWithBlob(th.jpeg, "image/jpeg", "data",
                        Json.obj("part_id", t.partId, "width", (long) th.width, "height", (long) th.height));
                return;
            }
            case "thread.open": {
                // (revision 5, companion 0.3.1) only through the
                // accessibility service, which Android lets start an
                // activity from the background; the SMS app shows it. It
                // acts as the phone's user: remote control on, READ_SMS,
                // the input rate limit (confirmation review L5)
                long threadId = (Long) v;
                ControlService cs = ControlService.get();
                io.github.c0decave.axross.companion.protocol.ThreadOpen.check(
                        OptIns.on(service, io.github.c0decave.axross.companion.protocol.ThreadOpen.OPT_IN),
                        Perms.has(service, "READ_SMS"), cs != null,
                        () -> inputLimits.computeIfAbsent(session.number,
                                n -> new Remote.InputLimiter(android.os.SystemClock::elapsedRealtime)).tryAcquire());
                try {
                    cs.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse(Thumbs.conversationUri(threadId)))
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (android.content.ActivityNotFoundException e) {
                    throw new RequestException(ErrorCode.UNAVAILABLE, "no app on the phone opens a conversation");
                } catch (SecurityException e) {
                    throw new RequestException(ErrorCode.UNAVAILABLE, "Android did not let the conversation open");
                }
                call.ok(Json.obj("thread_id", threadId));
                return;
            }
            case "backup.export":
                exporter.export(call, (Requests.Export) v);
                return;
            case "backup.cancel":
                exporter.cancel(call, (Long) v);
                return;
            case "backup.ack":
                exporter.ack(call, (Requests.Ack) v);
                return;
            case "backup.restore.begin":
                restore.begin(call, (Requests.RestoreBegin) v);
                return;
            case "backup.restore.chunk":
                restore.chunk(call, (Requests.RestoreChunk) v);
                return;
            case "backup.restore.end":
                restore.end(call, (Long) v);
                return;
            default:
                // revision 4 first (input.focus would be revision 3's input.*)
                if (io.github.c0decave.axross.companion.protocol.Messenger.handles(call.method)) {
                    messenger(session, call);
                    return;
                }
                if (Remote.handles(call.method)) {
                    remote(session, call);
                    return;
                }
                throw new RequestException(ErrorCode.UNKNOWN_METHOD, "no such method");
        }
    }

    private void requireChatCopy() throws RequestException {
        if (!OptIns.on(service, OptIns.CHAT_COPY)) {
            throw new RequestException(ErrorCode.OPT_IN_REQUIRED, "this is switched off on the phone",
                    Json.obj("optin", OptIns.CHAT_COPY));
        }
    }

    /**
     * messages.stats' facts about the phone (counts and flags only): why
     * the provider may give the companion less than the phone has
     * (docs/PROTOCOL.md, messages.stats).
     */
    private Map<String, Object> statsContext() {
        boolean isDefault = Perms.isDefaultSmsApp(service);
        Object managed = null;
        Object profiles = null;
        android.os.UserManager um = service.getSystemService(android.os.UserManager.class);
        if (um != null) {
            try {
                if (Build.VERSION.SDK_INT >= 30) {
                    managed = um.isManagedProfile();
                }
                profiles = (long) um.getUserProfiles().size();
            } catch (RuntimeException e) {
                L.w("the profiles could not be read", e);
            }
        }
        return Json.obj(
                "android", Json.obj("sdk_int", (long) Build.VERSION.SDK_INT, "release", Build.VERSION.RELEASE),
                "default_sms_app", isDefault,
                "default_sms_package", Perms.defaultSmsPackage(service),
                // (ProviderUtil.isAccessRestricted: since Android 6 the
                // provider gives an app that is not the default SMS app only
                // sent and received SMS, and sent and received, downloaded MMS)
                "restricted", !isDefault && Build.VERSION.SDK_INT >= 23,
                // (ProviderUtil.getSelectionBySubIds, Android 14: rows of SIMs
                // not associated with this user are left out for every app)
                "sub_filter", Build.VERSION.SDK_INT >= 34,
                "profile", Json.obj("managed", managed, "profiles", profiles),
                "read_sms_op", readSmsOp(),
                "chat_copy", Json.obj("on", OptIns.on(service, OptIns.CHAT_COPY), "kept", ChatCopy.kept(service),
                        "listening", MessengerListener.connected()));
    }

    /** The READ_SMS app-op's mode ("ignore": Android answers with empty lists, no error). */
    private String readSmsOp() {
        try {
            android.app.AppOpsManager ops = service.getSystemService(android.app.AppOpsManager.class);
            if (ops == null) {
                return "unknown";
            }
            int uid = android.os.Process.myUid();
            int mode = Build.VERSION.SDK_INT >= 29
                    ? ops.unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_READ_SMS, uid, service.getPackageName())
                    : ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_READ_SMS, uid, service.getPackageName());
            switch (mode) {
                case android.app.AppOpsManager.MODE_ALLOWED:
                    return "allow";
                case android.app.AppOpsManager.MODE_IGNORED:
                    return "ignore";
                case android.app.AppOpsManager.MODE_ERRORED:
                    return "deny";
                case android.app.AppOpsManager.MODE_DEFAULT:
                    return "default";
                default:
                    return "other";
            }
        } catch (RuntimeException e) {
            return "unknown";
        }
    }

    private static Map<String, Object> page(MessageOrder.Page p) {
        return Json.obj("messages", new ArrayList<Object>(p.messages), "next", p.next == null ? null : p.next.toJson());
    }

    /**
     * Revision 4 (docs/PROTOCOL.md, section 12): messenger apps - the
     * focused field, the app in front, reading the clipboard, the
     * notification mirror - each behind its switch on the phone.
     */
    private void messenger(Session session, Session.Call call) throws Exception {
        String optin = io.github.c0decave.axross.companion.protocol.Messenger.optIn(call.method);
        if (!OptIns.on(service, optin)) {
            throw new RequestException(ErrorCode.OPT_IN_REQUIRED, "this is switched off on the phone",
                    Json.obj("optin", optin));
        }
        // acting as the phone's user (a reply, opening a chat) needs remote
        // control too: seeing notifications is not doing (review 4, N4-M2)
        String also = io.github.c0decave.axross.companion.protocol.Messenger.alsoNeeds(call.method);
        if (also != null && !OptIns.on(service, also)) {
            throw new RequestException(ErrorCode.OPT_IN_REQUIRED, "remote control is off on the phone",
                    Json.obj("optin", also));
        }
        switch (call.method) {
            case "input.enter": {
                ControlService control = ControlService.get();
                if (control == null) {
                    throw new RequestException(ErrorCode.SERVICE_DISABLED, "the accessibility service is not enabled",
                            Json.obj("service", "accessibility"));
                }
                control.enter(((io.github.c0decave.axross.companion.protocol.Messenger.Enter) call.value).field);
                call.ok(Json.obj());
                return;
            }
            case "input.key": {
                ControlService control = ControlService.get();
                if (control == null) {
                    throw new RequestException(ErrorCode.SERVICE_DISABLED, "the accessibility service is not enabled",
                            Json.obj("service", "accessibility"));
                }
                io.github.c0decave.axross.companion.protocol.Messenger.EditKey k =
                        (io.github.c0decave.axross.companion.protocol.Messenger.EditKey) call.value;
                control.key(k.field, k.key, k.count);
                call.ok(Json.obj());
                return;
            }
            case "input.check": {
                ControlService control = ControlService.get();
                if (control == null) {
                    throw new RequestException(ErrorCode.SERVICE_DISABLED, "the accessibility service is not enabled",
                            Json.obj("service", "accessibility"));
                }
                control.check(((io.github.c0decave.axross.companion.protocol.Messenger.Enter) call.value).field);
                call.ok(Json.obj());
                return;
            }
            case "clipboard.clear":
                clearClipboard();
                ClipImageProvider.forget(service);
                call.ok(Json.obj());
                return;
            case "screen.keep_awake":
                keepAwake(session,
                        ((io.github.c0decave.axross.companion.protocol.Messenger.Awake) call.value).on);
                call.ok(Json.obj());
                return;
            case "input.focus":
            case "window.foreground": {
                ControlService control = ControlService.get();
                if (control == null) {
                    throw new RequestException(ErrorCode.SERVICE_DISABLED, "the accessibility service is not enabled",
                            Json.obj("service", "accessibility"));
                }
                if ("input.focus".equals(call.method)) {
                    call.ok(control.focus());
                } else {
                    call.ok(Json.obj("package", control.foreground()));
                }
                return;
            }
            case "clipboard.set_image": {
                clipboardBudget(session);
                io.github.c0decave.axross.companion.protocol.Messenger.ClipSet set =
                        (io.github.c0decave.axross.companion.protocol.Messenger.ClipSet) call.value;
                byte[][] parts = new byte[set.blobs.length][];
                for (int i = 0; i < parts.length; i++) {
                    parts[i] = session.takeBlob(set.blobs[i], set.sizes[i]);
                }
                byte[] picture = io.github.c0decave.axross.companion.protocol.ClipImage.join(parts, set.mime);
                android.net.Uri uri = ClipImageProvider.put(service, picture, set.mime);
                setClip(android.content.ClipData.newUri(service.getContentResolver(), "axross", uri), false);
                call.ok(Json.obj());
                return;
            }
            case "clipboard.get": {
                int max = ((io.github.c0decave.axross.companion.protocol.Messenger.ClipGet) call.value).maxImage;
                ClipboardRead.Clip c = ClipboardRead.await(5_000,
                        max < 0 ? io.github.c0decave.axross.companion.protocol.Messenger.MAX_CLIP_IMAGE : max);
                Notes.clipboardRead(service);
                if (c != null && c.sensitive) {
                    // (marked sensitive on the phone - a password manager's
                    // copy: never sent - review 4, N4-L2)
                    call.ok(Json.obj("kind", "sensitive"));
                } else if (c != null && c.tooLarge && max >= 0) {
                    call.ok(Json.obj("kind", "too_large", "what", "image"));
                } else if (c == null || (c.text == null && c.image == null)) {
                    call.ok(Json.obj("kind", "none"));
                } else if (c.image != null) {
                    call.okWithBlob(c.image, c.mime, "image", Json.obj("kind", "image"));
                } else {
                    call.ok(c.truncated ? Json.obj("kind", "text", "text", c.text, "truncated", true)
                            : Json.obj("kind", "text", "text", c.text));
                }
                return;
            }
            case "notifications.list":
                call.ok(MessengerListener.list());
                return;
            case "notification.open":
                MessengerListener.open(((io.github.c0decave.axross.companion.protocol.Messenger.Key) call.value).key);
                call.ok(Json.obj());
                return;
            case "notification.reply": {
                io.github.c0decave.axross.companion.protocol.Messenger.Reply r =
                        (io.github.c0decave.axross.companion.protocol.Messenger.Reply) call.value;
                MessengerListener.reply(r.key, r.text);
                call.ok(Json.obj());
                return;
            }
            default:
                throw new RequestException(ErrorCode.UNKNOWN_METHOD, "no such method");
        }
    }

    /** The sessions' screen wake locks (review 4: released with the session). */
    private final ConcurrentHashMap<Long, android.os.PowerManager.WakeLock> awake = new ConcurrentHashMap<>();

    /**
     * screen.keep_awake: the screen stays on while this session lives and
     * asks for it - released when it asks so, or when it ends (an unplug, a
     * crash of the computer's program: the companion is the watchdog), at
     * the latest after 10 minutes without a renewal.
     */
    @SuppressWarnings("deprecation")
    private void keepAwake(Session session, boolean on) {
        android.os.PowerManager.WakeLock old = awake.remove(session.number);
        if (old != null && old.isHeld()) {
            old.release();
        }
        if (!on) {
            return;
        }
        android.os.PowerManager pm = service.getSystemService(android.os.PowerManager.class);
        if (pm == null) {
            return;
        }
        android.os.PowerManager.WakeLock w = pm.newWakeLock(
                android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "axross-companion:keep-awake");
        w.setReferenceCounted(false);
        w.acquire(10 * 60 * 1000L);
        awake.put(session.number, w);
    }

    /** The keep-awake switch went off: every session's wake lock goes. */
    void releaseAwake() {
        for (android.os.PowerManager.WakeLock w : awake.values()) {
            if (w.isHeld()) {
                w.release();
            }
        }
        awake.clear();
    }

    /** clipboard.clear: what was put there for a paste is gone again. */
    private void clearClipboard() {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            try {
                android.content.ClipboardManager cm = service.getSystemService(android.content.ClipboardManager.class);
                if (cm == null) {
                    return;
                }
                if (Build.VERSION.SDK_INT >= 28) {
                    cm.clearPrimaryClip();
                } else {
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("", ""));
                }
            } catch (RuntimeException e) {
                L.w("the clipboard could not be cleared", e);
            }
        });
    }

    /**
     * Revision 3 (docs/PROTOCOL.md, section 11): the screen stream and
     * input, each behind its switch on the phone.
     */
    private void remote(Session session, Session.Call call) throws Exception {
        String method = call.method;
        String optin = Remote.optIn(method);
        if (!OptIns.on(service, optin)) {
            throw new RequestException(ErrorCode.OPT_IN_REQUIRED, "this is switched off on the phone",
                    Json.obj("optin", optin));
        }
        switch (method) {
            case "screen.prepare":
                call.ok(Json.obj("consent", ScreenService.ready() ? "granted" : "needed"));
                return;
            case "screen.start":
                call.ok(Json.obj("stream", ScreenService.start(service, session, (Remote.ScreenStart) call.value)));
                return;
            case "screen.stop":
                if (!ScreenService.stopStreamOf(session, "client")) {
                    throw new RequestException(ErrorCode.BUSY, "the stream running is another session's");
                }
                call.ok(Json.obj());
                return;
            case "screen.keyframe":
                ScreenService.keyFrame();
                call.ok(Json.obj());
                return;
            default:
                break;
        }
        if ("clipboard.set".equals(method)) {
            clipboardBudget(session);
            Remote.TextInput text = (Remote.TextInput) call.value;
            setClip(android.content.ClipData.newPlainText("axross", text.text), text.sensitive);
            ClipImageProvider.forget(service);
            call.ok(Json.obj());
            return;
        }
        ControlService control = ControlService.get();
        if (control == null) {
            throw new RequestException(ErrorCode.SERVICE_DISABLED, "the accessibility service is not enabled",
                    Json.obj("service", "accessibility"));
        }
        long wait = inputLimits.computeIfAbsent(session.number,
                n -> new Remote.InputLimiter(android.os.SystemClock::elapsedRealtime)).tryAcquire();
        if (wait > 0) {
            throw new RequestException(ErrorCode.RATE_LIMITED, "too many input requests",
                    Json.obj("retry_after_ms", wait));
        }
        switch (method) {
            case "input.tap":
            case "input.long_press":
            case "input.swipe": {
                // points inside the display as it is now (its rotation)
                Remote.Gesture g = (Remote.Gesture) call.value;
                int[] wh = displaySize();
                Remote.checkInside(g, wh[0], wh[1]);
                control.gesture(g);
                break;
            }
            case "input.global":
                control.global(((Remote.Global) call.value).action);
                break;
            case "input.text":
                control.text((Remote.TextInput) call.value);
                break;
            default:
                throw new RequestException(ErrorCode.UNKNOWN_METHOD, "no such method");
        }
        call.ok(Json.obj());
    }

    /** Setting the clipboard is rate-limited as input, on a budget of its own. */
    private void clipboardBudget(Session session) throws RequestException {
        long wait = clipboardLimits.computeIfAbsent(session.number,
                n -> new Remote.InputLimiter(android.os.SystemClock::elapsedRealtime, Remote.CLIPBOARD_PER_SECOND))
                .tryAcquire();
        if (wait > 0) {
            throw new RequestException(ErrorCode.RATE_LIMITED, "too many clipboard requests",
                    Json.obj("retry_after_ms", wait));
        }
    }

    /**
     * The phone's clipboard, from the computer (revision 3, the "clipboard"
     * switch). Marked sensitive so Android's own preview does not show it;
     * set on the main thread, answered once it is set.
     */
    private void setClip(android.content.ClipData clip, boolean sensitive) throws Exception {
        // one state, changed only by compare-and-set (buddy review 3, C6):
        // the main thread claims it before setting, the waiter gives up
        // only while nothing was claimed - so "could not be set" is never
        // said of a clip that is set after all
        final int waiting = 0;
        final int setting = 1;
        final int givenUp = 2;
        final int set = 3;
        final int failed = 4;
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger state = new java.util.concurrent.atomic.AtomicInteger(waiting);
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            if (!state.compareAndSet(waiting, setting)) {
                done.countDown();
                return;
            }
            boolean ok = false;
            try {
                android.content.ClipboardManager cm = service.getSystemService(android.content.ClipboardManager.class);
                if (sensitive && Build.VERSION.SDK_INT >= 33) {
                    android.os.PersistableBundle extras = new android.os.PersistableBundle();
                    extras.putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true);
                    clip.getDescription().setExtras(extras);
                }
                cm.setPrimaryClip(clip);
                ok = true;
            } catch (RuntimeException e) {
                L.w("the clipboard could not be set", e);
            } finally {
                state.set(ok ? set : failed);
                done.countDown();
            }
        });
        if (!done.await(2, java.util.concurrent.TimeUnit.SECONDS)
                && !state.compareAndSet(waiting, givenUp)) {
            // (the main thread took it just now: its answer is waited for)
            done.await(2, java.util.concurrent.TimeUnit.SECONDS);
        }
        switch (state.get()) {
            case set:
                return;
            case setting:
                throw new RequestException(ErrorCode.INTERNAL, "the clipboard did not answer: it may be set");
            default:
                throw new RequestException(ErrorCode.INTERNAL, "the clipboard could not be set");
        }
    }

    private Map<String, Object> subscriptions() throws RequestException {
        Perms.require(service, "READ_PHONE_STATE");
        SubscriptionManager sm = service.getSystemService(SubscriptionManager.class);
        List<Object> out = new ArrayList<>();
        int defaultSms = SubscriptionManager.getDefaultSmsSubscriptionId();
        if (sm != null) {
            List<SubscriptionInfo> list;
            try {
                list = sm.getActiveSubscriptionInfoList();
            } catch (SecurityException e) {
                throw RequestException.permission("READ_PHONE_STATE");
            }
            if (list != null) {
                for (SubscriptionInfo i : list) {
                    out.add(Json.obj(
                            "sub_id", (long) i.getSubscriptionId(),
                            "slot_index", (long) i.getSimSlotIndex(),
                            "display_name", i.getDisplayName() == null ? null : i.getDisplayName().toString(),
                            "carrier_name", i.getCarrierName() == null ? null : i.getCarrierName().toString(),
                            "country_iso", i.getCountryIso(),
                            "is_default_sms", i.getSubscriptionId() == defaultSms));
                }
            }
        }
        return Json.obj("subscriptions", out, "default_sms_sub_id", (long) (defaultSms < 0 ? -1 : defaultSms));
    }
}
