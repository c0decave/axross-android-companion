package io.github.c0decave.axross.companion.relay;

import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

/**
 * Section 14, "Bounds": what the kernel holds between adbd and the relay stays near the window.
 * A loopback connection that has been busy lets its buffers grow to megabytes by itself.
 */
public class LoopbackBufferTest {
    private static final int WINDOW = 64 * 1024;
    private static final int WARM = 48 * 1024 * 1024;
    /** Both ends' buffers, doubled by the kernel, and slack. */
    private static final long BOUND = 8L * WINDOW;

    private static ServerSocketChannel listen() throws IOException {
        ServerSocketChannel s = ServerSocketChannel.open();
        s.setOption(StandardSocketOptions.SO_RCVBUF, WINDOW);
        s.bind(new InetSocketAddress("127.0.0.1", 0));
        return s;
    }

    @Test(timeout = 60_000)
    public void adbdCannotRunFarAheadOfARelayThatStoppedReading() throws Exception {
        try (ServerSocketChannel server = listen()) {
            final Pipe pipe = new LoopbackConnector().connect("127.0.0.1",
                    ((InetSocketAddress) server.getLocalAddress()).getPort(), 2000);
            pipe.limitBuffers(WINDOW);
            try (SocketChannel adbd = server.accept()) {
                adbd.setOption(StandardSocketOptions.SO_SNDBUF, WINDOW);
                Thread reader = new Thread(() -> {
                    byte[] b = new byte[64 * 1024];
                    long got = 0;
                    try {
                        while (got < WARM) {
                            got += pipe.read(b, 0, b.length);
                        }
                    } catch (IOException ignored) {
                        // (the count below shows it)
                    }
                });
                reader.start();
                ByteBuffer chunk = ByteBuffer.allocate(64 * 1024);
                for (long sent = 0; sent < WARM;) {
                    chunk.clear();
                    chunk.limit((int) Math.min(chunk.capacity(), WARM - sent));
                    sent += adbd.write(chunk);
                }
                reader.join();
                // (nobody reads now: what still goes in is what the kernel holds)
                adbd.configureBlocking(false);
                long held = 0;
                for (long quiet = System.nanoTime(); System.nanoTime() - quiet < 500_000_000L;) {
                    chunk.clear();
                    int n = adbd.write(chunk);
                    if (n > 0) {
                        held += n;
                        quiet = System.nanoTime();
                        assertTrue("held " + held, held <= BOUND);
                    } else {
                        Thread.sleep(5);
                    }
                }
            } finally {
                pipe.abort();
            }
        }
    }

    @Test(timeout = 60_000)
    public void theRelayCannotRunFarAheadOfAnAdbdThatStoppedReading() throws Exception {
        try (ServerSocketChannel server = listen()) {
            final Pipe pipe = new LoopbackConnector().connect("127.0.0.1",
                    ((InetSocketAddress) server.getLocalAddress()).getPort(), 2000);
            pipe.limitBuffers(WINDOW);
            try (SocketChannel adbd = server.accept()) {
                final AtomicLong written = new AtomicLong();
                Thread writer = new Thread(() -> {
                    byte[] b = new byte[16 * 1024];
                    try {
                        while (true) {
                            pipe.write(b, 0, b.length);
                            written.addAndGet(b.length);
                        }
                    } catch (IOException ignored) {
                        // (aborted at the end)
                    }
                });
                writer.start();
                ByteBuffer chunk = ByteBuffer.allocate(64 * 1024);
                long got = 0;
                while (got < WARM) {
                    chunk.clear();
                    got += adbd.read(chunk);
                }
                long last = -1;
                while (written.get() != last) {
                    last = written.get();
                    Thread.sleep(500);
                }
                assertTrue("held " + (last - got), last - got <= BOUND);
                pipe.abort();
                writer.join();
            } finally {
                pipe.abort();
            }
        }
    }
}
