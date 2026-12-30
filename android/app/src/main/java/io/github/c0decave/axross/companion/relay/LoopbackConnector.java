package io.github.c0decave.axross.companion.relay;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * THE only place of the app that opens a network socket (scripts/ci/check_loopback_only.py holds
 * the code to it): one TCP connect to 127.0.0.1, to the port the computer named, made by the
 * relay after the adb check ({@link AdbGate}). No listening socket, no other address, no name
 * lookup: the host must be the literal "127.0.0.1" and anything else is refused here, whatever
 * the caller says.
 */
public final class LoopbackConnector implements Connector {
    /** The one address. */
    public static final String HOST = "127.0.0.1";

    /** A target that is not 127.0.0.1, or a port out of range. */
    public static final class NotLoopback extends IOException {
        private static final long serialVersionUID = 1L;

        NotLoopback(String message) {
            super(message);
        }
    }

    @Override
    public Pipe connect(String host, int port, int timeoutMs) throws IOException {
        if (!HOST.equals(host)) {
            throw new NotLoopback("only 127.0.0.1 is allowed");
        }
        if (port < 1 || port > 0xffff) {
            throw new NotLoopback("port out of range");
        }
        // (the literal bytes: no lookup, whatever the resolver says)
        InetAddress loopback = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        if (!loopback.isLoopbackAddress()) {
            throw new NotLoopback("not a loopback address");
        }
        Socket s = new Socket();
        try {
            // (before the handshake: what is on its way to the computer already waits in the
            // window, and more in front of it only delays what comes after, adb's OKAY or a
            // helper's answer)
            s.setReceiveBufferSize(RelayLimits.SOCKET_BUFFER_MIN);
            s.connect(new InetSocketAddress(loopback, port), timeoutMs);
            s.setTcpNoDelay(true);
            s.setKeepAlive(true);
        } catch (IOException | RuntimeException e) {
            try {
                s.close();
            } catch (IOException ignored) {
                // (nothing to keep)
            }
            throw e;
        }
        return new SocketPipe(s);
    }

    private static final class SocketPipe implements Pipe {
        private final Socket socket;
        private final InputStream in;
        private final OutputStream out;

        SocketPipe(Socket socket) throws IOException {
            this.socket = socket;
            this.in = socket.getInputStream();
            this.out = socket.getOutputStream();
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            return in.read(b, off, len);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            out.flush();
        }

        @Override
        public void shutdownOutput() throws IOException {
            socket.shutdownOutput();
        }

        @Override
        public void setReadTimeout(int ms) throws IOException {
            socket.setSoTimeout(ms);
        }

        @Override
        public void limitBuffers(int bytes) throws IOException {
            // (only the send side: a receive buffer made smaller on an established connection
            // takes back window the other end was told of, and it can stall; see connect)
            socket.setSendBufferSize(Math.max(bytes, RelayLimits.SOCKET_BUFFER_MIN));
        }

        @Override
        public void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
                // (closed)
            }
        }

        @Override
        public void abort() {
            try {
                socket.setSoLinger(true, 0);
            } catch (IOException ignored) {
                // (close anyway)
            }
            close();
        }
    }
}
