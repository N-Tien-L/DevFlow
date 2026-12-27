package io.devflow.split.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.split.RealtimeTarget;
import io.devflow.split.SplitRuntimeEndpoints.RealtimeAccess;
import io.devflow.split.SplitRuntimeEndpoints.RealtimeBoard;
import io.devflow.split.SplitRuntimeEndpoints.RealtimeSession;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.websocket.CloseReason;
import jakarta.websocket.MessageHandler;
import jakarta.websocket.RemoteEndpoint;
import jakarta.websocket.SendHandler;
import jakarta.websocket.SendResult;
import jakarta.websocket.Session;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class StompConnectionTest {
    @Test
    void theSixtyFifthPendingFrameClosesTheSocketWithoutWaitingForItsWriter() throws Exception {
        var meters = new SimpleMeterRegistry();
        var sessions = new StompSessions(meters, StompSessions.HEARTBEAT_MILLIS);
        try {
            UUID user = UUID.randomUUID();
            var access = new RealtimeAccess() {
                @Override
                public RealtimeSession verifySession(String authorization, Instant deadline) {
                    return new RealtimeSession(200, user, deadline);
                }

                @Override
                public RealtimeBoard readBoard(String authorization, UUID boardId, Instant deadline) {
                    return new RealtimeBoard(200, UUID.randomUUID());
                }
            };
            var policy = new GatewayStompHandshakePolicy(Set.of(), false);
            var connection = new StompConnection(policy, sessions, access, "127.0.0.1");
            var socket = mock(Session.class);
            var remote = mock(RemoteEndpoint.Async.class);
            var incoming = new AtomicReference<MessageHandler.Whole<String>>();
            var outgoing = new LinkedBlockingQueue<String>();
            when(socket.getAsyncRemote()).thenReturn(remote);
            when(socket.getUserProperties()).thenReturn(new HashMap<>());
            doAnswer(call -> {
                incoming.set(call.getArgument(1));
                return null;
            }).when(socket).addMessageHandler(eq(String.class), any(MessageHandler.Whole.class));
            doAnswer(call -> {
                String frame = call.getArgument(0);
                // Model a write that has started, but whose completion never arrives.
                if (!frame.startsWith("MESSAGE\n")) call.<SendHandler>getArgument(1).onResult(new SendResult());
                outgoing.add(frame);
                return null;
            }).when(remote).sendText(any(String.class), any(SendHandler.class));

            connection.onOpen(socket, null);
            String claims = "{\"exp\":" + Instant.now().plusSeconds(60).getEpochSecond() + "}";
            String token = "e30." + Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(claims.getBytes(StandardCharsets.US_ASCII)) + ".test";
            incoming.get().onMessage("CONNECT\naccept-version:1.2\nAuthorization:Bearer " + token + "\n\n\0");
            assertThat(outgoing.poll(5, TimeUnit.SECONDS)).startsWith("CONNECTED\n");
            incoming.get().onMessage("SUBSCRIBE\nid:inbox\ndestination:" + RealtimeTarget.NOTIFICATIONS
                    + "\nreceipt:sub\n\n\0");
            assertThat(outgoing.poll(5, TimeUnit.SECONDS)).startsWith("RECEIPT\n");

            var target = RealtimeTarget.parse(RealtimeTarget.NOTIFICATIONS, user);
            var deadline = Instant.now().plusSeconds(2);
            sessions.deliver(target, Collections.nCopies(64, "1"), deadline);
            assertThat(outgoing.poll(5, TimeUnit.SECONDS)).startsWith("MESSAGE\n");
            verify(socket, never()).close(any(CloseReason.class));

            sessions.deliver(target, java.util.List.of("2"), deadline);
            verify(socket, timeout(1000)).close(any(CloseReason.class));
            assertThat(meters.get("devflow.split.realtime.sockets").gauge().value()).isZero();
            assertThat(meters.get("devflow.split.realtime.subscriptions").gauge().value()).isZero();
        } finally {
            sessions.close();
            meters.close();
        }
    }

    @Test
    void aSocketThatNeverConnectsIsClosedAfterTenSecondsEvenWhenItSendsHeartbeats() {
        var meters = new SimpleMeterRegistry();
        var sessions = new StompSessions(meters, StompSessions.HEARTBEAT_MILLIS);
        try {
            var connection = new StompConnection(new GatewayStompHandshakePolicy(Set.of(), false), sessions,
                    mock(RealtimeAccess.class), "127.0.0.1");
            var socket = mock(Session.class);
            var incoming = new AtomicReference<MessageHandler.Whole<String>>();
            when(socket.getAsyncRemote()).thenReturn(mock(RemoteEndpoint.Async.class));
            when(socket.getUserProperties()).thenReturn(new HashMap<>());
            doAnswer(call -> {
                incoming.set(call.getArgument(1));
                return null;
            }).when(socket).addMessageHandler(eq(String.class), any(MessageHandler.Whole.class));
            long opened = System.nanoTime();
            connection.onOpen(socket, null);
            incoming.get().onMessage("\n");
            connection.checkLiveness(Instant.now(), opened + TimeUnit.SECONDS.toNanos(9));
            assertThat(meters.get("devflow.split.realtime.sockets").gauge().value()).isEqualTo(1);
            connection.checkLiveness(Instant.now(), System.nanoTime() + TimeUnit.SECONDS.toNanos(10));
            assertThat(meters.get("devflow.split.realtime.sockets").gauge().value()).isZero();
        } finally {
            sessions.close();
            meters.close();
        }
    }

    @Test
    void aSocketThatNobodyConfirmsForThirtySecondsIsClosedForARetry() throws Exception {
        var meters = new SimpleMeterRegistry();
        var sessions = new StompSessions(meters, StompSessions.HEARTBEAT_MILLIS);
        try {
            UUID user = UUID.randomUUID();
            var available = new AtomicBoolean(true);
            var checks = new AtomicInteger();
            var access = mock(RealtimeAccess.class);
            when(access.verifySession(any(), any())).thenAnswer(call -> {
                boolean answers = available.get(); // Read first: the test changes it as soon as it sees the count.
                checks.incrementAndGet();
                return answers ? new RealtimeSession(200, user, call.getArgument(1))
                        : new RealtimeSession(503, null, null);
            });
            var connection = new StompConnection(new GatewayStompHandshakePolicy(Set.of(), false), sessions,
                    access, "127.0.0.1");
            var socket = mock(Session.class);
            var remote = mock(RemoteEndpoint.Async.class);
            var incoming = new AtomicReference<MessageHandler.Whole<String>>();
            var outgoing = new LinkedBlockingQueue<String>();
            when(socket.getAsyncRemote()).thenReturn(remote);
            when(socket.getUserProperties()).thenReturn(new HashMap<>());
            doAnswer(call -> {
                incoming.set(call.getArgument(1));
                return null;
            }).when(socket).addMessageHandler(eq(String.class), any(MessageHandler.Whole.class));
            doAnswer(call -> {
                call.<SendHandler>getArgument(1).onResult(new SendResult());
                outgoing.add(call.getArgument(0));
                return null;
            }).when(remote).sendText(any(String.class), any(SendHandler.class));

            connection.onOpen(socket, null);
            String claims = "{\"exp\":" + Instant.now().plusSeconds(300).getEpochSecond() + "}";
            String token = "e30." + Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(claims.getBytes(StandardCharsets.US_ASCII)) + ".test";
            // The longest client interval, so that the silence limit does not end the socket first.
            incoming.get().onMessage("CONNECT\naccept-version:1.2\nheart-beat:60000,0\nAuthorization:Bearer "
                    + token + "\n\n\0");
            assertThat(outgoing.poll(5, TimeUnit.SECONDS)).startsWith("CONNECTED\n");
            long connected = System.nanoTime();

            available.set(false);
            checkAt(connection, connected, 10, checks);
            available.set(true);
            checkAt(connection, connected, 20, checks);
            available.set(false);
            checkAt(connection, connected, 26, checks);
            checkAt(connection, connected, 49, checks);
            verify(socket, never()).close(any(CloseReason.class));

            connection.checkLiveness(Instant.now(), connected + TimeUnit.SECONDS.toNanos(51));
            verify(socket, timeout(1000)).close(StompConnection.UNAVAILABLE);
        } finally {
            sessions.close();
            meters.close();
        }
    }

    @Test
    void aHangingBoardDelaysNeitherInboxDeliveriesNorTheEndOfASession() throws Exception {
        var meters = new SimpleMeterRegistry();
        var sessions = new StompSessions(meters, 200);
        try {
            var users = new ConcurrentHashMap<String, UUID>();
            var ended = ConcurrentHashMap.<String>newKeySet();
            var hanging = new AtomicBoolean();
            var waiting = new AtomicInteger();
            var access = new RealtimeAccess() {
                @Override
                public RealtimeSession verifySession(String authorization, Instant deadline) {
                    return ended.contains(authorization) ? new RealtimeSession(401, null, null)
                            : new RealtimeSession(200, users.get(authorization), deadline);
                }

                @Override
                public RealtimeBoard readBoard(String authorization, UUID boardId, Instant deadline) {
                    if (hanging.get()) {
                        waiting.incrementAndGet();
                        try {
                            Thread.sleep(1_900);
                        } catch (InterruptedException stopped) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return new RealtimeBoard(200, UUID.randomUUID());
                }
            };
            for (int member = 0; member < 120; member++) {
                var viewer = new Client(sessions, access, users);
                viewer.subscribe("/topic/boards/" + UUID.randomUUID());
            }
            var inbox = new Client(sessions, access, users);
            inbox.subscribe(RealtimeTarget.NOTIFICATIONS);
            var signedOut = new Client(sessions, access, users);
            signedOut.subscribe(RealtimeTarget.NOTIFICATIONS);
            var signedOutViewer = new Client(sessions, access, users);
            signedOutViewer.subscribe("/topic/boards/" + UUID.randomUUID());
            hanging.set(true);
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (waiting.get() < 32 && System.nanoTime() < until) Thread.sleep(5);
            assertThat(waiting.get()).isGreaterThanOrEqualTo(32);

            ended.addAll(Set.of(signedOut.authorization, signedOutViewer.authorization));
            sessions.deliver(RealtimeTarget.parse(RealtimeTarget.NOTIFICATIONS, inbox.user), java.util.List.of("1"),
                    Instant.now().plusSeconds(1));

            assertThat(inbox.outgoing.poll(1, TimeUnit.SECONDS)).startsWith("MESSAGE\n");
            verify(signedOut.socket, timeout(1500)).close(any(CloseReason.class));
            // Its own board check still waits behind the others.
            verify(signedOutViewer.socket, timeout(1500)).close(any(CloseReason.class));
            verify(inbox.socket, never()).close(any(CloseReason.class));
        } finally {
            sessions.close();
            meters.close();
        }
    }

    /** One signed-in browser whose writes finish at once. */
    private static final class Client {
        private static final AtomicInteger COUNT = new AtomicInteger();
        final UUID user = UUID.randomUUID();
        final String authorization;
        final Session socket = mock(Session.class);
        final LinkedBlockingQueue<String> outgoing = new LinkedBlockingQueue<>();
        private final AtomicReference<MessageHandler.Whole<String>> incoming = new AtomicReference<>();

        Client(StompSessions sessions, RealtimeAccess access, Map<String, UUID> users) throws Exception {
            var remote = mock(RemoteEndpoint.Async.class);
            when(socket.getAsyncRemote()).thenReturn(remote);
            when(socket.getUserProperties()).thenReturn(new HashMap<>());
            doAnswer(call -> {
                incoming.set(call.getArgument(1));
                return null;
            }).when(socket).addMessageHandler(eq(String.class), any(MessageHandler.Whole.class));
            doAnswer(call -> {
                call.<SendHandler>getArgument(1).onResult(new SendResult());
                if (!"\n".equals(call.getArgument(0))) outgoing.add(call.getArgument(0));
                return null;
            }).when(remote).sendText(any(String.class), any(SendHandler.class));
            String claims = "{\"exp\":" + Instant.now().plusSeconds(300).getEpochSecond() + ",\"n\":\"" + user + "\"}";
            authorization = "Bearer e30." + Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(claims.getBytes(StandardCharsets.US_ASCII)) + ".test";
            users.put(authorization, user);
            new StompConnection(new GatewayStompHandshakePolicy(Set.of(), false), sessions, access,
                    "client-" + COUNT.incrementAndGet()).onOpen(socket, null);
            incoming.get().onMessage("CONNECT\naccept-version:1.2\nheart-beat:60000,0\nAuthorization:" + authorization
                    + "\n\n\0");
            assertThat(outgoing.poll(5, TimeUnit.SECONDS)).startsWith("CONNECTED\n");
        }

        void subscribe(String destination) throws Exception {
            incoming.get().onMessage("SUBSCRIBE\nid:1\ndestination:" + destination + "\nreceipt:r\n\n\0");
            assertThat(outgoing.poll(5, TimeUnit.SECONDS)).startsWith("RECEIPT\n");
        }
    }

    /** Moves the clock of the connection until the access check that is then due has started. */
    private static void checkAt(StompConnection connection, long connected, int second, AtomicInteger checks)
            throws InterruptedException {
        int before = checks.get();
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (checks.get() == before && System.nanoTime() < until) {
            // An earlier check may still be finishing, and then this call changes nothing.
            connection.checkLiveness(Instant.now(), connected + TimeUnit.SECONDS.toNanos(second));
            Thread.sleep(5);
        }
        assertThat(checks.get()).isEqualTo(before + 1);
    }
}
