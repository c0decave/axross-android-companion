package io.github.c0decave.axross.mirror;

import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.os.IBinder;
import android.view.Surface;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * The display, through Android's hidden classes (reflection only: each
 * failure falls through or is a clean error, never a crash): its size and
 * rotation (DisplayManagerGlobal.getDisplayInfo), and a virtual display
 * that mirrors it into the encoder's surface - first
 * DisplayManager.createVirtualDisplay(name, w, h, displayIdToMirror,
 * surface) (Android 12+), else SurfaceControl.createDisplay with a
 * transaction (projection, layer stack).
 */
final class Capture {
    private Capture() {
    }

    /** The default display as it is now. */
    static final class Info {
        final int width;
        final int height;
        /** Surface.ROTATION_0..270 (0..3). */
        final int rotation;
        final int layerStack;

        Info(int width, int height, int rotation, int layerStack) {
            this.width = width;
            this.height = height;
            this.rotation = rotation;
            this.layerStack = layerStack;
        }

        boolean sameAs(Info o) {
            return o != null && width == o.width && height == o.height && rotation == o.rotation
                    && layerStack == o.layerStack;
        }
    }

    /** A virtual display: released at the end. */
    interface Handle {
        void release();
    }

    /** Display 0's logical size (in its rotation), rotation and layer stack. */
    static Info info() throws ReflectiveOperationException {
        Class<?> global = Class.forName("android.hardware.display.DisplayManagerGlobal");
        Object dmg = global.getMethod("getInstance").invoke(null);
        Object info = global.getMethod("getDisplayInfo", int.class).invoke(dmg, 0);
        if (info == null) {
            throw new ReflectiveOperationException("no display 0");
        }
        Class<?> c = info.getClass();
        int width = c.getField("logicalWidth").getInt(info);
        int height = c.getField("logicalHeight").getInt(info);
        int rotation = c.getField("rotation").getInt(info);
        int layerStack = c.getField("layerStack").getInt(info);
        if (width < 1 || height < 1 || rotation < 0 || rotation > 3) {
            throw new ReflectiveOperationException("display info");
        }
        return new Info(width, height, rotation, layerStack);
    }

    /**
     * A virtual display of {@code width} x {@code height} that mirrors
     * display 0 (as {@code info} says it is) into {@code surface}; null
     * when neither way works.
     */
    static Handle mirror(String name, int width, int height, Info info, Surface surface) {
        try {
            Method m = DisplayManager.class.getMethod("createVirtualDisplay", String.class, int.class, int.class,
                    int.class, Surface.class);
            if (Modifier.isStatic(m.getModifiers())) {
                final VirtualDisplay vd = (VirtualDisplay) m.invoke(null, name, width, height, 0, surface);
                if (vd != null) {
                    return new Handle() {
                        @Override
                        public void release() {
                            vd.release();
                        }
                    };
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // (before Android 12, or refused: the older way)
        }
        try {
            final Class<?> sc = Class.forName("android.view.SurfaceControl");
            final IBinder token = (IBinder) sc.getMethod("createDisplay", String.class, boolean.class)
                    .invoke(null, name, false);
            if (token == null) {
                return null;
            }
            boolean done = false;
            try {
                sc.getMethod("openTransaction").invoke(null);
                try {
                    sc.getMethod("setDisplaySurface", IBinder.class, Surface.class).invoke(null, token, surface);
                    sc.getMethod("setDisplayProjection", IBinder.class, int.class, Rect.class, Rect.class)
                            .invoke(null, token, 0, new Rect(0, 0, info.width, info.height),
                                    new Rect(0, 0, width, height));
                    sc.getMethod("setDisplayLayerStack", IBinder.class, int.class)
                            .invoke(null, token, info.layerStack);
                } finally {
                    sc.getMethod("closeTransaction").invoke(null);
                }
                done = true;
            } finally {
                if (!done) {
                    destroy(sc, token);
                }
            }
            return new Handle() {
                @Override
                public void release() {
                    destroy(sc, token);
                }
            };
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Main.warn("virtual display", e);
            return null;
        }
    }

    private static void destroy(Class<?> sc, IBinder token) {
        try {
            sc.getMethod("destroyDisplay", IBinder.class).invoke(null, token);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // (gone with the process anyway)
        }
    }
}
