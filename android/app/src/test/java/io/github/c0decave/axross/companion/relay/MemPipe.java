package io.github.c0decave.axross.companion.relay;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;

/** A Pipe in memory: what the "socket" says is fed in, what is written to it is kept; can be slowed, stopped or broken. */
class MemPipe implements Pipe {
    private final ArrayDeque<byte[]> inbox = new ArrayDeque<>();
    private byte[] current;
    private int currentAt;
    private boolean eof;
    private boolean aborted;
    private boolean closed;
    private boolean outShut;
    private long allowance = Long.MAX_VALUE;
    private IOException writeFail;
    private boolean resetInWrite;
    private boolean eofRead;
    private final ByteArrayOutputStream written = new ByteArrayOutputStream();
    private long consumed;
    private int timeoutMs;

    /** Bytes the "socket" delivers to the relay. */
    synchronized void feed(byte[] b) {
        inbox.addLast(b.clone());
        notifyAll();
    }

    synchronized void eof() {
        eof = true;
        notifyAll();
    }

    /** Writes block unless allowed: {@code allow(n)} lets n more bytes through. */
    synchronized void stopWrites() {
        allowance = 0;
    }

    synchronized void allow(long n) {
        allowance = allowance == Long.MAX_VALUE ? n : allowance + n;
        notifyAll();
    }

    synchronized void allowAll() {
        allowance = Long.MAX_VALUE;
        notifyAll();
    }

    synchronized void failWrites(IOException e) {
        writeFail = e;
        notifyAll();
    }

    /**
     * The other end resets while the relay writes: the OS reports a reset once, so the next write is
     * told the error and the read running beside it gets a plain end of file. The write reports it
     * only after that end was read (and had time to be acted on).
     */
    synchronized void resetInWrite() {
        resetInWrite = true;
    }

    synchronized byte[] written() {
        return written.toByteArray();
    }

    synchronized long writtenCount() {
        return written.size();
    }

    /** Bytes the relay has read out of this pipe. */
    synchronized long consumed() {
        return consumed;
    }

    synchronized boolean aborted() {
        return aborted;
    }

    synchronized boolean closed() {
        return closed;
    }

    synchronized boolean outputShut() {
        return outShut;
    }

    @Override
    public synchronized int read(byte[] b, int off, int len) throws IOException {
        while (true) {
            if (aborted) {
                throw new IOException("aborted");
            }
            if (current == null && !inbox.isEmpty()) {
                current = inbox.pollFirst();
                currentAt = 0;
            }
            if (current != null) {
                int n = Math.min(len, current.length - currentAt);
                System.arraycopy(current, currentAt, b, off, n);
                currentAt += n;
                consumed += n;
                if (currentAt == current.length) {
                    current = null;
                }
                return n;
            }
            if (eof) {
                eofRead = true;
                notifyAll();
                return -1;
            }
            try {
                if (timeoutMs > 0) {
                    long t0 = System.nanoTime();
                    wait(timeoutMs);
                    if (System.nanoTime() - t0 >= timeoutMs * 1_000_000L && inbox.isEmpty() && !eof && !aborted) {
                        throw new java.net.SocketTimeoutException("read timed out");
                    }
                } else {
                    wait();
                }
            } catch (InterruptedException e) {
                throw new IOException("interrupted");
            }
        }
    }

    @Override
    public synchronized void write(byte[] b, int off, int len) throws IOException {
        long done = 0;
        while (done < len) {
            if (aborted || closed) {
                throw new IOException("closed");
            }
            if (writeFail != null) {
                throw writeFail;
            }
            if (resetInWrite) {
                eof = true;
                notifyAll();
                try {
                    long end = System.nanoTime() + 10_000_000_000L;
                    while (!eofRead && !aborted && System.nanoTime() < end) {
                        wait(10);
                    }
                    long grace = System.nanoTime() + 300_000_000L;
                    while (!aborted && System.nanoTime() < grace) {
                        wait(10);
                    }
                } catch (InterruptedException e) {
                    throw new IOException("interrupted");
                }
                throw new IOException("Connection reset");
            }
            long n = Math.min(len - done, allowance);
            if (n > 0) {
                written.write(b, off + (int) done, (int) n);
                done += n;
                if (allowance != Long.MAX_VALUE) {
                    allowance -= n;
                }
                continue;
            }
            try {
                wait();
            } catch (InterruptedException e) {
                throw new IOException("interrupted");
            }
        }
    }

    @Override
    public synchronized void shutdownOutput() throws IOException {
        if (aborted || closed) {
            throw new IOException("closed");
        }
        outShut = true;
    }

    @Override
    public synchronized void setReadTimeout(int ms) {
        timeoutMs = ms;
    }

    private int bufferLimit;

    synchronized int bufferLimit() {
        return bufferLimit;
    }

    @Override
    public synchronized void limitBuffers(int bytes) {
        bufferLimit = bytes;
    }

    @Override
    public synchronized void close() {
        closed = true;
        notifyAll();
    }

    @Override
    public synchronized void abort() {
        aborted = true;
        notifyAll();
    }
}
