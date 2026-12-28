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
        b.putInt(command).putInt(0x01000001).putInt(4096).putInt(length).putInt(0).putInt(~command);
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
    public void theSixthOpenInTenSecondsIsRefusedAndTheWindowSlides() throws Exception {
        int port = server(header(AdbGate.CNXN, 0), false);
        AdbGate g = gate();
        for (int i = 0; i < 5; i++) {
            g.accept(port).pipe.abort();
            clock.addAndGet(100);
        }
        refused(g, port, Rst.POLICY);
        clock.addAndGet(10_000);
        g.accept(port).pipe.abort();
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
