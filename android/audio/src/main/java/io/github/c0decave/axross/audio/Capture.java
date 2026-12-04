package io.github.c0decave.axross.audio;

import android.annotation.SuppressLint;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.SystemClock;
import java.lang.reflect.Method;

/**
 * The phone's sound, as 48 kHz stereo 16-bit PCM (docs/ADB-AUDIO.md,
 * "Capture"):
 *
 * <ul>
 * <li>{@code playback} (Android 13+): an audio policy with one loopback
 * mix of the players' sound (the hidden AudioPolicy API, by reflection,
 * as scrcpy's "playback" source). With {@code keep=1} the mix is
 * LOOP_BACK_RENDER: the phone plays on, and Android leaves out the sound
 * of apps that refuse to be captured ({@code allowAudioPlaybackCapture
 * false}, ALLOW_CAPTURE_BY_NONE/SYSTEM). With {@code keep=0} it is
 * LOOP_BACK: the phone is quiet for that sound - which Android then routes
 * here whatever the app's choice. Calls (voice communication) are never
 * taken.</li>
 * <li>{@code submix} (Android 11, 12): the remote submix, the whole output
 * (scrcpy's "output" source); the phone is quiet meanwhile. On Android 11
 * the computer brings the shell's own activity to the front first (only
 * the app in front may record); the start is tried a few times.</li>
 * </ul>
 */
final class Capture {
    static final int RATE = 48_000;
    static final int CHANNELS = 2;
    /** One read: 1024 frames (the framework's own block; 21 ms). */
    static final int BLOCK_BYTES = 1024 * CHANNELS * 2;

    /** The usages taken: what apps play - not calls. */
    private static final int[] USAGES = {
        AudioAttributes.USAGE_MEDIA,
        AudioAttributes.USAGE_GAME,
        AudioAttributes.USAGE_UNKNOWN,
        AudioAttributes.USAGE_ASSISTANT,
        AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY,
        AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE,
        AudioAttributes.USAGE_ASSISTANCE_SONIFICATION,
        AudioAttributes.USAGE_ALARM,
        AudioAttributes.USAGE_NOTIFICATION,
        AudioAttributes.USAGE_NOTIFICATION_EVENT,
        AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
    };

    private final Args args;
    private final int sdk;
    private AudioRecord record;
    private Object policy;

    Capture(Args args, int sdk) {
        this.args = args;
        this.sdk = sdk;
    }

    static AudioFormat format() {
        return new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build();
    }

    /** Starts the capture (the reason it cannot: an exception). */
    void start() throws Exception {
        if (Args.PLAYBACK.equals(args.source)) {
            record = playbackRecord();
            record.startRecording();
        } else {
            startSubmix();
        }
        if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
            throw new IllegalStateException("not recording");
        }
    }

    /** At most {@code buf.length} bytes, blocking for one block; below 0: an error. */
    int read(byte[] buf) {
        return record.read(buf, 0, buf.length);
    }

    /** Stops and releases everything (each step on its own). */
    void stop() {
        if (record != null) {
            try {
                record.release();
            } catch (RuntimeException e) {
                Main.warn("release", e);
            }
        }
        if (policy != null) {
            try {
                Method unregister = AudioManager.class.getDeclaredMethod("unregisterAudioPolicyStatic",
                        Class.forName("android.media.audiopolicy.AudioPolicy"));
                unregister.setAccessible(true);
                unregister.invoke(null, policy);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                Main.warn("unregister", e);
            }
            policy = null;
        }
    }

    @SuppressLint({"MissingPermission", "WrongConstant"})
    private void startSubmix() throws Exception {
        int tries = sdk == 30 ? 5 : 1;
        RuntimeException last = null;
        for (int i = 0; i < tries; i++) {
            if (i > 0) {
                // (Android 11: the shell's activity may not be in front yet)
                SystemClock.sleep(100);
            }
            try {
                AudioRecord.Builder b = new AudioRecord.Builder()
                        .setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX)
                        .setAudioFormat(format());
                if (Build.VERSION.SDK_INT >= 31) {
                    b.setContext(FakeContext.get());
                }
                int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT);
                if (min > 0) {
                    // (the framework's buffer: no part of the delay)
                    b.setBufferSizeInBytes(8 * min);
                }
                AudioRecord r = b.build();
                try {
                    r.startRecording();
                } catch (RuntimeException e) {
                    r.release();
                    throw e;
                }
                record = r;
                return;
            } catch (RuntimeException e) {
                last = e;
            }
        }
        throw last;
    }

    @SuppressLint("PrivateApi")
    private AudioRecord playbackRecord() throws Exception {
        Class<?> ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule");
        Class<?> ruleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule$Builder");
        Object ruleBuilder = ruleBuilderClass.getConstructor().newInstance();
        int players = ruleClass.getField("MIX_ROLE_PLAYERS").getInt(null);
        ruleBuilderClass.getMethod("setTargetMixRole", int.class).invoke(ruleBuilder, players);
        int matchUsage = ruleClass.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null);
        Method addRule = ruleBuilderClass.getMethod("addMixRule", int.class, Object.class);
        for (int usage : USAGES) {
            AudioAttributes a = new AudioAttributes.Builder().setUsage(usage).build();
            addRule.invoke(ruleBuilder, matchUsage, a);
        }
        // (voice communication stays out: voiceCommunicationCaptureAllowed is false)
        Object rule = ruleBuilderClass.getMethod("build").invoke(ruleBuilder);

        Class<?> mixClass = Class.forName("android.media.audiopolicy.AudioMix");
        Class<?> mixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix$Builder");
        Object mixBuilder = mixBuilderClass.getConstructor(ruleClass).newInstance(rule);
        mixBuilderClass.getMethod("setFormat", AudioFormat.class).invoke(mixBuilder, format());
        String flag = args.keep ? "ROUTE_FLAG_LOOP_BACK_RENDER" : "ROUTE_FLAG_LOOP_BACK";
        int route = mixClass.getField(flag).getInt(null);
        mixBuilderClass.getMethod("setRouteFlags", int.class).invoke(mixBuilder, route);
        Object mix = mixBuilderClass.getMethod("build").invoke(mixBuilder);

        Class<?> policyClass = Class.forName("android.media.audiopolicy.AudioPolicy");
        Class<?> policyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy$Builder");
        Object policyBuilder = policyBuilderClass.getConstructor(android.content.Context.class)
                .newInstance(FakeContext.get());
        policyBuilderClass.getMethod("addMix", mixClass).invoke(policyBuilder, mix);
        Object p = policyBuilderClass.getMethod("build").invoke(policyBuilder);

        Method register = AudioManager.class.getDeclaredMethod("registerAudioPolicyStatic", policyClass);
        register.setAccessible(true);
        int result = (Integer) register.invoke(null, p);
        if (result != 0) {
            throw new IllegalStateException("register " + result);
        }
        policy = p;
        return (AudioRecord) policyClass.getMethod("createAudioRecordSink", mixClass).invoke(p, mix);
    }
}
