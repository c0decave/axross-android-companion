package io.github.c0decave.axross.companion.relay;

/**
 * A peer broke the relay's rules (an oversized frame, an unknown stream, credit it does not have):
 * the session ends ({@code protocol_error}) and every stream is reset. The text names the rule; it
 * never holds data.
 */
public final class RelayError extends Exception {
    private static final long serialVersionUID = 1L;

    public RelayError(String message) {
        super(message);
    }
}
