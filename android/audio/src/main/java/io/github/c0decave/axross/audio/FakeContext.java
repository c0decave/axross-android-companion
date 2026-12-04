package io.github.c0decave.axross.audio;

import android.annotation.TargetApi;
import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;

/**
 * A context that names the shell's package and uid (2000) - what the
 * helper is: the audio framework checks the recording "app" by these
 * (AudioRecord.Builder.setContext and AudioPolicy.Builder on Android 12+).
 * The way scrcpy's server does it.
 */
final class FakeContext extends ContextWrapper {
    static final String PACKAGE_NAME = "com.android.shell";
    private static final int SHELL_UID = 2000;
    private static FakeContext instance;

    private FakeContext() {
        super(Workarounds.systemContext());
    }

    static synchronized FakeContext get() {
        if (instance == null) {
            instance = new FakeContext();
        }
        return instance;
    }

    @Override
    public String getPackageName() {
        return PACKAGE_NAME;
    }

    @Override
    public String getOpPackageName() {
        return PACKAGE_NAME;
    }

    @TargetApi(31)
    @Override
    public AttributionSource getAttributionSource() {
        AttributionSource.Builder b = new AttributionSource.Builder(SHELL_UID);
        b.setPackageName(PACKAGE_NAME);
        return b.build();
    }

    /** Android 14+: the default device. */
    @SuppressWarnings("unused")
    public int getDeviceId() {
        return 0;
    }

    @Override
    public Context getApplicationContext() {
        return this;
    }
}
