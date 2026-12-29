package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/** The Board half of the combined audit log: one page of projected rows, for Auth only. */
class AuthAuditSliceReadTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_board");
    private static final Instant BASE = Instant.parse("2026-12-20T10:00:00.123456Z");
    private static final String NONE = "-";
    private static final AtomicInteger ANSWERED = new AtomicInteger();

    @TempDir static Path temp;
    private static JdbcTemplate jdbc;
    private static HttpServer server;
    private static String origin;
    private static ConfigurableApplicationContext board;

    @BeforeAll
    static void start() throws Exception {
        POSTGRES.start();
        var data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        jdbc.execute("CREATE EXTENSION pg_trgm");
        Database.configureFlyway(data, "classpath:db/migration").migrate();

        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Map.of("devflow.split.owner", "board", "server.port", 0, "management.server.port", 0,
                "spring.main.banner-mode", "off"));
        var audit = new AuditSliceReads[1];
        app.addInitializers(context -> {
            var beans = context.getBeanFactory();
            beans.registerSingleton("ready", (BooleanSupplier) () -> true);
            beans.registerSingleton("onShutdown", (Runnable) () -> {});
            beans.registerSingleton("splitMeters", new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
            audit[0] = BoardApplication.registerRest(data, beans);
        });
        board = app.run("--devflow.split.auth-url=http://127.0.0.1:9",
                "--devflow.split.internal-secret-file=" + Files.write(temp.resolve("split.key"), KEY),
                "--devflow.board.recurring.enabled=false");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        ScopedReads.registerHandler(server, "board", KEY, parts -> {
            ANSWERED.incrementAndGet();
            return BoardApplication.privateRead(audit[0], jdbc, parts);
        });
        server.start();
        origin = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stop() {
        if (server != null) server.stop(0);
        if (board != null) board.close();
        POSTGRES.close();
    }

    @Test
    void onlyAuthMayReadTheAuditSlice() throws Exception {
        UUID workspace = UUID.randomUUID();
        row(UUID.randomUUID(), workspace, UUID.randomUUID(), "CREATE", "BOARD", null, BASE);
        assertThat(slice(workspace, NONE, NONE, NONE, NONE, BASE, NONE, NONE, 5).path("items")).hasSize(1);

        int answered = ANSWERED.get();
        String resource = resource(workspace, NONE, NONE, NONE, NONE, BASE, NONE, NONE, 5);
        for (String caller : List.of("gitci", "notification", "ai", "gateway", "board")) {
            assertThat(status(caller, KEY, resource)).as(caller).isEqualTo(403);
        }
        assertThat(status("auth", new byte[32], resource)).as("a wrong key").isEqualTo(403);
        assertThat(ANSWERED).as("a refused read reached the database").hasValue(answered);
    }

    @Test
    void everyInvalidArgumentIsRefusedBeforeTheDatabase() throws Exception {
        String space = UUID.randomUUID().toString();
        String id = UUID.randomUUID().toString();
        String at = micros(BASE);
        int answered = ANSWERED.get();
        for (String[] bad : new String[][] {
                {"no-uuid", NONE, NONE, NONE, NONE, at, NONE, NONE, "5"},
                {space, "someone", NONE, NONE, NONE, at, NONE, NONE, "5"},
                {space, NONE, "task_created", NONE, NONE, at, NONE, NONE, "5"},
                {space, NONE, "X".repeat(41), NONE, NONE, at, NONE, NONE, "5"},
                {space, NONE, NONE, "-1", NONE, at, NONE, NONE, "5"},
                {space, NONE, NONE, NONE, "2026-12-20", at, NONE, NONE, "5"},
                {space, NONE, NONE, NONE, NONE, NONE, NONE, NONE, "5"},
                {space, NONE, NONE, NONE, NONE, "12345678901234567", NONE, NONE, "5"},
                {space, NONE, NONE, NONE, NONE, at, at, NONE, "5"},
                {space, NONE, NONE, NONE, NONE, at, NONE, id, "5"},
                {space, NONE, NONE, NONE, NONE, at, at, "last", "5"},
                {space, NONE, NONE, NONE, NONE, at, NONE, NONE, "0"},
                {space, NONE, NONE, NONE, NONE, at, NONE, NONE, "501"},
                {space, NONE, NONE, NONE, NONE, at, NONE, NONE, "-5"},
                {space, NONE, NONE, NONE, NONE, at, NONE, NONE},
                {space, NONE, NONE, NONE, NONE, at, NONE, NONE, "5", "6"}}) {
            assertThat(status("auth", KEY, "audit-slice/" + String.join("/", bad))).as(String.join("/", bad)).isEqualTo(400);
        }
        assertThat(ANSWERED).hasValue(answered);
        // A well-formed action that Board does not have matches nothing.
        assertThat(slice(UUID.fromString(space), NONE, "WORKSPACE_MEMBER_REMOVED", NONE, NONE, BASE, NONE, NONE, 500)
                .path("items")).isEmpty();
    }

    @Test
    void answersOnlyProjectedFieldsOfTheWorkspace() throws Exception {
        UUID workspace = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID moved = UUID.randomUUID();
        row(moved, workspace, null, "MOVE", "TASK", null, BASE.plusSeconds(1));
        UUID edited = UUID.randomUUID();
        row(edited, workspace, actor, "UPDATE", "TASK", "EDIT", BASE);
        row(UUID.randomUUID(), UUID.randomUUID(), actor, "CREATE", "BOARD", null, BASE);

        var answer = slice(workspace, NONE, NONE, NONE, NONE, BASE.plusSeconds(1), NONE, NONE, 500);
        assertThat(fields(answer)).containsExactlyInAnyOrder("items", "hasMore");
        assertThat(answer.path("hasMore").asBoolean(true)).isFalse();
        assertThat(ids(answer)).containsExactly(moved, edited);
        for (var item : answer.path("items")) {
            assertThat(fields(item)).containsExactlyInAnyOrder("localId", "action", "resourceType", "resourceId",
                    "actorKind", "actorId", "changedFields", "occurredAt");
        }
        var git = answer.path("items").get(0);
        assertThat(git.path("action").asText()).isEqualTo("TASK_MOVED");
        assertThat(git.path("actorKind").asText()).isEqualTo("SYSTEM_GIT");
        assertThat(git.path("actorId").isNull()).isTrue();
        var comment = answer.path("items").get(1);
        assertThat(comment.path("action").asText()).isEqualTo("TASK_COMMENT_EDITED");
        assertThat(comment.path("actorId").asText()).isEqualTo(actor.toString());
        assertThat(comment.path("changedFields").get(0).asText()).isEqualTo("title");
        assertThat(comment.path("occurredAt").asText()).isEqualTo("2026-12-20T10:00:00.123456Z");
        assertThat(answer.toString()).doesNotContain("203.0.113.9");
    }

    @Test
    void filtersAndPagesWithTheKeyset() throws Exception {
        UUID workspace = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        // The same microsecond: only the unsigned identifier decides.
        var sameTime = List.of(UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff"),
                UUID.fromString("80000000-0000-0000-0000-000000000000"),
                UUID.fromString("7fffffff-ffff-ffff-ffff-ffffffffffff"),
                UUID.fromString("00000000-0000-0000-0000-000000000001"));
        for (UUID id : sameTime) row(id, workspace, UUID.randomUUID(), "UPDATE", "BOARD", null, BASE);
        UUID older = UUID.randomUUID();
        row(older, workspace, actor, "CREATE", "TASK", null, BASE.minus(1, ChronoUnit.MICROS));
        UUID newer = UUID.randomUUID();
        row(newer, workspace, actor, "DELETE", "TASK", null, BASE.plus(1, ChronoUnit.MICROS));

        var seen = new ArrayList<UUID>();
        String beforeAt = NONE;
        String beforeId = NONE;
        for (int page = 0; page < 3; page++) {
            var answer = slice(workspace, NONE, NONE, NONE, NONE, BASE, beforeAt, beforeId, 2);
            assertThat(answer.path("hasMore").asBoolean()).as("page " + page).isEqualTo(page < 2);
            seen.addAll(ids(answer));
            var last = answer.path("items").get(answer.path("items").size() - 1);
            beforeAt = micros(Instant.parse(last.path("occurredAt").asText()));
            beforeId = last.path("localId").asText();
        }
        var expected = new ArrayList<>(sameTime);
        expected.add(older);
        assertThat(seen).as("a row was repeated, skipped or newer than the cutoff").isEqualTo(expected);

        Instant end = BASE.plusSeconds(1);
        assertThat(ids(slice(workspace, actor.toString(), NONE, NONE, NONE, end, NONE, NONE, 10)))
                .containsExactly(newer, older);
        assertThat(ids(slice(workspace, NONE, "TASK_DELETED", NONE, NONE, end, NONE, NONE, 10))).containsExactly(newer);
        assertThat(ids(slice(workspace, NONE, NONE, micros(BASE), NONE, end, NONE, NONE, 10)))
                .containsExactly(newer, sameTime.get(0), sameTime.get(1), sameTime.get(2), sameTime.get(3));
        assertThat(ids(slice(workspace, NONE, NONE, NONE, micros(BASE.minus(1, ChronoUnit.MICROS)), end, NONE, NONE, 10)))
                .containsExactly(older);
    }

    @Test
    void aReadBeforeBoardIsReadyIsRefusedAsUnavailable() {
        assertThatThrownBy(() -> new AuditSliceReads().answer(new String[14])).isInstanceOf(IllegalStateException.class);
    }

    private static void row(UUID id, UUID workspace, UUID actor, String action, String type, String comment, Instant at) {
        boolean move = "MOVE".equals(action);
        jdbc.update("""
                INSERT INTO board_audit_events(id, workspace_id, actor_id, action, resource_type, resource_id,
                    correlation_id, client_ip, changed_fields, created_at, source_column_id, destination_column_id,
                    cause, source_event_id, comment_id, comment_operation)
                VALUES (?, ?, ?, ?, ?, ?, ?, '203.0.113.9', '["title"]', ?, ?, ?, ?, ?, ?, ?)
                """, id, workspace, actor, action, type, UUID.randomUUID(), UUID.randomUUID(), Timestamp.from(at),
                move ? UUID.randomUUID() : null, move ? UUID.randomUUID() : null, actor == null ? "GIT" : "MANUAL",
                actor == null ? UUID.randomUUID() : null, comment == null ? null : UUID.randomUUID(), comment);
    }

    private static String micros(Instant at) {
        return Long.toString(ChronoUnit.MICROS.between(Instant.EPOCH, at));
    }

    private static String resource(UUID workspace, String actor, String action, String from, String to, Instant cutoff,
            String beforeAt, String beforeId, int limit) {
        return String.join("/", "audit-slice", workspace.toString(), actor, action, from, to, micros(cutoff), beforeAt,
                beforeId, Integer.toString(limit));
    }

    private static JsonNode slice(UUID workspace, String actor, String action, String from, String to, Instant cutoff,
            String beforeAt, String beforeId, int limit) throws Exception {
        return JSON.readTree(new ScopedReads("auth", KEY, owner -> origin).get("board",
                resource(workspace, actor, action, from, to, cutoff, beforeAt, beforeId, limit)));
    }

    private static int status(String caller, byte[] key, String resource) throws Exception {
        String path = "/reads/" + caller + "/" + Instant.now().getEpochSecond() + "/" + resource;
        try (var http = HttpClient.newHttpClient()) {
            return http.send(HttpRequest.newBuilder(URI.create(origin + path))
                    .header("X-Read", SplitRuntimeEndpoints.hmac(key, "board" + path)).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    private static List<UUID> ids(JsonNode answer) {
        return answer.path("items").findValuesAsText("localId").stream().map(UUID::fromString).toList();
    }

    private static List<String> fields(JsonNode node) {
        var names = new ArrayList<String>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
