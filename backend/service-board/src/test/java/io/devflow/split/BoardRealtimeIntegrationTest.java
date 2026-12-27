package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/** The real Board owner and its PostgreSQL behind a gateway, with a stub Auth and a stub relay receiver. */
@ExtendWith(OutputCaptureExtension.class)
class BoardRealtimeIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_board");
    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID ALICE = UUID.randomUUID();
    private static final UUID BOB = UUID.randomUUID();
    private static final AtomicLong OFFSET_SECONDS = new AtomicLong();
    private static final Clock CLOCK = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.now().plusSeconds(OFFSET_SECONDS.get());
        }
    };

    private enum GatewayState { HEALTHY, SLOW, REFUSING, DOWN }

    /** Relay batches by destination, in arrival order. */
    private static final Map<String, List<JsonNode>> RELAYED = new ConcurrentHashMap<>();
    private static final Set<String> FORMER_MEMBERS = ConcurrentHashMap.newKeySet();
    private static volatile boolean memberAnswers = true;
    private static volatile GatewayState gatewayState = GatewayState.HEALTHY;

    @TempDir static Path temp;
    private static JdbcTemplate jdbc;
    private static HttpServer stub;
    private static HttpServer privatePort;
    private static BoardRealtimeRelay realtime;
    private static SimpleMeterRegistry meters;
    private static ServletWebServerApplicationContext owner;
    private static ServletWebServerApplicationContext gateway;

    private final UUID gatewayProducer = UUID.randomUUID();
    private long sequence;
    private String board;
    private String todo;
    private String done;

    @BeforeAll
    static void startStack() throws IOException {
        POSTGRES.start();
        var data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        jdbc.execute("CREATE EXTENSION pg_trgm");
        Database.configureFlyway(data, "classpath:db/migration").migrate();
        // Fails inside COMMIT, after the service has already done everything else.
        jdbc.execute("""
                CREATE FUNCTION refuse_doomed_task() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    IF NEW.title = 'doomed' THEN RAISE EXCEPTION 'refused at commit'; END IF;
                    RETURN NULL;
                END $$;
                CREATE CONSTRAINT TRIGGER refuse_doomed_task AFTER INSERT OR UPDATE ON tasks
                DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION refuse_doomed_task()
                """);

        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 64);
        stub.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        stub.createContext("/internal/auth/", BoardRealtimeIntegrationTest::authDecision);
        stub.createContext("/relay", BoardRealtimeIntegrationTest::relay);
        stub.start();
        String origin = "http://127.0.0.1:" + stub.getAddress().getPort();
        meters = new SimpleMeterRegistry();
        realtime = new BoardRealtimeRelay(new RealtimeRelay("board", URI.create(origin + "/relay"), KEY, meters), KEY,
                (workspace, id) -> BoardApplication.boardInWorkspace(jdbc, workspace, id), meters, CLOCK);
        privatePort = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 32);
        privatePort.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        realtime.register(privatePort);
        privatePort.start();

        String key = "--devflow.split.internal-secret-file=" + Files.write(temp.resolve("split.key"), KEY);
        String authUrl = "--devflow.split.auth-url=" + origin;
        owner = start("board", data, authUrl, key);
        gateway = start("", data, authUrl, key,
                "--devflow.split.board-url=http://127.0.0.1:" + owner.getWebServer().getPort());
    }

    @AfterAll
    static void stopStack() {
        if (gateway != null) gateway.close();
        if (owner != null) owner.close();
        if (realtime != null) realtime.close();
        if (privatePort != null) privatePort.stop(0);
        if (stub != null) stub.stop(0);
        HTTP.close();
        POSTGRES.close();
    }

    @BeforeEach
    void createBoard() throws Exception {
        gatewayState = GatewayState.HEALTHY;
        FORMER_MEMBERS.clear();
        memberAnswers = true;
        OFFSET_SECONDS.set(0);
        board = write(UUID.randomUUID(), "POST", "/api/v1/boards", "{\"workspaceId\":\"" + WORKSPACE + "\",\"name\":\"Live\"}", 201)
                .path("id").asText();
        todo = column("Ready", "TODO");
        done = column("Shipped", "DONE");
        await(() -> hints().size() >= 2);
        RELAYED.clear();
    }

    @Test
    void writesSendTheMonolithHintOncePerCommit() throws Exception {
        String task = task("Secret plan");
        await(() -> !hints().isEmpty());
        JsonNode created = hints().getFirst();
        assertThat(created.fieldNames()).toIterable().containsExactlyInAnyOrder("schemaVersion", "eventId", "type",
                "boardId", "occurredAt", "correlationId", "actorId", "data");
        assertThat(created.path("schemaVersion").asInt()).isEqualTo(1);
        assertThat(created.path("type").asText()).isEqualTo("CARD_CREATED");
        assertThat(created.path("boardId").asText()).isEqualTo(board);
        assertThat(created.path("actorId").asText()).isEqualTo(ALICE.toString());
        assertThat(Instant.parse(created.path("occurredAt").asText())).isBeforeOrEqualTo(Instant.now());
        assertThat(created.path("data").fieldNames()).toIterable().containsExactlyInAnyOrder("taskId", "columnId",
                "sourceColumnId", "destinationColumnId", "fromPosition", "toPosition", "affectedColumnIds",
                "changedFields", "refresh");
        assertThat(created.path("data").path("taskId").asText()).isEqualTo(task);
        assertThat(created.toString()).doesNotContain("Secret plan");

        write("PATCH", "/api/v1/tasks/" + task + "/move", "{\"columnId\":\"" + done + "\",\"position\":0}", 200);
        await(() -> hints().size() == 2);
        JsonNode moved = hints().getLast();
        assertThat(moved.path("type").asText()).isEqualTo("CARD_MOVED");
        assertThat(moved.path("data").path("sourceColumnId").asText()).isEqualTo(todo);
        assertThat(moved.path("data").path("destinationColumnId").asText()).isEqualTo(done);
        Thread.sleep(200);
        assertThat(hints()).hasSize(2);
    }

    @Test
    void aRolledBackOrRefusedWriteSendsNoHint() throws Exception {
        write("POST", "/api/v1/columns/" + todo + "/tasks", "{\"title\":\"doomed\"}", -1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tasks WHERE title='doomed'", Integer.class)).isZero();
        write("POST", "/api/v1/columns/" + todo + "/tasks", "{\"title\":\"\"}", 400);
        // The next hint is the first one, so nothing was queued before it.
        String task = task("accepted");
        await(() -> !hints().isEmpty());
        assertThat(hints().getFirst().path("data").path("taskId").asText()).isEqualTo(task);
    }

    @Test
    void aGatewayThatIsDownSlowOrRefusingNeitherFailsNorSlowsTheWrite() throws Exception {
        for (int i = 0; i < 10; i++) rename("warm-up " + i);
        var medians = new LinkedHashMap<GatewayState, Long>();
        for (var state : GatewayState.values()) {
            gatewayState = state;
            var millis = new ArrayList<Long>();
            for (int i = 0; i < 15; i++) millis.add(rename(state + " " + i));
            medians.put(state, millis.stream().sorted().toList().get(7));
        }
        System.out.println("board write median ms by gateway state " + medians);
        // A write that waited for the slow gateway would take two seconds longer. A busy machine explains less.
        assertThat(medians.values()).allMatch(median -> median < medians.get(GatewayState.HEALTHY) + 1000);
        assertThat(meters.counter("devflow.split.realtime.sender.dropped").count()).isPositive();
        gatewayState = GatewayState.HEALTHY;
    }

    @Test
    void joinSecondTabAndLeaveSendMonolithSnapshotsAndFeedTheRestSnapshot() throws Exception {
        var alice = viewer(ALICE);
        var bob = viewer(BOB);
        var bobSecond = viewer(BOB);
        assertThat(announce(alice)).isEqualTo(204);
        await(() -> snapshots().size() == 1);
        assertThat(snapshots().getFirst().fieldNames()).toIterable()
                .containsExactlyInAnyOrder("boardId", "activeUserIds", "memberCount", "updatedAt");
        assertThat(snapshots().getFirst().path("boardId").asText()).isEqualTo(board);
        assertThat(users(snapshots().getFirst())).containsExactly(ALICE.toString());

        announce(bob);
        announce(bobSecond);
        announce(alice, bob, bobSecond);
        assertThat(rest()).isEqualTo(sorted(ALICE, BOB));
        announce(gone(bobSecond));
        assertThat(rest()).isEqualTo(sorted(ALICE, BOB));
        announce(gone(bob));
        assertThat(rest()).isEqualTo(sorted(ALICE));
        announce(gone(bob));
        await(() -> snapshots().size() == 3);
        Thread.sleep(200);
        assertThat(snapshots()).as("one frame per change of the visible users").hasSize(3);
        assertThat(users(snapshots().get(1))).isEqualTo(sorted(ALICE, BOB));
        assertThat(snapshots().get(1).path("memberCount").asInt()).isEqualTo(2);
        assertThat(users(snapshots().get(2))).isEqualTo(sorted(ALICE));
        announce(gone(alice));
        await(() -> snapshots().size() == 4);
        assertThat(users(snapshots().get(3))).isEmpty();
    }

    @Test
    void aLostSnapshotIsSentAgainWithTheLatestViewers() throws Exception {
        var alice = viewer(ALICE);
        var bob = viewer(BOB);
        announce(alice, bob);
        await(() -> !snapshots().isEmpty() && users(snapshots().getLast()).equals(sorted(ALICE, BOB)));
        gatewayState = GatewayState.REFUSING;
        double lost = meters.counter("devflow.split.realtime.sender.dropped").count();
        announce(gone(bob));
        await(() -> meters.counter("devflow.split.realtime.sender.dropped").count() > lost);
        var carol = viewer(UUID.randomUUID());
        announce(carol);
        // Long enough for this snapshot to be refused as well, if it was sent.
        Thread.sleep(500);
        int before = snapshots().size();
        gatewayState = GatewayState.HEALTHY;
        OFFSET_SECONDS.set(6);
        // No further join, leave or renewal happens.
        await(() -> snapshots().size() > before);
        assertThat(users(snapshots().getLast())).isEqualTo(sorted(ALICE, carol.userId()));
        Thread.sleep(1500);
        assertThat(snapshots()).as("one snapshot repairs both changes").hasSize(before + 1);
    }

    @Test
    void aBurstOfJoinsKeepsOneSnapshotWaitingAndLeavesRoomForHints() throws Exception {
        gatewayState = GatewayState.SLOW;
        double lost = meters.counter("devflow.split.realtime.sender.dropped").count();
        var viewers = new ArrayList<RealtimeViewer>();
        for (int i = 0; i < 150; i++) viewers.add(viewer(UUID.randomUUID()));
        announce(viewers.toArray(RealtimeViewer[]::new));
        String task = task("during the burst");
        gatewayState = GatewayState.HEALTHY;
        await(() -> !snapshots().isEmpty() && snapshots().getLast().path("memberCount").asInt() == 150);
        await(() -> hints().stream().anyMatch(hint -> hint.path("data").path("taskId").asText().equals(task)));
        assertThat(snapshots()).hasSizeLessThan(10);
        assertThat(meters.counter("devflow.split.realtime.sender.dropped").count()).isEqualTo(lost);
    }

    @Test
    void theRestSnapshotAsksAuthAboutEveryViewer(CapturedOutput output) throws Exception {
        announce(viewer(ALICE), viewer(BOB));
        assertThat(rest()).isEqualTo(sorted(ALICE, BOB));
        FORMER_MEMBERS.add(BOB.toString());
        assertThat(rest()).isEqualTo(sorted(ALICE));
        assertThat(output.getAll()).doesNotContain("Workspace membership check failed",
                "Presence membership verification unavailable");

        memberAnswers = false;
        announce(viewer(BOB));
        write("GET", "/api/v1/boards/" + board + "/presence", null, 503);
    }

    @Test
    void viewersDisappearThirtySecondsAfterTheLastRenewal() throws Exception {
        var alice = viewer(ALICE);
        var bob = viewer(BOB);
        announce(alice, bob);
        OFFSET_SECONDS.set(20);
        announce(alice);
        OFFSET_SECONDS.set(27);
        Thread.sleep(1500);
        assertThat(rest()).isEqualTo(sorted(ALICE, BOB));
        assertThat(snapshots()).as("one per join, none for the renewal").hasSize(2);
        OFFSET_SECONDS.set(31);
        await(() -> snapshots().size() == 3);
        assertThat(users(snapshots().getLast())).containsExactly(ALICE.toString());
        assertThat(rest()).isEqualTo(sorted(ALICE));
        // Nothing is heard from the gateway any more.
        OFFSET_SECONDS.set(51);
        await(() -> snapshots().size() == 4);
        assertThat(users(snapshots().getLast())).isEmpty();
        assertThat(rest()).isEmpty();
    }

    @Test
    void presenceEndsWithTheSessionEvenWhenTheLeaseIsLonger() throws Exception {
        announce(new RealtimeViewer(true, WORKSPACE, ALICE, UUID.randomUUID(), UUID.randomUUID(),
                Instant.now().plusSeconds(5)));
        announce(new RealtimeViewer(true, WORKSPACE, BOB, UUID.randomUUID(), UUID.randomUUID(),
                Instant.now().minusSeconds(1)));
        await(() -> snapshots().size() == 1);
        assertThat(users(snapshots().getFirst())).containsExactly(ALICE.toString());
        OFFSET_SECONDS.set(6);
        await(() -> snapshots().size() == 2);
        assertThat(users(snapshots().getLast())).isEmpty();
    }

    @Test
    void presenceAcceptsOnlyFreshSignedMessagesOfTheGatewayForTheRightWorkspace() throws Exception {
        var alice = viewer(ALICE);
        String topic = "/topic/boards/" + board + "/presence";
        byte[] join = batch(1, topic, alice);
        assertThat(post("gateway", KEY, join, "POST")).isEqualTo(204);
        assertThat(post("gateway", KEY, join, "POST")).as("replay").isEqualTo(409);
        assertThat(post("gateway", KEY, batch(1, topic, gone(alice)), "POST")).as("old sequence").isEqualTo(409);
        for (String caller : List.of("board", "gitci", "notification", "ai")) {
            assertThat(post(caller, KEY, batch(2, topic, alice), "POST")).as(caller).isEqualTo(403);
        }
        byte[] otherKey = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
        assertThat(post("gateway", otherKey, batch(2, topic, alice), "POST")).isEqualTo(403);
        assertThat(post("gateway", null, batch(2, topic, alice), "POST")).isEqualTo(403);
        assertThat(post("gateway", KEY, batch(2, "/topic/boards/" + board, alice), "POST")).isEqualTo(403);
        assertThat(post("gateway", KEY, batch(2, topic, Map.of("present", true)), "POST")).isEqualTo(400);
        assertThat(post("gateway", KEY, "{}".getBytes(StandardCharsets.UTF_8), "POST")).isEqualTo(400);
        assertThat(post("gateway", KEY, new byte[RealtimeRelayBatch.MAX_BYTES + 1], "POST")).isEqualTo(413);
        assertThat(post("gateway", KEY, batch(2, topic, alice), "PUT")).isEqualTo(405);

        var foreign = new RealtimeViewer(true, UUID.randomUUID(), BOB, UUID.randomUUID(), UUID.randomUUID(),
                Instant.now().plusSeconds(300));
        assertThat(post("gateway", KEY, batch(2, topic, foreign), "POST")).isEqualTo(403);
        assertThat(post("gateway", KEY, batch(2, "/topic/boards/" + UUID.randomUUID() + "/presence", alice), "POST"))
                .isEqualTo(403);
        assertThat(rest()).isEqualTo(sorted(ALICE));
        assertThat(meters.counter("devflow.split.realtime.presence.rejected").count()).isGreaterThanOrEqualTo(10);
    }

    private String column(String name, String category) throws Exception {
        return write(UUID.randomUUID(), "POST", "/api/v1/boards/" + board + "/columns",
                "{\"name\":\"" + name + "\",\"statusCategory\":\"" + category + "\"}", 201).path("id").asText();
    }

    private String task(String title) throws Exception {
        return write("POST", "/api/v1/columns/" + todo + "/tasks", "{\"title\":\"" + title + "\"}", 201)
                .path("id").asText();
    }

    private long rename(String name) throws Exception {
        long start = System.nanoTime();
        // Another member each time, because Board limits the changes of one user.
        write(UUID.randomUUID(), "PATCH", "/api/v1/boards/" + board, "{\"name\":\"" + name + "\"}", 200);
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    /** An expected status of -1 stands for any server error. */
    private static JsonNode write(String method, String path, String body, int expected) throws Exception {
        return write(ALICE, method, path, body, expected);
    }

    private static JsonNode write(UUID actor, String method, String path, String body, int expected) throws Exception {
        var response = HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                        + gateway.getWebServer().getPort() + path)).header("Authorization", "Bearer " + actor)
                .header("Content-Type", "application/json").timeout(Duration.ofSeconds(10))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        if (expected == -1) assertThat(response.statusCode()).as(path).isGreaterThanOrEqualTo(400);
        else assertThat(response.statusCode()).as(path + " " + response.body()).isEqualTo(expected);
        return JSON.readTree(response.body());
    }

    private List<String> rest() throws Exception {
        return users(write("GET", "/api/v1/boards/" + board + "/presence", null, 200));
    }

    private List<JsonNode> hints() {
        return RELAYED.getOrDefault("/topic/boards/" + board, List.of());
    }

    private List<JsonNode> snapshots() {
        return RELAYED.getOrDefault("/topic/boards/" + board + "/presence", List.of());
    }

    private static List<String> users(JsonNode snapshot) {
        var users = new ArrayList<String>();
        snapshot.path("activeUserIds").forEach(id -> users.add(id.asText()));
        return users;
    }

    private static List<String> sorted(UUID... users) {
        return Arrays.stream(users).sorted().map(UUID::toString).toList();
    }

    private static RealtimeViewer viewer(UUID user) {
        return new RealtimeViewer(true, WORKSPACE, user, UUID.randomUUID(), UUID.randomUUID(),
                Instant.now().plusSeconds(300));
    }

    private static RealtimeViewer gone(RealtimeViewer viewer) {
        return new RealtimeViewer(false, viewer.workspaceId(), viewer.userId(), viewer.connectionId(),
                viewer.subscriptionId(), viewer.expiresAt());
    }

    private int announce(RealtimeViewer... viewers) throws Exception {
        int status = 204;
        for (var viewer : viewers) {
            status = post("gateway", KEY, batch(++sequence, "/topic/boards/" + board + "/presence", viewer), "POST");
            assertThat(status).isEqualTo(204);
        }
        return status;
    }

    private byte[] batch(long sequence, String destination, Object message) throws IOException {
        return RealtimeRelayBatch.encode(gatewayProducer, sequence, RealtimeTarget.parse(destination, null), message);
    }

    private static int post(String caller, byte[] key, byte[] body, String method) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + privatePort.getAddress().getPort()
                + "/presence")).header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofByteArray(body));
        if (key != null) {
            RequestSignature.sign(key, caller, method, "/presence", Instant.now().plusSeconds(4), null,
                    name -> "Content-Type".equalsIgnoreCase(name) ? List.of("application/json") : List.of(), body)
                    .forEach(request::header);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < until) Thread.sleep(10);
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private static void relay(HttpExchange exchange) throws IOException {
        try (exchange) {
            byte[] body = exchange.getRequestBody().readAllBytes();
            switch (gatewayState) {
                case SLOW -> {
                    try {
                        Thread.sleep(2000);
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                    }
                }
                case REFUSING -> {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                case DOWN -> {
                    return; // Closes the connection without an answer.
                }
                case HEALTHY -> {
                }
            }
            boolean signed = RequestSignature.verify(KEY, "board", "POST", "/relay",
                    name -> exchange.getRequestHeaders().getOrDefault(name, List.of()), body);
            if (signed) {
                var batch = JSON.readTree(body);
                batch.path("messages").forEach(message -> RELAYED.computeIfAbsent(batch.path("destination").asText(),
                        destination -> new CopyOnWriteArrayList<>()).add(message));
            }
            exchange.sendResponseHeaders(signed ? 204 : 403, -1);
        }
    }

    private static ServletWebServerApplicationContext start(String service, DriverManagerDataSource data, String... args) {
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Map.of("devflow.split.owner", service, "server.port", 0,
                "management.server.port", 0, "spring.main.banner-mode", "off"));
        app.addInitializers(context -> {
            var beans = context.getBeanFactory();
            beans.registerSingleton("ready", (BooleanSupplier) () -> true);
            beans.registerSingleton("onShutdown", (Runnable) () -> {});
            beans.registerSingleton("splitMeters", new SimpleMeterRegistry());
            if (service.equals("board")) {
                BoardApplication.registerRest(data, beans);
                beans.registerSingleton("realtimeRelay", realtime);
            }
        });
        return (ServletWebServerApplicationContext) app.run(args);
    }

    private static void authDecision(HttpExchange exchange) throws IOException {
        try (exchange) {
            UUID actor = UUID.fromString(exchange.getRequestHeaders().getFirst("Authorization").substring(7));
            var fields = exchange.getRequestURI().getRawPath().split("/");
            String expires = Instant.now().plusSeconds(3).toString();
            Map<String, Object> decision;
            if (fields.length > 5 && "members".equals(fields[5]) && !memberAnswers) {
                exchange.sendResponseHeaders(503, -1);
                return;
            }
            if (fields.length > 5 && "members".equals(fields[5])) {
                decision = Map.of("actorUserId", actor, "expiresAt", expires, "members",
                        Arrays.stream(fields[6].split(",")).collect(Collectors.toMap(id -> id, id -> !FORMER_MEMBERS.contains(id))));
            } else if (fields.length > 5) {
                decision = Map.of("actorUserId", actor, "expiresAt", expires, "role", "OWNER");
            } else if ("me".equals(fields[3])) {
                decision = Map.of("actorUserId", actor, "expiresAt", expires,
                        "workspaces", List.of(Map.of("id", WORKSPACE, "name", "Development")));
            } else {
                decision = Map.of("id", actor, "actorUserId", actor, "expiresAt", expires);
            }
            byte[] bytes = JSON.writeValueAsBytes(decision);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
