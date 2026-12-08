package io.github.c0decave.axross.display;

import android.annotation.SuppressLint;
import android.os.Build;
import android.os.IBinder;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * The display's power through the platform's hidden APIs (reached by
 * reflection; app_process runs without the apps' hidden-API checks) - the
 * way {@link Ways} chose for this Android. Turning the display off this
 * way changes the panel only: the phone stays awake for Android (its
 * power manager, the screen timeout, the mirror's capture all go on) -
 * which is the point: the screen is mirrored while the phone's own panel
 * is dark.
 */
final class Power {
    private static Class<?> displayControl;

    private Power() {
    }

    /** The way this phone uses (scrcpy's choice). */
    static String way() {
        return Ways.choose(Build.VERSION.SDK_INT, surfaceControlHasIds());
    }

    private static Class<?> surfaceControl() throws ClassNotFoundException {
        return Class.forName("android.view.SurfaceControl");
    }

    private static boolean surfaceControlHasIds() {
        try {
            surfaceControl().getMethod("getPhysicalDisplayIds");
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return false;
        }
    }

    /**
     * DisplayControl from the system server's classpath (Android 14+), loaded once.
     *
     * <p>BlockedPrivateApi (ClassLoaderFactory.createClassLoader,
     * Runtime.loadLibrary0) is suppressed on purpose: this runs only under
     * app_process as the shell, where apps' hidden-API checks do not apply
     * (scrcpy's way, the one that turns the panel off on Android 14+). The
     * companion app compiles this class into its dex (docs/HELPERS-IN-APK.md)
     * but never calls it, so the app itself never reaches these APIs.
     */
    @SuppressLint("BlockedPrivateApi")
    private static synchronized Class<?> displayControl() throws ReflectiveOperationException {
        if (displayControl != null) {
            return displayControl;
        }
        Class<?> factory = Class.forName("com.android.internal.os.ClassLoaderFactory");
        Method create = factory.getDeclaredMethod("createClassLoader", String.class, String.class,
                String.class, ClassLoader.class, int.class, boolean.class, String.class);
        String classpath = System.getenv("SYSTEMSERVERCLASSPATH");
        if (classpath == null || classpath.isEmpty()) {
            throw new ClassNotFoundException("SYSTEMSERVERCLASSPATH");
        }
        ClassLoader loader = (ClassLoader) create.invoke(null, classpath, null, null,
                ClassLoader.getSystemClassLoader(), 0, true, null);
        Class<?> dc = loader.loadClass("com.android.server.display.DisplayControl");
        Method load = Runtime.class.getDeclaredMethod("loadLibrary0", Class.class, String.class);
        load.setAccessible(true);
        load.invoke(Runtime.getRuntime(), dc, "android_servers");
        displayControl = dc;
        return dc;
    }

    /** The physical displays' tokens (at least one, or an exception). */
    static List<IBinder> tokens(String way) throws ReflectiveOperationException {
        List<IBinder> out = new ArrayList<>();
        if (Ways.BUILT_IN.equals(way)) {
            Object t = surfaceControl().getMethod("getBuiltInDisplay", int.class).invoke(null, 0);
            if (t instanceof IBinder) {
                out.add((IBinder) t);
            }
        } else {
            Class<?> c = Ways.DISPLAY_CONTROL.equals(way) ? displayControl() : surfaceControl();
            long[] ids = (long[]) c.getMethod("getPhysicalDisplayIds").invoke(null);
            Method token = c.getMethod("getPhysicalDisplayToken", long.class);
            if (ids != null) {
                for (long id : ids) {
                    Object t = token.invoke(null, id);
                    if (t instanceof IBinder) {
                        out.add((IBinder) t);
                    }
                }
            }
        }
        if (out.isEmpty()) {
            throw new NoSuchFieldException("no display");
        }
        return out;
    }

    /**
     * Every physical display to {@code mode}: how many took it (an
     * exception when none did).
     */
    static int set(String way, int mode) throws ReflectiveOperationException {
        Method m = surfaceControl().getMethod("setDisplayPowerMode", IBinder.class, int.class);
        int ok = 0;
        ReflectiveOperationException last = null;
        for (IBinder t : tokens(way)) {
            try {
                m.invoke(null, t, mode);
                ok++;
            } catch (ReflectiveOperationException e) {
                last = e;
            }
        }
        if (ok == 0) {
            throw last != null ? last : new NoSuchMethodException("setDisplayPowerMode");
        }
        return ok;
    }

    /**
     * Whether Android has the phone awake (PowerManager.isInteractive). A
     * phone asleep is left to its power manager: turning the panel on then
     * would light a screen Android thinks is off; the next wake turns it on
     * anyway. When it can't be read: true (the display rather on than off).
     */
    static boolean interactive() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Object b = sm.getMethod("getService", String.class).invoke(null, "power");
            if (!(b instanceof IBinder)) {
                return true;
            }
            Class<?> stub = Class.forName("android.os.IPowerManager$Stub");
            Object pm = stub.getMethod("asInterface", IBinder.class).invoke(null, b);
            Object r = pm.getClass().getMethod("isInteractive").invoke(pm);
            return !(r instanceof Boolean) || (Boolean) r;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return true;
        }
    }

    /** The display on again, unless the phone sleeps (see {@link #interactive}). */
    static void restore(String way) {
        if (!interactive()) {
            return;
        }
        try {
            set(way, Ways.POWER_MODE_NORMAL);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Main.warn("restore", e);
        }
    }
}
