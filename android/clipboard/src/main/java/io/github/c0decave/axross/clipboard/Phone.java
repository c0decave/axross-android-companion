package io.github.c0decave.axross.clipboard;

import android.content.AttributionSource;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * The phone's side of the helper: a context that calls itself the shell's,
 * the clipboard on it, and a clip's picture read from its provider as the
 * shell's "content" command reads one.
 */
final class Phone {
    private static final String SHELL = "com.android.shell";
    private static final int SHELL_UID = 2000;
    /** A provider must have given its picture within this. */
    static final long READ_MS = 3_000;

    final ClipboardManager clipboard;

    private Phone(ClipboardManager clipboard) {
        this.clipboard = clipboard;
    }

    /** The package every call names: the shell's own. */
    private static final class ShellContext extends ContextWrapper {
        ShellContext(Context base) {
            super(base);
        }

        @Override
        public String getPackageName() {
            return SHELL;
        }

        @Override
        public String getOpPackageName() {
            return SHELL;
        }

        @Override
        public AttributionSource getAttributionSource() {
            return new AttributionSource.Builder(SHELL_UID).setPackageName(SHELL).build();
        }

        @Override
        public int getDeviceId() {
            return 0;
        }
    }

    static Phone open() throws ReflectiveOperationException {
        Class<?> at = Class.forName("android.app.ActivityThread");
        Constructor<?> make = at.getDeclaredConstructor();
        make.setAccessible(true);
        Object thread = make.newInstance();
        Field current = at.getDeclaredField("sCurrentActivityThread");
        current.setAccessible(true);
        current.set(null, thread);
        Method system = at.getDeclaredMethod("getSystemContext");
        system.setAccessible(true);
        Context base = (Context) system.invoke(thread);
        Context shell = new ShellContext(base);
        ClipboardManager cm = (ClipboardManager) base.getSystemService(Context.CLIPBOARD_SERVICE);
        Field context = ClipboardManager.class.getDeclaredField("mContext");
        context.setAccessible(true);
        context.set(cm, shell);
        return new Phone(cm);
    }

    /**
     * The bytes behind a clip's address, at most {@code max} + 1; null when
     * they cannot be had within {@link #READ_MS}. On a thread of its own: a
     * slow provider never holds the commands.
     */
    byte[] read(Uri uri, int max) {
        final byte[][] result = new byte[1][];
        Thread t = new Thread(() -> result[0] = readNow(uri, max), "axross-clipboard-read");
        t.setDaemon(true);
        t.start();
        try {
            t.join(READ_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return t.isAlive() ? null : result[0];
    }

    private static byte[] readNow(Uri uri, int max) {
        try (InputStream in = openFile(uri)) {
            if (in == null) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > max) {
                    break;
                }
            }
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private static InputStream openFile(Uri uri) throws ReflectiveOperationException {
        Object am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
        String authority = uri.getAuthority();
        IBinder token = new Binder();
        Method get = method("android.app.IActivityManager", "getContentProviderExternal");
        Object holder = get.invoke(am, HiddenArgs.external(get.getParameterTypes(), authority, IBinder.class, token));
        if (holder == null) {
            return null;
        }
        try {
            Object provider = holder.getClass().getField("provider").get(holder);
            Method open = method("android.content.IContentProvider", "openFile");
            Class<?> sourceType = null;
            Object source = null;
            if (Build.VERSION.SDK_INT >= 31) {
                sourceType = AttributionSource.class;
                source = new AttributionSource.Builder(SHELL_UID).setPackageName(SHELL).build();
            }
            Object fd = open.invoke(provider,
                    HiddenArgs.openFile(open.getParameterTypes(), Uri.class, uri, sourceType, source, SHELL));
            return fd == null ? null : new ParcelFileDescriptor.AutoCloseInputStream((ParcelFileDescriptor) fd);
        } finally {
            method("android.app.IActivityManager", "removeContentProviderExternal").invoke(am, authority, token);
        }
    }

    private static Method method(String type, String name) throws ReflectiveOperationException {
        for (Method m : Class.forName(type).getMethods()) {
            if (m.getName().equals(name)) {
                return m;
            }
        }
        throw new NoSuchMethodException(name);
    }
}
