package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

/**
 * Ports BoardPresenceStompIntegrationTest to the split gateway. The stub Board answers access reads, records viewers
 * and sends a snapshot back through the signed relay, as the real Board does.
 */
class GatewayPresenceIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
    private static final UUID WORKSPACE = UUID.randomUUID();
    @TempDir Path temp;

    private final Map<String, UUID> actors = new ConcurrentHashMap<>();
    private final Set<UUID> members = ConcurrentHashMap.newKeySet();
    private final Map<UUID, UUID> watching = new ConcurrentHashMap<>();
    private final List<RealtimeViewer> announced = new CopyOnWriteArrayList<>();
    private final List<Client> clients = new ArrayList<>();
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private final UUID boardId = UUID.randomUUID();
    private final String topic = "/topic/boards/" + boardId;
    private final UUID alice = member();
    private final UUID bob = member();
    private volatile int boardFailure;
    private final java.util.concurrent.atomic.AtomicInteger boardReads = new java.util.concurrent.atomic.AtomicInteger();
    private volatile int authFailure;
    private HttpServer stub;
    private RealtimeRelay board;
    private ServletWebServerApplicationContext gateway;

    @BeforeEach
    void start() throws IOException {
        int relayPort;
        try (var free = new ServerSocket(0)) {
            relayPort = free.getLocalPort();
        }
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 32);
        stub.setExecutor(threads);
        stub.createContext("/internal/auth/session", this::session);
        stub.createContext("/api/v1/boards/", this::boardRead);
        stub.createContext("/presence", this::presence);
        stub.start();
        String origin = "http://127.0.0.1:" + stub.getAddress().getPort();
        board = new RealtimeRelay("board", URI.create("http://127.0.0.1:" + relayPort + "/relay"), KEY,
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Management.defaults(""));
        app.addInitializers(ctx -> {
            ctx.getBeanFactory().registerSingleton("ready", (BooleanSupplier) () -> true);
            ctx.getBeanFactory().registerSingleton("onShutdown", (Runnable) () -> {});
            ctx.getBeanFactory().registerSingleton("splitMeters",
                    new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
        });
        gateway = (ServletWebServerApplicationContext) app.run("--server.port=0", "--management.server.port=-1",
                "--spring.main.banner-mode=off", "--spring.threads.virtual.enabled=true",
                "--devflow.split.internal-secret-file=" + Files.write(temp.resolve("key"), KEY),
                "--devflow.split.relay-port=" + relayPort, "--devflow.split.stomp-heartbeat-ms=200",
                "--devflow.split.auth-url=" + origin, "--devflow.split.board-url=" + origin,
                "--devflow.split.presence-url=" + origin + "/presence");
    }

    @AfterEach
    void stop() {
        clients.forEach(client -> client.socket.abort());
        gateway.close();
        board.close();
        stub.stop(0);
        threads.close();
        http.close();
    }

    @Test
    void joinSecondTabAndLeaveReachTheOtherViewers() throws Exception {
        var aliceTab = connect(alice);
        aliceTab.subscribe(topic + "/presence", "presence");
        await(() -> aliceTab.latestUsers().equals(users(alice)));

        var bobTab = connect(bob);
        bobTab.subscribe(topic + "/presence", "presence");
        await(() -> aliceTab.latestUsers().equals(users(alice, bob)) && bobTab.latestUsers().equals(users(alice, bob)));

        var secondTab = connect(bob);
        secondTab.subscribe(topic + "/presence", "presence");
        await(() -> watching.size() == 3);
        secondTab.send("DISCONNECT\nreceipt:bye\n\n\0");
        await(() -> watching.size() == 2);
        assertThat(aliceTab.latestUsers()).isEqualTo(users(alice, bob));

        bobTab.send("UNSUBSCRIBE\nid:presence\n\n\0");
        await(() -> aliceTab.latestUsers().equals(users(alice)));
        aliceTab.socket.abort();
        await(watching::isEmpty);
    }

    @Test
    void announcesOnlyVerifiedValuesAndRenewsThemWithEveryHeartbeat() throws Exception {
        var tab = connect(alice);
        tab.subscribe(topic + "/presence", "chosen-by-the-client");
        await(() -> announced.size() >= 3);
        var first = announced.getFirst();
        assertThat(first.present()).isTrue();
        assertThat(first.workspaceId()).isEqualTo(WORKSPACE);
        assertThat(first.userId()).isEqualTo(alice);
        assertThat(first.expiresAt()).isEqualTo(tab.expiry);
        assertThat(announced).allMatch(first::equals);

        // A board topic subscription alone is no presence.
        int before = watching.size();
        connect(bob).subscribe(topic, "hints");
        Thread.sleep(500);
        assertThat(watching).hasSize(before);
    }

    @Test
    void outsiderGetsNeitherHintNorPresence() throws Exception {
        for (String destination : List.of(topic, topic + "/presence")) {
            UUID mallory = UUID.randomUUID();
            var outsider = connect(mallory);
            outsider.send("SUBSCRIBE\nid:1\ndestination:" + destination + "\n\n\0");
            outsider.awaitClose();
            assertThat(outsider.frames.getLast()).contains("STOMP_SUBSCRIPTION_DENIED");
            assertThat(announced).noneMatch(viewer -> viewer.userId().equals(mallory));
            board.publish(topic, null, Map.of("n", 1));
            Thread.sleep(150);
            assertThat(outsider.messages()).isEmpty();
        }
        var spoofer = connect(alice);
        spoofer.send("SEND\ndestination:" + topic + "/presence\n\n\0");
        spoofer.awaitClose();
        assertThat(spoofer.frames.getLast()).contains("STOMP_COMMAND_DENIED");
        assertThat(announced).isEmpty();
    }

    @Test
    void aRemovedMemberGetsNoSecondHint() throws Exception {
        var staying = connect(alice);
        var removed = connect(bob);
        staying.subscribe(topic, "hints");
        removed.subscribe(topic, "hints");
        board.publish(topic, null, Map.of("n", 1));
        await(() -> staying.messages().size() == 1 && removed.messages().size() == 1);
        members.remove(bob);
        board.publish(topic, null, Map.of("n", 2));
        await(() -> staying.messages().size() == 2);
        removed.awaitClose();
        assertThat(removed.messages()).hasSize(1);
    }

    @Test
    void aRemovedMemberLeavesPresenceWithTheNextHeartbeatWithoutAnyFrame() throws Exception {
        var aliceTab = connect(alice);
        aliceTab.subscribe(topic + "/presence", "presence");
        var bobTab = connect(bob);
        bobTab.subscribe(topic + "/presence", "presence");
        await(() -> aliceTab.latestUsers().equals(users(alice, bob)));
        members.remove(bob);
        bobTab.awaitClose();
        await(() -> aliceTab.latestUsers().equals(users(alice)));
    }

    @Test
    void anUnavailableBoardStopsRenewalsButKeepsTheSocket() throws Exception {
        var tab = connect(alice);
        tab.subscribe(topic + "/presence", "presence");
        await(() -> announced.size() >= 2);
        boardFailure = 503;
        Thread.sleep(300);
        int stopped = announced.size();
        Thread.sleep(600);
        assertThat(announced).hasSize(stopped);
        assertThat(tab.closed).isNotDone();
        boardFailure = 0;
        await(() -> announced.size() > stopped);
        assertThat(announced).allMatch(RealtimeViewer::present);
    }

    @Test
    void anUnreachablePresenceOwnerDoesNotDisturbSubscriptions() throws Exception {
        stub.removeContext("/presence");
        var tab = connect(alice);
        tab.subscribe(topic + "/presence", "presence");
        tab.subscribe(topic, "hints");
        board.publish(topic, null, Map.of("n", 1));
        await(() -> tab.messages().size() == 1);
    }

    @Test
    void aQuietSocketClosesSoonAfterItsOwnSessionEnds() throws Exception {
        var idle = connect(alice);
        var inbox = connect(alice);
        inbox.subscribe(RealtimeTarget.NOTIFICATIONS, "inbox");
        var hints = connect(alice);
        hints.subscribe(topic, "hints");
        var otherSession = connect(alice);
        otherSession.subscribe(RealtimeTarget.NOTIFICATIONS, "inbox");

        for (var ended : List.of(idle, inbox, hints)) actors.remove(ended.token);
        for (var ended : List.of(idle, inbox, hints)) {
            assertThat(ended.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1008);
            assertThat(ended.messages()).isEmpty();
        }
        Thread.sleep(400);
        assertThat(otherSession.closed).isNotDone();
    }

    @Test
    void aRemovedMemberLosesAQuietBoardSubscription() throws Exception {
        var staying = connect(alice);
        staying.subscribe(topic, "hints");
        var removed = connect(bob);
        removed.subscribe(topic, "hints");
        var withoutBoard = connect(bob);
        withoutBoard.subscribe(RealtimeTarget.NOTIFICATIONS, "inbox");
        members.remove(bob);
        assertThat(removed.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1008);
        Thread.sleep(400);
        assertThat(staying.closed).isNotDone();
        assertThat(withoutBoard.closed).isNotDone();
    }

    @Test
    void oneSocketCostsOneBoardReadAndOnePresencePerCheck() throws Exception {
        var tab = connect(alice);
        tab.subscribe(topic + "/presence", "presence");
        tab.subscribe(topic, "hints");
        tab.subscribe(topic, "hints-again");
        await(() -> announced.size() >= 2);
        int reads = boardReads.get();
        int renewals = announced.size();
        await(() -> announced.size() >= renewals + 3);
        // Every second check also renews, so three renewals come with about six reads and not with eighteen.
        assertThat(boardReads.get() - reads).isBetween(4, 9);

        tab.send("SUBSCRIBE\nid:presence-again\ndestination:" + topic + "/presence\n\n\0");
        tab.awaitClose();
        assertThat(tab.frames.getLast()).contains("STOMP_SUBSCRIPTION_DENIED");
        assertThat(announced.stream().map(RealtimeViewer::subscriptionId).distinct()).hasSize(1);
    }

    @Test
    void aShortOutageKeepsQuietSocketsAndTheNextCheckStillEndsThem() throws Exception {
        var inbox = connect(alice);
        inbox.subscribe(RealtimeTarget.NOTIFICATIONS, "inbox");
        var hints = connect(alice);
        hints.subscribe(topic, "hints");
        authFailure = 503;
        Thread.sleep(500);
        authFailure = 0;
        boardFailure = 503;
        Thread.sleep(500);
        assertThat(inbox.closed).isNotDone();
        assertThat(hints.closed).isNotDone();
        boardFailure = 0;
        actors.remove(inbox.token);
        members.remove(alice);
        assertThat(inbox.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1008);
        assertThat(hints.closed.get(5, TimeUnit.SECONDS)).isEqualTo(1008);
    }

    private UUID member() {
        UUID id = UUID.randomUUID();
        members.add(id);
        return id;
    }

    private static Set<String> users(UUID... ids) {
        return List.of(ids).stream().map(UUID::toString).collect(Collectors.toCollection(TreeSet::new));
    }

    private void session(HttpExchange exchange) throws IOException {
        try (exchange) {
            UUID actor = actors.get(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, authFailure != 0 ? authFailure : actor == null ? 401 : 200, Map.of("actorUserId", String.valueOf(actor),
                    "expiresAt", Instant.now().plusSeconds(2).toString()));
        }
    }

    private void boardRead(HttpExchange exchange) throws IOException {
        try (exchange) {
            UUID actor = actors.get(exchange.getRequestHeaders().getFirst("Authorization"));
            boardReads.incrementAndGet();
            boolean allowed = members.contains(actor) && exchange.getRequestURI().getPath().endsWith(boardId.toString());
            respond(exchange, boardFailure != 0 ? boardFailure : allowed ? 200 : 404,
                    Map.of("id", boardId, "workspaceId", WORKSPACE));
        }
    }

    private void presence(HttpExchange exchange) throws IOException {
        try (exchange) {
            byte[] body = exchange.getRequestBody().readAllBytes();
            boolean signed = RequestSignature.verify(KEY, "gateway", "POST", "/presence",
                    name -> exchange.getRequestHeaders().getOrDefault(name, List.of()), body);
            var batch = signed ? RealtimeRelayBatch.decode(body) : null;
            if (batch == null || !batch.target().equals(RealtimeTarget.presence(boardId))) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            for (String message : batch.messages()) {
                var viewer = RealtimeViewer.parse(message);
                announced.add(viewer);
                var before = Set.copyOf(watching.values());
                if (viewer.present()) watching.put(viewer.subscriptionId(), viewer.userId());
                else watching.remove(viewer.subscriptionId());
                Collection<UUID> after = Set.copyOf(watching.values());
                if (!before.equals(after)) board.publish(topic + "/presence", null, Map.of("activeUserIds", after));
            }
            exchange.sendResponseHeaders(204, -1);
        }
    }

    private static void respond(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.sendResponseHeaders(status, status == 200 ? bytes.length : -1);
        if (status == 200) exchange.getResponseBody().write(bytes);
    }

    private Client connect(UUID actor) throws Exception {
        var client = new Client();
        client.expiry = Instant.ofEpochSecond(Instant.now().plusSeconds(300).getEpochSecond());
        String claims = "{\"exp\":" + client.expiry.getEpochSecond() + ",\"jti\":\"" + UUID.randomUUID() + "\"}";
        String token = "Bearer e30." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(claims.getBytes(StandardCharsets.US_ASCII)) + ".test";
        actors.put(token, actor);
        client.token = token;
        client.socket = http.newWebSocketBuilder().subprotocols("v12.stomp").buildAsync(
                URI.create("ws://127.0.0.1:" + gateway.getWebServer().getPort() + "/ws"), client).get(5, TimeUnit.SECONDS);
        clients.add(client);
        client.send("CONNECT\naccept-version:1.2\nheart-beat:10000,0\nAuthorization:" + token + "\n\n\0");
        await(() -> client.has("CONNECTED\n"));
        return client;
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < until) Thread.sleep(10);
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private static final class Client implements WebSocket.Listener {
        final List<String> frames = new CopyOnWriteArrayList<>();
        final CompletableFuture<Integer> closed = new CompletableFuture<>();
        private final StringBuilder incoming = new StringBuilder();
        WebSocket socket;
        Instant expiry;
        String token;

        void send(String frame) throws Exception {
            socket.sendText(frame, true).get(5, TimeUnit.SECONDS);
        }

        void subscribe(String destination, String id) throws Exception {
            String receipt = UUID.randomUUID().toString();
            send("SUBSCRIBE\nid:" + id + "\ndestination:" + destination + "\nreceipt:" + receipt + "\n\n\0");
            await(() -> has("RECEIPT\nreceipt-id:" + receipt));
        }

        boolean has(String prefix) {
            return frames.stream().anyMatch(frame -> frame.startsWith(prefix));
        }

        List<JsonNode> messages() {
            return frames.stream().filter(frame -> frame.startsWith("MESSAGE\n")).map(frame -> {
                try {
                    return JSON.readTree(frame.substring(frame.indexOf("\n\n") + 2, frame.length() - 1));
                } catch (IOException malformed) {
                    throw new AssertionError(malformed);
                }
            }).toList();
        }

        Set<String> latestUsers() {
            var messages = messages();
            var users = new TreeSet<String>();
            if (!messages.isEmpty()) messages.getLast().path("activeUserIds").forEach(id -> users.add(id.asText()));
            return users;
        }

        void awaitClose() throws Exception {
            closed.get(5, TimeUnit.SECONDS);
        }

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            incoming.append(data);
            if (last) {
                frames.add(incoming.toString());
                incoming.setLength(0);
            }
            socket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket socket, int status, String reason) {
            closed.complete(status);
            return null;
        }
    }
}
