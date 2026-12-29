package io.devflow.split;

import java.io.IOException;
import java.net.BindException;
import java.net.ServerSocket;
import java.util.concurrent.ThreadLocalRandom;

/** A port for a gateway that opens it a moment later. */
final class RelayPorts {
    private RelayPorts() {
    }

    /** Below 32768, where Linux takes the ports of outgoing connections from. One of those could take the port meanwhile. */
    static int free() throws IOException {
        while (true) {
            try (var socket = new ServerSocket(ThreadLocalRandom.current().nextInt(20_000, 32_000))) {
                return socket.getLocalPort();
            } catch (BindException taken) {
                // Another one.
            }
        }
    }
}
