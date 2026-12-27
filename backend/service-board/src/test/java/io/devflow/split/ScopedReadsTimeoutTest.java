package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ScopedReadsTimeoutTest {
    @Test
    void anAnswerThatStopsAfterItsHeadersEndsWithTheBudget() throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            var answering = Thread.ofVirtual().start(() -> {
                try (var socket = server.accept()) {
                    socket.getInputStream().read();
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\n".getBytes());
                    socket.getOutputStream().flush();
                    Thread.sleep(Duration.ofSeconds(30));
                } catch (Exception closed) {
                    // The test is over.
                }
            });
            var reads = new ScopedReads("board", new byte[32], owner -> "http://127.0.0.1:" + server.getLocalPort());
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertThrows(IllegalStateException.class,
                    () -> reads.get("auth", "member/" + UUID.randomUUID() + "/" + UUID.randomUUID(),
                            Duration.ofMillis(500))));
            answering.interrupt();
        }
    }
}
