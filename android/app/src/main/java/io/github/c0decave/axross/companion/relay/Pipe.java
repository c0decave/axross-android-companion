package io.github.c0decave.axross.companion.relay;

import java.io.IOException;

/** One connection to adbd, as the relay sees it: bytes in, bytes out, two ways to end it. */
public interface Pipe {
    /** Blocks; -1 at the end of what adbd sends. */
    int read(byte[] b, int off, int len) throws IOException;

    /** Blocks until written (this is what makes a slow adbd slow the sender). */
    void write(byte[] b, int off, int len) throws IOException;

    /** Nothing more will be written; reading goes on. */
    void shutdownOutput() throws IOException;

    /** 0: no timeout. A read that waits longer throws an IOException. */
    void setReadTimeout(int ms) throws IOException;

    /**
     * Holds the kernel's send buffer of this connection to about {@code bytes} (the receive buffer
     * was held small before the connect), so
     * that what waits between adbd and the relay stays near the credit window and does not grow by
     * itself to megabytes (section 14, "Bounds").
     */
    void limitBuffers(int bytes) throws IOException;

    /** An orderly close. */
    void close();

    /** A reset: the other end sees an error, never a clean end. */
    void abort();
}
