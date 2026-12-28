package io.github.c0decave.axross.companion.relay;

import java.io.IOException;

/**
 * Opens a connection to a port of this phone. Behind an interface so that tests can fake it; the
 * only real one is {@link LoopbackConnector}, which connects to 127.0.0.1 and nothing else.
 */
public interface Connector {
    Pipe connect(String host, int port, int timeoutMs) throws IOException;
}
