package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.devflow.board.api.BoardMutationMessage;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.internal.BoardRecurringTaskScheduler;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.testcontainers.containers.PostgreSQLContainer;

/** Automation rules and bulk edits of the split Board (W2B.2). */
class BoardAutomationSplitIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_board")
            .withCommand("postgres", "-c", "fsync=off", "-c", "shared_preload_libraries=pg_stat_statements");
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID FOREIGN_WORKSPACE = UUID.randomUUID();
    private static final UUID FOREIGN_USER = UUID.randomUUID();
    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
    private static final Map<UUID, String> ROLES = new ConcurrentHashMap<>();
    /** Users Auth no longer counts as members of WORKSPACE. */
    private static final Set<UUID> GONE = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean ACCESS_AVAILABLE = new AtomicBoolean(true);
    private static final AtomicBoolean MEMBERS_AVAILABLE = new AtomicBoolean(true);
    private static final ExecutorService AUTH_THREADS = Executors.newVirtualThreadPerTaskExecutor();
    private static final AtomicLong MEMBERS_MILLIS = new AtomicLong();
    private static final AtomicBoolean MEMBER_READS_AVAILABLE = new AtomicBoolean(true);
    private static final AtomicLong MEMBER_READ_MILLIS = new AtomicLong();
    /** The users of every batch the owner asked Auth about. */
    private static final List<Set<UUID>> ASKED = new CopyOnWriteArrayList<>();
    private static final List<BoardMutationMessage> HINTS = new CopyOnWriteArrayList<>();

    @TempDir static Path temp;
    private static JdbcTemplate jdbc;
    private static DriverManagerDataSource runtime;
    private static HttpServer auth;
    private static HttpServer reads;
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

        Path keyFile = Files.write(temp.resolve("split.key"), KEY);
        auth = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        // One slow answer must not hold up the others.
        auth.setExecutor(AUTH_THREADS);
        auth.createContext("/", BoardAutomationSplitIntegrationTest::authDecision);
        auth.start();
        reads = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        ScopedReads.registerHandler(reads, "auth", KEY, parts -> {
            LockSupport.parkNanos(Duration.ofMillis(MEMBER_READ_MILLIS.get()).toNanos());
            if (!MEMBER_READS_AVAILABLE.get()) throw new IllegalStateException("Auth database unavailable");
            return Boolean.toString(WORKSPACE.toString().equals(parts[5]) && !GONE.contains(UUID.fromString(parts[6])));
        });
        reads.start();
        String authUrl = "--devflow.split.auth-url=http://127.0.0.1:" + auth.getAddress().getPort();
        String key = "--devflow.split.internal-secret-file=" + keyFile;
        owner = start("board", authUrl, key,
                "--devflow.split.auth-reads-url=http://127.0.0.1:" + reads.getAddress().getPort(),
                "--devflow.board.recurring.enabled=false");
        gateway = start("", authUrl, key, "--devflow.split.board-url=" + base(owner));
    }

    @AfterAll
    static void closeStack() {
        if (gateway != null) gateway.close();
        if (owner != null) owner.close();
        if (auth != null) auth.stop(0);
        AUTH_THREADS.shutdownNow();
        if (reads != null) reads.stop(0);
        HTTP.close();
        POSTGRES.close();
    }

    @BeforeEach
    void reset() {
        ACCESS_AVAILABLE.set(true);
        MEMBERS_AVAILABLE.set(true);
        MEMBERS_MILLIS.set(0);
        MEMBER_READS_AVAILABLE.set(true);
        MEMBER_READ_MILLIS.set(0);
        ASKED.clear();
    }

    @Test
    void ruleRoutesKeepTheMonolithContract() throws Exception {
        UUID member = UUID.randomUUID();
        UUID leaver = UUID.randomUUID();
        var board = board("Rules");
        var other = board("Other rules");
        UUID label = label(board, "needs-triage");
        UUID otherLabel = label(other, "elsewhere");
        GONE.add(leaver);

        reject("POST", board.rules(), member, rule("TASK_CREATED", Map.of(), "SET_PRIORITY", Map.of("priority", "HIGH")),
                403, "AUTOMATION_FORBIDDEN");
        reject("POST", board.rules(), board.admin(), rule("TASK_MOVED_TO_COLUMN", Map.of("columnId", other.todo()),
                "SET_PRIORITY", Map.of("priority", "HIGH")), 400, "INVALID_TRIGGER_CONFIG");
        reject("POST", board.rules(), board.admin(), rule("TASK_CREATED", Map.of(), "ADD_LABEL",
                Map.of("labelId", otherLabel)), 400, "INVALID_ACTION_CONFIG");
        reject("POST", board.rules(), board.admin(), rule("TASK_CREATED", Map.of(), "ASSIGN_USER",
                Map.of("assigneeId", leaver)), 400, "INVALID_ACTION_CONFIG");
        reject("POST", board.rules(), board.admin(), rule("TASK_ASSIGNED", Map.of("assigneeId", leaver), "ADD_COMMENT",
                Map.of("content", "Hello")), 400, "INVALID_TRIGGER_CONFIG");
        reject("POST", board.rules(), board.admin(), Map.of("name", "x".repeat(70_000)), 413, "PAYLOAD_TOO_LARGE");
        assertThat(rules(board)).isZero();

        // Markup is plain text: it is stored as typed.
        var response = call("POST", board.rules(), board.admin(), Map.of("name", "  <b>Auto</b> Comment ",
                "triggerType", "TASK_ASSIGNED", "triggerConfig", Map.of("assigneeId", member),
                "actionType", "ADD_COMMENT", "actionConfig", Map.of("content", "<img src=x>Welcome!")), 201);
        var created = json(response);
        String path = board.rules() + "/" + id(created);
        assertThat(response.headers().firstValue("Location")).contains(path);
        assertThat(created.path("name").asText()).isEqualTo("<b>Auto</b> Comment");
        assertThat(created.path("actionConfig").path("content").asText()).isEqualTo("<img src=x>Welcome!");
        assertThat(created.path("createdBy").asText()).isEqualTo(board.admin().toString());
        assertThat(json(call("GET", board.rules(), member, null, 200))).hasSize(1);
        assertThat(json(call("GET", board.rules() + "/executions", member, null, 200))).isEmpty();

        reject("PATCH", path, member, Map.of("enabled", false), 403, "AUTOMATION_FORBIDDEN");
        reject("DELETE", path, member, null, 403, "AUTOMATION_FORBIDDEN");
        reject("PATCH", path, board.admin(), Map.of(), 400, "EMPTY_PATCH");
        reject("PATCH", other.rules() + "/" + id(created), other.admin(), Map.of("enabled", false),
                404, "RESOURCE_NOT_FOUND");
        reject("DELETE", other.rules() + "/" + id(created), other.admin(), null, 404, "RESOURCE_NOT_FOUND");
        var assign = Map.of("actionType", "ASSIGN_USER", "actionConfig", Map.of("assigneeId", member));
        assertThat(json(call("PATCH", path, board.admin(), assign, 200)).path("actionType").asText())
                .isEqualTo("ASSIGN_USER");
        reject("PATCH", path, board.admin(), Map.of("actionConfig", Map.of("assigneeId", leaver)),
                400, "INVALID_ACTION_CONFIG");
        // The member of the stored rule leaves: it can be switched off, but not on again.
        GONE.add(member);
        assertThat(json(call("PATCH", path, board.admin(), Map.of("enabled", false), 200)).path("enabled").asBoolean())
                .isFalse();
        reject("PATCH", path, board.admin(), Map.of("enabled", true), 400, "INVALID_TRIGGER_CONFIG");
        call("DELETE", path, board.admin(), null, 204);
        reject("DELETE", path, board.admin(), null, 404, "RESOURCE_NOT_FOUND");

        jdbc.update("""
                INSERT INTO board_automation_rules(board_id, name, trigger_type, action_type, action_config_json, created_by)
                SELECT ?, 'Rule ' || n, 'TASK_CREATED', 'ADD_LABEL', ?, ? FROM generate_series(1, 50) n
                """, board.id(), "{\"labelId\":\"" + label + "\"}", board.admin());
        reject("POST", board.rules(), board.admin(), rule("TASK_CREATED", Map.of(), "SET_PRIORITY",
                Map.of("priority", "HIGH")), 409, "AUTOMATION_RULE_LIMIT_REACHED");
    }

    @Test
    void theSixRoutesNeedASessionAndAccessAndWriteNothingWhenAuthIsDown() throws Exception {
        var board = board("Guarded");
        UUID task = task(board, "Guarded card");
        UUID rule = createRule(board, "TASK_CREATED", Map.of(), "SET_PRIORITY", Map.of("priority", "HIGH"));
        var body = rule("TASK_CREATED", Map.of(), "SET_PRIORITY", Map.of("priority", "LOW"));
        var bulk = Map.of("action", "PRIORITY", "taskIds", List.of(task), "priority", "URGENT");
        record Route(String method, String path, Object body) {}
        var routes = List.of(new Route("GET", board.rules(), null), new Route("GET", board.rules() + "/executions", null),
                new Route("POST", board.rules(), body), new Route("PATCH", board.rules() + "/" + rule, Map.of("enabled", false)),
                new Route("DELETE", board.rules() + "/" + rule, null), new Route("POST", board.bulk(), bulk));
        String before = state(board);
        for (var route : routes) {
            call(route.method(), route.path(), null, route.body(), 401);
            reject(route.method(), route.path(), FOREIGN_USER, route.body(), 404, "RESOURCE_NOT_FOUND");
            String missing = route.path().replace(board.id().toString(), UUID.randomUUID().toString());
            reject(route.method(), missing, board.admin(), route.body(), 404, "RESOURCE_NOT_FOUND");
            ACCESS_AVAILABLE.set(false);
            call(route.method(), route.path(), board.admin(), route.body(), 503);
            ACCESS_AVAILABLE.set(true);
        }
        assertThat(state(board)).isEqualTo(before);
    }

    @Test
    void rulesRunAcrossTriggersOnceWithTheEventsAndHintsOfAManualChange() throws Exception {
        UUID member = UUID.randomUUID();
        UUID reviewer = UUID.randomUUID();
        var board = board("Across triggers");
        UUID label = label(board, "needs-triage");
        createRule(board, "TASK_CREATED", Map.of(), "ADD_LABEL", Map.of("labelId", label));
        createRule(board, "TASK_MOVED_TO_CATEGORY", Map.of("statusCategory", "IN_REVIEW"),
                "SET_PRIORITY", Map.of("priority", "HIGH"));
        createRule(board, "TASK_MOVED_TO_COLUMN", Map.of("columnId", board.review()),
                "ASSIGN_USER", Map.of("assigneeId", reviewer));
        createRule(board, "TASK_ASSIGNED", Map.of("assigneeId", reviewer), "ADD_COMMENT",
                Map.of("content", "Assigned for review"));
        createRule(board, "CHECKLIST_COMPLETED", Map.of(), "MOVE_TO_COLUMN", Map.of("columnId", board.done()));

        var created = json(call("POST", board.tasks(), member, Map.of("title", "Ship it"), 201));
        UUID task = id(created);
        assertThat(created.path("labels")).hasSize(1);
        HINTS.clear();

        var moved = json(call("PATCH", "/api/v1/tasks/" + task + "/move", member,
                Map.of("columnId", board.review(), "position", 0), 200)).path("task");
        assertThat(moved.path("priority").asText()).isEqualTo("HIGH");
        assertThat(moved.path("assigneeId").asText()).isEqualTo(reviewer.toString());
        assertThat(assignees(task)).containsExactly(reviewer);
        assertThat(comments(task)).containsExactly("Assigned for review");
        assertThat(events(task, "task.status_changed")).isEqualTo(1);
        assertThat(assigned(task)).containsExactly(reviewer);
        assertThat(hints(board)).containsExactlyInAnyOrder(BoardMutationType.CARD_MOVED, BoardMutationType.CARD_UPDATED,
                BoardMutationType.CARD_UPDATED, BoardMutationType.CARD_UPDATED);

        UUID item = id(json(call("POST", "/api/v1/tasks/" + task + "/checklist-items", member,
                Map.of("title", "Run tests"), 201)));
        call("PATCH", "/api/v1/tasks/" + task + "/checklist-items/" + item, member, Map.of("completed", true), 200);
        assertThat(column(task)).isEqualTo(board.done());
        assertThat(events(task, "task.status_changed")).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT (payload_json->>'actorId')::uuid FROM split_transport_outbox WHERE aggregate_id=?
                    AND event_type='task.status_changed' ORDER BY occurred_at DESC LIMIT 1
                """, UUID.class, task)).isEqualTo(member);
        assertThat(executions(board)).hasSize(5).allSatisfy(run -> assertThat(run).startsWith("SUCCEEDED"));
        var log = json(call("GET", board.rules() + "/executions", member, null, 200));
        assertThat(log.get(0).path("ruleName").asText()).isEqualTo("CHECKLIST_COMPLETED MOVE_TO_COLUMN");
    }

    @Test
    void aFailedRuleKeepsTheUsersOwnChange() throws Exception {
        UUID member = UUID.randomUUID();
        UUID leaver = UUID.randomUUID();
        var board = board("Failing rules");
        UUID label = label(board, "gone soon");
        createRule(board, "TASK_CREATED", Map.of(), "ADD_LABEL", Map.of("labelId", label));
        createRule(board, "TASK_PRIORITY_CHANGED", Map.of("priority", "URGENT"), "MOVE_TO_COLUMN",
                Map.of("columnId", board.done()));
        createRule(board, "TASK_MOVED_TO_COLUMN", Map.of("columnId", board.review()), "ASSIGN_USER",
                Map.of("assigneeId", leaver));
        jdbc.update("DELETE FROM task_tags WHERE id=?", label);
        jdbc.update("INSERT INTO tasks(column_id, title, \"position\") SELECT ?, 'Full', n - 1 FROM generate_series(1, 1000) n",
                board.done());
        GONE.add(leaver);

        UUID task = task(board, "Survivor", member);
        assertThat(executions(board)).containsExactly("FAILED LABEL_NOT_FOUND 0");
        assertThat(replace(task, member, Map.of("title", "Survivor", "priority", "URGENT")).path("columnId").asText())
                .isEqualTo(board.todo().toString());
        assertThat(executions(board)).contains("FAILED TASK_LIMIT_REACHED 0");
        call("PATCH", "/api/v1/tasks/" + task + "/move", member, Map.of("columnId", board.review(), "position", 0), 200);

        assertThat(column(task)).isEqualTo(board.review());
        assertThat(executions(board)).hasSize(3).contains("FAILED ASSIGNEE_NOT_MEMBER 0");
        assertThat(assignees(task)).isEmpty();
        assertThat(assigned(task)).isEmpty();
    }

    @Test
    void chainsStopAtTheDepthLimitAndOnACycle() throws Exception {
        UUID member = UUID.randomUUID();
        var chained = board("Depth");
        var columns = new ArrayList<UUID>();
        for (int n = 0; n < 5; n++) columns.add(column(chained, "Step " + n, "IN_PROGRESS"));
        for (int n = 0; n < 4; n++) {
            createRule(chained, "TASK_MOVED_TO_COLUMN", Map.of("columnId", columns.get(n)), "MOVE_TO_COLUMN",
                    Map.of("columnId", columns.get(n + 1)));
        }
        UUID task = task(chained, "Runner", member);
        var moved = json(call("PATCH", "/api/v1/tasks/" + task + "/move", member,
                Map.of("columnId", columns.get(0), "position", 0), 200));
        assertThat(moved.path("destinationColumnId").asText()).isEqualTo(columns.get(3).toString());
        assertThat(executions(chained)).containsExactlyInAnyOrder("SUCCEEDED null 0", "SUCCEEDED null 1",
                "SUCCEEDED null 2", "SKIPPED_DEPTH_LIMIT MAX_DEPTH_EXCEEDED 3");
        // One event for each step of the chain, as for four manual moves.
        assertThat(events(task, "task.status_changed")).isEqualTo(4);

        var cycle = board("Cycle");
        createRule(cycle, "TASK_MOVED_TO_COLUMN", Map.of("columnId", cycle.review()), "MOVE_TO_COLUMN",
                Map.of("columnId", cycle.todo()));
        createRule(cycle, "TASK_MOVED_TO_COLUMN", Map.of("columnId", cycle.todo()), "MOVE_TO_COLUMN",
                Map.of("columnId", cycle.review()));
        UUID circling = task(cycle, "Circling", member);
        call("PATCH", "/api/v1/tasks/" + circling + "/move", member, Map.of("columnId", cycle.review(), "position", 0), 200);
        assertThat(column(circling)).isEqualTo(cycle.review());
        assertThat(executions(cycle)).containsExactlyInAnyOrder("SUCCEEDED null 0", "SUCCEEDED null 1",
                "SKIPPED_DEPTH_LIMIT CYCLE_DETECTED 2");
    }

    @Test
    void onlyWritesThatCanStartARuleAskAboutItsAssigneeAndOnlyWhenThereIsOne() throws Exception {
        UUID member = UUID.randomUUID();
        UUID assignee = UUID.randomUUID();
        var plain = board("No assigning rule");
        createRule(plain, "TASK_CREATED", Map.of(), "SET_PRIORITY", Map.of("priority", "HIGH"));
        UUID off = createRule(plain, "TASK_CREATED", Map.of(), "ASSIGN_USER", Map.of("assigneeId", assignee));
        call("PATCH", plain.rules() + "/" + off, plain.admin(), Map.of("enabled", false), 200);
        ASKED.clear();
        exerciseWrites(plain, member);
        assertThat(ASKED).isEmpty();

        var board = board("Assigning rule");
        createRule(board, "TASK_MOVED_TO_COLUMN", Map.of("columnId", board.done()), "ASSIGN_USER",
                Map.of("assigneeId", assignee));
        ASKED.clear();
        exerciseWrites(board, member);
        // Create, from a template, a plan, move, PUT, complete and delete a checklist item, bulk.
        assertThat(ASKED).hasSize(8).allSatisfy(users -> assertThat(users).containsExactly(assignee));

        // The person a request names is asked about first and alone. The acting user is already known.
        ASKED.clear();
        UUID named = UUID.randomUUID();
        call("POST", board.tasks(), member, Map.of("title", "Named", "assigneeId", named), 201);
        assertThat(ASKED).containsExactly(Set.of(named), Set.of(assignee));
        ASKED.clear();
        call("POST", board.tasks(), member, Map.of("title", "Same person", "assigneeId", assignee), 201);
        assertThat(ASKED).containsExactly(Set.of(assignee));
        ASKED.clear();
        call("POST", board.tasks(), assignee, Map.of("title", "Own rule"), 201);
        assertThat(ASKED).isEmpty();
    }

    private static void exerciseWrites(Board board, UUID member) throws Exception {
        UUID task = task(board, "Written", member);
        String path = "/api/v1/tasks/" + task;
        var templates = json(call("GET", board.path() + "/task-templates", member, null, 200));
        UUID other = id(json(call("POST", board.tasks() + "/from-template", member,
                Map.of("templateId", templates.get(0).path("id").asText(), "title", "From a template"), 201)));
        call("POST", board.path() + "/planned-tasks", member, Map.of("planId", UUID.randomUUID(), "columnId", board.todo(),
                "tasks", List.of(Map.of("title", "Planned"))), 201);
        call("PATCH", path + "/move", member, Map.of("columnId", board.review(), "position", 0), 200);
        replace(task, member, Map.of("title", "Written", "priority", "LOW"));
        UUID first = id(json(call("POST", path + "/checklist-items", member, Map.of("title", "One"), 201)));
        UUID second = id(json(call("POST", path + "/checklist-items", member, Map.of("title", "Two"), 201)));
        call("PATCH", path + "/checklist-items/" + first, member, Map.of("completed", true), 200);
        call("DELETE", path + "/checklist-items/" + second, member, null, 204);
        call("POST", board.bulk(), member, Map.of("action", "PRIORITY", "taskIds", List.of(task), "priority", "HIGH"), 200);
        // These never reach the engine.
        call("POST", path + "/comments", member, Map.of("content", "Looks good"), 201);
        call("PATCH", board.path() + "/backlog/rank", member, Map.of("taskId", task, "previousTaskId", other), 200);
        send("PUT", path + "/archive", member, null, Map.of("If-Match", etag(path, member)), 200);
    }

    @Test
    void aRuleThatAppearsOrChangesDuringTheRequestIsRecordedAsFailed() throws Exception {
        UUID member = UUID.randomUUID();
        UUID assignee = UUID.randomUUID();
        UUID replacement = UUID.randomUUID();
        var board = board("Changing rules");
        UUID task = task(board, "Waiting", member);
        String move = "/api/v1/tasks/" + task + "/move";
        var toReview = Map.of("columnId", board.review(), "position", 0);

        var appeared = whileLocked(board, member, move, toReview, locked -> locked.update("""
                INSERT INTO board_automation_rules(board_id, name, trigger_type, trigger_config_json, action_type,
                    action_config_json, created_by) VALUES (?, 'Late', 'TASK_MOVED_TO_COLUMN', ?, 'ASSIGN_USER', ?, ?)
                """, board.id(), "{\"columnId\":\"" + board.review() + "\"}", "{\"assigneeId\":\"" + assignee + "\"}",
                board.admin()));
        assertThat(appeared.statusCode()).isEqualTo(200);
        assertThat(column(task)).isEqualTo(board.review());
        assertThat(executions(board)).containsExactly("FAILED PERMISSION_CHECK_UNAVAILABLE 0");
        assertThat(assignees(task)).isEmpty();

        call("PATCH", move, member, Map.of("columnId", board.todo(), "position", 0), 200);
        whileLocked(board, member, move, toReview, locked -> locked.update(
                "UPDATE board_automation_rules SET action_config_json=? WHERE board_id=?",
                "{\"assigneeId\":\"" + replacement + "\"}", board.id()));
        assertThat(executions(board)).containsExactly("FAILED PERMISSION_CHECK_UNAVAILABLE 0",
                "FAILED PERMISSION_CHECK_UNAVAILABLE 0");
        assertThat(assignees(task)).isEmpty();
        assertThat(assigned(task)).isEmpty();

        call("PATCH", move, member, Map.of("columnId", board.todo(), "position", 0), 200);
        call("PATCH", move, member, toReview, 200);
        assertThat(assignees(task)).containsExactly(replacement);
    }

    @Test
    void aMissingAnswerAboutARulesAssigneeFailsTheRuleAndNotTheWrite() throws Exception {
        UUID member = UUID.randomUUID();
        UUID assignee = UUID.randomUUID();
        var board = board("Half an answer");
        UUID rule = createRule(board, "TASK_CREATED", Map.of(), "ASSIGN_USER", Map.of("assigneeId", assignee));
        MEMBERS_AVAILABLE.set(false);

        UUID task = task(board, "Kept", member);
        assertThat(assignees(task)).isEmpty();
        assertThat(assigned(task)).isEmpty();
        assertThat(executions(board)).containsExactly("FAILED PERMISSION_CHECK_UNAVAILABLE 0");
        // Someone the request names must be answered for, as before.
        String before = state(board);
        call("POST", board.tasks(), member, Map.of("title", "Refused", "assigneeId", UUID.randomUUID()), 503);
        call("POST", board.bulk(), member, Map.of("action", "ASSIGN", "taskIds", List.of(task),
                "assigneeId", UUID.randomUUID()), 503);
        call("POST", board.rules(), board.admin(), rule("TASK_CREATED", Map.of(), "ASSIGN_USER",
                Map.of("assigneeId", assignee)), 503);
        assertThat(state(board)).isEqualTo(before);
        // A rule can always be switched off. Switching it on needs the answer.
        call("PATCH", board.rules() + "/" + rule, board.admin(), Map.of("enabled", false), 200);
        call("PATCH", board.rules() + "/" + rule, board.admin(), Map.of("enabled", true), 503);
        assertThat(jdbc.queryForObject("SELECT enabled FROM board_automation_rules WHERE id=?", Boolean.class, rule))
                .isFalse();
    }

    @Test
    void aHangingAnswerAboutARulesAssigneeLeavesTimeForTheWrite() throws Exception {
        UUID member = UUID.randomUUID();
        var board = board("No answer in time");
        UUID rule = createRule(board, "TASK_MOVED_TO_COLUMN", Map.of("columnId", board.review()), "ASSIGN_USER",
                Map.of("assigneeId", UUID.randomUUID()));
        UUID task = task(board, "Moved", member);
        MEMBERS_MILLIS.set(3000);

        call("PATCH", "/api/v1/tasks/" + task + "/move", member, Map.of("columnId", board.review(), "position", 0), 200);
        assertThat(column(task)).isEqualTo(board.review());
        assertThat(assignees(task)).isEmpty();
        assertThat(executions(board)).containsExactly("FAILED PERMISSION_CHECK_UNAVAILABLE 0");
        call("PATCH", board.rules() + "/" + rule, board.admin(), Map.of("enabled", false), 200);
        // Someone the request names must be answered for.
        ASKED.clear();
        UUID named = UUID.randomUUID();
        var refused = call("POST", board.tasks(), member, Map.of("title", "Refused", "assigneeId", named), 503);
        assertThat(json(refused).path("code").asText()).isEqualTo("PERMISSION_CHECK_UNAVAILABLE");
        assertThat(ASKED).containsExactly(Set.of(named));
    }

    @Test
    void twoWritesAtOnceRunTheRuleOnce() throws Exception {
        UUID member = UUID.randomUUID();
        UUID assignee = UUID.randomUUID();
        var board = board("Race");
        createRule(board, "TASK_MOVED_TO_COLUMN", Map.of("columnId", board.review()), "ASSIGN_USER",
                Map.of("assigneeId", assignee));
        createRule(board, "TASK_PRIORITY_CHANGED", Map.of("priority", "URGENT"), "MOVE_TO_COLUMN",
                Map.of("columnId", board.review()));
        UUID task = task(board, "Contested", member);
        String path = "/api/v1/tasks/" + task;
        String tag = etag(path, member);
        var edit = Map.of("title", "Contested", "priority", "URGENT");
        var edits = race(board, request("PUT", path, member, edit, Map.of("If-Match", tag)),
                request("PUT", path, member, edit, Map.of("If-Match", tag)));
        assertThat(edits).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 412);
        assertThat(executions(board)).containsExactlyInAnyOrder("SUCCEEDED null 0", "SUCCEEDED null 1");
        assertThat(assigned(task)).containsExactly(assignee);
        assertThat(column(task)).isEqualTo(board.review());

        UUID other = task(board, "Moved twice", member);
        String move = "/api/v1/tasks/" + other + "/move";
        var toReview = Map.of("columnId", board.review(), "position", 0);
        var moves = race(board, request("PATCH", move, member, toReview, Map.of()),
                request("PATCH", move, member, toReview, Map.of()));
        assertThat(moves).extracting(HttpResponse::statusCode).containsExactly(200, 200);
        assertThat(executions(board)).hasSize(3);
        assertThat(assigned(other)).containsExactly(assignee);
        assertThat(events(other, "task.status_changed")).isEqualTo(1);
    }

    @Test
    void aRulesAssigneeIsToldOnceAndNobodyAboutTheirOwnAction() throws Exception {
        UUID member = UUID.randomUUID();
        UUID assignee = UUID.randomUUID();
        var board = board("Alerts");
        createRule(board, "TASK_PRIORITY_CHANGED", Map.of("priority", "LOW"), "ASSIGN_USER",
                Map.of("assigneeId", assignee));
        createRule(board, "TASK_MOVED_TO_COLUMN", Map.of("columnId", board.done()), "ASSIGN_USER",
                Map.of("assigneeId", member));
        UUID edited = task(board, "Edited", member);
        replace(edited, member, Map.of("title", "Edited", "priority", "LOW"));
        assertThat(assigned(edited)).containsExactly(assignee);

        // The rule replaces the person of the request, who has nothing to hear about any more.
        UUID replaced = task(board, "Replaced", member);
        UUID named = UUID.randomUUID();
        var answer = replace(replaced, member, Map.of("title", "Replaced", "priority", "LOW", "assigneeId", named));
        assertThat(answer.path("assigneeId").asText()).isEqualTo(assignee.toString());
        assertThat(assigned(replaced)).containsOnlyOnce(assignee);

        UUID first = task(board, "Bulk one", member);
        UUID second = task(board, "Bulk two", member);
        call("POST", board.bulk(), member, Map.of("action", "PRIORITY", "taskIds", List.of(first, second),
                "priority", "LOW"), 200);
        assertThat(assigned(first)).containsExactly(assignee);
        assertThat(assigned(second)).containsExactly(assignee);

        call("PATCH", "/api/v1/tasks/" + first + "/move", member, Map.of("columnId", board.done(), "position", 0), 200);
        assertThat(assignees(first)).containsExactly(member);
        assertThat(assigned(first)).containsExactly(assignee);
    }

    @Test
    void aScheduledTaskRunsTheRulesOfItsBoard() throws Exception {
        UUID assignee = UUID.randomUUID();
        UUID leaver = UUID.randomUUID();
        var board = board("Scheduled");
        createRule(board, "TASK_CREATED", Map.of(), "ASSIGN_USER", Map.of("assigneeId", assignee));
        createRule(board, "TASK_ASSIGNED", Map.of(), "ASSIGN_USER", Map.of("assigneeId", leaver));
        GONE.add(leaver);
        call("POST", board.path() + "/recurring-tasks", board.admin(), Map.of("columnId", board.todo(),
                "cadence", "DAILY", "intervalValue", 1, "title", "Nightly",
                "nextRunAt", Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS).toString()), 201);
        var scheduler = owner.getBean(BoardRecurringTaskScheduler.class);

        MEMBER_READS_AVAILABLE.set(false);
        assertThat(scheduler.runDueNow()).isZero();
        assertThat(executions(board)).isEmpty();
        MEMBER_READS_AVAILABLE.set(true);
        assertThat(scheduler.runDueNow()).isEqualTo(1);

        UUID task = jdbc.queryForObject("SELECT id FROM tasks WHERE column_id=?", UUID.class, board.todo());
        assertThat(assignees(task)).containsExactly(assignee);
        assertThat(assigned(task)).containsExactly(assignee);
        assertThat(executions(board)).containsExactlyInAnyOrder("SUCCEEDED null 0", "FAILED ASSIGNEE_NOT_MEMBER 1");
    }

    @Test
    void aScheduledRunAsksAboutAllRuleAssigneesWithinOneBudget() throws Exception {
        var board = board("Slow Auth");
        for (int rule = 0; rule < 4; rule++) {
            createRule(board, "TASK_ASSIGNED", Map.of(), "ASSIGN_USER", Map.of("assigneeId", UUID.randomUUID()));
        }
        call("POST", board.path() + "/recurring-tasks", board.admin(), Map.of("columnId", board.todo(),
                "cadence", "DAILY", "intervalValue", 1, "title", "Slow",
                "nextRunAt", Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS).toString()), 201);
        var scheduler = owner.getBean(BoardRecurringTaskScheduler.class);

        // Each of the five answers is in time on its own, all together are not.
        MEMBER_READ_MILLIS.set(1500);
        long started = System.nanoTime();
        assertThat(scheduler.runDueNow()).isZero();
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofMillis(6500));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tasks WHERE column_id=?", Long.class, board.todo())).isZero();

        MEMBER_READ_MILLIS.set(0);
        assertThat(scheduler.runDueNow()).isEqualTo(1);
    }

    @Test
    void bulkMovesReportEachTaskAndSendOneHint() throws Exception {
        UUID member = UUID.randomUUID();
        var board = board("Bulk move");
        var foreign = board("Bulk elsewhere");
        UUID first = task(board, "One", member);
        UUID second = task(board, "Two", member);
        UUID remaining = task(board, "Three", member);
        UUID archived = archived(board, member);
        UUID elsewhere = task(foreign, "Foreign", member);
        UUID missing = UUID.randomUUID();
        HINTS.clear();

        var result = json(call("POST", board.bulk(), member, Map.of("action", "MOVE", "destinationColumnId", board.done(),
                "taskIds", List.of(first, second, archived, elsewhere, missing, first)), 200));

        assertThat(result.path("totalCount").asInt()).isEqualTo(5);
        assertThat(result.path("succeededCount").asInt()).isEqualTo(2);
        assertThat(errors(result)).containsExactly("", "", "TASK_ARCHIVED", "TASK_NOT_FOUND", "TASK_NOT_FOUND");
        // A task of another board answers exactly like one that does not exist.
        assertThat(result.path("results").get(3).path("message")).isEqualTo(result.path("results").get(4).path("message"));
        assertThat(jdbc.queryForList("SELECT id FROM tasks WHERE column_id=? ORDER BY \"position\"", UUID.class, board.done()))
                .containsExactly(first, second);
        assertThat(jdbc.queryForObject("SELECT \"position\" FROM tasks WHERE id=?", Integer.class, remaining)).isZero();
        assertThat(events(first, "task.status_changed")).isEqualTo(1);
        assertThat(events(second, "task.status_changed")).isEqualTo(1);
        assertThat(hints(board)).containsExactly(BoardMutationType.BOARD_BULK_MUTATED);
        assertThat(column(elsewhere)).isEqualTo(foreign.todo());
    }

    @Test
    void bulkAssignPriorityAndArchiveKeepTheMonolithContract() throws Exception {
        UUID member = UUID.randomUUID();
        UUID teammate = UUID.randomUUID();
        UUID leaver = UUID.randomUUID();
        GONE.add(leaver);
        var board = board("Bulk edits");
        var foreign = board("Bulk target");
        UUID first = task(board, "Alpha", member);
        UUID second = task(board, "Beta", member);
        UUID archived = archived(board, member);
        var both = List.of(first, second);

        var priority = json(call("POST", board.bulk(), member, Map.of("action", "PRIORITY", "priority", "URGENT",
                "taskIds", List.of(first, second, archived, UUID.randomUUID())), 200));
        assertThat(errors(priority)).containsExactly("", "", "TASK_ARCHIVED", "TASK_NOT_FOUND");
        assertThat(jdbc.queryForObject("SELECT priority FROM tasks WHERE id=?", String.class, second)).isEqualTo("URGENT");

        call("POST", board.bulk(), member, Map.of("action", "ASSIGN", "taskIds", both, "assigneeId", teammate), 200);
        assertThat(assignees(first)).containsExactly(teammate);
        assertThat(assigned(first)).containsExactly(teammate);
        assertThat(assigned(second)).containsExactly(teammate);
        // Repeating the assignment and assigning oneself are both silent.
        call("POST", board.bulk(), member, Map.of("action", "ASSIGN", "taskIds", both, "assigneeId", teammate), 200);
        call("POST", board.bulk(), member, Map.of("action", "ASSIGN", "taskIds", both, "assigneeIds",
                List.of(teammate, member)), 200);
        assertThat(assignees(first)).containsExactly(teammate, member);
        assertThat(assigned(first)).containsExactly(teammate);

        String before = state(board);
        reject("POST", board.bulk(), member, Map.of("action", "PRIORITY", "taskIds", List.of(), "priority", "HIGH"),
                400, "INVALID_TASK_IDS");
        reject("POST", board.bulk(), member, Map.of("action", "PRIORITY", "priority", "HIGH",
                "taskIds", Stream.generate(UUID::randomUUID).limit(51).toList()), 400, "BULK_LIMIT_EXCEEDED");
        reject("POST", board.bulk(), member, Map.of("action", "MOVE", "taskIds", both,
                "destinationColumnId", foreign.todo()), 404, "RESOURCE_NOT_FOUND");
        reject("POST", board.bulk(), member, Map.of("action", "ASSIGN", "taskIds", both, "assigneeId", leaver),
                400, "INVALID_ASSIGNEE");
        reject("POST", board.bulk(), member, Map.of("action", "ARCHIVE", "taskIds", both, "padding", "x".repeat(70_000)),
                413, "PAYLOAD_TOO_LARGE");
        assertThat(state(board)).isEqualTo(before);

        call("POST", board.bulk(), member, Map.of("action", "ARCHIVE", "taskIds", List.of(first, archived)), 200);
        assertThat(jdbc.queryForObject("SELECT is_archived FROM tasks WHERE id=?", Boolean.class, first)).isTrue();
        call("POST", board.bulk(), member, Map.of("action", "ARCHIVE", "taskIds", List.of(first), "archived", false), 200);
        assertThat(jdbc.queryForObject("SELECT is_archived FROM tasks WHERE id=?", Boolean.class, first)).isFalse();

        jdbc.update("UPDATE boards SET is_archived=true WHERE id=?", board.id());
        reject("POST", board.bulk(), member, Map.of("action", "PRIORITY", "taskIds", both, "priority", "LOW"),
                409, "BOARD_ARCHIVED");
    }

    @Test
    void theLargestBulkEditWithRulesFitsTheBudget() throws Exception {
        UUID member = UUID.randomUUID();
        UUID assignee = UUID.randomUUID();
        // The budget is one of a service that runs. The first edits of a cold JVM take twice as long, on a runner that
        // shares its processors longer than the budget. Their answer does not matter, and they go to other boards.
        for (int warmUp = 0; warmUp < 3; warmUp++) {
            var other = ruledBoard("Warm-up " + warmUp, assignee);
            HTTP.send(moveAll(other, member), HttpResponse.BodyHandlers.discarding());
        }
        var board = ruledBoard("Largest bulk", assignee);
        var tasks = cards(board.todo());
        jdbc.execute("CREATE EXTENSION IF NOT EXISTS pg_stat_statements");
        jdbc.execute("SELECT pg_stat_statements_reset()");
        long started = System.nanoTime();
        var response = HTTP.send(moveAll(board, member), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        var result = json(response);
        System.out.println("Bulk of 50 with two rules took " + (System.nanoTime() - started) / 1_000_000 + " ms");
        // Every statement costs a part of the 2 s. The rules used to be read four times per card.
        assertThat(count("SELECT coalesce(sum(calls), 0) FROM pg_stat_statements WHERE query ILIKE '%from board_automation_rules%'"))
                .isBetween(1L, 6L);
        assertThat(count("SELECT sum(calls) FROM pg_stat_statements")).isLessThan(1600);
        assertThat(result.path("succeededCount").asInt()).isEqualTo(50);
        assertThat(executions(board)).hasSize(100).allSatisfy(run -> assertThat(run).startsWith("SUCCEEDED"));
        assertThat(count("SELECT count(*) FROM tasks WHERE column_id=? AND assignee_id=? AND priority='HIGH'",
                board.review(), assignee)).isEqualTo(50);

        // The rules are read once per transaction, so a rule that is switched off is gone in the next one.
        jdbc.update("UPDATE board_automation_rules SET enabled=false WHERE board_id=?", board.id());
        call("POST", board.bulk(), member, Map.of("action", "MOVE", "destinationColumnId", board.todo(),
                "taskIds", tasks), 200);
        call("POST", board.bulk(), member, Map.of("action", "MOVE", "destinationColumnId", board.review(),
                "taskIds", tasks), 200);
        assertThat(executions(board)).hasSize(100);
    }

    /**
     * Every card used to read both columns, and to number the whole one it left when it was archived. Archiving 50 of
     * 300 cards then never fitted the budget.
     */
    @Test
    void aBulkEditCostsTheSameInALargeColumn() throws Exception {
        UUID member = UUID.randomUUID();
        var board = board("Large columns");
        for (UUID column : List.of(board.todo(), board.review())) {
            // Positions with gaps, as an older write may have left them.
            jdbc.update("INSERT INTO tasks(column_id, title, \"position\") SELECT ?, 'Card ' || n, 3 * n FROM generate_series(1, 400) n",
                    column);
        }
        var todo = cards(board.todo());
        var review = cards(board.review());
        var moved = todo.subList(0, 50);
        jdbc.execute("CREATE EXTENSION IF NOT EXISTS pg_stat_statements");

        jdbc.execute("SELECT pg_stat_statements_reset()");
        call("POST", board.bulk(), member, Map.of("action", "MOVE", "destinationColumnId", board.review(),
                "taskIds", moved), 200);
        assertThat(cardsRead()).isLessThan(1000);
        assertThat(cards(board.todo())).isEqualTo(todo.subList(50, 400));
        assertThat(cards(board.review())).isEqualTo(Stream.concat(review.stream(), moved.stream()).toList());

        var archived = review.subList(0, 50);
        jdbc.execute("SELECT pg_stat_statements_reset()");
        call("POST", board.bulk(), member, Map.of("action", "ARCHIVE", "taskIds", archived), 200);
        assertThat(cardsRead()).isLessThan(1000);
        assertThat(count("SELECT sum(calls) FROM pg_stat_statements WHERE query ILIKE 'update tasks%'")).isLessThan(500);
        assertThat(cards(board.review()))
                .isEqualTo(Stream.concat(review.subList(50, 400).stream(), moved.stream()).toList());

        call("POST", board.bulk(), member, Map.of("action", "ARCHIVE", "archived", false, "taskIds", archived), 200);
        assertThat(cards(board.review())).isEqualTo(
                Stream.of(review.subList(50, 400), moved, archived).flatMap(List::stream).toList());
        for (UUID column : List.of(board.todo(), board.review())) {
            assertThat(jdbc.queryForList("SELECT \"position\" FROM tasks WHERE column_id=? ORDER BY 1", Integer.class, column))
                    .isEqualTo(java.util.stream.IntStream.range(0, cards(column).size()).boxed().toList());
        }
    }

    private static long cardsRead() {
        return count("SELECT coalesce(sum(rows), 0) FROM pg_stat_statements WHERE query ILIKE 'select%from tasks%'");
    }

    private static List<UUID> cards(UUID column) {
        return jdbc.queryForList("SELECT id FROM tasks WHERE column_id=? AND NOT is_archived ORDER BY \"position\", id",
                UUID.class, column);
    }

    /** 50 cards, and two rules for each card that reaches the review column. */
    private static Board ruledBoard(String name, UUID assignee) throws Exception {
        var board = board(name);
        createRule(board, "TASK_MOVED_TO_COLUMN", Map.of("columnId", board.review()), "ASSIGN_USER",
                Map.of("assigneeId", assignee));
        createRule(board, "TASK_ASSIGNED", Map.of(), "SET_PRIORITY", Map.of("priority", "HIGH"));
        jdbc.update("INSERT INTO tasks(column_id, title, \"position\") SELECT ?, 'Card ' || n, n - 1 FROM generate_series(1, 50) n",
                board.todo());
        return board;
    }

    private static HttpRequest moveAll(Board board, UUID actor) throws IOException {
        return request("POST", board.bulk(), actor, Map.of("action", "MOVE", "destinationColumnId", board.review(),
                "taskIds", cards(board.todo())), Map.of());
    }

    /** Auth's answer lives 2 s. Past it the whole edit is refused, and nothing of it may stay. */
    @Test
    void aBulkEditThatIsRefusedAtItsEndWritesNothing() throws Exception {
        UUID member = UUID.randomUUID();
        var board = board("Refused bulk");
        createRule(board, "TASK_MOVED_TO_COLUMN", Map.of("columnId", board.review()), "SET_PRIORITY",
                Map.of("priority", "HIGH"));
        jdbc.update("INSERT INTO tasks(column_id, title, \"position\") SELECT ?, 'Card ' || n, n - 1 FROM generate_series(1, 50) n",
                board.todo());
        var tasks = jdbc.queryForList("SELECT id FROM tasks WHERE column_id=? ORDER BY \"position\"", UUID.class, board.todo());
        String before = state(board);
        jdbc.execute("""
                CREATE FUNCTION slow_execution() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN PERFORM pg_sleep(0.1); RETURN NEW; END $$;
                CREATE TRIGGER slow_execution BEFORE INSERT ON board_automation_executions
                FOR EACH ROW EXECUTE FUNCTION slow_execution()
                """);
        try {
            call("POST", board.bulk(), member, Map.of("action", "MOVE", "destinationColumnId", board.review(),
                    "taskIds", tasks), 503);
        } finally {
            jdbc.execute("DROP TRIGGER slow_execution ON board_automation_executions; DROP FUNCTION slow_execution()");
        }
        assertThat(state(board)).isEqualTo(before);
        assertThat(executions(board)).isEmpty();
        assertThat(count("SELECT count(*) FROM tasks WHERE column_id=?", board.todo())).isEqualTo(50);
    }

    @Test
    void aGitMoveRunsTheRulesOnceInItsOwnTransaction() throws Exception {
        UUID assignee = UUID.randomUUID();
        var board = board("Git rules");
        UUID doing = column(board, "Doing", "IN_PROGRESS");
        createRule(board, "TASK_MOVED_TO_CATEGORY", Map.of("statusCategory", "IN_PROGRESS"), "ASSIGN_USER",
                Map.of("assigneeId", assignee));
        createRule(board, "TASK_ASSIGNED", Map.of(), "MOVE_TO_COLUMN", Map.of("columnId", board.review()));
        UUID task = task(board, "Pushed");
        var consumer = BoardApplication.gitConsumer(runtime, owner, HINTS::add);
        HINTS.clear();
        var push = git("git.commit_linked", task, 1);

        assertThat(consumer.consume(push, Instant.now())).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);

        assertThat(column(task)).isEqualTo(board.review());
        assertThat(assignees(task)).containsExactly(assignee);
        assertThat(assigned(task)).containsExactly(assignee);
        assertThat(events(task, "task.status_changed")).isEqualTo(2);
        assertThat(executions(board)).containsExactlyInAnyOrder("SUCCEEDED null 0", "SUCCEEDED null 1");
        assertThat(hints(board)).containsExactly(BoardMutationType.CARD_MOVED, BoardMutationType.CARD_UPDATED,
                BoardMutationType.CARD_MOVED);
        assertThat(HINTS.getFirst().data().destinationColumnId()).isEqualTo(doing);

        String after = state(board);
        assertThat(consumer.consume(push, Instant.now())).isEqualTo(ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED);
        assertThat(state(board)).isEqualTo(after);
        assertThat(HINTS).hasSize(3);
    }

    @Test
    void eventsParkedBehindAGapRunTheRulesOfEveryMove() throws Exception {
        var board = board("Git gap");
        UUID doing = column(board, "Doing", "IN_PROGRESS");
        createRule(board, "TASK_MOVED_TO_COLUMN", Map.of("columnId", doing), "SET_PRIORITY", Map.of("priority", "HIGH"));
        createRule(board, "TASK_MOVED_TO_COLUMN", Map.of("columnId", board.done()), "ADD_COMMENT", Map.of("content", "Merged"));
        UUID task = task(board, "Out of order");
        var consumer = BoardApplication.gitConsumer(runtime, owner, HINTS::add);

        assertThat(consumer.consume(git("git.pr_merged", task, 2), Instant.now()))
                .isEqualTo(ConsumerDeliveryOutcome.GAP_PARKED);
        assertThat(executions(board)).isEmpty();
        assertThat(consumer.consume(git("git.commit_linked", task, 1), Instant.now()))
                .isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);

        assertThat(column(task)).isEqualTo(board.done());
        assertThat(jdbc.queryForObject("SELECT priority FROM tasks WHERE id=?", String.class, task)).isEqualTo("HIGH");
        assertThat(comments(task)).containsExactly("Merged");
        assertThat(executions(board)).hasSize(2).allSatisfy(run -> assertThat(run).startsWith("SUCCEEDED"));
    }

    @Test
    void aFailedGitDeliveryLeavesNothingAndTheRetryRunsTheRuleOnce() throws Exception {
        UUID assignee = UUID.randomUUID();
        var board = board("Git retry");
        column(board, "Doing", "IN_PROGRESS");
        createRule(board, "TASK_MOVED_TO_CATEGORY", Map.of("statusCategory", "IN_PROGRESS"), "ASSIGN_USER",
                Map.of("assigneeId", assignee));
        UUID task = task(board, "Retried");
        var consumer = BoardApplication.gitConsumer(runtime, owner, HINTS::add);
        HINTS.clear();
        String before = state(board);
        // Refuses at the commit, after the rule has run.
        jdbc.execute("""
                CREATE FUNCTION refuse_at_commit() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'refused at commit'; END $$;
                CREATE CONSTRAINT TRIGGER refuse_at_commit AFTER INSERT ON board_git_event_receipts
                DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION refuse_at_commit()
                """);
        var push = git("git.commit_linked", task, 1);
        try {
            assertThatThrownBy(() -> consumer.consume(push, Instant.now())).isInstanceOf(Exception.class);
        } finally {
            jdbc.execute("DROP FUNCTION refuse_at_commit() CASCADE");
        }
        assertThat(state(board)).isEqualTo(before);
        assertThat(HINTS).isEmpty();

        assertThat(consumer.consume(push, Instant.now())).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(executions(board)).containsExactly("SUCCEEDED null 0");
        assertThat(assigned(task)).containsExactly(assignee);
    }

    @Test
    void aGitMoveTellsTheAuthorWhomTheirOwnRuleAssigns() throws Exception {
        var board = board("Git and the author");
        UUID doing = column(board, "Doing", "IN_PROGRESS");
        // The second rule assigns inside a chain, where the author stands in as the acting user.
        createRule(board, "TASK_MOVED_TO_COLUMN", Map.of("columnId", doing), "MOVE_TO_COLUMN",
                Map.of("columnId", board.review()));
        createRule(board, "TASK_MOVED_TO_COLUMN", Map.of("columnId", board.review()), "ASSIGN_USER",
                Map.of("assigneeId", board.admin()));
        UUID task = task(board, "Pushed for the author");

        assertThat(BoardApplication.gitConsumer(runtime, owner, HINTS::add).consume(
                git("git.commit_linked", task, 1), Instant.now())).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);

        assertThat(assignees(task)).containsExactly(board.admin());
        assertThat(assigned(task)).containsExactly(board.admin());
    }

    @Test
    void aGitDeliveryInterruptedWhileAskingLeavesNothing() throws Exception {
        var board = board("Git at shutdown");
        UUID doing = column(board, "Doing", "IN_PROGRESS");
        createRule(board, "TASK_MOVED_TO_COLUMN", Map.of("columnId", doing), "ASSIGN_USER",
                Map.of("assigneeId", UUID.randomUUID()));
        UUID task = task(board, "Pushed at shutdown");
        String before = state(board);
        var consumer = BoardApplication.gitConsumer(runtime, owner, HINTS::add);
        var push = git("git.commit_linked", task, 1);
        MEMBER_READ_MILLIS.set(1500);
        var outcome = new AtomicReference<Object>();
        var broker = Thread.ofPlatform().start(() -> {
            try {
                outcome.set(consumer.consume(push, Instant.now()));
            } catch (Exception failed) {
                outcome.set(failed);
            }
        });
        Thread.sleep(500);
        broker.interrupt();
        broker.join(10_000);
        assertThat(outcome.get()).isNotEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(state(board)).isEqualTo(before);

        MEMBER_READ_MILLIS.set(0);
        assertThat(consumer.consume(push, Instant.now())).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(executions(board)).containsExactly("SUCCEEDED null 0");
    }

    @Test
    void aGitMoveStaysWhenAuthCannotAnswerForItsRule() throws Exception {
        var board = board("Git without Auth");
        UUID doing = column(board, "Doing", "IN_PROGRESS");
        createRule(board, "TASK_MOVED_TO_COLUMN", Map.of("columnId", doing), "ASSIGN_USER",
                Map.of("assigneeId", UUID.randomUUID()));
        UUID task = task(board, "Pushed without Auth");
        MEMBER_READS_AVAILABLE.set(false);

        assertThat(BoardApplication.gitConsumer(runtime, owner, HINTS::add).consume(
                git("git.commit_linked", task, 1), Instant.now())).isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);

        assertThat(column(task)).isEqualTo(doing);
        assertThat(assignees(task)).isEmpty();
        assertThat(executions(board)).containsExactly("FAILED PERMISSION_CHECK_UNAVAILABLE 0");
    }

    @Test
    void aGitMoveAheadOfAColumnDeletionKeepsTheColumnAndItsCard() throws Exception {
        var board = board("Git move first");
        UUID doing = column(board, "Doing", "IN_PROGRESS");
        UUID task = task(board, "Pushed");

        var answers = gitMoveAndColumnDeletion(board, doing, task, true);

        assertThat(answers.deletion().statusCode()).isEqualTo(409);
        assertThat(json(answers.deletion()).path("code").asText()).isEqualTo("COLUMN_NOT_EMPTY");
        assertThat(column(task)).isEqualTo(doing);
        assertThat(answers.receipt()).isEqualTo("APPLIED");
        assertThat(events(task, "task.status_changed")).isEqualTo(1);
    }

    @Test
    void aColumnDeletionAheadOfAGitMoveLeavesTheCardWhereItWas() throws Exception {
        var board = board("Column deletion first");
        UUID doing = column(board, "Doing", "IN_PROGRESS");
        UUID task = task(board, "Pushed");

        var answers = gitMoveAndColumnDeletion(board, doing, task, false);

        assertThat(answers.deletion().statusCode()).isEqualTo(204);
        assertThat(count("SELECT count(*) FROM columns WHERE id=?", doing)).isZero();
        assertThat(column(task)).isEqualTo(board.todo());
        assertThat(answers.receipt()).isEqualTo("SKIPPED_TARGET_MISSING");
        assertThat(events(task, "task.status_changed")).isZero();
    }

    private record MoveAndDeletion(HttpResponse<String> deletion, String receipt) {}

    /** Both wait for the board, one after the other, so PostgreSQL lets them go on in that order. */
    private static MoveAndDeletion gitMoveAndColumnDeletion(Board board, UUID column, UUID task, boolean gitFirst)
            throws Exception {
        var consumer = BoardApplication.gitConsumer(runtime, owner, HINTS::add);
        var push = git("git.commit_linked", task, 1);
        CompletableFuture<ConsumerDeliveryOutcome> move;
        CompletableFuture<HttpResponse<String>> deletion;
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            new JdbcTemplate(new SingleConnectionDataSource(connection, true))
                    .queryForList("SELECT id FROM boards WHERE id=? FOR UPDATE", board.id());
            java.util.function.Supplier<CompletableFuture<ConsumerDeliveryOutcome>> git =
                    () -> CompletableFuture.supplyAsync(() -> {
                        try {
                            return consumer.consume(push, Instant.now());
                        } catch (java.sql.SQLException failed) {
                            throw new IllegalStateException(failed);
                        }
                    });
            var delete = request("DELETE", "/api/v1/columns/" + column, board.admin(), null, Map.of());
            if (gitFirst) {
                move = git.get();
                awaitWaiting(1);
                deletion = HTTP.sendAsync(delete, HttpResponse.BodyHandlers.ofString());
            } else {
                deletion = HTTP.sendAsync(delete, HttpResponse.BodyHandlers.ofString());
                awaitWaiting(1);
                move = git.get();
            }
            awaitWaiting(2);
            connection.commit();
        }
        assertThat(move.get(10, java.util.concurrent.TimeUnit.SECONDS))
                .isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        var answer = deletion.get(10, java.util.concurrent.TimeUnit.SECONDS);
        return new MoveAndDeletion(answer, jdbc.queryForObject(
                "SELECT outcome FROM board_git_event_receipts WHERE event_id=?", String.class, push.eventId()));
    }

    private static void awaitWaiting(int expected) throws Exception {
        long end = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(1500);
        int waiting = 0;
        while (waiting < expected && System.nanoTime() < end) {
            waiting = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock'"
                    + " AND datname=current_database()", Integer.class);
            Thread.sleep(5);
        }
        assertThat(waiting).as("transactions that wait for the board").isEqualTo(expected);
    }

    @Test
    void aRuleThatTargetsADeletedColumnStaysAndRecordsTheFailure() throws Exception {
        var board = board("Rule target gone");
        UUID gone = column(board, "Gone", "IN_PROGRESS");
        UUID rule = createRule(board, "TASK_CREATED", Map.of(), "MOVE_TO_COLUMN", Map.of("columnId", gone));

        call("DELETE", "/api/v1/columns/" + gone, board.admin(), null, 204);

        assertThat(count("SELECT count(*) FROM board_automation_rules WHERE id=?", rule)).isEqualTo(1);
        UUID task = task(board, "Created later");
        assertThat(column(task)).isEqualTo(board.todo());
        assertThat(executions(board)).containsExactly("FAILED COLUMN_NOT_FOUND 0");
    }

    private static SplitEventEnvelope git(String type, UUID task, long sequence) {
        return new SplitEventEnvelope(UUID.randomUUID(), type, 1, Instant.now().plusSeconds(sequence), UUID.randomUUID(),
                UUID.randomUUID(), WORKSPACE, task, "gitci", "board", sequence,
                "{\"taskId\":\"" + task + "\",\"repositoryId\":\"" + UUID.randomUUID() + "\"}");
    }

    private record Board(UUID id, UUID admin, UUID todo, UUID review, UUID done) {
        String path() {
            return "/api/v1/boards/" + id;
        }

        String rules() {
            return path() + "/automation-rules";
        }

        String bulk() {
            return path() + "/bulk-actions";
        }

        String tasks() {
            return "/api/v1/columns/" + todo + "/tasks";
        }
    }

    /** A board with its own admin, so that no test uses up the rate limit of another. */
    private static Board board(String name) throws Exception {
        UUID admin = UUID.randomUUID();
        ROLES.put(admin, "ADMIN");
        UUID board = id(json(call("POST", "/api/v1/boards", admin, Map.of("workspaceId", WORKSPACE, "name", name), 201)));
        var empty = new Board(board, admin, null, null, null);
        return new Board(board, admin, column(empty, "To do", "TODO"), column(empty, "In review", "IN_REVIEW"),
                column(empty, "Done", "DONE"));
    }

    private static UUID column(Board board, String name, String category) throws Exception {
        return id(json(call("POST", board.path() + "/columns", board.admin(),
                Map.of("name", name, "statusCategory", category), 201)));
    }

    private static UUID label(Board board, String name) throws Exception {
        return id(json(call("POST", board.path() + "/labels", board.admin(),
                Map.of("name", name, "color", "#4F46E5"), 201)));
    }

    private static UUID task(Board board, String title) throws Exception {
        return task(board, title, board.admin());
    }

    private static UUID task(Board board, String title, UUID actor) throws Exception {
        return id(json(call("POST", board.tasks(), actor, Map.of("title", title), 201)));
    }

    private static UUID archived(Board board, UUID actor) throws Exception {
        UUID task = task(board, "Archived", actor);
        String path = "/api/v1/tasks/" + task;
        send("PUT", path + "/archive", actor, null, Map.of("If-Match", etag(path, actor)), 200);
        return task;
    }

    private static JsonNode replace(UUID task, UUID actor, Map<String, Object> body) throws Exception {
        String path = "/api/v1/tasks/" + task;
        return json(send("PUT", path, actor, body, Map.of("If-Match", etag(path, actor)), 200));
    }

    private static String etag(String path, UUID actor) throws Exception {
        return call("GET", path, actor, null, 200).headers().firstValue("ETag").orElseThrow();
    }

    private static Map<String, Object> rule(String trigger, Map<String, Object> triggerConfig, String action,
            Map<String, Object> actionConfig) {
        return Map.of("name", trigger + " " + action, "triggerType", trigger, "triggerConfig", triggerConfig,
                "actionType", action, "actionConfig", actionConfig);
    }

    private static UUID createRule(Board board, String trigger, Map<String, Object> triggerConfig, String action,
            Map<String, Object> actionConfig) throws Exception {
        return id(json(call("POST", board.rules(), board.admin(), rule(trigger, triggerConfig, action, actionConfig), 201)));
    }

    private static long rules(Board board) {
        return jdbc.queryForObject("SELECT count(*) FROM board_automation_rules WHERE board_id=?", Long.class, board.id());
    }

    /** Status, reason and depth of every recorded run, oldest first. */
    private static List<String> executions(Board board) {
        return jdbc.queryForList("""
                SELECT status || ' ' || coalesce(reason, 'null') || ' ' || depth FROM board_automation_executions
                WHERE board_id=? ORDER BY executed_at, id
                """, String.class, board.id());
    }

    private static long count(String sql, Object... arguments) {
        return jdbc.queryForObject(sql, Long.class, arguments);
    }

    private static UUID column(UUID task) {
        return jdbc.queryForObject("SELECT column_id FROM tasks WHERE id=?", UUID.class, task);
    }

    private static List<UUID> assignees(UUID task) {
        return jdbc.queryForList("SELECT user_id FROM task_assignees WHERE task_id=? ORDER BY \"position\"", UUID.class, task);
    }

    private static List<String> comments(UUID task) {
        return jdbc.queryForList("SELECT content FROM task_comments WHERE task_id=?", String.class, task);
    }

    private static long events(UUID task, String type) {
        return jdbc.queryForObject("SELECT count(*) FROM split_transport_outbox WHERE aggregate_id=? AND event_type=?",
                Long.class, task, type);
    }

    private static List<UUID> assigned(UUID task) {
        return jdbc.queryForList("""
                SELECT (payload_json->>'assigneeId')::uuid FROM split_transport_outbox
                WHERE aggregate_id=? AND event_type='task.assigned' ORDER BY occurred_at
                """, UUID.class, task);
    }

    private static List<BoardMutationType> hints(Board board) {
        return HINTS.stream().filter(hint -> hint.boardId().equals(board.id())).map(BoardMutationMessage::type).toList();
    }

    private static List<String> errors(JsonNode bulk) {
        var errors = new ArrayList<String>();
        bulk.path("results").forEach(result -> errors.add(result.path("errorCode").asText("").replace("null", "")));
        return errors;
    }

    /** Everything a refused write could have changed on a board. */
    private static String state(Board board) {
        return jdbc.queryForObject("""
                SELECT (SELECT coalesce(string_agg(t::text, ';' ORDER BY t.id), '') FROM tasks t JOIN columns c ON c.id=t.column_id
                            WHERE c.board_id=b.id)
                    || (SELECT coalesce(string_agg(r::text, ';' ORDER BY r.id), '') FROM board_automation_rules r WHERE r.board_id=b.id)
                    || (SELECT count(*) FROM board_automation_executions e WHERE e.board_id=b.id)
                    || '/' || (SELECT count(*) FROM split_transport_outbox)
                    || '/' || (SELECT count(*) FROM board_audit_events)
                FROM boards b WHERE b.id=?
                """, String.class, board.id());
    }

    /** Holds the board, starts the request, changes something once it has passed its preflight, and lets it go on. */
    private static HttpResponse<String> whileLocked(Board board, UUID actor, String path, Object body,
            Consumer<JdbcTemplate> change) throws Exception {
        return locked(board, change, request("PATCH", path, actor, body, Map.of())).getFirst();
    }

    private static List<HttpResponse<String>> race(Board board, HttpRequest... requests) throws Exception {
        return locked(board, unused -> {}, requests);
    }

    private static List<HttpResponse<String>> locked(Board board, Consumer<JdbcTemplate> change, HttpRequest... requests)
            throws Exception {
        try (var connection = runtime.getConnection()) {
            connection.setAutoCommit(false);
            var locked = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            locked.queryForList("SELECT id FROM boards WHERE id=? FOR UPDATE", board.id());
            var pending = Arrays.stream(requests)
                    .map(request -> HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString())).toList();
            long end = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(1500);
            int waiting = 0;
            while (waiting < requests.length && System.nanoTime() < end) {
                waiting = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock'"
                        + " AND datname=current_database()", Integer.class);
                Thread.sleep(10);
            }
            assertThat(waiting).as("requests that wait for the board").isEqualTo(requests.length);
            assertThat(pending).noneMatch(CompletableFuture::isDone);
            change.accept(locked);
            connection.commit();
            var responses = new ArrayList<HttpResponse<String>>();
            for (var response : pending) responses.add(response.get());
            return responses;
        }
    }

    private static UUID id(JsonNode body) {
        return UUID.fromString(body.path("id").asText());
    }

    private static HttpRequest request(String method, String path, UUID actor, Object body, Map<String, String> headers)
            throws IOException {
        var request = HttpRequest.newBuilder(URI.create(base(gateway) + path)).method(method, body == null
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        if (actor != null) request.header("Authorization", "Bearer " + actor);
        if (body != null) request.header("Content-Type", "application/json");
        headers.forEach(request::header);
        return request.build();
    }

    private static HttpResponse<String> send(String method, String path, UUID actor, Object body,
            Map<String, String> headers, int status) throws Exception {
        var response = HTTP.send(request(method, path, actor, body, headers), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s %s", method, path, response.body()).isEqualTo(status);
        return response;
    }

    private static HttpResponse<String> call(String method, String path, UUID actor, Object body, int status)
            throws Exception {
        return send(method, path, actor, body, Map.of(), status);
    }

    private static void reject(String method, String path, UUID actor, Object body, int status, String code)
            throws Exception {
        assertThat(json(call(method, path, actor, body, status)).path("code").asText()).isEqualTo(code);
    }

    private static JsonNode json(HttpResponse<String> response) throws IOException {
        return JSON.readTree(response.body());
    }

    private static String base(ServletWebServerApplicationContext server) {
        return "http://127.0.0.1:" + server.getWebServer().getPort();
    }

    private static ServletWebServerApplicationContext start(String service, String... args) {
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Map.of("devflow.split.owner", service, "server.port", 0,
                "management.server.port", 0, "spring.main.banner-mode", "off"));
        app.addInitializers(context -> {
            var beans = context.getBeanFactory();
            beans.registerSingleton("ready", (BooleanSupplier) () -> true);
            beans.registerSingleton("onShutdown", (Runnable) () -> {});
            beans.registerSingleton("splitMeters", new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
            if (service.equals("board")) {
                BoardApplication.registerRest(runtime, beans);
                beans.registerSingleton("testHintSink", (BoardMutationHintSink) HINTS::add);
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
            String bearer = headers.getFirst("Authorization");
            if (bearer == null) {
                respond(exchange, 401, Map.of("code", "AUTHENTICATION_REQUIRED"));
                return;
            }
            UUID actor = UUID.fromString(bearer.substring("Bearer ".length()));
            UUID membership = actor.equals(FOREIGN_USER) ? FOREIGN_WORKSPACE : WORKSPACE;
            String expires = Instant.now().plusSeconds(3).toString();
            var fields = path.split("/");
            if (fields.length <= 5 || !path.startsWith("/internal/auth/workspaces/")) {
                respond(exchange, 200, Map.of("id", actor, "actorUserId", actor, "expiresAt", expires));
                return;
            }
            boolean members = "members".equals(fields[5]);
            if (members) ASKED.add(Arrays.stream(fields[6].split(",")).map(UUID::fromString).collect(Collectors.toSet()));
            if (members) LockSupport.parkNanos(Duration.ofMillis(MEMBERS_MILLIS.get()).toNanos());
            if (!ACCESS_AVAILABLE.get() || members && !MEMBERS_AVAILABLE.get()) {
                respond(exchange, 503, Map.of("code", "AUTH_DEPENDENCY_UNAVAILABLE"));
            } else if (GONE.contains(actor) || !membership.toString().equals(fields[4])) {
                respond(exchange, 403, Map.of("code", "FORBIDDEN"));
            } else if (members) {
                var answers = new LinkedHashMap<String, Boolean>();
                for (String id : fields[6].split(",")) answers.put(id, !GONE.contains(UUID.fromString(id)));
                respond(exchange, 200, Map.of("actorUserId", actor, "expiresAt", expires, "members", answers));
            } else {
                respond(exchange, 200, Map.of("actorUserId", actor, "expiresAt", expires,
                        "role", ROLES.getOrDefault(actor, "MEMBER")));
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
