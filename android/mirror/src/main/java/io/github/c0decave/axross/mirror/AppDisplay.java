package io.github.c0decave.axross.mirror;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.os.Build;
import android.view.Display;
import android.view.Surface;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * A display of the session's own with one app on it (Android 10+, as
 * scrcpy's --new-display with --start-app): a virtual display made through
 * a DisplayManager on the shell's {@link FakeContext} with
 * {@link DisplayFlags#flags} for this Android, the encoder's surface as its
 * content; the app started there with the shell's {@code am start
 * --display} ({@link Launch}). Releasing it removes the display, and with
 * DESTROY_CONTENT_ON_REMOVAL the app's task on it.
 */
final class AppDisplay {
    private final VirtualDisplay display;
    final int id;
    final int width;
    final int height;
    final int dpi;

    private AppDisplay(VirtualDisplay display, int width, int height, int dpi) {
        this.display = display;
        this.id = display.getDisplay().getDisplayId();
        this.width = width;
        this.height = height;
        this.dpi = dpi;
    }

    /** The main display's density (DisplayInfo.logicalDensityDpi), or 0. */
    static int mainDpi() {
        try {
            Class<?> global = Class.forName("android.hardware.display.DisplayManagerGlobal");
            Object dmg = global.getMethod("getInstance").invoke(null);
            Object info = global.getMethod("getDisplayInfo", int.class).invoke(dmg, 0);
            return info == null ? 0 : info.getClass().getField("logicalDensityDpi").getInt(info);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Main.warn("display density", e);
            return 0;
        }
    }

    /** A new display of {@code width} x {@code height} at {@code dpi}, showing {@code surface}. */
    static AppDisplay create(int width, int height, int dpi, Surface surface) throws ReflectiveOperationException {
        Constructor<DisplayManager> make = DisplayManager.class.getDeclaredConstructor(Context.class);
        make.setAccessible(true);
        DisplayManager dm = make.newInstance(FakeContext.get());
        VirtualDisplay vd = dm.createVirtualDisplay("axross-app", width, height, dpi, surface,
                DisplayFlags.flags(Build.VERSION.SDK_INT));
        if (vd == null || vd.getDisplay() == null) {
            throw new ReflectiveOperationException("no display");
        }
        return new AppDisplay(vd, width, height, dpi);
    }

    /** The encoder's new surface (after a restart of the encoder). */
    void setSurface(Surface surface) {
        display.setSurface(surface);
    }

    /** The display's unique id (Display.getUniqueId, hidden), or null. */
    String uniqueId() {
        try {
            Display d = display.getDisplay();
            Object v = Display.class.getMethod("getUniqueId").invoke(d);
            return v instanceof String ? (String) v : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    /**
     * Starts {@code pkg}'s launcher activity on this display; null when it
     * started, else a short reason (am's output is not passed on: it may
     * name other apps).
     */
    String launch(String pkg) {
        Process p = null;
        try {
            p = new ProcessBuilder(Launch.command(id, pkg)).redirectErrorStream(true).start();
            p.getOutputStream().close();
            String out = readSome(p.getInputStream(), 8192);
            if (!p.waitFor(10, TimeUnit.SECONDS)) {
                return "the app did not start in time";
            }
            return Launch.failed(p.exitValue(), out) ? "the app could not be started on its display" : null;
        } catch (IOException | RuntimeException e) {
            Main.warn("am start", e);
            return "the app could not be started on its display";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        } finally {
            if (p != null) {
                p.destroy();
            }
        }
    }

    private static String readSome(InputStream in, int max) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (b.size() < max) {
                b.write(buf, 0, Math.min(n, max - b.size()));
            }
        }
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    /** The display removed (and the app's task on it). */
    void release() {
        try {
            display.release();
        } catch (RuntimeException e) {
            // (gone with the process anyway)
        }
    }
}
