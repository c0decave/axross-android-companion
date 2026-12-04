package io.github.c0decave.axross.mirror;

import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Looper;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * What a program started by app_process lacks compared with an app: a main
 * Looper and a current ActivityThread (some framework code asks for it);
 * for a camera or an app's own display also the shell's package as the
 * ActivityThread's application and a system context ({@link
 * FakeContext}'s base) - the way scrcpy's server does it (axross-adb-audio
 * the same). Each step on its own, best effort: one that fails is left out
 * (a short line on stderr), never fatal - the capture then says whether it
 * could start.
 */
final class Workarounds {
    private static Class<?> activityThreadClass;
    private static Object activityThread;

    private Workarounds() {
    }

    /**
     * The main Looper and a current ActivityThread; with {@code appContext}
     * (a camera, an app's display) also the application and its context.
     */
    @SuppressWarnings("deprecation")
    static void apply(boolean appContext) {
        try {
            Looper.prepareMainLooper();
        } catch (RuntimeException e) {
            Main.warn("main looper", e);
        }
        try {
            activityThreadClass = Class.forName("android.app.ActivityThread");
            Constructor<?> make = activityThreadClass.getDeclaredConstructor();
            make.setAccessible(true);
            activityThread = make.newInstance();
            Field current = activityThreadClass.getDeclaredField("sCurrentActivityThread");
            current.setAccessible(true);
            current.set(null, activityThread);
            try {
                Field system = activityThreadClass.getDeclaredField("mSystemThread");
                system.setAccessible(true);
                system.setBoolean(activityThread, true);
            } catch (ReflectiveOperationException | RuntimeException e) {
                // (an older or newer field set: not needed for what the helper does)
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Main.warn("activity thread", e);
            return;
        }
        if (!appContext) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 31) {
            fillConfigurationController();
        }
        fillAppInfo();
        fillAppContext();
    }

    /** The ActivityThread's system context, or null. */
    static Context systemContext() {
        if (activityThread == null) {
            return null;
        }
        try {
            Method get = activityThreadClass.getDeclaredMethod("getSystemContext");
            get.setAccessible(true);
            return (Context) get.invoke(activityThread);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Main.warn("system context", e);
            return null;
        }
    }

    /** ActivityThread.mBoundApplication with the shell's package as its app. */
    private static void fillAppInfo() {
        try {
            Class<?> bindData = Class.forName("android.app.ActivityThread$AppBindData");
            Constructor<?> make = bindData.getDeclaredConstructor();
            make.setAccessible(true);
            Object data = make.newInstance();
            ApplicationInfo info = new ApplicationInfo();
            info.packageName = FakeContext.PACKAGE_NAME;
            Field appInfo = bindData.getDeclaredField("appInfo");
            appInfo.setAccessible(true);
            appInfo.set(data, info);
            Field bound = activityThreadClass.getDeclaredField("mBoundApplication");
            bound.setAccessible(true);
            bound.set(activityThread, data);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Main.warn("app info", e);
        }
    }

    /** ActivityThread.mInitialApplication: an Application on the fake context. */
    private static void fillAppContext() {
        try {
            Application app = Instrumentation.newApplication(Application.class, FakeContext.get());
            Field initial = activityThreadClass.getDeclaredField("mInitialApplication");
            initial.setAccessible(true);
            initial.set(activityThread, app);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Main.warn("app context", e);
        }
    }

    /** Android 12+: a ConfigurationController (some vendors' framework code asks for it). */
    private static void fillConfigurationController() {
        try {
            Class<?> controller = Class.forName("android.app.ConfigurationController");
            Class<?> internal = Class.forName("android.app.ActivityThreadInternal");
            Constructor<?> make = controller.getDeclaredConstructor(internal);
            make.setAccessible(true);
            Object c = make.newInstance(activityThread);
            Field field = activityThreadClass.getDeclaredField("mConfigurationController");
            field.setAccessible(true);
            field.set(activityThread, c);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Main.warn("configuration controller", e);
        }
    }
}
