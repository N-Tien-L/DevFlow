package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.devflow.board.internal.BoardApiException;
import io.devflow.board.internal.TaskCommentService;
import io.devflow.common.security.AuthenticatedActor;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.support.OpenEntityManagerInViewInterceptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.HandlerMapping;
import org.testcontainers.containers.PostgreSQLContainer;

class BoardSplitHttpIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_board");
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID FOREIGN_WORKSPACE = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();
    private static final UUID MEMBER = UUID.randomUUID();
    private static final UUID FOREIGN_USER = UUID.randomUUID();
    private static final UUID BOARD = UUID.randomUUID();
    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
    private static final AtomicBoolean ACCESS_AVAILABLE = new AtomicBoolean(true);
    private static final AtomicBoolean SESSION_REVOKED = new AtomicBoolean(false);
    private static final AtomicReference<String> MEMBER_ROLE = new AtomicReference<>("MEMBER");
    private static final AtomicBoolean INCOMPLETE_NAMES = new AtomicBoolean(false);
    private static final AtomicInteger FAILED_HINTS = new AtomicInteger();

    @TempDir static Path temp;
    private static JdbcTemplate jdbc;
    private static DriverManagerDataSource runtime;
    private static HttpServer auth;
    private static ServletWebServerApplicationContext owner;
    private static ServletWebServerApplicationContext gateway;

    @BeforeAll
    static void startStack() throws IOException {
        POSTGRES.start();
        var migration = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(migration);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        jdbc.execute("CREATE EXTENSION pg_trgm");
        Database.configureFlyway(migration, "classpath:db/migration").migrate();
        jdbc.execute("CREATE ROLE board_runtime LOGIN PASSWORD 'local-test-only'");
        jdbc.execute("GRANT USAGE ON SCHEMA public TO board_runtime");
        jdbc.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO board_runtime");
        runtime = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "board_runtime", "local-test-only");
        assertThat(Database.ready(runtime, "board", "board_runtime")).isTrue();
        jdbc.update("INSERT INTO boards (id, workspace_id, name) VALUES (?, ?, ?)", BOARD, WORKSPACE, "Roadmap");

        Path keyFile = Files.write(temp.resolve("split.key"), KEY);
        auth = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        auth.createContext("/", BoardSplitHttpIntegrationTest::authDecision);
        auth.start();
        String authUrl = "--devflow.split.auth-url=http://127.0.0.1:" + auth.getAddress().getPort();
        String key = "--devflow.split.internal-secret-file=" + keyFile;
        owner = start("board", authUrl, key);
        gateway = start("", authUrl, key, "--devflow.split.board-url=" + base(owner));
    }

    @AfterAll
    static void closeStack() {
        if (gateway != null) gateway.close();
        if (owner != null) owner.close();
        if (auth != null) auth.stop(0);
        HTTP.close();
        POSTGRES.close();
    }

    @Test
    void returnsOnlyVerifiedPresenceAndMasksForeignWorkspace() throws Exception {
        String path = "/api/v1/boards/" + BOARD + "/presence";
        JsonNode snapshot = json(call(gateway, "GET", path, MEMBER, null, null, 200));
        assertThat(snapshot.path("boardId").asText()).isEqualTo(BOARD.toString());
        assertThat(snapshot.path("activeUserIds").isArray()).isTrue();
        assertThat(snapshot.path("activeUserIds")).isEmpty();
        assertThat(snapshot.path("memberCount").asInt()).isZero();
        assertThat(Instant.parse(snapshot.path("updatedAt").asText())).isBeforeOrEqualTo(Instant.now());
        JsonNode foreign = json(call(gateway, "GET", path, FOREIGN_USER, null, null, 404));
        JsonNode absent = json(call(gateway, "GET", "/api/v1/boards/" + UUID.randomUUID() + "/presence",
                FOREIGN_USER, null, null, 404));
        assertThat(foreign.path("code").asText()).isNotEmpty().isEqualTo(absent.path("code").asText());
    }

    @Test
    void commentModerationUsesTheLiveRoleOnEveryPreflight() throws Exception {
        String column = createColumn("/api/v1/boards/" + BOARD + "/columns", "Moderation role", "TODO");
        UUID task = createTask(column, "Moderation role");
        UUID first = insertComment(task);
        UUID second = insertComment(task);
        try {
            assertThatExceptionOfType(BoardApiException.class).isThrownBy(() -> moderate(task, first))
                    .matches(failure -> failure.code().equals("COMMENT_ACCESS_DENIED"));
            MEMBER_ROLE.set("ADMIN");
            moderate(task, first);
            assertThat(count("SELECT count(*) FROM task_comments WHERE id=?", first)).isZero();

            MEMBER_ROLE.set("MEMBER");
            assertThatExceptionOfType(BoardApiException.class).isThrownBy(() -> moderate(task, second))
                    .matches(failure -> failure.code().equals("COMMENT_ACCESS_DENIED"));
            MEMBER_ROLE.set("UNKNOWN");
            assertThatExceptionOfType(BoardApiException.class).isThrownBy(() -> moderate(task, second))
                    .matches(failure -> failure.status().value() == 503);
            assertThat(count("SELECT count(*) FROM task_comments WHERE id=?", second)).isEqualTo(1);
        } finally {
            MEMBER_ROLE.set("MEMBER");
        }
    }

    @Test
    void workspacePathsResolveSprintsAndAttachmentsBeforeLocalWork() throws Exception {
        String column = createColumn("/api/v1/boards/" + BOARD + "/columns", "Resource scope", "TODO");
        UUID task = createTask(column, "Attachment scope");
        UUID sprint = jdbc.queryForObject("INSERT INTO sprints (board_id, name) VALUES (?, 'Scope') RETURNING id",
                UUID.class, BOARD);
        UUID attachment = jdbc.queryForObject("""
                INSERT INTO task_attachments (task_id, workspace_id, object_key, original_filename,
                    content_type, byte_size, status, uploader_id)
                VALUES (?, ?, ?, 'report.csv', 'text/csv', 12, 'READY', ?) RETURNING id
                """, UUID.class, task, WORKSPACE, "scope/" + task, MEMBER);

        for (var resource : Map.of("sprintId", sprint, "id", attachment).entrySet()) {
            var variables = Map.of(resource.getKey(), resource.getValue().toString());
            withPreflight(MEMBER, variables, access -> assertThat(access.isWorkspaceMember(MEMBER, WORKSPACE)).isTrue());
            assertThatExceptionOfType(BoardApiException.class)
                    .isThrownBy(() -> withPreflight(FOREIGN_USER, variables, access -> {}))
                    .matches(failure -> failure.status().value() == 404);
        }
    }

    @Test
    void boardNamesAreScopedAndRequireACompleteAnswer() {
        var variables = Map.of("boardId", BOARD.toString());
        withPreflight(MEMBER, variables, access -> {
            var names = access.findUsers(List.of(MEMBER, FOREIGN_USER));
            assertThat(names).containsOnlyKeys(MEMBER);
            assertThat(names.get(MEMBER).displayName()).isEqualTo("Board Member");
            assertThat(names.get(MEMBER).email()).isNull();
            assertThat(access.findUser(FOREIGN_USER)).isEmpty();
        });

        INCOMPLETE_NAMES.set(true);
        try {
            assertThatExceptionOfType(BoardApiException.class).isThrownBy(() ->
                    withPreflight(MEMBER, variables, access -> access.findUsers(List.of(MEMBER, FOREIGN_USER))))
                    .matches(failure -> failure.status().value() == 503);
        } finally {
            INCOMPLETE_NAMES.set(false);
        }
    }

    private static UUID insertComment(UUID task) {
        return jdbc.queryForObject("""
                INSERT INTO task_comments (task_id, author_id, content) VALUES (?, ?, 'Moderate me') RETURNING id
                """, UUID.class, task, USER);
    }

    private static void moderate(UUID task, UUID comment) {
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                (AuthenticatedActor) () -> MEMBER, null, List.of()));
        SecurityContextHolder.setContext(context);
        try {
            withPreflight(MEMBER, Map.of("taskId", task.toString()), access ->
                    owner.getBean(TaskCommentService.class).delete(task, comment, "\"comment-" + comment + "-v0\""));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static void withPreflight(UUID actor, Map<String, String> variables,
            java.util.function.Consumer<BoardOwnerAccess> action) {
        var request = new MockHttpServletRequest("GET", "/");
        request.addHeader("Authorization", "Bearer " + actor);
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, variables);
        if (variables.containsKey("id")) {
            request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/attachments/{id}/download");
        }
        request.setAttribute(BoardOwnerAccess.SESSION,
                new SplitRuntimeEndpoints.OwnerDecision(actor, Instant.now().plusSeconds(2), null, 200, null));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            var access = owner.getBean(BoardOwnerAccess.class);
            access.preflight(new Object[0]);
            action.accept(access);
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    void taskWritesUseMonolithVersionsAndPersistOrderedOutboxWithAudit() throws Exception {
        String board = json(call(gateway, "POST", "/api/v1/boards", USER,
                """
                {"workspaceId":"%s","name":"Delivery"}
                """.formatted(WORKSPACE), null, 201)).path("id").asText();
        String boardPath = "/api/v1/boards/" + board;
        String columns = boardPath + "/columns";
        String todo = createColumn(columns, "Ready", "TODO");
        String done = createColumn(columns, "Shipped", "DONE");
        assertThat(json(call(gateway, "GET", boardPath, MEMBER, null, null, 200)).path("id").asText()).isEqualTo(board);
        assertThat(json(call(gateway, "GET", columns, USER, null, null, 200))).hasSize(2);
        call(gateway, "PATCH", boardPath, MEMBER, "{\"name\":\"Delivery board\"}", null, 200);
        String columnPath = "/api/v1/columns/" + todo;
        call(gateway, "GET", columnPath, USER, null, null, 200);
        call(gateway, "PATCH", columnPath, MEMBER, "{\"name\":\"Prepared\"}", null, 200);
        call(gateway, "PATCH", columnPath + "/reorder", MEMBER, "{\"position\":1}", null, 200);
        assertThat(json(call(gateway, "GET", "/api/v1/workspaces/" + WORKSPACE + "/boards",
                MEMBER, null, null, 200)).toString()).contains(board);

        String tasks = columnPath + "/tasks";
        int initialHintFailures = FAILED_HINTS.get();
        String task = json(call(gateway, "POST", tasks, USER,
                """
                {"title":"Inspect regression","assigneeIds":["%s"]}
                """.formatted(MEMBER), null, 201)).path("id").asText();
        assertThat(FAILED_HINTS.get()).isEqualTo(initialHintFailures + 1);
        UUID taskId = UUID.fromString(task);
        String taskPath = "/api/v1/tasks/" + task;
        assertThat(json(call(gateway, "GET", tasks + "?page=0&size=1", MEMBER, null, null, 200))
                .toString()).contains(task);
        String originalEtag = call(gateway, "GET", taskPath, MEMBER, null, null, 200)
                .headers().firstValue("ETag").orElseThrow();
        String replacement = """
                {"title":"Inspect regression and retry","priority":"HIGH","assigneeIds":["%s","%s"]}
                """.formatted(MEMBER, USER);
        var updated = json(call(gateway, "PUT", taskPath, MEMBER, replacement, originalEtag, 200));
        assertThat(updated.path("title").asText()).isEqualTo("Inspect regression and retry");

        String move = """
                {"columnId":"%s","position":0}
                """.formatted(done);
        call(gateway, "PATCH", taskPath + "/move", USER, move, null, 200);
        long events = count("SELECT count(*) FROM split_transport_outbox WHERE aggregate_id=?", taskId);
        long audits = count("SELECT count(*) FROM board_audit_events WHERE resource_id=?", taskId);
        assertThat(json(call(gateway, "PUT", taskPath, MEMBER, replacement, originalEtag, 412))
                .path("code").asText()).isEqualTo("TASK_CHANGED");
        assertThat(count("SELECT count(*) FROM split_transport_outbox WHERE aggregate_id=?", taskId)).isEqualTo(events);
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE resource_id=?", taskId)).isEqualTo(audits);
        assertThat(audits).isEqualTo(3);
        assertThat(jdbc.queryForList("""
                SELECT e.event_type FROM split_transport_outbox e
                JOIN split_transport_deliveries d USING (event_id)
                WHERE e.aggregate_id=? AND d.destination='notification' ORDER BY d.sequence_number
                """, String.class, taskId)).containsExactly("task.created", "task.assigned", "task.assigned",
                        "task.status_changed");
        assertThat(jdbc.queryForList("""
                SELECT e.payload_json ->> 'assigneeId' FROM split_transport_outbox e
                JOIN split_transport_deliveries d USING (event_id)
                WHERE e.aggregate_id=? AND e.event_type='task.assigned' AND d.destination='notification'
                ORDER BY d.sequence_number
                """, String.class, taskId)).containsExactly(MEMBER.toString(), USER.toString());

        String own = json(call(gateway, "POST", tasks, USER, """
                {"title":"Assigned to myself","assigneeIds":["%s"]}
                """.formatted(USER), null, 201)).path("id").asText();
        assertThat(jdbc.queryForList("SELECT event_type FROM split_transport_outbox WHERE aggregate_id=?", String.class,
                UUID.fromString(own))).as("creators are not told about their own assignment").containsOnly("task.created");

        assertThat(json(call(gateway, "GET", "/api/v1/workspaces/" + WORKSPACE + "/tasks/search?q=regression",
                MEMBER, null, null, 200)).toString()).contains(task);
        assertThat(json(call(gateway, "GET", "/api/v1/tasks/me", MEMBER, null, null, 200))
                .toString()).contains(task);
        assertThat(json(call(gateway, "GET", boardPath + "/activity", MEMBER, null, null, 200))
                .toString()).contains(task);
        call(gateway, "GET", taskPath + "/activity", MEMBER, null, null, 200);
        call(gateway, "GET", taskPath + "/comments", MEMBER, null, null, 200);

        String latestEtag = call(gateway, "GET", taskPath, MEMBER, null, null, 200)
                .headers().firstValue("ETag").orElseThrow();
        assertThat(json(call(gateway, "PATCH", taskPath, MEMBER, "{\"storyPoints\":3}", latestEtag, 200))
                .path("storyPoints").intValue()).isEqualTo(3);
        for (String path : List.of(boardPath, boardPath + "/activity", columns, boardPath + "/presence", columnPath,
                tasks, taskPath, taskPath + "/activity", taskPath + "/comments",
                "/api/v1/workspaces/" + WORKSPACE + "/tasks/search?q=regression",
                "/api/v1/tasks/me?workspaceId=" + WORKSPACE)) {
            call(gateway, "GET", path, FOREIGN_USER, null, null, 404);
        }
        call(gateway, "GET", "/api/v1/workspaces/" + WORKSPACE + "/boards", FOREIGN_USER, null, null, 403);
        call(gateway, "POST", "/api/v1/boards", FOREIGN_USER,
                "{\"workspaceId\":\"" + WORKSPACE + "\",\"name\":\"Foreign\"}", null, 403);
        call(gateway, "PATCH", boardPath, FOREIGN_USER, "{\"name\":\"Foreign\"}", null, 404);
        call(gateway, "POST", columns, FOREIGN_USER, "{\"name\":\"Foreign\",\"statusCategory\":\"TODO\"}", null, 404);
        call(gateway, "PATCH", columnPath, FOREIGN_USER, "{\"name\":\"Foreign\"}", null, 404);
        call(gateway, "PATCH", columnPath + "/reorder", FOREIGN_USER, "{\"position\":0}", null, 404);
        call(gateway, "POST", tasks, FOREIGN_USER, "{\"title\":\"Foreign\"}", null, 404);
        call(gateway, "PATCH", taskPath + "/move", FOREIGN_USER, move, null, 404);
        call(gateway, "PUT", taskPath, FOREIGN_USER, replacement, latestEtag, 404);
        call(gateway, "PATCH", taskPath, FOREIGN_USER, "{\"storyPoints\":5}", latestEtag, 404);
        assertThat(count("SELECT count(*) FROM split_transport_outbox WHERE aggregate_id=?", taskId)).isEqualTo(events);
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE resource_id=?", taskId)).isEqualTo(audits + 1);
    }

    @Test
    void aForeignResourceAnswersLikeAMissingOneBeforeValidation() throws Exception {
        String column = createColumn("/api/v1/boards/" + BOARD + "/columns", "Masked", "TODO");
        String task = json(call(gateway, "POST", "/api/v1/columns/" + column + "/tasks", MEMBER,
                "{\"title\":\"Masked\"}", null, 201)).path("id").asText();
        String missing = UUID.randomUUID().toString();
        var paths = Map.of("/api/v1/boards/%s/activity?size=0", BOARD.toString(),
                "/api/v1/tasks/%s/activity?size=0", task, "/api/v1/columns/%s/tasks?size=0", column);
        for (var path : paths.entrySet()) {
            call(gateway, "GET", path.getKey().formatted(path.getValue()), MEMBER, null, null, 400);
            assertMasked("GET", path.getKey(), path.getValue(), missing, null);
        }
        String body = "{\"title\":\"Foreign\",\"priority\":\"HIGH\"}";
        call(gateway, "PUT", "/api/v1/tasks/" + task, MEMBER, body, null, 428);
        assertMasked("PUT", "/api/v1/tasks/%s", task, missing, body);
    }

    private static void assertMasked(String method, String path, String foreign, String missing, String body)
            throws Exception {
        assertThat(json(call(gateway, method, path.formatted(foreign), FOREIGN_USER, body, null, 404)).path("code"))
                .isEqualTo(json(call(gateway, method, path.formatted(missing), FOREIGN_USER, body, null, 404)).path("code"));
    }

    @Test
    void aTaskWriteWaitingOnALockRollsBackWhenTheGatewayDeadlinePasses() throws Exception {
        String column = createColumn("/api/v1/boards/" + BOARD + "/columns", "Late", "TODO");
        var created = json(call(gateway, "POST", "/api/v1/columns/" + column + "/tasks", MEMBER,
                "{\"title\":\"Before\"}", null, 201));
        UUID task = UUID.fromString(created.path("id").asText());
        String path = "/api/v1/tasks/" + task;
        String etag = call(gateway, "GET", path, MEMBER, null, null, 200).headers().firstValue("ETag").orElseThrow();
        long audits = count("SELECT count(*) FROM board_audit_events WHERE workspace_id=?", WORKSPACE);
        long events = count("SELECT count(*) FROM split_transport_outbox WHERE workspace_id=?", WORKSPACE);
        String body = "{\"storyPoints\":8}";
        try (var lock = POSTGRES.createConnection("")) {
            lock.setAutoCommit(false);
            try (var statement = lock.prepareStatement("SELECT id FROM tasks WHERE id=? FOR UPDATE")) {
                statement.setObject(1, task);
                statement.executeQuery().close();
            }
            Instant deadline = Instant.now().plusSeconds(2);
            var headers = Map.of("Authorization", "Bearer " + MEMBER, "Content-Type", "application/json", "If-Match", etag);
            var request = HttpRequest.newBuilder(URI.create(base(owner) + path))
                    .method("PATCH", HttpRequest.BodyPublishers.ofString(body));
            headers.forEach(request::header);
            RequestSignature.sign(KEY, "gateway", "PATCH", path, deadline, "127.0.0.1",
                    name -> headers.containsKey(name) ? List.of(headers.get(name)) : List.of(),
                    body.getBytes(StandardCharsets.UTF_8)).forEach(request::header);
            var pending = HTTP.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString());
            boolean waiting = false;
            while (Instant.now().isBefore(deadline)) {
                waiting |= jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock'",
                        Long.class) > 0;
                Thread.sleep(25);
            }
            lock.rollback();
            assertThat(waiting).as("the edit reached its write; early answer %s",
                    pending.isDone() ? pending.join().statusCode() + pending.join().body() : "none").isTrue();
            assertThat(pending.get(6, java.util.concurrent.TimeUnit.SECONDS).statusCode()).isEqualTo(503);
        }
        assertThat(jdbc.queryForObject("SELECT story_points IS NULL FROM tasks WHERE id=?", Boolean.class, task)).isTrue();
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE workspace_id=?", WORKSPACE)).isEqualTo(audits);
        assertThat(count("SELECT count(*) FROM split_transport_outbox WHERE workspace_id=?", WORKSPACE)).isEqualTo(events);
    }

    @Test
    void authFailureAndRevocationLeaveWritesUntouched() throws Exception {
        String path = "/api/v1/boards";
        String body = """
                {"workspaceId":"%s","name":"Outage"}
                """.formatted(WORKSPACE);
        long before = count("SELECT count(*) FROM boards WHERE workspace_id=?", WORKSPACE);
        try {
            ACCESS_AVAILABLE.set(false);
            call(gateway, "POST", path, MEMBER, body, null, 503);
            ACCESS_AVAILABLE.set(true);
            SESSION_REVOKED.set(true);
            call(gateway, "POST", path, MEMBER, body, null, 401);
        } finally {
            ACCESS_AVAILABLE.set(true);
            SESSION_REVOKED.set(false);
        }
        assertThat(count("SELECT count(*) FROM boards WHERE workspace_id=?", WORKSPACE)).isEqualTo(before);
    }

    @Test
    void rollsBackTaskAndAuditWhenOutboxInsertFails() throws Exception {
        UUID columnId = UUID.fromString(createColumn("/api/v1/boards/" + BOARD + "/columns", "Rollback", "TODO"));
        long auditCount = count("SELECT count(*) FROM board_audit_events WHERE workspace_id=?", WORKSPACE);
        long outboxCount = count("SELECT count(*) FROM split_transport_outbox WHERE workspace_id=?", WORKSPACE);
        jdbc.execute("""
                ALTER TABLE split_transport_outbox ADD CONSTRAINT reject_test_outbox
                CHECK ((payload_json ->> 'columnId') IS DISTINCT FROM '%s') NOT VALID
                """.formatted(columnId));
        try {
            call(gateway, "POST", "/api/v1/columns/" + columnId + "/tasks", MEMBER,
                    "{\"title\":\"Rollback together\"}", null, 409);
        } finally {
            jdbc.execute("ALTER TABLE split_transport_outbox DROP CONSTRAINT reject_test_outbox");
        }
        assertThat(count("SELECT count(*) FROM tasks WHERE column_id=?", columnId)).isZero();
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE workspace_id=?", WORKSPACE)).isEqualTo(auditCount);
        assertThat(count("SELECT count(*) FROM split_transport_outbox WHERE workspace_id=?", WORKSPACE)).isEqualTo(outboxCount);
    }

    @Test
    void deniesClosedAndOptionalRoutesAtOwner() throws Exception {
        assertThat(json(call(owner, "DELETE", "/api/v1/boards/" + BOARD, USER, null, null, 403))
                .path("code").asText()).isEqualTo("ROUTE_CLOSED");
        assertThat(json(call(owner, "GET", "/api/v1/attachments/" + UUID.randomUUID() + "/download", USER,
                null, null, 403)).path("code").asText()).isEqualTo("ROUTE_CLOSED");
        assertThat(owner.getBeanNamesForType(io.devflow.board.internal.BoardDraftSaveService.class)).isEmpty();
        assertThat(owner.getBeanNamesForType(io.devflow.board.internal.BoardAutomationEngine.class)).isEmpty();
        assertThat(owner.getBeanNamesForType(io.devflow.board.internal.AttachmentDeletionWorker.class)).isEmpty();
    }

    @Test
    void keepsPersistenceClosedOutsideLocalTransactions() {
        assertThat(owner.getBeanNamesForType(OpenEntityManagerInViewInterceptor.class)).isEmpty();
    }

    private static String createColumn(String path, String name, String category) throws Exception {
        return json(call(gateway, "POST", path, MEMBER,
                """
                {"name":"%s","statusCategory":"%s"}
                """.formatted(name, category), null, 201)).path("id").asText();
    }

    private static UUID createTask(String column, String title) throws Exception {
        return UUID.fromString(json(call(gateway, "POST", "/api/v1/columns/" + column + "/tasks", MEMBER,
                JSON.writeValueAsString(Map.of("title", title)), null, 201)).path("id").asText());
    }

    private static long count(String sql, UUID id) {
        return jdbc.queryForObject(sql, Long.class, id);
    }

    private static JsonNode json(HttpResponse<String> response) throws IOException {
        return JSON.readTree(response.body());
    }

    private static HttpResponse<String> call(ServletWebServerApplicationContext server, String method,
            String path, UUID actor, String body, String ifMatch, int expected) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base(server) + path))
                .header("Authorization", "Bearer " + actor)
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) request.header("Content-Type", "application/json");
        if (ifMatch != null) request.header("If-Match", ifMatch);
        var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s", method, path).isEqualTo(expected);
        return response;
    }

    private static String base(ServletWebServerApplicationContext server) {
        return "http://127.0.0.1:" + server.getWebServer().getPort();
    }

    private static ServletWebServerApplicationContext start(String service, String... args) {
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Map.of("devflow.split.owner", service, "server.port", 0,
                "management.server.port", 0, "spring.main.banner-mode", "off"));
        app.addInitializers(ctx -> {
            var beans = ctx.getBeanFactory();
            beans.registerSingleton("ready", (BooleanSupplier) () -> true);
            beans.registerSingleton("onShutdown", (Runnable) () -> {});
            beans.registerSingleton("splitMeters", new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
            if (service.equals("board")) {
                BoardApplication.registerRest(runtime, beans);
                beans.registerSingleton("testHintSink", (BoardMutationHintSink) message -> {
                    if (message.type() == io.devflow.board.api.BoardMutationType.CARD_CREATED) {
                        FAILED_HINTS.incrementAndGet();
                        throw new IllegalStateException("Test hint sink unavailable");
                    }
                });
            }
        });
        return (ServletWebServerApplicationContext) app.run(args);
    }

    private static void authDecision(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getRequestHeaders();
            String path = exchange.getRequestURI().getRawPath();
            String caller = headers.getFirst(RequestSignature.CALLER);
            var received = new MockHttpServletRequest("GET", path);
            headers.forEach((name, values) -> values.forEach(value -> received.addHeader(name, value)));
            if (!RequestSignature.verify(KEY, caller, received)) {
                respond(exchange, 403, Map.of("code", "FORGED_INTERNAL_CALLER"));
                return;
            }
            // Revoked after the gateway checked the session, so only the owner can notice.
            if (SESSION_REVOKED.get() && !"gateway".equals(caller)) {
                respond(exchange, 401, Map.of("code", "SESSION_REVOKED"));
                return;
            }
            UUID actor = UUID.fromString(headers.getFirst("Authorization").substring("Bearer ".length()));
            UUID membership = actor.equals(FOREIGN_USER) ? FOREIGN_WORKSPACE : WORKSPACE;
            String expires = Instant.now().plusSeconds(3).toString();
            var fields = path.split("/");
            if (fields.length > 5 && path.startsWith("/internal/auth/workspaces/")) {
                if (!ACCESS_AVAILABLE.get()) {
                    respond(exchange, 503, Map.of("code", "AUTH_DEPENDENCY_UNAVAILABLE"));
                    return;
                }
                if (!membership.toString().equals(fields[4])) {
                    respond(exchange, 403, Map.of("code", "FORBIDDEN"));
                    return;
                }
                if ("names".equals(fields[5])) {
                    var names = new LinkedHashMap<String, String>();
                    for (String id : fields[6].split(",")) {
                        if (id.equals(MEMBER.toString())) names.put(id, "Board Member");
                        else if (!INCOMPLETE_NAMES.get()) names.put(id, null);
                    }
                    respond(exchange, 200, Map.of("actorUserId", actor, "expiresAt", expires, "names", names));
                    return;
                }
                Object decision = "members".equals(fields[5])
                        ? Map.of("actorUserId", actor, "expiresAt", expires, "members",
                                Arrays.stream(fields[6].split(",")).collect(Collectors.toMap(id -> id,
                                        id -> id.equals(USER.toString()) || id.equals(MEMBER.toString()))))
                        : Map.of("actorUserId", actor, "expiresAt", expires, "role",
                                actor.equals(USER) ? "OWNER" : MEMBER_ROLE.get());
                respond(exchange, 200, decision);
            } else if ("/internal/auth/me/workspaces".equals(path)) {
                respond(exchange, 200, Map.of("actorUserId", actor, "expiresAt", expires,
                        "workspaces", List.of(Map.of("id", membership, "name", "Development",
                                "role", actor.equals(USER) ? "OWNER" : MEMBER_ROLE.get()))));
            } else {
                respond(exchange, 200, Map.of("id", actor, "actorUserId", actor, "expiresAt", expires));
            }
        }
    }

    private static void respond(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
