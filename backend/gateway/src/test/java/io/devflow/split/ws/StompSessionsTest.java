package io.devflow.split.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.devflow.split.SplitRuntimeEndpoints.RealtimeAccess;
import io.devflow.split.SplitRuntimeEndpoints.RealtimeSession;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.websocket.CloseReason;
import jakarta.websocket.MessageHandler;
import jakarta.websocket.RemoteEndpoint;
import jakarta.websocket.SendHandler;
import jakarta.websocket.SendResult;
import jakarta.websocket.Session;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class StompSessionsTest {
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final StompSessions sessions = new StompSessions(meters, StompSessions.HEARTBEAT_MILLIS);
    private final AtomicInteger authChecks = new AtomicInteger();

    @AfterEach
    void stop() {
        sessions.close();
        meters.close();
    }

    @Test
    void socketsBeforeConnectAreCappedPerAddress() {
        var waiting = new ArrayList<StompConnection>();
        for (int i = 0; i < 16; i++) waiting.add(opened("10.0.0.1", true));
        opened("10.0.0.1", false);
        opened("10.0.0.2", true);
        waiting.forEach(sessions::remove);
        waiting.forEach(sessions::remove); // Every way to end a socket may run after another one.
        for (int i = 0; i < 16; i++) opened("10.0.0.1", true);
        opened("10.0.0.1", false);
    }

    @Test
    void aFullPoolBeforeConnectClosesItsOldestSocketForANewOne() throws Exception {
        var waiting = new ArrayList<Socket>();
        for (int i = 0; i < 128; i++) waiting.add(new Socket("10.0.0." + i / 16, false));
        var crowded = new Socket("10.0.0.0", false);
        crowded.awaitRetryableClose("STOMP_SOCKET_LIMIT");
        assertThat(waiting).as("a full address cannot push others out").noneMatch(socket -> socket.closed.isDone());

        var newcomer = new Socket("10.0.1.1", false);
        waiting.removeFirst().awaitRetryableClose("STOMP_SOCKET_LIMIT");
        assertThat(waiting).noneMatch(socket -> socket.closed.isDone());
        assertThat(meters.get("devflow.split.realtime.sockets").gauge().value()).isEqualTo(128);
        newcomer.connect(UUID.randomUUID());
        new Socket("10.0.1.1", false).connect(UUID.randomUUID());
        assertThat(waiting).as("the newcomer left the pool").noneMatch(socket -> socket.closed.isDone());
    }

    @Test
    void connectAttemptsAreLimitedPerAddress() throws Exception {
        int accepted = 0;
        Socket refused = null;
        // The bucket refills with ten per second, so a slow machine may allow a few more than 120.
        for (int i = 0; i < 400 && refused == null; i++) {
            var socket = new Socket("10.0.0.1", false);
            socket.sendConnect(UUID.randomUUID());
            if (socket.answered()) {
                accepted++;
                socket.connection.onClose(null, null);
            } else {
                refused = socket;
            }
        }
        assertThat(accepted).isBetween(120, 250);
        refused.awaitRetryableClose("STOMP_RATE_LIMITED");
        assertThat(authChecks.get()).isEqualTo(accepted);
        new Socket("10.0.0.2", false).connect(UUID.randomUUID());
    }

    @Test
    void aFullPoolBeforeConnectLeavesRoomForSignedInSocketsUpToTheAddressAndTotalCaps() {
        var signedIn = new ArrayList<StompConnection>();
        for (int i = 0; i < 512; i++) {
            var socket = opened("10.0.0." + i / 128, true);
            assertThat(sessions.identify(socket, UUID.randomUUID())).isEqualTo(200);
            signedIn.add(socket);
        }
        opened("10.0.0.0", false);
        var extra = opened("10.0.0.9", true);
        assertThat(sessions.identify(extra, UUID.randomUUID())).isEqualTo(503);
        sessions.remove(signedIn.getFirst());
        assertThat(sessions.identify(extra, UUID.randomUUID())).isEqualTo(200);
        opened("10.0.0.0", true);
    }

    @Test
    void oneUserKeepsSixteenSocketsAndOneIpv6NetworkCountsAsOneAddress() {
        UUID user = UUID.randomUUID();
        var sockets = new ArrayList<StompConnection>();
        for (int i = 0; i < 16; i++) {
            sockets.add(opened("10.0.0.1", true));
            assertThat(sessions.identify(sockets.getLast(), user)).isEqualTo(200);
        }
        var seventeenth = opened("10.0.0.1", true);
        assertThat(sessions.identify(seventeenth, user)).isEqualTo(429);
        sessions.remove(sockets.getFirst());
        assertThat(sessions.identify(seventeenth, user)).isEqualTo(200);

        for (int i = 1; i <= 16; i++) opened("2001:db8:1:2::" + i, true);
        opened("2001:db8:1:2:ffff::1", false);
        opened("2001:db8:1:3::1", true);
    }

    @Test
    void aFailingOpenAndEveryCloseReturnTheirPlaces() {
        for (int i = 0; i < 20; i++) {
            var socket = new Socket("10.0.0.1", true);
            assertThat(socket.connection).isNotNull();
        }
        for (int i = 0; i < 20; i++) new Socket("10.0.0.1", false).connection.onClose(null, null);
        for (int i = 0; i < 20; i++) new Socket("10.0.0.1", false).connection.onError(null, new IllegalStateException());
        assertThat(meters.get("devflow.split.realtime.sockets").gauge().value()).isZero();
        for (int i = 0; i < 16; i++) opened("10.0.0.1", true);
        opened("10.0.0.1", false);
    }

    @Test
    void subscribeLoopsAreLimitedForTheUserAcrossSocketsAndReconnects() throws Exception {
        UUID user = UUID.randomUUID();
        for (int round = 0; round < 3; round++) {
            var socket = new Socket("10.0.0.1", false).connect(user);
            for (int i = 0; i < 20; i++) {
                socket.receive("SUBSCRIBE\nid:1\ndestination:/user/queue/notifications\nreceipt:r\n\n\0");
                assertThat(socket.next()).startsWith("RECEIPT\n");
                socket.receive("UNSUBSCRIBE\nid:1\n\n\0");
            }
            socket.connection.onClose(null, null);
        }
        int checks = authChecks.get();
        var limited = new Socket("10.0.0.1", false).connect(user);
        // The bucket refills with two per second, so a slow machine may allow a few more.
        boolean answered = true;
        for (int i = 0; i < 20 && answered; i++) {
            limited.receive("SUBSCRIBE\nid:" + i + "\ndestination:/user/queue/notifications\nreceipt:r\n\n\0");
            answered = limited.answered();
        }
        limited.awaitRetryableClose("STOMP_RATE_LIMITED");
        assertThat(authChecks.get() - checks).isLessThan(15);
        new Socket("10.0.0.1", false).connect(UUID.randomUUID())
                .receive("SUBSCRIBE\nid:1\ndestination:/user/queue/notifications\n\n\0");
        assertThat(meters.get("devflow.split.realtime.subscriptions").gauge().value()).isEqualTo(1);
    }

    @Test
    void aFloodOfInboundFramesClosesTheSocket() throws Exception {
        for (boolean signedIn : List.of(true, false)) {
            var socket = new Socket("10.0.0.1", false);
            if (signedIn) socket.connect(UUID.randomUUID());
            for (int i = 0; i < 400; i++) socket.receive("\n");
            socket.awaitRetryableClose("STOMP_RATE_LIMITED");
        }
    }

    @Test
    void bucketsAllowABurstAndThenTheirRate() {
        var bucket = new RateLimit(60, 2);
        long start = System.nanoTime();
        for (int i = 0; i < 60; i++) assertThat(bucket.take(start)).isTrue();
        assertThat(bucket.take(start)).isFalse();
        assertThat(bucket.take(start + TimeUnit.MILLISECONDS.toNanos(499))).isFalse();
        assertThat(bucket.take(start + TimeUnit.MILLISECONDS.toNanos(501))).isTrue();
        assertThat(bucket.take(start + TimeUnit.MILLISECONDS.toNanos(502))).isFalse();
        assertThat(bucket.full(start + TimeUnit.SECONDS.toNanos(29))).isFalse();
        assertThat(bucket.full(start + TimeUnit.SECONDS.toNanos(31))).isTrue();
        long later = start + TimeUnit.HOURS.toNanos(1);
        for (int i = 0; i < 60; i++) assertThat(bucket.take(later)).isTrue();
        assertThat(bucket.take(later)).isFalse();
    }

    private StompConnection opened(String address, boolean expected) {
        var connection = new StompConnection(null, sessions, null, address);
        assertThat(sessions.open(connection)).as(address).isEqualTo(expected);
        return connection;
    }

    private final class Socket {
        final StompConnection connection;
        private final LinkedBlockingQueue<String> outgoing = new LinkedBlockingQueue<>();
        final CompletableFuture<CloseReason> closed = new CompletableFuture<>();
        private MessageHandler.Whole<String> incoming;
        private UUID user;

        Socket(String address, boolean openFails) {
            var access = mock(RealtimeAccess.class);
            when(access.verifySession(any(), any())).thenAnswer(call -> {
                authChecks.incrementAndGet();
                return new RealtimeSession(200, user, call.getArgument(1));
            });
            connection = new StompConnection(new GatewayStompHandshakePolicy(Set.of(), false), sessions, access, address);
            var session = mock(Session.class);
            var remote = mock(RemoteEndpoint.Async.class);
            when(session.getAsyncRemote()).thenReturn(remote);
            when(session.getUserProperties()).thenReturn(new HashMap<>());
            if (openFails) {
                doThrow(new IllegalStateException("closed")).when(session)
                        .addMessageHandler(any(), any(MessageHandler.Whole.class));
            } else {
                doAnswer(call -> {
                    if (String.class.equals(call.getArgument(0))) incoming = call.getArgument(1);
                    return null;
                }).when(session).addMessageHandler(any(), any(MessageHandler.Whole.class));
            }
            try {
                doAnswer(call -> closed.complete(call.getArgument(0))).when(session).close(any());
            } catch (IOException impossible) {
                throw new AssertionError(impossible);
            }
            doAnswer(call -> {
                outgoing.add(call.getArgument(0));
                call.<SendHandler>getArgument(1).onResult(new SendResult());
                return null;
            }).when(remote).sendText(any(String.class), any(SendHandler.class));
            try {
                connection.onOpen(session, null);
            } catch (IllegalStateException failed) {
                assertThat(openFails).isTrue();
            }
        }

        Socket connect(UUID actor) throws Exception {
            sendConnect(actor);
            assertThat(next()).startsWith("CONNECTED\n");
            return this;
        }

        void sendConnect(UUID actor) {
            user = actor;
            String claims = "{\"exp\":" + Instant.now().plusSeconds(60).getEpochSecond() + "}";
            receive("CONNECT\naccept-version:1.2\nheart-beat:10000,0\nAuthorization:Bearer e30." + Base64.getUrlEncoder()
                    .withoutPadding().encodeToString(claims.getBytes(StandardCharsets.US_ASCII)) + ".test\n\n\0");
        }

        /** True for a frame other than ERROR, false when the socket closes without one. */
        boolean answered() throws InterruptedException {
            while (!closed.isDone()) {
                String frame = outgoing.poll(10, TimeUnit.MILLISECONDS);
                if (frame != null) {
                    assertThat(frame).doesNotStartWith("ERROR");
                    return true;
                }
            }
            return false;
        }

        void awaitRetryableClose(String code) throws Exception {
            var reason = closed.get(5, TimeUnit.SECONDS);
            assertThat(reason.getCloseCode().getCode()).isEqualTo(1013);
            assertThat(reason.getReasonPhrase()).isEqualTo(code);
            assertThat(outgoing).noneMatch(frame -> frame.startsWith("ERROR"));
        }

        void receive(String frame) {
            incoming.onMessage(frame);
        }

        String next() throws InterruptedException {
            return String.valueOf(outgoing.poll(5, TimeUnit.SECONDS));
        }
    }
}
