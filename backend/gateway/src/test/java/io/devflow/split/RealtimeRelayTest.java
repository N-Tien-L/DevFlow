package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class RealtimeRelayTest {
    private static final String DROPPED = "devflow.split.realtime.sender.dropped";

    @Test
    void signsAndNumbersMessagesAndCountsAnUnavailableGateway() throws Exception {
        byte[] key = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
        var observed = new LinkedBlockingQueue<RealtimeRelayBatch>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        server.createContext("/relay", exchange -> {
            try (exchange) {
                var batch = verify(exchange, key, "board");
                if (batch == null) {
                    exchange.sendResponseHeaders(403, -1);
                    return;
                }
                observed.add(batch);
                exchange.sendResponseHeaders(batch.sequence() == 1 ? 503 : 204, -1);
            }
        });
        server.start();
        var meters = new SimpleMeterRegistry();
        String destination = "/topic/boards/" + UUID.randomUUID();
        var now = Instant.now();
        try (var relay = new RealtimeRelay("board", uri(server), key, meters)) {
            assertThat(relay.publish(destination, null, Map.of("when", now))).isTrue();
            assertThat(relay.publish(destination, null, Map.of("again", true))).isTrue();
            var first = observed.poll(5, TimeUnit.SECONDS);
            var second = observed.poll(5, TimeUnit.SECONDS);
            assertThat(first).isNotNull();
            assertThat(second).isNotNull();
            assertThat(first.target().destination()).isEqualTo(destination);
            assertThat(first.messages()).containsExactly("{\"when\":\"" + now + "\"}");
            assertThat(second.producerId()).isEqualTo(first.producerId());
            assertThat(first.sequence()).isEqualTo(1);
            assertThat(second.sequence()).isEqualTo(2);
            assertThat(meters.get(DROPPED).counter().count()).isEqualTo(1);
        } finally {
            server.stop(0);
            meters.close();
        }
    }

    @Test
    void shedsWorkWithABoundedQueueWhileTheGatewayIsWaiting() throws Exception {
        var entered = new CountDownLatch(1);
        var exit = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        server.createContext("/relay", exchange -> {
            try (exchange) {
                entered.countDown();
                exit.await(5, TimeUnit.SECONDS);
                exchange.sendResponseHeaders(204, -1);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        byte[] key = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
        var meters = new SimpleMeterRegistry();
        String destination = RealtimeTarget.NOTIFICATIONS;
        UUID recipient = UUID.randomUUID();
        try (var relay = new RealtimeRelay("notification", uri(server), key, meters)) {
            assertThat(relay.publish(destination, recipient, Map.of("changed", true))).isTrue();
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            for (int i = 0; i < 128; i++) {
                assertThat(relay.publish(destination, recipient, Map.of("changed", true))).isTrue();
            }
            assertThat(relay.publish(destination, recipient, Map.of("changed", true))).isFalse();
            assertThat(meters.get(DROPPED).counter().count()).isEqualTo(1);
        } finally {
            exit.countDown();
            server.stop(0);
            meters.close();
        }
    }

    @Test
    void sendsAStreamFrameOnceAndSaysWhetherTheGatewayTookIt() throws Exception {
        byte[] key = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
        var observed = new LinkedBlockingQueue<RealtimeRelayBatch>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        server.createContext("/relay", exchange -> {
            try (exchange) {
                var batch = verify(exchange, key, "ai");
                observed.add(batch);
                exchange.sendResponseHeaders(batch.sequence() == 1 ? 204 : 410, -1);
            }
        });
        server.start();
        var meters = new SimpleMeterRegistry();
        UUID stream = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        try (var relay = new RealtimeRelay("ai", uri(server), key, meters);
                var foreign = new RealtimeRelay("notification", uri(server), key, meters)) {
            assertThat(relay.send(stream, 1, RealtimeTarget.CHAT, recipient, Map.of("seq", 0))).isTrue();
            assertThat(relay.send(stream, 2, RealtimeTarget.CHAT, recipient, Map.of("seq", 1))).isFalse();
            assertThat(observed).hasSize(2).allSatisfy(batch -> {
                assertThat(batch.producerId()).isEqualTo(stream);
                assertThat(batch.target()).isEqualTo(RealtimeTarget.chat(recipient));
            });
            // Only AI writes to chat, and only to one named user.
            assertThat(foreign.send(stream, 1, RealtimeTarget.CHAT, recipient, Map.of("seq", 0))).isFalse();
            assertThat(relay.send(stream, 3, RealtimeTarget.CHAT, null, Map.of("seq", 0))).isFalse();
            assertThat(relay.send(stream, 3, RealtimeTarget.CHAT, recipient, "x".repeat(70_000))).isFalse();
            assertThat(observed).hasSize(2);
            assertThat(meters.get(DROPPED).counter().count()).isEqualTo(4);
        } finally {
            server.stop(0);
            meters.close();
        }
    }

    /** The recipient was checked when the message was offered, so a late one may be for somebody who has left. */
    @Test
    void neverSendsAPersonalMessageThatWaitedTooLong() throws Exception {
        assertThat(sentAfterAWait("notification", RealtimeTarget.NOTIFICATIONS, UUID.randomUUID())).containsExactly("first", "fresh");
    }

    /** The gateway asks for the readers of a board at delivery, and a skipped last hint would leave them stale. */
    @Test
    void sendsABoardHintHoweverLongItWaited() throws Exception {
        assertThat(sentAfterAWait("board", "/topic/boards/" + UUID.randomUUID(), null)).containsExactly("first", "late", "fresh");
    }

    private static java.util.List<String> sentAfterAWait(String caller, String destination, UUID recipient) throws Exception {
        var entered = new CountDownLatch(1);
        var exit = new CountDownLatch(1);
        var bodies = new java.util.concurrent.LinkedBlockingQueue<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        server.createContext("/relay", exchange -> {
            try (exchange) {
                bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                entered.countDown();
                exit.await(5, TimeUnit.SECONDS);
                exchange.sendResponseHeaders(204, -1);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        byte[] key = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
        var meters = new SimpleMeterRegistry();
        var sent = new java.util.ArrayList<String>();
        // The first message must leave within the limit, also on a slow runner, and before the gateway call times out.
        try (var relay = new RealtimeRelay(caller, uri(server), key, meters, 8, java.time.Duration.ofMillis(1_500))) {
            relay.publish(destination, recipient, Map.of("item", "first"));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            relay.publish(destination, recipient, Map.of("item", "late"));
            Thread.sleep(1_700);
            exit.countDown();
            relay.publish(destination, recipient, Map.of("item", "fresh"));
            while (sent.isEmpty() || !"fresh".equals(sent.getLast())) {
                String body = bodies.poll(5, TimeUnit.SECONDS);
                assertThat(body).isNotNull();
                sent.add(java.util.stream.Stream.of("first", "late", "fresh").filter(body::contains).findFirst().orElseThrow());
            }
            assertThat(meters.get(DROPPED).counter().count()).isEqualTo(3 - sent.size());
            return sent;
        } finally {
            exit.countDown();
            server.stop(0);
            meters.close();
        }
    }

    /** A state replaces the one before it, so a lost one must not look like a gap to the gateway. */
    @Test
    void aStateKeepsItsNumberUntilTheGatewayHasSeenIt() throws Exception {
        byte[] key = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
        var answers = new java.util.concurrent.ConcurrentLinkedQueue<>(java.util.List.of(503, 204, 409, 204));
        var observed = new LinkedBlockingQueue<Long>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        server.createContext("/relay", exchange -> {
            try (exchange) {
                observed.add(verify(exchange, key, "board").sequence());
                exchange.sendResponseHeaders(answers.remove(), -1);
            }
        });
        server.start();
        var meters = new SimpleMeterRegistry();
        String destination = "/topic/boards/" + UUID.randomUUID() + "/presence";
        var outcomes = new LinkedBlockingQueue<Boolean>();
        try (var relay = new RealtimeRelay("board", uri(server), key, meters)) {
            for (boolean delivered : new boolean[] {false, true, false, true}) {
                assertThat(relay.publishState(destination, Map.of("n", 1), outcomes::add)).isTrue();
                assertThat(outcomes.poll(5, TimeUnit.SECONDS)).isEqualTo(delivered);
            }
            assertThat(observed).containsExactly(1L, 1L, 2L, 3L);
            assertThat(relay.publishState(RealtimeTarget.NOTIFICATIONS, 1, outcomes::add)).isFalse();
        } finally {
            server.stop(0);
            meters.close();
        }
        assertThat(outcomes).isEmpty();
    }

    @Test
    void refusesForeignTargetsAndNeverThrowsWhenTheGatewayOrKeyIsMissing() throws Exception {
        byte[] key = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
        var meters = new SimpleMeterRegistry();
        String board = "/topic/boards/" + UUID.randomUUID();
        var closedPort = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 1);
        URI gone = uri(closedPort);
        closedPort.stop(0);
        var relay = new RealtimeRelay("gitci", gone, key, meters);
        try (relay; var unsigned = new RealtimeRelay("gitci", gone, null, meters)) {
            assertThat(relay.publish(board + "/presence", null, 1)).isFalse();
            assertThat(relay.publish(RealtimeTarget.NOTIFICATIONS, UUID.randomUUID(), 1)).isFalse();
            assertThat(relay.publish(board, UUID.randomUUID(), 1)).isFalse();
            assertThat(relay.publish("/topic/*", null, 1)).isFalse();
            assertThat(relay.publish(board, null, null)).isFalse();
            assertThat(unsigned.publish(board, null, 1)).isFalse();
            assertThat(meters.get(DROPPED).counter().count()).isEqualTo(6);
            // The first is too large, the second meets a refused connection. The worker survives both.
            assertThat(relay.publish(board, null, "a".repeat(RealtimeRelayBatch.MAX_BYTES))).isTrue();
            assertThat(relay.publish(board, null, 1)).isTrue();
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (meters.get(DROPPED).counter().count() < 8 && System.nanoTime() < until) Thread.sleep(10);
            assertThat(meters.get(DROPPED).counter().count()).isEqualTo(8);
        }
        assertThat(relay.publish(board, null, 1)).isFalse();
        meters.close();
    }

    private static URI uri(HttpServer server) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/relay");
    }

    private static RealtimeRelayBatch verify(HttpExchange exchange, byte[] key, String caller) throws IOException {
        var request = new MockHttpServletRequest(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath());
        exchange.getRequestHeaders().forEach((name, values) -> values.forEach(value -> request.addHeader(name, value)));
        byte[] body = exchange.getRequestBody().readNBytes(RealtimeRelayBatch.MAX_BYTES + 1);
        if (!RequestSignature.verify(key, caller, RequestSignature.withBody(request, body))) return null;
        return RealtimeRelayBatch.decode(body);
    }
}
