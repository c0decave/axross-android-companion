package io.github.c0decave.axross.clipboard;

import static org.junit.Assert.assertArrayEquals;

import org.junit.Test;

/**
 * The hidden calls' arguments, filled by type: Android's shapes of
 * openFile and getContentProviderExternal from 8 to 16, with stand-in
 * classes for the platform's types.
 */
public class HiddenArgsTest {
    private static final class Source {
    }

    private static final class Address {
    }

    private interface Binder {
    }

    private interface Signal {
    }

    private final Source source = new Source();
    private final Address uri = new Address();
    private final Binder token = new Binder() {
    };

    private Object[] open(Class<?>... types) {
        return HiddenArgs.openFile(types, Address.class, uri, Source.class, source, "com.android.shell");
    }

    @Test
    public void openFileOfEachAndroid() {
        // 8-10: (callingPkg, uri, mode, signal, callerToken)
        assertArrayEquals(new Object[] {"com.android.shell", uri, "r", null, null},
                open(String.class, Address.class, String.class, Signal.class, Binder.class));
        // 11: (callingPkg, featureId, uri, mode, signal, callerToken)
        assertArrayEquals(new Object[] {"com.android.shell", null, uri, "r", null, null},
                open(String.class, String.class, Address.class, String.class, Signal.class, Binder.class));
        // 12+: (attributionSource, uri, mode, signal)
        assertArrayEquals(new Object[] {source, uri, "r", null},
                open(Source.class, Address.class, String.class, Signal.class));
    }

    @Test
    public void theExternalProviderOfEachAndroid() {
        // 8-9: (name, userId, token); 10+: (name, userId, token, tag)
        assertArrayEquals(new Object[] {"media", 0, token},
                HiddenArgs.external(new Class<?>[] {String.class, int.class, Binder.class}, "media",
                        Binder.class, token));
        assertArrayEquals(new Object[] {"media", 0, token, "axross"},
                HiddenArgs.external(new Class<?>[] {String.class, int.class, Binder.class, String.class}, "media",
                        Binder.class, token));
    }
}
