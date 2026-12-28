package io.github.c0decave.axross.companion.relay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.After;
import org.junit.Test;

/** The loopback connector and the adb guard, against real sockets on 127.0.0.1 (the tests' own fake "adbd"). */
public class AdbGateTest {
    private final Set<ServerSocket> servers = new HashSet<>();
    private final AtomicLong clock = new AtomicLong(1000);
    private volatile boolean allowed = true;

    @After
    public void close() throws IOException {
        for (ServerSocket s : servers) {
            s.close();
        }
    }

    private AdbGate gate(Set<Integer> keptOut) {
        return new AdbGate(new LoopbackConnector(), new AdbGate.Policy() {
            @Override
            public boolean allowed() {
                return allowed;
            }
        }, keptOut, new java.util.function.LongSupplier() {
            @Override
            public long getAsLong() {
                return clock.get();
            }
        }, 400);
    }

    private AdbGate gate() {
        return gate(Collections.<Integer>emptySet());
    }

    /** A server that answers every connection with {@code reply} (null: says nothing, "close": closes at once). */
    private int server(final byte[] reply, final boolean close) throws IOException {
        final ServerSocket s = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        servers.add(s);
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    while (true) {
                        final Socket c = s.accept();
                        Thread h = new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    InputStream in = c.getInputStream();
                                    byte[] b = new byte[24];
                                    int n = in.read(b);
                                    if (!close && reply != null && n > 0) {
                                        OutputStream out = c.getOutputStream();
                                        out.write(reply);
                                        out.flush();
                                    }
                                    if (close) {
                                        c.close();
                                        return;
                                    }
                                    Thread.sleep(1500);
                                    c.close();
                                } catch (Exception e) {
                                    // (done)
                                }
                            }
                        });
                        h.setDaemon(true);
                        h.start();
                    }
                } catch (IOException e) {
                    // (closed)
                }
            }
        });
        t.setDaemon(true);
        t.start();
        return s.getLocalPort();
    }

    private static byte[] header(int command, int length) {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        // (as adbd says it: AUTH is a TOKEN request, CNXN names its own maximum, not the host's 4096)
        b.putInt(command).putInt(command == AdbGate.AUTH ? 1 : 0x01000001).putInt(command == AdbGate.CNXN ? 1024 * 1024 : 4096)
                .putInt(length).putInt(0).putInt(~command);
        return b.array();
    }

    private void refused(AdbGate g, int port, int code) {
        try {
            g.accept(port);
            fail("accepted " + port);
        } catch (Acceptor.Refusal r) {
            assertEquals(r.getMessage(), code, r.code);
        }
    }

    @Test
    public void aServerThatSpeaksAdbIsAcceptedAndTheKindOfItsFirstWordIsReported() throws Exception {
        int stls = server(header(AdbGate.STLS, 0), false);
        int auth = server(header(AdbGate.AUTH, 20), false);
        int cnxn = server(header(AdbGate.CNXN, 100), false);
        Acceptor.Accepted a = gate().accept(stls);
        assertEquals(RelayFrame.FIRST_STLS, a.first);
        assertTrue(a.verifyReply);
        a.pipe.abort();
        a = gate().accept(auth);
        assertEquals(RelayFrame.FIRST_AUTH, a.first);
        a.pipe.abort();
        a = gate().accept(cnxn);
        assertEquals(RelayFrame.FIRST_CNXN, a.first);
        assertNotNull(a.pipe);
        a.pipe.abort();
    }

    @Test
    public void anHttpServerIsNotAdb() throws Exception {
        int port = server("HTTP/1.1 200 OK\r\nContent-Length: 0\r\nServer: x\r\n\r\n".getBytes("US-ASCII"), false);
        refused(gate(), port, Rst.NOT_ADB);
    }

    @Test
    public void aServerThatClosesOrSaysNothingOrSaysTooLittleIsNotAdb() throws Exception {
        refused(gate(), server(null, true), Rst.NOT_ADB);
        refused(gate(), server(null, false), Rst.NOT_ADB);
        refused(gate(), server(new byte[] {'C', 'N', 'X', 'N', 0, 0}, false), Rst.NOT_ADB);
    }

    @Test
    public void anAdbLookingHeaderWithAWrongMagicOrAnUnknownCommandOrAHugeLengthIsNotAdb() throws Exception {
        byte[] wrongMagic = header(AdbGate.CNXN, 0);
        wrongMagic[20] ^= 1;
        refused(gate(), server(wrongMagic, false), Rst.NOT_ADB);
        refused(gate(), server(header(0x45534c43 /* CLSE */, 0), false), Rst.NOT_ADB);
        refused(gate(), server(header(AdbGate.CNXN, 2 * 1024 * 1024), false), Rst.NOT_ADB);
    }

    @Test
    public void aClosedPortIsRefusedWithItsOwnReason() throws Exception {
        ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        int port = s.getLocalPort();
        s.close();
        refused(gate(), port, Rst.REFUSED);
    }

    @Test
    public void portsOutsideTheRangeAndKeptOutPortsAreNeverTried() throws Exception {
        final AtomicInteger connects = new AtomicInteger();
        AdbGate g = new AdbGate(new Connector() {
            @Override
            public Pipe connect(String host, int port, int timeoutMs) throws IOException {
                connects.incrementAndGet();
                throw new IOException("no");
            }
        }, new AdbGate.Policy() {
            @Override
            public boolean allowed() {
                return true;
            }
        }, Collections.singleton(7000), new java.util.function.LongSupplier() {
            @Override
            public long getAsLong() {
                return 0;
            }
        });
        for (int port : new int[] {-1, 0, 1, 22, 80, 443, 1023, 65536, 100000, 7000}) {
            refused(g, port, Rst.POLICY);
        }
        assertEquals(0, connects.get());
    }

    @Test
    public void theSwitchOffRefusesBeforeAnyConnect() throws Exception {
        int port = server(header(AdbGate.CNXN, 0), false);
        allowed = false;
        refused(gate(), port, Rst.POLICY);
        allowed = true;
        gate().accept(port).pipe.abort();
    }

    @Test
    public void theEleventhEstablishedOpenInTenSecondsIsRefusedAndTheWindowSlides() throws Exception {
        int port = server(header(AdbGate.CNXN, 0), false);
        AdbGate g = gate();
        for (int i = 0; i < RelayLimits.OPEN_RATE_COUNT; i++) {
            g.accept(port).pipe.abort();
            clock.addAndGet(100);
        }
        try {
            g.accept(port);
            fail("accepted");
        } catch (Acceptor.Refusal r) {
            assertEquals(Rst.POLICY, r.code);
            assertTrue(r.getMessage(), r.getMessage().matches(".*retry in \\d+ s"));
        }
        clock.addAndGet(10_000);
        g.accept(port).pipe.abort();
    }

    /** What adbd does when it restarts: refused, then listening again. */
    private static final class Restarting implements Connector {
        volatile boolean up;
        int connects;

        @Override
        public Pipe connect(String host, int port, int timeoutMs) throws IOException {
            connects++;
            if (!up) {
                throw new IOException("connection refused");
            }
            return new MemPipe() {
                private boolean said;

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    if (said) {
                        return -1;
                    }
                    said = true;
                    byte[] h = header(AdbGate.AUTH, 20);
                    System.arraycopy(h, 0, b, off, 24);
                    return 24;
                }
            };
        }
    }

    private AdbGate restartGate(Restarting r) {
        return new AdbGate(r, new AdbGate.Policy() {
            @Override
            public boolean allowed() {
                return true;
            }
        }, Collections.<Integer>emptySet(), new java.util.function.LongSupplier() {
            @Override
            public long getAsLong() {
                return clock.get();
            }
        });
    }

    @Test
    public void adbsReconnectRetriesDuringAnAdbdRestartNeverLockThemselvesOut() throws Exception {
        Restarting adbd = new Restarting();
        AdbGate g = restartGate(adbd);
        adbd.up = true;
        // adb tcpip: the transport is up, then dropped; adb connects again and again, about once a second, adbd is down 30 s
        g.accept(5555).pipe.abort();
        adbd.up = false;
        for (int second = 0; second < 30; second++) {
            refused(g, 5555, Rst.REFUSED); // (never POLICY: refused connects do not count against the pipes)
            clock.addAndGet(1000);
        }
        // and in bursts: adb retries three times a second for 8 s while adbd is still starting
        for (int i = 0; i < 24; i++) {
            refused(g, 5555, Rst.REFUSED);
            clock.addAndGet(333);
        }
        adbd.up = true;
        Acceptor.Accepted a = g.accept(5555);
        assertEquals(RelayFrame.FIRST_AUTH, a.first);
        a.pipe.abort();
        // and it goes on: the sequence repeats (adb root, then adb usb, ...) without a lock
        for (int round = 0; round < 3; round++) {
            adbd.up = false;
            for (int i = 0; i < 12; i++) {
                refused(g, 5555, Rst.REFUSED);
                clock.addAndGet(1000);
            }
            adbd.up = true;
            g.accept(5555).pipe.abort();
        }
    }

    @Test
    public void attemptsThemselvesAreBoundedLeniently() throws Exception {
        Restarting adbd = new Restarting();
        AdbGate g = restartGate(adbd);
        for (int i = 0; i < RelayLimits.ATTEMPT_RATE_COUNT; i++) {
            refused(g, 5555, Rst.REFUSED);
        }
        int before = adbd.connects;
        refused(g, 5555, Rst.POLICY);
        assertEquals("no connect for a refused attempt", before, adbd.connects);
        clock.addAndGet(10_000);
        refused(g, 5555, Rst.REFUSED);
    }

    /** A pipe whose peer drips one byte every {@code gapMs}, honouring the read timeout. */
    private static final class Dripping extends MemPipe {
        private final int gapMs;
        private int sent;
        private int timeout;

        Dripping(int gapMs) {
            this.gapMs = gapMs;
        }

        @Override
        public synchronized void setReadTimeout(int ms) {
            timeout = ms;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (timeout > 0 && timeout < gapMs) {
                try {
                    Thread.sleep(timeout);
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
                throw new java.io.InterruptedIOException("read timed out");
            }
            try {
                Thread.sleep(gapMs);
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
            b[off] = header(AdbGate.AUTH, 20)[sent++];
            return 1;
        }
    }

    @Test
    public void aPeerThatDripsBytesGetsNoMoreTimeThanTheOneDeadline() throws Exception {
        // 24 bytes at 80 ms is 1.9 s, every single read well inside the 400 ms read timeout
        AdbGate g = new AdbGate(new Connector() {
            @Override
            public Pipe connect(String host, int port, int timeoutMs) {
                return new Dripping(80);
            }
        }, new AdbGate.Policy() {
            @Override
            public boolean allowed() {
                return true;
            }
        }, Collections.<Integer>emptySet(), new java.util.function.LongSupplier() {
            @Override
            public long getAsLong() {
                return clock.get();
            }
        }, 400);
        long t0 = System.nanoTime();
        refused(g, 5555, Rst.NOT_ADB);
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        assertTrue("took " + ms + " ms", ms < 1000);
    }

    @Test
    public void theConnectsAreGivenTheTimeThatIsLeftNotAFreshFive() throws Exception {
        final java.util.List<Integer> given = new java.util.ArrayList<>();
        AdbGate g = new AdbGate(new Connector() {
            @Override
            public Pipe connect(String host, int port, int timeoutMs) throws IOException {
                given.add(timeoutMs);
                try {
                    Thread.sleep(150);
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
                return new MemPipe() {
                    @Override
                    public int read(byte[] b, int off, int len) {
                        System.arraycopy(header(AdbGate.AUTH, 20), 0, b, off, 24);
                        return 24;
                    }
                };
            }
        }, new AdbGate.Policy() {
            @Override
            public boolean allowed() {
                return true;
            }
        }, Collections.<Integer>emptySet(), new java.util.function.LongSupplier() {
            @Override
            public long getAsLong() {
                return clock.get();
            }
        }, 1000);
        g.accept(5555).pipe.abort();
        assertEquals(2, given.size());
        assertTrue(given.toString(), given.get(0) <= 1000 && given.get(1) <= 1000 - 140);
    }

    @Test
    public void whatLooksLikeAnAdbHeaderButIsNotAnAdbdsAnswerIsRefused() throws Exception {
        // our own CNXN read back (an echo service)
        refused(gate(), server(java.util.Arrays.copyOf(AdbGate.cnxn(), 24), false), Rst.NOT_ADB);
        // an AUTH that is no token request: wrong type, wrong size
        byte[] noToken = header(AdbGate.AUTH, 20);
        noToken[4] = 2;
        refused(gate(), server(noToken, false), Rst.NOT_ADB);
        refused(gate(), server(header(AdbGate.AUTH, 0), false), Rst.NOT_ADB);
        refused(gate(), server(header(AdbGate.AUTH, 1025), false), Rst.NOT_ADB);
        // an STLS has no payload
        refused(gate(), server(header(AdbGate.STLS, 5), false), Rst.NOT_ADB);
    }

    @Test
    public void aTokenOfAnotherSizeThanTwentyIsStillAnAuthRequest() throws Exception {
        // (the exact size buys nothing - a squatter writes 20 bytes as easily - and a future adbd may send another;
        // the exact reply shapes of real adbd versions are to be confirmed on real phones, docs/PROTOCOL.md section 14)
        for (int size : new int[] {1, 19, 20, 21, 64, 1024}) {
            assertEquals("token of " + size, RelayFrame.FIRST_AUTH, AdbGate.firstOf(header(AdbGate.AUTH, size)));
        }
        assertEquals(0, AdbGate.firstOf(header(AdbGate.AUTH, 0)));
        assertEquals(0, AdbGate.firstOf(header(AdbGate.AUTH, 1025)));
        // ... and our own CNXN read back is refused whatever else changes
        assertEquals(0, AdbGate.firstOf(java.util.Arrays.copyOf(AdbGate.cnxn(), 24)));
    }

    @Test
    public void theConnectorTakesOnlyTheLiteralLoopbackAddress() throws Exception {
        int port = server(header(AdbGate.CNXN, 0), false);
        LoopbackConnector c = new LoopbackConnector();
        for (String host : new String[] {"192.0.2.1", "10.0.0.1", "8.8.8.8", "127.0.0.2", "127.1", "0.0.0.0", "localhost",
            "LOCALHOST", "::1", "[::1]", "0:0:0:0:0:0:0:1", "example.com", "", " 127.0.0.1", "127.0.0.1 ",
            "127.0.0.1.example.com", "0x7f.0.0.1", "2130706433", "::ffff:127.0.0.1", null}) {
            try {
                c.connect(host, port, 300).abort();
                fail("connected to " + host);
            } catch (LoopbackConnector.NotLoopback expected) {
                // (refused before any socket)
            }
        }
        for (int bad : new int[] {-5, 0, 65536}) {
            try {
                c.connect("127.0.0.1", bad, 300);
                fail("port " + bad);
            } catch (LoopbackConnector.NotLoopback expected) {
                // (refused)
            }
        }
        Pipe p = c.connect("127.0.0.1", port, 300);
        p.abort();
    }

    @Test
    public void thePipeMovesBytesAndShutdownOutputKeepsReading() throws Exception {
        final ServerSocket s = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        servers.add(s);
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Socket c = s.accept();
                    InputStream in = c.getInputStream();
                    int total = 0;
                    int n;
                    byte[] b = new byte[100];
                    while ((n = in.read(b)) > 0) {
                        total += n;
                    }
                    c.getOutputStream().write(new byte[] {(byte) total});
                    c.close();
                } catch (IOException e) {
                    // (done)
                }
            }
        });
        t.setDaemon(true);
        t.start();
        Pipe p = new LoopbackConnector().connect("127.0.0.1", s.getLocalPort(), 500);
        p.write(new byte[7], 0, 7);
        p.shutdownOutput();
        byte[] b = new byte[4];
        assertEquals(1, p.read(b, 0, 4));
        assertEquals(7, b[0]);
        assertEquals(-1, p.read(b, 0, 4));
        p.close();
    }
}
