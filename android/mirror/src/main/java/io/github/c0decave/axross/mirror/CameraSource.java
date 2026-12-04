package io.github.c0decave.axross.mirror;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.content.Context;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.MediaCodec;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A camera of the phone as the picture's source (Android 12+, as scrcpy's
 * --video-source=camera): Camera2 through a CameraManager on the shell's
 * {@link FakeContext}, a regular capture session whose one output is the
 * encoder's input surface, TEMPLATE_RECORD at the frame rate range closest
 * below max_fps. Android shows its own camera-in-use indicator (the green
 * dot) while the camera is open, and its camera access switch (sensor
 * privacy) still applies. Nothing of the picture is logged.
 */
@TargetApi(31)
final class CameraSource {
    /** How long an open or a session may take. */
    private static final long WAIT_MS = 5000;

    private final CameraManager manager;
    private final HandlerThread thread;
    private final Handler handler;
    private final Executor executor;
    /** Why the camera went (null while it is fine): disconnected, an error. */
    private final AtomicReference<String> lost = new AtomicReference<>();
    private CameraDevice device;
    private String openId;
    private CameraCaptureSession session;

    private CameraSource(CameraManager manager) {
        this.manager = manager;
        this.thread = new HandlerThread("axross-mirror-camera");
        this.thread.start();
        this.handler = new Handler(thread.getLooper());
        this.executor = handler::post;
    }

    /** The camera service on the shell's context. */
    static CameraSource create() throws ReflectiveOperationException {
        Constructor<CameraManager> make = CameraManager.class.getDeclaredConstructor(Context.class);
        make.setAccessible(true);
        return new CameraSource(make.newInstance(FakeContext.get()));
    }

    /** The phone's cameras, each with the sizes the encoder takes as they are. */
    List<Cameras.Info> list() throws CameraAccessException {
        List<Cameras.Info> out = new ArrayList<>();
        for (String id : manager.getCameraIdList()) {
            if (!Args.CAMERA_ID.matcher(id).matches()) {
                continue;
            }
            CameraCharacteristics c = manager.getCameraCharacteristics(id);
            Integer lens = c.get(CameraCharacteristics.LENS_FACING);
            int facing;
            if (lens == null) {
                facing = Args.FACING_EXTERNAL;
            } else if (lens == CameraCharacteristics.LENS_FACING_FRONT) {
                facing = Args.FACING_FRONT;
            } else if (lens == CameraCharacteristics.LENS_FACING_BACK) {
                facing = Args.FACING_BACK;
            } else {
                facing = Args.FACING_EXTERNAL;
            }
            Integer orientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION);
            int maxFps = 30;
            int[][] ranges = ranges(c);
            for (int[] r : ranges) {
                maxFps = Math.max(maxFps, r[1]);
            }
            StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Size[] declared = map == null ? null : map.getOutputSizes(MediaCodec.class);
            int[][] sizes = new int[declared == null ? 0 : declared.length][];
            for (int i = 0; i < sizes.length; i++) {
                sizes[i] = new int[] {declared[i].getWidth(), declared[i].getHeight()};
            }
            out.add(new Cameras.Info(id, facing, orientation == null ? 0 : orientation, maxFps,
                    Cameras.usable(sizes)));
        }
        return out;
    }

    private static int[][] ranges(CameraCharacteristics c) {
        Range<Integer>[] r = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (r == null) {
            return new int[0][];
        }
        int[][] out = new int[r.length][];
        for (int i = 0; i < r.length; i++) {
            out[i] = new int[] {r[i].getLower(), r[i].getUpper()};
        }
        return out;
    }

    /** Why the camera went, or null. */
    String lost() {
        return lost.get();
    }

    /**
     * Captures {@code id} into {@code surface} (the encoder's, of the
     * chosen size) at up to {@code maxFps}: opens the camera when it is not
     * the open one, then a new capture session. Throws with a short reason
     * (no content) when it does not work.
     */
    @SuppressLint("MissingPermission")
    synchronized void start(String id, Surface surface, int maxFps) throws CameraAccessException {
        stopSession();
        if (device == null || !id.equals(openId)) {
            closeDevice();
            lost.set(null);
            final CountDownLatch opened = new CountDownLatch(1);
            final AtomicReference<CameraDevice> got = new AtomicReference<>();
            final AtomicReference<Integer> error = new AtomicReference<>();
            manager.openCamera(id, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    got.set(camera);
                    opened.countDown();
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    // (another app took it, or the phone's camera switch went off)
                    lost.compareAndSet(null, "camera disconnected");
                    camera.close();
                    opened.countDown();
                }

                @Override
                public void onError(CameraDevice camera, int code) {
                    error.set(code);
                    lost.compareAndSet(null, reason(code));
                    camera.close();
                    opened.countDown();
                }
            }, handler);
            await(opened);
            if (got.get() == null) {
                Integer code = error.get();
                throw new CameraAccessException(code != null && code == CameraDevice.StateCallback.ERROR_CAMERA_DISABLED
                        ? CameraAccessException.CAMERA_DISABLED : CameraAccessException.CAMERA_ERROR);
            }
            device = got.get();
            openId = id;
        }
        CameraCharacteristics c = manager.getCameraCharacteristics(id);
        final int[] fps = Cameras.fpsRange(ranges(c), maxFps);
        final CameraDevice dev = device;
        final CountDownLatch configured = new CountDownLatch(1);
        final AtomicReference<CameraCaptureSession> made = new AtomicReference<>();
        OutputConfiguration out = new OutputConfiguration(surface);
        SessionConfiguration config = new SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
                Collections.singletonList(out), executor, new CameraCaptureSession.StateCallback() {
                    @Override
                    public void onConfigured(CameraCaptureSession s) {
                        try {
                            CaptureRequest.Builder b = dev.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                            b.addTarget(surface);
                            if (fps != null) {
                                b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, new Range<>(fps[0], fps[1]));
                            }
                            s.setRepeatingRequest(b.build(), null, handler);
                            made.set(s);
                        } catch (CameraAccessException | RuntimeException e) {
                            Main.warn("camera request", e);
                            s.close();
                        }
                        configured.countDown();
                    }

                    @Override
                    public void onConfigureFailed(CameraCaptureSession s) {
                        configured.countDown();
                    }
                });
        dev.createCaptureSession(config);
        await(configured);
        if (made.get() == null) {
            throw new CameraAccessException(CameraAccessException.CAMERA_ERROR, "session");
        }
        session = made.get();
    }

    private static String reason(int code) {
        switch (code) {
            case CameraDevice.StateCallback.ERROR_CAMERA_IN_USE:
            case CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE:
                return "camera in use";
            case CameraDevice.StateCallback.ERROR_CAMERA_DISABLED:
                return "camera disabled";
            default:
                return "camera error";
        }
    }

    private static void await(CountDownLatch l) throws CameraAccessException {
        try {
            if (!l.await(WAIT_MS, TimeUnit.MILLISECONDS)) {
                throw new CameraAccessException(CameraAccessException.CAMERA_ERROR, "timeout");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CameraAccessException(CameraAccessException.CAMERA_ERROR, "interrupted");
        }
    }

    /** The capture session stopped (the camera stays open for the next one). */
    synchronized void stopSession() {
        CameraCaptureSession s = session;
        session = null;
        if (s != null) {
            try {
                s.close();
            } catch (RuntimeException e) {
                // (closed with the camera)
            }
        }
    }

    private synchronized void closeDevice() {
        CameraDevice d = device;
        device = null;
        openId = null;
        if (d != null) {
            try {
                d.close();
            } catch (RuntimeException e) {
                // (gone)
            }
        }
    }

    /** Everything closed: the camera (Android's indicator goes) and the thread. */
    synchronized void release() {
        stopSession();
        closeDevice();
        thread.quitSafely();
    }
}
