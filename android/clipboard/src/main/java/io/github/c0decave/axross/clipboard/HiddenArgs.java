package io.github.c0decave.axross.clipboard;

/**
 * The arguments of two hidden calls, filled by their types, so that one
 * piece of code serves the shapes of Android 8 to 16. Pure Java.
 */
final class HiddenArgs {
    /**
     * IContentProvider.openFile: (callingPkg, [featureId,] uri, mode,
     * signal, [callerToken]) or (attributionSource, uri, mode, signal).
     */
    static Object[] openFile(Class<?>[] types, Class<?> uriType, Object uri, Class<?> sourceType, Object source,
            String pkg) {
        Object[] out = new Object[types.length];
        boolean uriSeen = false;
        boolean pkgGiven = false;
        boolean modeGiven = false;
        for (int i = 0; i < types.length; i++) {
            if (types[i] == sourceType) {
                out[i] = source;
            } else if (types[i] == uriType) {
                out[i] = uri;
                uriSeen = true;
            } else if (types[i] == String.class) {
                if (uriSeen && !modeGiven) {
                    out[i] = "r";
                    modeGiven = true;
                } else if (!uriSeen && !pkgGiven) {
                    out[i] = pkg;
                    pkgGiven = true;
                }
            }
        }
        return out;
    }

    /** IActivityManager.getContentProviderExternal: (name, userId, token, [tag]). */
    static Object[] external(Class<?>[] types, String authority, Class<?> binderType, Object token) {
        Object[] out = new Object[types.length];
        boolean named = false;
        for (int i = 0; i < types.length; i++) {
            if (types[i] == int.class) {
                out[i] = 0;
            } else if (types[i] == binderType) {
                out[i] = token;
            } else if (types[i] == String.class) {
                out[i] = named ? "axross" : authority;
                named = true;
            }
        }
        return out;
    }

    private HiddenArgs() {
    }
}
