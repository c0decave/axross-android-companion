package io.github.c0decave.axross.mirror;

import android.os.Looper;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;

/**
 * What a program started by app_process lacks compared with an app: a main
 * Looper, and a current ActivityThread (some framework code asks for it).
 * Each step on its own, best effort: one that fails is left out (a short
 * line on stderr), never fatal.
 */
final class Workarounds {
    private Workarounds() {
    }

    @SuppressWarnings("deprecation")
    static void apply() {
        try {
            Looper.prepareMainLooper();
        } catch (RuntimeException e) {
            Main.warn("main looper", e);
        }
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Constructor<?> make = activityThread.getDeclaredConstructor();
            make.setAccessible(true);
            Object thread = make.newInstance();
            Field current = activityThread.getDeclaredField("sCurrentActivityThread");
            current.setAccessible(true);
            current.set(null, thread);
            try {
                Field system = activityThread.getDeclaredField("mSystemThread");
                system.setAccessible(true);
                system.setBoolean(thread, true);
            } catch (ReflectiveOperationException | RuntimeException e) {
                // (an older or newer field set: not needed for what the helper does)
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Main.warn("activity thread", e);
        }
    }
}
