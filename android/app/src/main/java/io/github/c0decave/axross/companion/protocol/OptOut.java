package io.github.c0decave.axross.companion.protocol;

/**
 * "Turn off" in the app's own notifications (OptOutReceiver): which
 * switches it takes. Every switch there is - turning one off is always
 * allowed, and a notification that offers "Turn off" for a switch the
 * receiver does not take would leave it on while the user believes it is
 * off (0.4.1 and before: "The computer read the clipboard" named
 * clipboard_read, which the receiver ignored). Plain Java, JVM-tested.
 */
public final class OptOut {
    private OptOut() {
    }

    /** Whether "Turn off" for {@code name} turns a switch off (an exact switch name only). */
    public static boolean takes(String name) {
        return name != null && Protocol.OPTINS.contains(name);
    }
}
