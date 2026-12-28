package io.github.c0decave.axross.companion.relay;

/** What the phone does with an OPEN: connect to adbd (or refuse), on a worker thread. */
public interface Acceptor {
    /** A connection that passed the guard. */
    final class Accepted {
        public final Pipe pipe;
        /** {@link RelayFrame#FIRST_STLS}, {@link RelayFrame#FIRST_AUTH} or {@link RelayFrame#FIRST_CNXN}. */
        public final int first;
        /** Check the first 24 bytes adbd sends (the connection could have been another one than the probe's). */
        public final boolean verifyReply;

        public Accepted(Pipe pipe, int first, boolean verifyReply) {
            this.pipe = pipe;
            this.first = first;
            this.verifyReply = verifyReply;
        }
    }

    /** A refusal: the RST code and a text without data. */
    final class Refusal extends Exception {
        private static final long serialVersionUID = 1L;
        public final int code;

        public Refusal(int code, String text) {
            super(text);
            this.code = code;
        }
    }

    Accepted accept(int port) throws Refusal;
}
