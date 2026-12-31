package io.github.c0decave.axross.companion;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.net.Uri;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.ScrollView;
import android.widget.TextView;
import io.github.c0decave.axross.companion.protocol.Protocol;
import io.github.c0decave.axross.companion.protocol.ShowOptIn;

/**
 * The one screen: what the app is, the permissions and their state (with a
 * button to ask for the missing ones), whether it is the default SMS app,
 * whether the service listens. It is the launcher's, and so exported: any
 * app may start it. It therefore takes nothing from its intent - no token,
 * no "listen" (since 0.1.2); its button starts the service without a token.
 * The shell gives tokens to the service directly, or through
 * {@link ShellStartActivity}, which only the shell may start.
 *
 * <p>The shell may also ask, through ShellStartActivity ({@code --es
 * show_optin <switch>}), that a switch be shown: the screen then opens
 * scrolled to it, marked, with a line saying the computer asks for it. That
 * comes through {@link #SHOW}, this process's memory - still nothing from
 * the intent - and it only shows: the user's tap is what turns it on.
 */
public final class MainActivity extends Activity {
    private static final int REQUEST_PERMISSIONS = 1;

    /** The switch the shell asked to show (set by ShellStartActivity and ScreenCaptureActivity only). */
    static final ShowOptIn SHOW = new ShowOptIn();

    private TextView state;
    private TextView pairState;
    private Button forgetPair;
    private boolean forgetArmed;
    private Switch screenSwitch;
    private Switch controlSwitch;
    private Switch clipboardSwitch;
    private Switch clipboardReadSwitch;
    private Switch shareSwitch;
    private Switch notificationsSwitch;
    private Switch keepAwakeSwitch;
    private Switch relaySwitch;
    private TextView relayNotificationsOff;
    private Switch chatCopySwitch;
    private final java.util.Map<String, android.widget.CheckBox> mirrorBoxes = new java.util.LinkedHashMap<>();
    /** refresh() sets the switches: not a change by the user. */
    private boolean refreshing;
    /** Each switch by its name (the shell's show_optin scrolls to one). */
    private final java.util.Map<String, Switch> switches = new java.util.HashMap<>();
    private LinearLayout box;
    private ScrollView scroll;
    private int pad;
    /** The switch shown for the shell, and the line above it (null: none). */
    private Switch marked;
    private android.graphics.drawable.Drawable markedBackground;
    private TextView markNote;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pad = (int) (16 * getResources().getDisplayMetrics().density);
        box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText(R.string.app_name);
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);

        TextView about = new TextView(this);
        about.setText(R.string.about);
        about.setPadding(0, pad / 2, 0, pad);
        box.addView(about);

        state = new TextView(this);
        state.setTypeface(Typeface.MONOSPACE);
        state.setPadding(0, 0, 0, pad);
        box.addView(state);

        Button grant = new Button(this);
        grant.setText(R.string.grant);
        grant.setOnClickListener(v -> {
            String[] missing = Perms.missing(this);
            if (missing.length > 0) {
                requestPermissions(missing, REQUEST_PERMISSIONS);
            } else {
                refresh();
            }
        });
        box.addView(grant);

        Button settings = new Button(this);
        settings.setText(R.string.app_settings);
        settings.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null))));
        box.addView(settings);

        Button listen = new Button(this);
        listen.setText(R.string.listen);
        listen.setOnClickListener(v -> {
            startListening();
            state.postDelayed(this::refresh, 500);
        });
        box.addView(listen);

        // the computer's key this phone is paired with (revision 6): shown, and
        // forgotten here - the way out when the computer's key is lost
        pairState = new TextView(this);
        pairState.setPadding(0, pad, 0, pad / 4);
        box.addView(pairState);
        forgetPair = new Button(this);
        forgetPair.setText(R.string.pair_forget);
        // (taps through an overlay are ignored: tapjacking)
        forgetPair.setFilterTouchesWhenObscured(true);
        forgetPair.setOnClickListener(v -> {
            if (!forgetArmed) {
                // (a second tap confirms: forgetting is not undone)
                forgetArmed = true;
                forgetPair.setText(R.string.pair_forget_sure);
                forgetPair.postDelayed(() -> {
                    forgetArmed = false;
                    forgetPair.setText(R.string.pair_forget);
                }, 5000);
                return;
            }
            forgetArmed = false;
            SecureGlue.forget(this);
            forgetPair.setText(R.string.pair_forget);
            // (the adb relay switch went off with the pairing)
            refresh();
        });
        box.addView(forgetPair);
        showPairState();

        // revision 3: the screen and remote control, each a switch of its
        // own, off unless the user turns it on (nothing else can)
        TextView remoteTitle = new TextView(this);
        remoteTitle.setText(R.string.remote_title);
        remoteTitle.setTypeface(Typeface.DEFAULT_BOLD);
        remoteTitle.setPadding(0, pad, 0, pad / 4);
        box.addView(remoteTitle);
        TextView remoteAbout = new TextView(this);
        remoteAbout.setText(R.string.remote_about);
        box.addView(remoteAbout);
        screenSwitch = new Switch(this);
        screenSwitch.setText(R.string.optin_screen);
        screenSwitch.setPadding(0, pad / 2, 0, 0);
        // (taps through an overlay are ignored: tapjacking)
        screenSwitch.setFilterTouchesWhenObscured(true);
        screenSwitch.setOnCheckedChangeListener((b, on) -> {
            if (!refreshing) {
                OptIns.set(this, OptIns.SCREEN, on);
            }
        });
        box.addView(screenSwitch);
        controlSwitch = new Switch(this);
        controlSwitch.setText(R.string.optin_control);
        controlSwitch.setPadding(0, pad / 2, 0, 0);
        // (taps through an overlay are ignored: tapjacking)
        controlSwitch.setFilterTouchesWhenObscured(true);
        controlSwitch.setOnCheckedChangeListener((b, on) -> {
            if (!refreshing) {
                OptIns.set(this, OptIns.CONTROL, on);
            }
        });
        box.addView(controlSwitch);
        clipboardSwitch = new Switch(this);
        clipboardSwitch.setText(R.string.optin_clipboard);
        clipboardSwitch.setPadding(0, pad / 2, 0, 0);
        // (taps through an overlay are ignored: tapjacking)
        clipboardSwitch.setFilterTouchesWhenObscured(true);
        clipboardSwitch.setOnCheckedChangeListener((b, on) -> {
            if (!refreshing) {
                OptIns.set(this, OptIns.CLIPBOARD, on);
                if (!on) {
                    ClipImageProvider.forget(this);
                }
            }
        });
        box.addView(clipboardSwitch);
        TextView controlNote = new TextView(this);
        controlNote.setText(R.string.control_needs_service);
        controlNote.setPadding(0, pad / 4, 0, 0);
        box.addView(controlNote);
        Button accessibility = new Button(this);
        accessibility.setText(R.string.open_accessibility);
        accessibility.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (RuntimeException e) {
                L.w("the accessibility settings could not be opened", e);
            }
        });
        box.addView(accessibility);

        // revision 4: messenger apps - reading the clipboard, sharing files
        // into apps, mirroring notifications (only the apps ticked below)
        TextView messengerTitle = new TextView(this);
        messengerTitle.setText(R.string.messenger_title);
        messengerTitle.setTypeface(Typeface.DEFAULT_BOLD);
        messengerTitle.setPadding(0, pad, 0, pad / 4);
        box.addView(messengerTitle);
        clipboardReadSwitch = optInSwitch(R.string.optin_clipboard_read, OptIns.CLIPBOARD_READ, pad);
        box.addView(clipboardReadSwitch);
        shareSwitch = optInSwitch(R.string.optin_share, OptIns.SHARE, pad);
        box.addView(shareSwitch);
        notificationsSwitch = optInSwitch(R.string.optin_notifications, OptIns.NOTIFICATIONS, pad);
        box.addView(notificationsSwitch);
        keepAwakeSwitch = optInSwitch(R.string.optin_keep_awake, OptIns.KEEP_AWAKE, pad);
        box.addView(keepAwakeSwitch);
        TextView mirrorNote = new TextView(this);
        mirrorNote.setText(R.string.mirror_note);
        mirrorNote.setPadding(0, pad / 4, 0, 0);
        box.addView(mirrorNote);
        for (String pkg : io.github.c0decave.axross.companion.protocol.Messenger.KNOWN) {
            CharSequence label;
            try {
                label = getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg, 0));
            } catch (android.content.pm.PackageManager.NameNotFoundException e) {
                // (not installed: not offered)
                continue;
            }
            android.widget.CheckBox cb = new android.widget.CheckBox(this);
            cb.setText(label);
            cb.setFilterTouchesWhenObscured(true);
            cb.setOnCheckedChangeListener((b, on) -> {
                if (!refreshing) {
                    OptIns.setMirrored(this, pkg, on);
                }
            });
            mirrorBoxes.put(pkg, cb);
            box.addView(cb);
        }
        Button access = new Button(this);
        access.setText(R.string.open_notification_access);
        access.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            } catch (RuntimeException e) {
                L.w("the notification access settings could not be opened", e);
            }
        });
        box.addView(access);

        // revision 5: the SMS apps' chats (RCS) kept from their notifications
        TextView chatTitle = new TextView(this);
        chatTitle.setText(R.string.chat_copy_title);
        chatTitle.setTypeface(Typeface.DEFAULT_BOLD);
        chatTitle.setPadding(0, pad, 0, pad / 4);
        box.addView(chatTitle);
        chatCopySwitch = optInSwitch(R.string.optin_chat_copy, OptIns.CHAT_COPY, pad);
        box.addView(chatCopySwitch);
        TextView chatNote = new TextView(this);
        chatNote.setText(R.string.chat_copy_note);
        chatNote.setPadding(0, pad / 4, 0, 0);
        box.addView(chatNote);
        Button chatClear = new Button(this);
        chatClear.setText(R.string.chat_copy_clear);
        chatClear.setFilterTouchesWhenObscured(true);
        chatClear.setOnClickListener(v -> {
            ChatCopy.clear(this);
            android.widget.Toast.makeText(this, R.string.chat_copy_cleared, android.widget.Toast.LENGTH_SHORT).show();
        });
        box.addView(chatClear);

        // revision 6: the sealed adb relay (docs/PROTOCOL.md, section 14). Off until the phone's user turns it
        // on here; the text says what that means before the switch is touched.
        TextView relayTitle = new TextView(this);
        relayTitle.setText(R.string.relay_title);
        relayTitle.setTypeface(Typeface.DEFAULT_BOLD);
        relayTitle.setPadding(0, pad, 0, pad / 4);
        box.addView(relayTitle);
        TextView relayWhat = new TextView(this);
        relayWhat.setText(R.string.relay_note);
        box.addView(relayWhat);
        relaySwitch = optInSwitch(R.string.optin_relay, OptIns.RELAY, pad);
        box.addView(relaySwitch);
        relayNotificationsOff = new TextView(this);
        relayNotificationsOff.setText(R.string.relay_notifications_off);
        relayNotificationsOff.setVisibility(android.view.View.GONE);
        box.addView(relayNotificationsOff);

        TextView privacy = new TextView(this);
        privacy.setText(R.string.privacy);
        privacy.setPadding(0, pad, 0, 0);
        box.addView(privacy);

        switches.put(OptIns.SCREEN, screenSwitch);
        switches.put(OptIns.CONTROL, controlSwitch);
        switches.put(OptIns.CLIPBOARD, clipboardSwitch);
        switches.put(OptIns.CLIPBOARD_READ, clipboardReadSwitch);
        switches.put(OptIns.SHARE, shareSwitch);
        switches.put(OptIns.NOTIFICATIONS, notificationsSwitch);
        switches.put(OptIns.KEEP_AWAKE, keepAwakeSwitch);
        switches.put(OptIns.CHAT_COPY, chatCopySwitch);
        switches.put(OptIns.RELAY, relaySwitch);

        scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(box);
        setContentView(scroll);
    }

    /** A switch of revision 4 (taps through an overlay are ignored: tapjacking). */
    private Switch optInSwitch(int text, String name, int pad) {
        Switch s = new Switch(this);
        s.setText(text);
        s.setPadding(0, pad / 2, 0, 0);
        s.setFilterTouchesWhenObscured(true);
        s.setOnCheckedChangeListener((b, on) -> {
            if (!refreshing) {
                OptIns.set(this, name, on);
            }
        });
        return s;
    }

    /** The button: the service listens (a client still needs a token from the shell). */
    private void startListening() {
        Intent start = new Intent(this, CompanionService.class);
        try {
            startForegroundService(start);
        } catch (RuntimeException e) {
            L.w("the service could not be started", e);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        String asked = SHOW.take(SystemClock.elapsedRealtime());
        if (asked != null) {
            mark(asked);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        unmark();
    }

    // show-optin: begin - the shell's "show this switch". It scrolls and
    // marks, nothing else: no setChecked, no click, no OptIns call
    // (ShowOptInTest reads this part of the file and fails on them).

    /** The switch scrolled to and marked, with a line above it. */
    private void mark(String name) {
        Switch s = switches.get(name);
        if (s == null) {
            return;
        }
        unmark();
        marked = s;
        markedBackground = s.getBackground();
        s.setBackgroundColor(getColor(R.color.optin_marked));
        markNote = new TextView(this);
        markNote.setText(R.string.optin_asked);
        markNote.setTypeface(Typeface.DEFAULT_BOLD);
        markNote.setPadding(0, pad / 2, 0, 0);
        box.addView(markNote, box.indexOfChild(s));
        scroll.post(() -> {
            if (marked == s && markNote != null) {
                scroll.smoothScrollTo(0, Math.max(0, markNote.getTop() - pad));
            }
        });
    }

    /** The mark gone (the screen left). */
    private void unmark() {
        if (marked != null) {
            marked.setBackground(markedBackground);
            marked = null;
            markedBackground = null;
        }
        if (markNote != null) {
            box.removeView(markNote);
            markNote = null;
        }
    }

    // show-optin: end

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refresh();
    }

    /** Says whether a computer's key is pinned, and what to do to pair another. */
    private void showPairState() {
        boolean pinned = SecureGlue.pinned(this);
        pairState.setText(pinned ? R.string.pair_state_paired : R.string.pair_state_none);
        forgetPair.setEnabled(pinned);
    }

    private void refresh() {
        showPairState();
        StringBuilder sb = new StringBuilder();
        for (String p : Protocol.PERMISSIONS) {
            sb.append(Perms.has(this, p) ? "[x] " : "[ ] ").append(p).append('\n');
        }
        sb.append('\n');
        sb.append(getString(Perms.isDefaultSmsApp(this) ? R.string.state_default : R.string.state_not_default)).append('\n');
        CompanionService service = CompanionService.get();
        if (service == null) {
            sb.append(getString(R.string.state_stopped));
        } else {
            int n = service.sessions().size();
            sb.append(n > 0 ? getResources().getQuantityString(R.plurals.state_sessions, n, n) : getString(R.string.state_listening));
        }
        sb.append('\n').append(getString(R.string.state_version, BuildConfig.VERSION_NAME, Protocol.VERSION));
        state.setText(sb.toString());
        refreshing = true;
        screenSwitch.setChecked(OptIns.on(this, OptIns.SCREEN));
        controlSwitch.setChecked(OptIns.on(this, OptIns.CONTROL));
        clipboardSwitch.setChecked(OptIns.on(this, OptIns.CLIPBOARD));
        clipboardReadSwitch.setChecked(OptIns.on(this, OptIns.CLIPBOARD_READ));
        shareSwitch.setChecked(OptIns.on(this, OptIns.SHARE));
        notificationsSwitch.setChecked(OptIns.on(this, OptIns.NOTIFICATIONS));
        keepAwakeSwitch.setChecked(OptIns.on(this, OptIns.KEEP_AWAKE));
        chatCopySwitch.setChecked(OptIns.on(this, OptIns.CHAT_COPY));
        relaySwitch.setChecked(OptIns.on(this, OptIns.RELAY));
        relayNotificationsOff.setVisibility(Notes.connectionShown(this) ? android.view.View.GONE : android.view.View.VISIBLE);
        java.util.List<String> mirrored = OptIns.mirrored(this);
        for (java.util.Map.Entry<String, android.widget.CheckBox> e : mirrorBoxes.entrySet()) {
            e.getValue().setChecked(mirrored.contains(e.getKey()));
        }
        refreshing = false;
    }
}
