package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

class GatewayStompRelayIntegrationTest {
    private static final String ORIGIN = "http://localhost:5173";
    private static final String INBOX = "/user/queue/notifications";
    private static final String JSON_TYPE = "application/json";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static final Map<String, UUID> ACTORS = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> BOARDS = new ConcurrentHashMap<>();
    private static final AtomicInteger AUTH_STATUS = new AtomicInteger(200);
    private static final AtomicInteger AUTH_CHECKS = new AtomicInteger();
    private static final AtomicInteger BOARD_CHECKS = new AtomicInteger();
    private static final AtomicInteger AUTH_DELAY = new AtomicInteger();
    private static final AtomicInteger BOARD_DELAY = new AtomicInteger();
    private static final java.util.concurrent.ExecutorService STUB_THREADS = Executors.newVirtualThreadPerTaskExecutor();
    @TempDir static Path temp;
    private static Path keyFile;
    private static HttpServer auth;
    private static HttpServer board;
    private static ServletWebServerApplicationContext gateway;
    private static int relayPort;

    private final List<SocketProbe> sockets = new ArrayList<>();
    private final UUID producer = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();
    private final UUID boardId = UUID.randomUUID();
    private String token;

    @BeforeAll
    static void startStack() throws IOException {
        keyFile = Files.write(temp.resolve("key"), KEY);
        auth = stub("/internal/auth/session", GatewayStompRelayIntegrationTest::auth);
        board = stub("/api/v1/boards/", GatewayStompRelayIntegrationTest::board);
        relayPort = freePort();
        gateway = startGateway(relayPort);
    }

    @AfterAll
    static void stopStack() {
        if (gateway != null) gateway.close();
        if (auth != null) auth.stop(0);
        if (board != null) board.stop(0);
        STUB_THREADS.close();
        HTTP.close();
    }

    @BeforeEach
    void registerActorsAndBoards() {
        AUTH_STATUS.set(200);
        AUTH_DELAY.set(0);
        BOARD_DELAY.set(0);
        AUTH_CHECKS.set(0);
        BOARD_CHECKS.set(0);
        token = token(user, Instant.now().plusSeconds(300));
        BOARDS.put(boardId, 200);
    }

    @AfterEach
    void closeSockets() throws InterruptedException {
        sockets.forEach(probe -> probe.socket.abort());
        await(() -> count(gateway, "devflow.split.realtime.sockets") == 0
                && count(gateway, "devflow.split.realtime.subscriptions") == 0);
        ACTORS.clear();
        BOARDS.clear();
    }

    @Test
    void checksNativeAndBrowserHandshakeAndRequiresValidConnectBearer() throws Exception {
        connected(gateway, null, token, "CONNECT");
        connected(gateway, ORIGIN, token, "STOMP");
        for (String origin : List.of("https://evil.example", "null", "")) {
            assertThatThrownBy(() -> upgrade(gateway, origin)).hasCauseInstanceOf(WebSocketHandshakeException.class)
                    .satisfies(failure -> assertThat(((WebSocketHandshakeException) failure.getCause())
                            .getResponse().statusCode()).isEqualTo(403));
        }
        for (String bearer : List.of("", "not-an-access-token", "dfp_fake")) {
            var probe = upgrade(gateway, null);
            probe.send(connectFrame("CONNECT", bearer, "10000,10000"));
            assertThat(probe.next("ERROR")).contains(bearer.startsWith("dfp_")
                    ? "CREDENTIAL_TRANSPORT_MISMATCH" : "AUTH_REQUIRED");
            probe.awaitClose();
        }
    }

    @Test
    void deliversWithStompEscapingAndChecksAccessOncePerSessionAndBoardForBatch() throws Exception {
        var probe = connect();
        subscribe(probe, topic(boardId), "id\\cwith\\nlines", "sub\\r1");
        subscribe(probe, topic(boardId), "second", "sub2");
        int authBefore = AUTH_CHECKS.get();
        int boardBefore = BOARD_CHECKS.get();
        assertThat(relay("board", producer, 1, topic(boardId), null, List.of(Map.of("ok", "é"), Map.of("ok", true))))
                .isEqualTo(204);
        assertThat(probe.next("MESSAGE")).contains("subscription:id\\cwith\\nlines", "content-length:11", "{\"ok\":\"é\"}");
        assertThat(probe.next("MESSAGE")).contains("subscription:second");
        assertThat(probe.next("MESSAGE")).contains("subscription:id\\cwith\\nlines", "{\"ok\":true}");
        assertThat(probe.next("MESSAGE")).contains("subscription:second");
        assertThat(AUTH_CHECKS.get() - authBefore).isEqualTo(1);
        assertThat(BOARD_CHECKS.get() - boardBefore).isEqualTo(1);
        probe.send("UNSUBSCRIBE\nid:id\\cwith\\nlines\nreceipt:bye\\csub\n\n\0");
        assertThat(probe.next("RECEIPT")).contains("receipt-id:bye\\csub");
        assertThat(relay("board", producer, 2, topic(boardId), null, List.of(Map.of("ok", true)))).isEqualTo(204);
        assertThat(probe.next("MESSAGE")).contains("subscription:second");
        assertThat(probe.noMessage()).isTrue();
        probe.send("DISCONNECT\nreceipt:closing\n\n\0");
        assertThat(probe.next("RECEIPT")).contains("receipt-id:closing");
        probe.awaitClose();
        await(() -> count(gateway, "devflow.split.realtime.sockets") == 0 && count(gateway, "devflow.split.realtime.subscriptions") == 0);
    }

    @Test
    void refusesOutsiderForeignAndOddDestinationsAndSend() throws Exception {
        UUID outsider = UUID.randomUUID();
        BOARDS.put(outsider, 403);
        for (String destination : List.of(topic(outsider), topic(UUID.randomUUID()), topic(boardId) + "/*",
                topic(boardId) + "/", topic(boardId) + "%2fpresence", "/topic/boards/1-1-1-1-1",
                "/user/" + user + "/queue/notifications", "/queue/notifications", "/topic/unknown",
                "/topic/boards/*", "/topic/**", topic(boardId).replace("/topic", "/topic/.."))) {
            var probe = connect();
            probe.send(subscribeFrame(destination, "denied", "receipt"));
            assertThat(probe.next("ERROR")).contains("STOMP_SUBSCRIPTION_DENIED");
            probe.awaitClose();
        }
        var probe = connect();
        probe.send("SEND\ndestination:" + topic(boardId) + "\n\n\0");
        assertThat(probe.next("ERROR")).contains("STOMP_COMMAND_DENIED");
        probe.awaitClose();
        var malformed = connect();
        malformed.send(subscribeFrame(topic(boardId), "invalid\\xescape", "receipt"));
        assertThat(malformed.next("ERROR")).contains("STOMP_INVALID_FRAME");
        malformed.awaitClose();
    }

    @Test
    void relayAllowsOnlyOwnedDestinationsAndKeepsUserQueuesPrivate() throws Exception {
        var own = connect();
        var other = connected(gateway, null, token(UUID.randomUUID(), Instant.now().plusSeconds(120)), "CONNECT");
        subscribe(own, INBOX, "inbox", "own");
        subscribe(other, INBOX, "inbox", "other");
        subscribe(own, topic(boardId) + "/presence", "presence", "presence-sub");
        assertThat(relay("notification", producer, 1, INBOX, user, List.of(Map.of("changed", true)))).isEqualTo(204);
        assertThat(own.next("MESSAGE")).contains("destination:" + INBOX, "subscription:inbox");
        assertThat(other.noMessage()).isTrue();
        assertThat(relay("ai", producer, 1, INBOX, user, List.of(Map.of("changed", true)))).isEqualTo(204);
        assertThat(own.next("MESSAGE")).contains("subscription:inbox");
        assertThat(relay("board", producer, 1, topic(boardId) + "/presence", null, List.of(Map.of("online", 1))))
                .isEqualTo(204);
        assertThat(own.next("MESSAGE")).contains("subscription:presence");
        assertThat(relay("gitci", producer, 1, topic(boardId) + "/presence", null, List.of(1))).isEqualTo(403);
        assertThat(relay("board", producer, 1, INBOX, user, List.of(1))).isEqualTo(403);
        assertThat(relay("notification", producer, 1, topic(boardId), null, List.of(1))).isEqualTo(403);
        assertThat(relay("auth", producer, 1, INBOX, user, List.of(1))).isEqualTo(403);
    }

    @Test
    void privateRelayRefusesForgedExpiredReplayedOversizedAndMalformedCalls() throws Exception {
        var probe = connect();
        subscribe(probe, topic(boardId), "board", "receipt");
        byte[] body = batch(producer, 1, topic(boardId), null, List.of(Map.of("changed", true)));
        assertThat(post(port(gateway), "/relay", "board", body, KEY, Instant.now().plusSeconds(4))).isEqualTo(404);
        assertThat(post(port(gateway), "/api/relay", "board", body, KEY, Instant.now().plusSeconds(4))).isEqualTo(404);
        assertThat(post(relayPort, "/ws", "board", body, KEY, Instant.now().plusSeconds(4))).isEqualTo(404);
        assertThat(post(relayPort, "/relay", "board", body, new byte[] {1}, Instant.now().plusSeconds(4))).isEqualTo(403);
        assertThat(post(relayPort, "/relay", "board", body, KEY, Instant.now().minusSeconds(1))).isEqualTo(403);
        assertThat(post(relayPort, "/relay", "board", new byte[65_537], KEY, Instant.now().plusSeconds(4))).isEqualTo(413);
        byte[] unknown = new String(body, StandardCharsets.UTF_8).replaceFirst("^\\{", "{\"unexpected\":true,")
                .getBytes(StandardCharsets.UTF_8);
        assertThat(post(relayPort, "/relay", "board", unknown, KEY, Instant.now().plusSeconds(4))).isEqualTo(400);
        assertThat(post(relayPort, "/relay", "board", new byte[] {'{'}, KEY, Instant.now().plusSeconds(4))).isEqualTo(400);
        String valid = new String(body, StandardCharsets.UTF_8);
        for (String invalid : List.of(valid + "{}", valid.replaceFirst("^\\{", "{\"sequence\":1,"),
                valid.replaceFirst("\"sequence\":1", "\"sequence\":0"),
                valid.replaceFirst("\"sequence\":1", "\"sequence\":\"1\""),
                valid.replaceFirst("^\\{", "{\"recipientUserId\":null,"))) {
            assertThat(post(relayPort, "/relay", "board", invalid.getBytes(StandardCharsets.UTF_8), KEY,
                    Instant.now().plusSeconds(4))).as(invalid).isEqualTo(400);
        }
        // A signature binds the caller, path and body, and it may not outlive the short validity.
        var foreignCaller = request(relayPort, "/relay", "gitci", body, KEY, Instant.now().plusSeconds(4));
        assertThat(send(resign(foreignCaller, body, "board"))).isEqualTo(403);
        var otherPath = request(relayPort, "/other", "board", body, KEY, Instant.now().plusSeconds(4));
        assertThat(send(resign(otherPath, body, "board"))).isEqualTo(403);
        var otherBody = request(relayPort, "/relay", "board", unknown, KEY, Instant.now().plusSeconds(4));
        assertThat(send(resign(otherBody, body, "board"))).isEqualTo(403);
        assertThat(post(relayPort, "/relay", "board", body, KEY, Instant.now().plusSeconds(30))).isEqualTo(403);
        assertThat(send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + relayPort + "/relay"))
                .header("Content-Type", JSON_TYPE).POST(HttpRequest.BodyPublishers.ofByteArray(body)).build()))
                .isEqualTo(403);
        assertThat(probe.noMessage()).isTrue();
        HttpRequest signed = request(relayPort, "/relay", "board", body, KEY, Instant.now().plusSeconds(4));
        assertThat(send(signed)).isEqualTo(204);
        assertThat(probe.next("MESSAGE")).contains("subscription:board");
        assertThat(send(signed)).isEqualTo(409);
        assertThat(probe.noMessage()).isTrue();
    }

    @Test
    void acceptsBinaryStompFramesFromReactNative() throws Exception {
        var probe = upgrade(gateway, null);
        probe.sendBinary(connectFrame("CONNECT", token, "10000,10000"));
        assertThat(probe.next("CONNECTED")).contains("version:1.2");
        probe.sendBinary(subscribeFrame(INBOX, "inbox", "receipt"));
        assertThat(probe.next("RECEIPT")).contains("receipt-id:receipt");
        probe.sendBinary("SEND\ndestination:" + topic(boardId) + "\n\n\0");
        assertThat(probe.next("ERROR")).contains("STOMP_COMMAND_DENIED");
        probe.awaitClose();
        var malformed = upgrade(gateway, null);
        malformed.sendBinary(new byte[] {(byte) 0xc3, 0x28, 0});
        assertThat(malformed.next("ERROR")).contains("STOMP_INVALID_FRAME");
        malformed.awaitClose();
    }

    @Test
    void anUnavailableAuthAtConnectAllowsAReconnectAndADenialIsFinal() throws Exception {
        for (int status : List.of(503, 500, 401, 403)) {
            AUTH_STATUS.set(status);
            var probe = upgrade(gateway, null);
            probe.send(connectFrame("CONNECT", token, "10000,10000"));
            if (status >= 500) {
                probe.awaitRetryableClose("STOMP_AUTH_UNAVAILABLE");
            } else {
                assertThat(probe.next("ERROR")).contains("status:" + status);
                assertThat(probe.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1008);
            }
        }
        AUTH_STATUS.set(200);
        connect();
    }

    @Test
    void refusesSubscriptionsWhileAuthOrBoardIsUnavailable() throws Exception {
        for (boolean authDown : List.of(true, false)) {
            var probe = connect();
            if (authDown) AUTH_STATUS.set(503); else BOARDS.put(boardId, 503);
            probe.send(subscribeFrame(topic(boardId), "board", "receipt"));
            probe.awaitRetryableClose("STOMP_SUBSCRIPTION_DENIED");
            AUTH_STATUS.set(200);
            BOARDS.put(boardId, 200);
        }
    }

    @Test
    void countsOutcomesWithoutIdentifyingTags() throws Exception {
        double refused = total("refused");
        double delivered = total("delivered");
        double rejected = total("rejected");
        var probe = connect();
        subscribe(probe, topic(boardId), "board", "receipt");
        assertThat(count(gateway, "devflow.split.realtime.sockets")).isEqualTo(1);
        assertThat(count(gateway, "devflow.split.realtime.subscriptions")).isEqualTo(1);
        assertThat(relay("board", producer, 1, topic(boardId), null, List.of(1))).isEqualTo(204);
        probe.next("MESSAGE");
        assertThat(relay("board", producer, 1, topic(boardId), null, List.of(1))).isEqualTo(409);
        probe.send(subscribeFrame("/topic/unknown", "denied", "receipt"));
        probe.awaitClose();
        await(() -> total("delivered") == delivered + 1);
        assertThat(total("refused")).isEqualTo(refused + 1);
        assertThat(total("rejected")).isEqualTo(rejected + 1);
        assertThat(gateway.getBean(MeterRegistry.class).getMeters().stream()
                .filter(meter -> meter.getId().getName().startsWith("devflow.split.realtime."))).hasSize(7)
                .allSatisfy(meter -> assertThat(meter.getId().getTags()).isEmpty());
    }

    @Test
    void revokedSessionAndUnavailableOrLateDependenciesPreventDelivery() throws Exception {
        for (int scenario = 0; scenario < 6; scenario++) {
            UUID target = UUID.randomUUID();
            BOARDS.put(target, 200);
            var probe = connect();
            subscribe(probe, topic(target), "board", "receipt");
            switch (scenario) {
                case 0 -> AUTH_STATUS.set(401);
                case 1 -> AUTH_STATUS.set(503);
                case 2 -> BOARDS.put(target, 503);
                case 3 -> BOARDS.put(target, 404);
                case 4 -> AUTH_DELAY.set(2500);
                case 5 -> BOARD_DELAY.set(2500);
                default -> throw new AssertionError("Unknown scenario");
            }
            assertThat(relay("board", producer, 1, topic(target), null, List.of(1))).isEqualTo(204);
            probe.awaitClose();
            assertThat(probe.noMessage()).isTrue();
            AUTH_STATUS.set(200);
            AUTH_DELAY.set(0);
            BOARD_DELAY.set(0);
        }
    }

    @Test
    void gapAndProducerReplacementCloseOnlyTheirSubscribers() throws Exception {
        String affected = topic(boardId);
        UUID secondBoard = UUID.randomUUID();
        BOARDS.put(secondBoard, 200);
        String unaffected = topic(secondBoard);
        var first = connect();
        var other = connect();
        subscribe(first, affected, "board", "receipt");
        subscribe(other, unaffected, "other", "receipt");
        assertThat(relay("board", producer, 1, affected, null, List.of(1))).isEqualTo(204);
        first.next("MESSAGE");
        assertThat(relay("board", producer, 3, affected, null, List.of(3))).isEqualTo(204);
        first.awaitClose();
        assertThat(first.noMessage()).isTrue();
        var reconnect = connect();
        subscribe(reconnect, affected, "board", "receipt");
        var replacement = UUID.randomUUID();
        assertThat(relay("board", replacement, 1, affected, null, List.of(1))).isEqualTo(204);
        reconnect.awaitClose();
        assertThat(reconnect.noMessage()).isTrue();
        assertThat(relay("board", producer, 4, affected, null, List.of(4))).isEqualTo(409);
        assertThat(relay("board", producer, 1, unaffected, null, List.of(1))).isEqualTo(204);
        other.next("MESSAGE");
    }

    @Test
    void enforcesUserAndSubscriptionLimitsAndMeasuresTenSocketFanout() throws Exception {
        var viewers = new ArrayList<SocketProbe>();
        for (int i = 0; i < 10; i++) {
            String actor = i < 8 ? token : token(UUID.randomUUID(), Instant.now().plusSeconds(120));
            var probe = connected(gateway, null, actor, "CONNECT");
            subscribe(probe, topic(boardId), "board", "receipt");
            viewers.add(probe);
        }
        long start = System.nanoTime();
        assertThat(relay("gitci", producer, 1, topic(boardId), null, List.of(Map.of("ok", true)))).isEqualTo(204);
        for (var viewer : viewers) viewer.next("MESSAGE");
        System.out.printf("Gateway ten-socket fanout: %.1f ms%n", (System.nanoTime() - start) / 1_000_000.0);
        for (int i = 8; i < 16; i++) connect();
        var seventeenth = upgrade(gateway, null);
        seventeenth.send(connectFrame("CONNECT", token, "10000,10000"));
        seventeenth.awaitRetryableClose("STOMP_SOCKET_LIMIT");
        var one = viewers.getFirst();
        for (int i = 1; i < 20; i++) subscribe(one, INBOX, "inbox-" + i, "receipt");
        one.send(subscribeFrame(INBOX, "twenty-first", "receipt"));
        assertThat(one.next("ERROR")).contains("STOMP_SUBSCRIPTION_DENIED");
        one.awaitClose();
    }

    @Test
    void slowSocketClosesWhileAReadingSocketKeepsReceiving() throws Exception {
        var slow = connect();
        var fast = connect();
        subscribe(slow, topic(boardId), "slow", "receipt");
        subscribe(fast, topic(boardId), "fast", "receipt");
        slow.readMore = false;
        double initialDrops = gateway.getBean(MeterRegistry.class).get("devflow.split.realtime.dropped").counter().count();
        var large = Map.of("body", "a".repeat(56_000));
        long sequence = 1;
        for (; sequence <= 120 && count(gateway, "devflow.split.realtime.sockets") == 2; sequence++) {
            assertThat(relay("board", producer, sequence, topic(boardId), null, List.of(large))).isEqualTo(204);
            assertThat(fast.next("MESSAGE")).contains("subscription:fast");
            fast.send("\n");
        }
        await(() -> count(gateway, "devflow.split.realtime.sockets") == 1);
        assertThat(gateway.getBean(MeterRegistry.class).get("devflow.split.realtime.dropped").counter().count())
                .isGreaterThan(initialDrops);
        assertThat(relay("board", producer, sequence, topic(boardId), null, List.of(1))).isEqualTo(204);
        assertThat(fast.next("MESSAGE")).contains("subscription:fast");
    }

    @Test
    void negotiatesTenSecondHeartbeatsAndClosesExpiredTokens() throws Exception {
        var probe = upgrade(gateway, null);
        probe.send(connectFrame("CONNECT", token(user, Instant.now().plusSeconds(2)), "10000,10000"));
        assertThat(probe.next("CONNECTED")).contains("version:1.2", "heart-beat:10000,10000");
        probe.awaitClose();
    }

    @Test
    void refusesAClientThatOffersNoHeartbeat() throws Exception {
        for (String heartbeat : List.of("0,0", "0,10000", "00,10000")) {
            var probe = upgrade(gateway, null);
            probe.send(connectFrame("CONNECT", token, heartbeat));
            assertThat(probe.next("ERROR")).contains("STOMP_INVALID_HEARTBEAT", "status:400");
            probe.awaitClose();
        }
    }

    @Test
    void socketsWithoutConnectCannotBlockSignedInOnesAndFreeTheirPlacesOnClose() throws Exception {
        var viewer = connect();
        subscribe(viewer, topic(boardId), "board", "receipt");
        var waiting = new ArrayList<SocketProbe>();
        for (int i = 0; i < 16; i++) waiting.add(upgrade(gateway, null));
        await(() -> count(gateway, "devflow.split.realtime.sockets") == 17);
        // Without a trusted proxy the header is only a claim, so it does not give the client another address.
        var refused = upgrade(gateway, null, "203.0.113.7");
        refused.awaitRetryableClose("STOMP_SOCKET_LIMIT");
        assertThat(relay("board", producer, 1, topic(boardId), null, List.of(1))).isEqualTo(204);
        assertThat(viewer.next("MESSAGE")).contains("subscription:board");
        waiting.forEach(probe -> probe.socket.abort());
        await(() -> count(gateway, "devflow.split.realtime.sockets") == 1);
        connect();
    }

    @Test
    void countsTheClientAddressThatTheTrustedProxyReports() throws Exception {
        try (var proxied = startGateway(freePort(), "--devflow.split.trusted-proxies=127\\.0\\.0\\.1")) {
            for (int i = 0; i < 16; i++) upgrade(proxied, null, "203.0.113.7");
            await(() -> count(proxied, "devflow.split.realtime.sockets") == 16);
            upgrade(proxied, null, "203.0.113.7").awaitRetryableClose("STOMP_SOCKET_LIMIT");
            var other = upgrade(proxied, null, "203.0.113.8");
            other.send(connectFrame("CONNECT", token, "10000,10000"));
            assertThat(other.next("CONNECTED")).contains("version:1.2");
        }
    }

    @Test
    void heartbeatsKeepQuietSocketAliveAndShutdownClosesIt() throws Exception {
        int port = freePort();
        try (var fast = startGateway(port, "--devflow.split.stomp-heartbeat-ms=100")) {
            var live = upgrade(fast, null);
            var silent = upgrade(fast, null);
            live.send(connectFrame("CONNECT", token, "100,100"));
            silent.send(connectFrame("CONNECT", token, "100,100"));
            assertThat(live.next("CONNECTED")).contains("heart-beat:100,100");
            silent.next("CONNECTED");
            for (int periods = 0; periods < 8; periods++) {
                live.send("\n");
                assertThat(live.next("\n")).isEqualTo("\n");
            }
            silent.awaitClose();
            subscribe(live, INBOX, "inbox", "receipt");
            assertThat(count(fast, "devflow.split.realtime.sockets")).isEqualTo(1);
            fast.close();
            live.awaitClose();
        }
    }

    /** A missing header means 0,0 in STOMP 1.2: the server sends none, and nothing forbids the client to send some. */
    @Test
    void aClientWithoutTheHeartbeatHeaderStaysOnlyWhileItIsHeard() throws Exception {
        try (var fast = startGateway(freePort(), "--devflow.split.stomp-heartbeat-ms=500")) {
            String connect = connectFrame("CONNECT", token, "0,0").replace("heart-beat:0,0\n", "");
            assertThat(connect).doesNotContain("heart-beat");
            var live = upgrade(fast, null);
            var silent = upgrade(fast, null);
            live.send(connect);
            silent.send(connect);
            live.next("CONNECTED");
            silent.next("CONNECTED");
            for (int periods = 0; periods < 16; periods++) {
                Thread.sleep(100);
                live.send("\n");
            }
            silent.awaitClose();
            subscribe(live, INBOX, "inbox", "receipt");
            assertThat(count(fast, "devflow.split.realtime.sockets")).isEqualTo(1);
        }
    }

    private SocketProbe connect() throws Exception {
        return connected(gateway, null, token, "CONNECT");
    }

    private SocketProbe connected(ServletWebServerApplicationContext app, String origin, String actor, String command)
            throws Exception {
        var probe = upgrade(app, origin);
        probe.send(connectFrame(command, actor, "10000,10000"));
        assertThat(probe.next("CONNECTED")).contains("version:1.2");
        return probe;
    }

    private SocketProbe upgrade(ServletWebServerApplicationContext app, String origin) throws Exception {
        return upgrade(app, origin, null);
    }

    private SocketProbe upgrade(ServletWebServerApplicationContext app, String origin, String forwardedFor)
            throws Exception {
        SocketProbe probe = new SocketProbe();
        var request = HTTP.newWebSocketBuilder().subprotocols("v12.stomp");
        if (origin != null) request.header("Origin", origin);
        if (forwardedFor != null) request.header("X-Forwarded-For", forwardedFor);
        probe.socket = request.buildAsync(URI.create("ws://127.0.0.1:" + port(app) + "/ws"), probe)
                .get(5, TimeUnit.SECONDS);
        sockets.add(probe);
        return probe;
    }

    private static String connectFrame(String command, String bearer, String heartbeat) {
        return command + "\naccept-version:1.2\nhost:localhost\nheart-beat:" + heartbeat
                + (bearer.isEmpty() ? "" : "\nAuthorization:Bearer " + bearer) + "\n\n\0";
    }

    private static String subscribeFrame(String destination, String id, String receipt) {
        return "SUBSCRIBE\nid:" + id + "\ndestination:" + destination + "\nreceipt:" + receipt + "\n\n\0";
    }

    private static void subscribe(SocketProbe probe, String destination, String id, String receipt) throws Exception {
        probe.send(subscribeFrame(destination, id, receipt));
        assertThat(probe.next("RECEIPT")).contains("receipt-id:" + receipt);
    }

    private static String topic(UUID id) {
        return "/topic/boards/" + id;
    }

    private static String token(UUID userId, Instant expiry) {
        String payload = "{\"exp\":" + expiry.getEpochSecond() + ",\"jti\":\"" + UUID.randomUUID() + "\"}";
        String token = "e30." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.US_ASCII)) + ".test";
        ACTORS.put("Bearer " + token, userId);
        return token;
    }

    private static int relay(String caller, UUID producer, long sequence, String destination, UUID recipient,
            List<?> payloads) throws Exception {
        return post(relayPort, "/relay", caller, batch(producer, sequence, destination, recipient, payloads), KEY,
                Instant.now().plusSeconds(4));
    }

    private static byte[] batch(UUID producer, long sequence, String destination, UUID recipient,
            List<?> payloads) throws IOException {
        var value = JSON.createObjectNode().put("producerId", producer.toString()).put("sequence", sequence)
                .put("destination", destination);
        if (recipient != null) value.put("recipientUserId", recipient.toString());
        value.set("messages", JSON.valueToTree(payloads));
        return JSON.writeValueAsBytes(value);
    }

    private static int post(int port, String path, String caller, byte[] body, byte[] key, Instant deadline)
            throws Exception {
        return send(request(port, path, caller, body, key, deadline));
    }

    private static HttpRequest request(int port, String path, String caller, byte[] body, byte[] key, Instant deadline) {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", JSON_TYPE).POST(HttpRequest.BodyPublishers.ofByteArray(body));
        RequestSignature.sign(key, caller, "POST", path, deadline, null,
                name -> "Content-Type".equalsIgnoreCase(name) ? List.of(JSON_TYPE) : List.of(), body)
                .forEach(request::header);
        return request.build();
    }

    /** Replays the headers of one signed call on the relay path with another caller or body. */
    private static HttpRequest resign(HttpRequest signed, byte[] body, String caller) {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + relayPort + "/relay"))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        signed.headers().map().forEach((name, values) -> values.forEach(value ->
                request.header(name, RequestSignature.CALLER.equalsIgnoreCase(name) ? caller : value)));
        return request.build();
    }

    private static double total(String name) {
        return gateway.getBean(MeterRegistry.class).get("devflow.split.realtime." + name).counter().count();
    }

    private static int send(HttpRequest request) throws Exception {
        return HTTP.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static HttpServer stub(String path, com.sun.net.httpserver.HttpHandler handler) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 32);
        server.setExecutor(STUB_THREADS);
        server.createContext(path, handler);
        server.start();
        return server;
    }

    private static void auth(HttpExchange exchange) throws IOException {
        try (exchange) {
            AUTH_CHECKS.incrementAndGet();
            delay(AUTH_DELAY.get());
            String header = exchange.getRequestHeaders().getFirst("Authorization");
            UUID actor = header == null ? null : ACTORS.get(header);
            int status = actor == null ? 401 : AUTH_STATUS.get();
            if (status != 200) {
                exchange.sendResponseHeaders(status, -1);
                return;
            }
            byte[] response = JSON.writeValueAsBytes(Map.of("actorUserId", actor.toString(),
                    "expiresAt", Instant.now().plusSeconds(2).toString()));
            exchange.getResponseHeaders().set("Content-Type", JSON_TYPE);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
        }
    }

    private static void board(HttpExchange exchange) throws IOException {
        try (exchange) {
            BOARD_CHECKS.incrementAndGet();
            delay(BOARD_DELAY.get());
            var headers = exchange.getRequestHeaders();
            var path = exchange.getRequestURI().getRawPath();
            if (!ACTORS.containsKey(headers.getFirst("Authorization"))
                    || !"GET".equals(exchange.getRequestMethod())
                    || !"gateway".equals(headers.getFirst(RequestSignature.CALLER))
                    || headers.getFirst(RequestSignature.SIGNATURE) == null) {
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            var id = UUID.fromString(path.substring("/api/v1/boards/".length()));
            int status = BOARDS.getOrDefault(id, 404);
            byte[] answer = JSON.writeValueAsBytes(Map.of("id", id, "workspaceId", WORKSPACE));
            exchange.sendResponseHeaders(status, status == 200 ? answer.length : -1);
            if (status == 200) exchange.getResponseBody().write(answer);
        }
    }

    private static void delay(int milliseconds) {
        try {
            Thread.sleep(milliseconds);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static ServletWebServerApplicationContext startGateway(int privatePort, String... overrides) {
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Management.defaults(""));
        app.addInitializers(ctx -> {
            ctx.getBeanFactory().registerSingleton("ready", (BooleanSupplier) () -> true);
            ctx.getBeanFactory().registerSingleton("onShutdown", (Runnable) () -> {});
            ctx.getBeanFactory().registerSingleton("splitMeters", new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
        });
        var args = new ArrayList<>(List.of("--server.port=0", "--management.server.port=-1",
                "--spring.main.banner-mode=off", "--spring.threads.virtual.enabled=true",
                "--devflow.split.internal-secret-file=" + keyFile, "--devflow.split.relay-port=" + privatePort,
                "--devflow.split.auth-url=http://127.0.0.1:" + auth.getAddress().getPort(),
                "--devflow.split.board-url=http://127.0.0.1:" + board.getAddress().getPort()));
        args.addAll(List.of(overrides));
        return (ServletWebServerApplicationContext) app.run(args.toArray(String[]::new));
    }

    private static int port(ServletWebServerApplicationContext app) {
        return app.getWebServer().getPort();
    }

    private static int freePort() throws IOException {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static double count(ServletWebServerApplicationContext app, String name) {
        return app.getBean(MeterRegistry.class).get(name).gauge().value();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < until) Thread.sleep(10);
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private static final class SocketProbe implements WebSocket.Listener {
        final BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        final CompletableFuture<Integer> closed = new CompletableFuture<>();
        volatile String closeReason;
        final StringBuilder incoming = new StringBuilder();
        WebSocket socket;
        volatile boolean readMore = true;

        void send(String frame) throws Exception {
            socket.sendText(frame, true).get(5, TimeUnit.SECONDS);
        }

        void sendBinary(String frame) throws Exception {
            sendBinary(frame.getBytes(StandardCharsets.UTF_8));
        }

        void sendBinary(byte[] frame) throws Exception {
            socket.sendBinary(ByteBuffer.wrap(frame), true).get(5, TimeUnit.SECONDS);
        }

        String next(String command) throws InterruptedException {
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < until) {
                String frame = frames.poll(Math.max(1, until - System.nanoTime()), TimeUnit.NANOSECONDS);
                if ("\n".equals(frame) && !"\n".equals(command)) continue;
                assertThat(frame).as("Expected STOMP %s", command).isNotNull();
                assertThat(frame).startsWith(command + ("\n".equals(command) ? "" : "\n"));
                return frame;
            }
            throw new AssertionError("Timed out waiting for STOMP " + command);
        }

        boolean noMessage() throws InterruptedException {
            Thread.sleep(100);
            return frames.stream().noneMatch(frame -> frame.startsWith("MESSAGE\n"));
        }

        void awaitClose() throws Exception {
            closed.get(5, TimeUnit.SECONDS);
        }

        /** The web client gives up on an ERROR frame and reconnects after a plain close. */
        void awaitRetryableClose(String code) throws Exception {
            assertThat(closed.get(5, TimeUnit.SECONDS)).isEqualTo(1013);
            assertThat(closeReason).isEqualTo(code);
            assertThat(frames).noneMatch(frame -> frame.startsWith("ERROR"));
        }

        @Override
        public java.util.concurrent.CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            incoming.append(data);
            if (last) {
                frames.add(incoming.toString());
                incoming.setLength(0);
            }
            if (readMore) socket.request(1);
            return null;
        }

        @Override
        public java.util.concurrent.CompletionStage<?> onClose(WebSocket socket, int statusCode, String reason) {
            closeReason = reason;
            closed.complete(statusCode);
            return null;
        }
    }
}
