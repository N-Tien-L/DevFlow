package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.fail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.springframework.mock.web.MockHttpServletResponse;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.ArrayList;
import java.time.ZoneOffset;
import java.time.LocalDate;
import java.sql.Timestamp;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.lowagie.text.pdf.PdfReader;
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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
    private static final UUID OUTSIDER = UUID.randomUUID();
    private static final UUID BOARD = UUID.randomUUID();
    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
    private static final AtomicBoolean ACCESS_AVAILABLE = new AtomicBoolean(true);
    private static final AtomicBoolean SESSION_REVOKED = new AtomicBoolean(false);
    private static final AtomicReference<String> MEMBER_ROLE = new AtomicReference<>("MEMBER");
    private static final AtomicBoolean INCOMPLETE_NAMES = new AtomicBoolean(false);
    private static final AtomicBoolean NAMES_AVAILABLE = new AtomicBoolean(true);
    private static final AtomicBoolean REVOKE_AFTER_NAMES = new AtomicBoolean(false);
    private static final AtomicBoolean REMOVE_AFTER_NAMES = new AtomicBoolean(false);
    private static final AtomicReference<String> REMOVED_MEMBER = new AtomicReference<>();
    private static final AtomicInteger ACCESS_DELAY_MS = new AtomicInteger();
    private static final AtomicReference<Map<String, String>> FULL_NAMES = new AtomicReference<>(Map.of());
    private static final AtomicBoolean ASSIGNEE_ACCESS_AVAILABLE = new AtomicBoolean(true);
    private static final AtomicInteger ASSIGNEE_LOOKUPS = new AtomicInteger();
    private static final AtomicInteger FAILED_HINTS = new AtomicInteger();
    private static final List<io.devflow.board.api.BoardMutationMessage> HINTS =
            new java.util.concurrent.CopyOnWriteArrayList<>();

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
    void customFieldsUseLiveRolesAndRoundTripTypedValues() throws Exception {
        UUID admin = MEMBER;
        UUID member = UUID.randomUUID();
        var fixture = featureBoard("Custom fields", WORKSPACE, member);
        String catalog = fixture.boardPath() + "/custom-fields";
        String values = fixture.taskPath() + "/custom-fields";
        var field = Map.of("name", "  Release   <track> ", "fieldType", "TEXT", "required", true);
        rejectFeature("POST", catalog, admin, field, 403, "CUSTOM_FIELD_FORBIDDEN");

        UUID text;
        UUID number;
        UUID select;
        UUID date;
        try {
            MEMBER_ROLE.set("ADMIN");
            var created = featureCall("POST", catalog, admin, field, 201);
            text = responseId(json(created));
            assertThat(created.headers().firstValue("Location")).contains(catalog + "/" + text);
            number = responseId(featureJson("POST", catalog, admin,
                    Map.of("name", "Budget", "fieldType", "NUMBER"), 201));
            select = responseId(featureJson("POST", catalog, admin,
                    Map.of("name", "Tier", "fieldType", "SELECT", "options", List.of(" P1 ", "<P2>")), 201));
            date = responseId(featureJson("POST", catalog, admin, Map.of("name", "Launch", "fieldType", "DATE"), 201));
            rejectFeature("POST", catalog, admin, field, 409, "CUSTOM_FIELD_NAME_TAKEN");
            rejectFeature("POST", catalog, admin, Map.of("name", "No options", "fieldType", "SELECT"),
                    400, "INVALID_CUSTOM_FIELD_OPTIONS");
            var listed = featureJson("GET", catalog, member, null, 200);
            assertThat(listed).hasSize(4);
            assertThat(listed.get(0).path("name").asText()).isEqualTo("Release <track>");
            assertThat(listed.get(0).path("required").asBoolean()).isTrue();
            assertThat(listed.get(2).path("options").get(1).asText()).isEqualTo("<P2>");
            rejectFeature("PATCH", catalog + "/" + select, admin, Map.of("fieldType", "TEXT"),
                    409, "FIELD_TYPE_IMMUTABLE");
            var patched = featureJson("PATCH", catalog + "/" + select, admin,
                    Map.of("name", "Priority tier", "position", 1), 200);
            assertThat(patched.path("name").asText()).isEqualTo("Priority tier");
            assertThat(patched.path("position").asInt()).isEqualTo(1);
        } finally {
            MEMBER_ROLE.set("MEMBER");
        }
        rejectFeature("PATCH", catalog + "/" + select, admin, Map.of("name", "Blocked"),
                403, "CUSTOM_FIELD_FORBIDDEN");
        rejectFeature("DELETE", catalog + "/" + date, admin, null, 403, "CUSTOM_FIELD_FORBIDDEN");

        var submitted = Map.of("values", List.of(Map.of("fieldId", text, "value", "<b>QA</b>\nRelease"),
                Map.of("fieldId", number, "value", 1250.5), Map.of("fieldId", select, "value", "P1"),
                Map.of("fieldId", date, "value", "2026-12-31")));
        var saved = featureJson("PUT", values, member, submitted, 200);
        assertThat(saved.path("taskId").asText()).isEqualTo(fixture.taskId().toString());
        var fields = saved.path("fields");
        assertThat(fields).hasSize(4);
        assertThat(fields.get(0).path("value").asText()).isEqualTo("<b>QA</b>\nRelease");
        assertThat(fields.get(1).path("value").asText()).isEqualTo("P1");
        assertThat(fields.get(2).path("value").doubleValue()).isEqualTo(1250.5);
        assertThat(fields.get(3).path("value").asText()).isEqualTo("2026-12-31");
        long audits = count("SELECT count(*) FROM board_audit_events WHERE resource_id=?", fixture.taskId());
        // A write answers with the in-memory timestamp; rereads carry the database's microseconds.
        var replayed = featureJson("PUT", values, member, submitted, 200);
        assertThat(withoutTimestamps(replayed)).isEqualTo(withoutTimestamps(saved));
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE resource_id=?", fixture.taskId())).isEqualTo(audits);
        rejectFeature("PUT", values, member, fieldValue(number, "1250.5"), 400, "CUSTOM_FIELD_TYPE_MISMATCH");
        rejectFeature("PUT", values, member, fieldValue(select, "not an option"), 400, "INVALID_CUSTOM_FIELD_OPTION");
        rejectFeature("PUT", values, member, fieldValue(date, "2026-02-30"), 400, "INVALID_CUSTOM_FIELD_DATE");
        rejectFeature("PUT", values, member, fieldValue(text, null), 400, "CUSTOM_FIELD_REQUIRED");
        rejectFeature("PUT", values, member, fieldValue(text, "x".repeat(70_000)), 413, "PAYLOAD_TOO_LARGE");
        assertThat(featureJson("GET", values, member, null, 200)).isEqualTo(replayed);
        featureJson("PATCH", catalog + "/" + select, USER, Map.of("options", List.of("<P2>")), 200);
        assertThat(featureJson("GET", values, member, null, 200).path("fields").get(1).path("value").asText())
                .isEqualTo("P1");
        assertThat(featureJson("PUT", values, member, fieldValue(number, null), 200)
                .path("fields").get(2).hasNonNull("value")).isFalse();
        featureCall("DELETE", catalog + "/" + date, USER, null, 204);
        assertThat(count("SELECT count(*) FROM task_custom_field_values WHERE field_id=?", date)).isZero();
        assertThat(featureJson("GET", catalog, member, null, 200)).hasSize(3);
    }

    @Test
    void filterPresetsKeepPrivateVisibilityAndCheckSharedRolesLive() throws Exception {
        UUID member = UUID.randomUUID();
        String board = createBoard("Preset visibility", member);
        String presets = board + "/filter-presets";
        UUID opaque = UUID.randomUUID();
        var personal = Map.of("name", "  My   <Urgent> & R&D ", "scope", "USER", "criteria", Map.of(
                "text", " checkout ", "assigneeId", "unassigned", "priority", "URGENT",
                "labelIds", List.of(opaque, opaque), "due", "OVERDUE", "issueType", "BUG", "blockedOnly", true));
        var response = featureCall("POST", presets, member, personal, 201);
        var saved = json(response);
        UUID personalId = responseId(saved);
        assertThat(response.headers().firstValue("Location")).contains(presets + "/" + personalId);
        assertThat(saved.path("scope").asText()).isEqualTo("USER");
        assertThat(saved.path("name").asText()).isEqualTo("My <Urgent> & R&D");
        assertThat(saved.path("ownerUserId").asText()).isEqualTo(member.toString());
        assertThat(saved.path("criteria")).isEqualTo(JSON.valueToTree(Map.of(
                "text", "checkout", "assigneeId", "unassigned", "priority", "URGENT",
                "labelIds", List.of(opaque), "due", "OVERDUE", "issueType", "BUG", "blockedOnly", true)));
        UUID otherPersonal = responseId(featureJson("POST", presets, USER, personal, 201));
        rejectFeature("POST", presets, member, personal, 409, "FILTER_PRESET_NAME_TAKEN");
        rejectFeature("POST", presets, member, Map.of("name", "Invalid", "scope", "USER",
                "criteria", Map.of("assigneeId", "bad-id")), 400, "INVALID_FILTER_CRITERIA");
        rejectFeature("POST", presets, member, Map.of("name", "Too large", "scope", "USER",
                "criteria", Map.of("text", "x".repeat(70_000))), 413, "PAYLOAD_TOO_LARGE");

        var shared = preset("Release triage", "BOARD");
        rejectFeature("POST", presets, MEMBER, shared, 403, "FILTER_PRESET_FORBIDDEN");
        UUID sharedId;
        try {
            MEMBER_ROLE.set("ADMIN");
            var created = featureJson("POST", presets, MEMBER, shared, 201);
            sharedId = responseId(created);
            assertThat(created.path("scope").asText()).isEqualTo("BOARD");
        } finally {
            MEMBER_ROLE.set("MEMBER");
        }
        rejectFeature("DELETE", presets + "/" + sharedId, MEMBER, null, 403, "FILTER_PRESET_FORBIDDEN");
        var visible = featureJson("GET", presets, member, null, 200);
        assertThat(visible.path("presets")).hasSize(2);
        assertThat(responseId(visible.path("presets").get(0))).isEqualTo(sharedId);
        assertThat(responseId(visible.path("presets").get(1))).isEqualTo(personalId);
        assertThat(featureJson("GET", board + "/filters", member, null, 200)).isEqualTo(visible);
        rejectFeature("DELETE", presets + "/" + otherPersonal, member, null, 404, "RESOURCE_NOT_FOUND");
        featureCall("DELETE", presets + "/" + personalId, member, null, 204);
        featureCall("DELETE", presets + "/" + sharedId, USER, null, 204);
        assertThat(featureJson("GET", presets, member, null, 200).path("presets")).isEmpty();
    }

    @Test
    void templatesKeepBuiltInsAndCreateExactlyOneEventWithAVerifiedAssignee() throws Exception {
        UUID actor = UUID.randomUUID();
        var fixture = featureBoard("Task templates", WORKSPACE, actor);
        String templates = fixture.boardPath() + "/task-templates";
        String instantiate = fixture.columnTasks() + "/from-template";
        var builtIns = featureJson("GET", templates, actor, null, 200);
        assertThat(builtIns).hasSize(2);
        assertThat(builtIns.get(0).path("builtInKey").asText()).isEqualTo("BUG");
        assertThat(builtIns.get(0).path("builtIn").asBoolean()).isTrue();
        assertThat(builtIns.get(0).path("checklistItems")).hasSize(4);
        assertThat(builtIns.get(1).path("builtInKey").asText()).isEqualTo("FEATURE");
        UUID bug = responseId(builtIns.get(0));
        rejectFeature("DELETE", templates + "/" + bug, USER, null, 409, "BUILT_IN_TEMPLATE_IMMUTABLE");
        rejectFeature("PATCH", templates + "/" + responseId(builtIns.get(1)), USER,
                Map.of("name", "Renamed"), 409, "BUILT_IN_TEMPLATE_IMMUTABLE");

        var template = Map.of("name", "Release prep", "descriptionTemplate", "Release steps",
                "defaultIssueType", "CHORE", "defaultPriority", "HIGH", "defaultStoryPoints", 8,
                "checklistItems", List.of("Tag release", "Run smoke test"));
        rejectFeature("POST", templates, MEMBER, template, 403, "TASK_TEMPLATE_FORBIDDEN");
        UUID custom;
        try {
            MEMBER_ROLE.set("ADMIN");
            var saved = featureJson("POST", templates, MEMBER, template, 201);
            assertThat(saved.path("builtIn").asBoolean()).isFalse();
            assertThat(saved.path("defaultStoryPoints").asInt()).isEqualTo(8);
            assertThat(saved.path("checklistItems")).hasSize(2);
            custom = responseId(saved);
            rejectFeature("POST", templates, MEMBER, Map.of("name", "  release prep  "),
                    409, "TASK_TEMPLATE_NAME_TAKEN");
            assertThat(featureJson("PATCH", templates + "/" + custom, MEMBER,
                    Map.of("defaultStoryPoints", 13), 200).path("defaultStoryPoints").asInt()).isEqualTo(13);
        } finally {
            MEMBER_ROLE.set("MEMBER");
        }
        rejectFeature("PATCH", templates + "/" + custom, MEMBER, Map.of("name", "Blocked"),
                403, "TASK_TEMPLATE_FORBIDDEN");
        rejectFeature("DELETE", templates + "/" + custom, MEMBER, null, 403, "TASK_TEMPLATE_FORBIDDEN");
        var request = Map.of("templateId", bug, "title", "Fix redirect", "assigneeId", MEMBER);
        assertThat(count("SELECT count(*) FROM tasks WHERE column_id=?", fixture.columnId())).isEqualTo(1);
        long audits = count("SELECT count(*) FROM board_audit_events WHERE workspace_id=?", WORKSPACE);
        long events = count("SELECT count(*) FROM split_transport_outbox WHERE workspace_id=?", WORKSPACE);
        for (UUID assignee : List.of(OUTSIDER, FOREIGN_USER)) {
            rejectFeature("POST", instantiate, actor, Map.of("templateId", bug, "assigneeId", assignee),
                    400, "INVALID_ASSIGNEE");
        }
        ASSIGNEE_ACCESS_AVAILABLE.set(false);
        try (var lock = runtime.getConnection()) {
            lock.setAutoCommit(false);
            try (var statement = lock.prepareStatement("SELECT id FROM boards WHERE id=? FOR UPDATE")) {
                statement.setObject(1, fixture.boardId());
                statement.executeQuery();
            }
            int lookups = ASSIGNEE_LOOKUPS.get();
            rejectFeature("POST", instantiate, actor, request, 503, "PERMISSION_CHECK_UNAVAILABLE");
            assertThat(ASSIGNEE_LOOKUPS.get()).isEqualTo(lookups + 1);
            lock.rollback();
        } finally {
            ASSIGNEE_ACCESS_AVAILABLE.set(true);
        }
        assertThat(count("SELECT count(*) FROM tasks WHERE column_id=?", fixture.columnId())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE workspace_id=?", WORKSPACE)).isEqualTo(audits);
        assertThat(count("SELECT count(*) FROM split_transport_outbox WHERE workspace_id=?", WORKSPACE)).isEqualTo(events);

        // Replaying the POST has the monolith's semantics: each successful request creates its own task.
        var created = featureCall("POST", instantiate, actor, request, 201);
        var task = json(created);
        UUID taskId = responseId(task);
        assertThat(created.headers().firstValue("Location")).contains("/api/v1/tasks/" + taskId);
        assertThat(task.path("title").asText()).isEqualTo("Fix redirect");
        assertThat(task.path("issueType").asText()).isEqualTo("BUG");
        assertThat(task.path("priority").asText()).isEqualTo("HIGH");
        assertThat(task.path("storyPoints").asInt()).isEqualTo(3);
        assertThat(task.path("assigneeId").asText()).isEqualTo(MEMBER.toString());
        assertThat(task.path("checklistTotal").asInt()).isEqualTo(4);
        assertThat(task.path("checklistCompleted").asInt()).isZero();
        var replay = featureJson("POST", instantiate, actor, request, 201);
        UUID replayId = responseId(replay);
        assertThat(replayId).isNotEqualTo(taskId);
        assertThat(taskEvents(taskId)).containsExactlyInAnyOrder("task.created", "task.assigned");
        assertThat(taskEvents(replayId)).containsExactlyInAnyOrder("task.created", "task.assigned");
        assertThat(jdbc.queryForList("SELECT user_id FROM task_assignees WHERE task_id=?", UUID.class, taskId))
                .containsExactly(MEMBER);
        var items = featureJson("GET", "/api/v1/tasks/" + taskId + "/checklist-items", actor, null, 200);
        assertThat(items).hasSize(4);
        assertThat(items.get(0).path("position").asInt()).isZero();
        assertThat(items.get(3).path("position").asInt()).isEqualTo(3);
        assertThat(owner.getBean(io.micrometer.core.instrument.MeterRegistry.class)
                .counter("devflow.board.templates.instantiations", "kind", "built_in", "outcome", "success").count())
                .isGreaterThanOrEqualTo(2.0);
        featureCall("DELETE", templates + "/" + custom, USER, null, 204);
        assertNoAutomation(fixture.boardId());
    }

    @Test
    void checklistsKeepProgressAndDoNotTriggerAutomationWithoutRules() throws Exception {
        UUID actor = UUID.randomUUID();
        var fixture = featureBoard("Checklist workflow", WORKSPACE, actor);
        String items = fixture.taskPath() + "/checklist-items";
        UUID first = responseId(featureJson("POST", items, actor, Map.of("title", " Draft   List<String> "), 201));
        UUID second = responseId(featureJson("POST", items, actor, Map.of("title", "Implement API"), 201));
        UUID third = responseId(featureJson("POST", items, actor, Map.of("title", "Write tests"), 201));
        var initial = featureJson("GET", items, actor, null, 200);
        assertThat(owner.getBeanNamesForType(io.devflow.board.internal.BoardAutomationEngine.class)).hasSize(1);
        assertThat(initial).hasSize(3);
        assertThat(initial.get(0).path("id").asText()).isEqualTo(first.toString());
        assertThat(initial.get(0).path("title").asText()).isEqualTo("Draft List<String>");
        assertThat(initial.get(0).path("completed").asBoolean()).isFalse();
        assertThat(initial.get(2).path("position").asInt()).isEqualTo(2);
        UUID sibling = responseId(featureJson("POST", fixture.columnTasks(), actor, Map.of("title", "Sibling"), 201));
        String siblingItem = "/api/v1/tasks/" + sibling + "/checklist-items/" + third;
        rejectFeature("PATCH", siblingItem, actor, Map.of("completed", true), 404, "RESOURCE_NOT_FOUND");
        rejectFeature("DELETE", siblingItem, actor, null, 404, "RESOURCE_NOT_FOUND");
        rejectFeature("POST", items, actor, Map.of("title", " "), 400, "VALIDATION_FAILED");
        rejectFeature("PATCH", items + "/" + third, actor, Map.of(), 400, "EMPTY_PATCH");
        rejectFeature("PATCH", items + "/" + third, actor, Map.of("position", 3), 400, "INVALID_POSITION");
        rejectFeature("PATCH", items + "/" + third, actor, Map.of("taskId", fixture.taskId()), 400, "UNKNOWN_FIELDS");
        var edit = Map.of("title", "Write <i>comprehensive</i> tests", "completed", true, "position", 0);
        var updated = featureJson("PATCH", items + "/" + third, actor, edit, 200);
        assertThat(updated.path("title").asText()).isEqualTo("Write <i>comprehensive</i> tests");
        assertThat(updated.path("completed").asBoolean()).isTrue();
        assertThat(updated.path("position").asInt()).isZero();
        long audits = count("SELECT count(*) FROM board_audit_events WHERE resource_id=?", fixture.taskId());
        var replayed = featureJson("PATCH", items + "/" + third, actor, edit, 200);
        assertThat(withoutTimestamps(replayed)).isEqualTo(withoutTimestamps(updated));
        assertThat(featureJson("PATCH", items + "/" + third, actor, edit, 200)).isEqualTo(replayed);
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE resource_id=?", fixture.taskId())).isEqualTo(audits);
        assertThat(featureJson("GET", fixture.taskPath(), actor, null, 200).path("checklistCompleted").asInt()).isEqualTo(1);
        var listed = featureJson("GET", fixture.columnTasks(), actor, null, 200).path("items").get(0);
        assertThat(listed.path("checklistTotal").asInt()).isEqualTo(3);

        featureCall("DELETE", items + "/" + first, actor, null, 204);
        var compacted = featureJson("GET", items, actor, null, 200);
        assertThat(compacted).hasSize(2);
        assertThat(responseId(compacted.get(0))).isEqualTo(third);
        assertThat(responseId(compacted.get(1))).isEqualTo(second);
        assertThat(compacted.get(1).path("position").asInt()).isEqualTo(1);
        featureJson("PATCH", items + "/" + second, actor, Map.of("completed", true), 200);
        assertThat(featureJson("GET", fixture.taskPath(), actor, null, 200).path("checklistCompleted").asInt()).isEqualTo(2);
        assertThat(taskEvents(fixture.taskId())).containsExactly("task.created");

        UUID done = UUID.fromString(createColumn(fixture.boardPath() + "/columns", "Done", "DONE", actor));
        featureJson("PATCH", fixture.taskPath() + "/move", actor, Map.of("columnId", done, "position", 0), 200);
        assertThat(taskEvents(fixture.taskId())).containsExactly("task.created", "task.status_changed");
        assertThat(jdbc.queryForObject("SELECT payload_json ->> 'newStatusCategory' FROM split_transport_outbox"
                + " WHERE aggregate_id=? AND event_type='task.status_changed'", String.class, fixture.taskId()))
                .isEqualTo("DONE");
        assertNoAutomation(fixture.boardId());
        featureCall("PUT", fixture.taskPath() + "/archive", actor, null, 428);
        call(gateway, "PUT", fixture.taskPath() + "/archive", actor, null, taskTag(fixture.taskPath()), 200);
        rejectFeature("DELETE", items + "/" + second, actor, null, 409, "TASK_ARCHIVED");
    }

    @Test
    void fieldPresetTemplateAndChecklistLimitsKeepTheirIndependentScopes() throws Exception {
        var fixture = featureBoard("Feature limits", WORKSPACE, USER);
        UUID board = fixture.boardId();
        jdbc.update("""
                INSERT INTO board_custom_fields (board_id, name, field_type, position, created_by)
                SELECT ?, 'Field ' || n, 'TEXT', n - 1, ? FROM generate_series(1, 20) n
                """, board, USER);
        jdbc.update("""
                INSERT INTO board_filter_presets (board_id, owner_user_id, name, scope, criteria_json)
                SELECT ?, ?, 'Preset ' || n, scope, '{"priority":"HIGH"}'
                FROM generate_series(1, 25) n CROSS JOIN (VALUES ('BOARD'), ('USER')) AS scopes(scope)
                """, board, USER);
        jdbc.update("""
                INSERT INTO board_task_templates (board_id, name, created_by)
                SELECT ?, 'Template ' || n, ? FROM generate_series(1, 30) n
                """, board, USER);
        jdbc.update("""
                INSERT INTO task_checklist_items (task_id, title, position, created_by)
                SELECT ?, 'Item ' || n, n - 1, ? FROM generate_series(1, 50) n
                """, fixture.taskId(), USER);

        rejectFeature("POST", fixture.boardPath() + "/custom-fields", USER,
                Map.of("name", "Extra", "fieldType", "TEXT"), 409, "CUSTOM_FIELD_LIMIT_REACHED");
        String presets = fixture.boardPath() + "/filter-presets";
        rejectFeature("POST", presets, USER, preset("Extra", "BOARD"), 409, "FILTER_PRESET_LIMIT_REACHED");
        rejectFeature("POST", presets, USER, preset("Extra", "USER"), 409, "FILTER_PRESET_LIMIT_REACHED");
        featureCall("POST", presets, UUID.randomUUID(), preset("Personal space", "USER"), 201);
        rejectFeature("POST", fixture.boardPath() + "/task-templates", USER, Map.of("name", "Extra"),
                409, "TASK_TEMPLATE_LIMIT_REACHED");
        rejectFeature("POST", fixture.taskPath() + "/checklist-items", USER, Map.of("title", "Extra"),
                409, "CHECKLIST_LIMIT_REACHED");
        assertThat(count("SELECT count(*) FROM board_custom_fields WHERE board_id=?", board)).isEqualTo(20);
        assertThat(count("SELECT count(*) FROM board_task_templates WHERE board_id=?", board)).isEqualTo(30);
        assertThat(count("SELECT count(*) FROM task_checklist_items WHERE task_id=?", fixture.taskId())).isEqualTo(50);

        featureCall("PATCH", fixture.boardPath(), USER, Map.of("archived", true), 200);
        rejectFeature("POST", presets, USER, preset("Archived", "BOARD"), 409, "BOARD_ARCHIVED");
        rejectFeature("POST", fixture.boardPath() + "/custom-fields", USER,
                Map.of("name", "Archived", "fieldType", "TEXT"), 409, "BOARD_ARCHIVED");
        rejectFeature("POST", fixture.taskPath() + "/checklist-items", USER, Map.of("title", "Archived"),
                409, "BOARD_ARCHIVED");
    }

    @Test
    void featureResourceIdsCannotCrossBoardOrWorkspaceBoundaries() throws Exception {
        UUID actor = UUID.randomUUID();
        var local = featureBoard("Feature isolation", WORKSPACE, actor);
        var other = featureBoard("Same workspace feature isolation", WORKSPACE, USER);
        var foreign = featureBoard("Foreign feature isolation", FOREIGN_WORKSPACE, FOREIGN_USER);
        for (var source : List.of(other, foreign)) {
            UUID admin = source.equals(foreign) ? FOREIGN_USER : USER;
            UUID field = responseId(featureJson("POST", source.boardPath() + "/custom-fields", admin,
                    Map.of("name", "Source field", "fieldType", "TEXT"), 201));
            UUID preset = responseId(featureJson("POST", source.boardPath() + "/filter-presets", admin,
                    preset("Source preset", "BOARD"), 201));
            UUID template = responseId(featureJson("POST", source.boardPath() + "/task-templates", admin,
                    Map.of("name", "Source template"), 201));
            UUID item = responseId(featureJson("POST", source.taskPath() + "/checklist-items", admin,
                    Map.of("title", "Source item"), 201));
            rejectFeature("PATCH", local.boardPath() + "/custom-fields/" + field, USER, Map.of("name", "Moved"),
                    404, "RESOURCE_NOT_FOUND");
            rejectFeature("DELETE", local.boardPath() + "/custom-fields/" + field, USER, null,
                    404, "RESOURCE_NOT_FOUND");
            rejectFeature("PUT", local.taskPath() + "/custom-fields", actor, fieldValue(field, "Cannot set"),
                    400, "INVALID_CUSTOM_FIELD");
            rejectFeature("DELETE", local.boardPath() + "/filter-presets/" + preset, USER, null,
                    404, "RESOURCE_NOT_FOUND");
            rejectFeature("PATCH", local.boardPath() + "/task-templates/" + template, USER, Map.of("name", "Moved"),
                    404, "RESOURCE_NOT_FOUND");
            rejectFeature("DELETE", local.boardPath() + "/task-templates/" + template, USER, null,
                    404, "RESOURCE_NOT_FOUND");
            rejectFeature("POST", local.columnTasks() + "/from-template", actor, Map.of("templateId", template),
                    404, "RESOURCE_NOT_FOUND");
            var builtIn = featureJson("GET", source.boardPath() + "/task-templates", admin, null, 200).get(0);
            rejectFeature("POST", local.columnTasks() + "/from-template", actor,
                    Map.of("templateId", responseId(builtIn)), 404, "RESOURCE_NOT_FOUND");
            rejectFeature("PATCH", local.taskPath() + "/checklist-items/" + item, actor, Map.of("title", "Moved"),
                    404, "RESOURCE_NOT_FOUND");
            rejectFeature("DELETE", local.taskPath() + "/checklist-items/" + item, actor, null,
                    404, "RESOURCE_NOT_FOUND");
        }
        UUID foreignLabel = responseId(featureJson("POST", foreign.boardPath() + "/labels", FOREIGN_USER,
                Map.of("name", "Foreign label", "color", "#123456"), 201));
        var criteria = Map.of("labelIds", List.of(foreignLabel), "assigneeId", FOREIGN_USER);
        var filter = featureJson("POST", local.boardPath() + "/filter-presets", actor,
                Map.of("name", "Opaque filter IDs", "scope", "USER", "criteria", criteria), 201);
        assertThat(filter.path("boardId").asText()).isEqualTo(local.boardId().toString());
        assertThat(filter.path("criteria").path("labelIds").get(0).asText()).isEqualTo(foreignLabel.toString());
        assertThat(filter.path("criteria").path("assigneeId").asText()).isEqualTo(FOREIGN_USER.toString());
        assertThat(count("SELECT count(*) FROM task_custom_field_values WHERE task_id=?", local.taskId())).isZero();
        assertThat(count("SELECT count(*) FROM task_checklist_items WHERE task_id=?", local.taskId())).isZero();
        assertThat(count("SELECT count(*) FROM tasks WHERE column_id=?", local.columnId())).isEqualTo(1);
    }

    @Test
    void newFeatureRoutesRequireLiveMembershipAndWriteNothingOnAuthFailure() throws Exception {
        UUID actor = UUID.randomUUID();
        var fixture = featureBoard("Feature authorization", WORKSPACE, actor);
        String board = fixture.boardPath();
        String task = fixture.taskPath();
        UUID id = UUID.randomUUID();
        record Request(String method, String path, Object body) {}
        var routes = List.of(
                new Request("GET", board + "/custom-fields", null),
                new Request("POST", board + "/custom-fields", Map.of("name", "Field", "fieldType", "TEXT")),
                new Request("PATCH", board + "/custom-fields/" + id, Map.of("name", "Field")),
                new Request("DELETE", board + "/custom-fields/" + id, null),
                new Request("GET", task + "/custom-fields", null),
                new Request("PUT", task + "/custom-fields", fieldValue(id, "Value")),
                new Request("GET", board + "/filter-presets", null),
                new Request("GET", board + "/filters", null),
                new Request("POST", board + "/filter-presets", preset("Filter", "USER")),
                new Request("DELETE", board + "/filter-presets/" + id, null),
                new Request("GET", board + "/task-templates", null),
                new Request("POST", board + "/task-templates", Map.of("name", "Template")),
                new Request("PATCH", board + "/task-templates/" + id, Map.of("name", "Template")),
                new Request("DELETE", board + "/task-templates/" + id, null),
                new Request("POST", fixture.columnTasks() + "/from-template", Map.of("templateId", id)),
                new Request("GET", task + "/checklist-items", null),
                new Request("POST", task + "/checklist-items", Map.of("title", "Checklist")),
                new Request("PATCH", task + "/checklist-items/" + id, Map.of("completed", true)),
                new Request("DELETE", task + "/checklist-items/" + id, null));
        long audits = count("SELECT count(*) FROM board_audit_events WHERE workspace_id=?", WORKSPACE);
        for (var route : routes) {
            featureCall(route.method(), route.path(), null, route.body(), 401);
            for (UUID refused : List.of(OUTSIDER, FOREIGN_USER)) {
                rejectFeature(route.method(), route.path(), refused, route.body(), 404, "RESOURCE_NOT_FOUND");
            }
        }
        ACCESS_AVAILABLE.set(false);
        try {
            for (var route : routes) {
                rejectFeature(route.method(), route.path(), actor, route.body(), 503, "PERMISSION_CHECK_UNAVAILABLE");
            }
        } finally {
            ACCESS_AVAILABLE.set(true);
        }
        assertThat(count("SELECT count(*) FROM board_custom_fields WHERE board_id=?", fixture.boardId())).isZero();
        assertThat(count("SELECT count(*) FROM board_filter_presets WHERE board_id=?", fixture.boardId())).isZero();
        assertThat(count("SELECT count(*) FROM board_task_templates WHERE board_id=?", fixture.boardId())).isZero();
        assertThat(count("SELECT count(*) FROM task_checklist_items WHERE task_id=?", fixture.taskId())).isZero();
        assertThat(count("SELECT count(*) FROM task_custom_field_values WHERE task_id=?", fixture.taskId())).isZero();
        assertThat(count("SELECT count(*) FROM tasks WHERE column_id=?", fixture.columnId())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE workspace_id=?", WORKSPACE)).isEqualTo(audits);
        assertThat(taskEvents(fixture.taskId())).containsExactly("task.created");
        assertNoAutomation(fixture.boardId());
    }

    @Test
    void featureValidationErrorsAndHintsMatchTheMonolith() throws Exception {
        UUID actor = UUID.randomUUID();
        var fixture = featureBoard("Feature validation", WORKSPACE, actor);
        String fields = fixture.boardPath() + "/custom-fields";
        String values = fixture.taskPath() + "/custom-fields";
        String items = fixture.taskPath() + "/checklist-items";
        String presets = fixture.boardPath() + "/filter-presets";

        rejectFeature("POST", fields, USER, Map.of("name", "Duplicate", "fieldType", "SELECT",
                "options", List.of("Prod", "prod")), 400, "INVALID_CUSTOM_FIELD_OPTIONS");
        rejectFeature("POST", fields, USER, Map.of("name", "Text", "fieldType", "TEXT", "options", List.of("A")),
                400, "INVALID_CUSTOM_FIELD_OPTIONS");
        UUID number = responseId(featureJson("POST", fields, USER,
                Map.of("name", "Budget", "fieldType", "NUMBER"), 201));
        for (String outOfRange : List.of("1.12345", "1e2147483648", "0e2147483648")) {
            var response = call(gateway, "PUT", values, actor,
                    "{\"values\":[{\"fieldId\":\"" + number + "\",\"value\":" + outOfRange + "}]}", null, 400);
            assertThat(json(response).path("code").asText()).isEqualTo("CUSTOM_FIELD_NUMBER_OUT_OF_RANGE");
        }
        featureCall("PUT", values, actor, fieldValue(number, 5), 200);

        rejectFeature("POST", items, actor, Map.of("title", "\u00A0\u200B"), 400, "CHECKLIST_TITLE_REQUIRED");
        rejectFeature("POST", items, actor, Map.of("title", "x".repeat(256)), 400, "CHECKLIST_TITLE_TOO_LONG");
        UUID item = responseId(featureJson("POST", items, actor, Map.of("title", "  " + "a".repeat(255) + "  "), 201));
        featureCall("PATCH", items + "/" + item, actor, Map.of("completed", true), 200);
        assertThat(HINTS.stream().filter(hint -> hint.boardId().equals(fixture.boardId())).map(hint -> hint.type().name()))
                .contains("BOARD_UPDATED", "CARD_UPDATED", "CARD_CHECKLIST_CHANGED");

        rejectFeature("POST", presets, actor, Map.of("name", " \u200B ", "scope", "USER", "criteria", Map.of()),
                400, "FILTER_PRESET_NAME_REQUIRED");
        rejectFeature("POST", presets, actor, Map.of("name", "Bad", "scope", "USER",
                "criteria", Map.of("unknown", "x")), 400, "INVALID_FILTER_CRITERIA");
        var labels = java.util.stream.Stream.generate(UUID::randomUUID).limit(21).toList();
        rejectFeature("POST", presets, actor, Map.of("name", "Too many labels", "scope", "USER",
                "criteria", Map.of("labelIds", labels)), 400, "INVALID_FILTER_CRITERIA");

        jdbc.update("UPDATE tasks SET is_archived=true, archived_at=CURRENT_TIMESTAMP WHERE id=?", fixture.taskId());
        rejectFeature("PUT", values, actor, fieldValue(number, 6), 409, "TASK_ARCHIVED");
        rejectFeature("POST", items, actor, Map.of("title", "Late"), 409, "TASK_ARCHIVED");
        featureCall("PATCH", fixture.boardPath(), USER, Map.of("archived", true), 200);
        rejectFeature("PUT", values, actor, fieldValue(number, 6), 409, "BOARD_ARCHIVED");

        // The preset budget is per actor, so a fresh one cannot disturb other tests.
        UUID throttled = UUID.randomUUID();
        HttpResponse<String> limited = null;
        for (int attempt = 0; attempt < 70 && limited == null; attempt++) {
            var request = HttpRequest.newBuilder(URI.create(base(gateway) + presets + "/" + UUID.randomUUID()))
                    .header("Authorization", "Bearer " + throttled).DELETE().build();
            var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 429) limited = response;
        }
        assertThat(limited).isNotNull();
        assertThat(limited.headers().firstValue("Retry-After")).isPresent();
        assertThat(json(limited).path("code").asText()).isEqualTo("RATE_LIMIT_EXCEEDED");
    }

    @Test
    void backlogRankingKeepsOrderRebalancesAndIgnoresRepeats() throws Exception {
        UUID actor = UUID.randomUUID();
        var scrum = scrumBoard("Backlog ranking", WORKSPACE, actor);
        UUID a = scrumTask(scrum.todo(), "Task A", 3, actor);
        UUID b = scrumTask(scrum.todo(), "Task B", 5, actor);
        UUID c = scrumTask(scrum.todo(), "Task C", 8, actor);
        String backlog = scrum.boardPath() + "/backlog";
        String rank = backlog + "/rank";

        var initial = featureJson("GET", backlog, actor, null, 200);
        assertThat(initial.path("boardId").asText()).isEqualTo(scrum.boardId().toString());
        assertThat(initial.path("workspaceId").asText()).isEqualTo(WORKSPACE.toString());
        assertThat(initial.path("totalCount").asInt()).isEqualTo(3);
        assertThat(initial.path("totalStoryPoints").asInt()).isEqualTo(16);
        assertThat(ids(initial.path("items"))).containsExactly(a, b, c);

        long hints = hintCount(scrum.boardId(), "BACKLOG_UPDATED");
        var between = Map.of("taskId", c, "previousTaskId", a, "nextTaskId", b);
        var moved = featureJson("PATCH", rank, actor, between, 200);
        assertThat(moved.path("rebalanced").asBoolean()).isFalse();
        assertThat(rankOf(a)).isLessThan(moved.path("backlogRank").asText());
        assertThat(moved.path("backlogRank").asText()).isLessThan(rankOf(b));
        long audits = count("SELECT count(*) FROM board_audit_events WHERE resource_id=?", c);
        assertThat(featureJson("PATCH", rank, actor, between, 200)).isEqualTo(moved);
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE resource_id=?", c)).isEqualTo(audits);
        assertThat(hintCount(scrum.boardId(), "BACKLOG_UPDATED")).isEqualTo(hints + 1);

        assertThat(featureJson("PATCH", rank, actor, Map.of("taskId", b, "nextTaskId", a), 200)
                .path("rebalanced").asBoolean()).isFalse();
        assertThat(ids(featureJson("GET", backlog, actor, null, 200).path("items"))).containsExactly(b, a, c);

        jdbc.update("UPDATE tasks SET backlog_rank=? WHERE id=?", "000010" + "a".repeat(42), b);
        jdbc.update("UPDATE tasks SET backlog_rank=? WHERE id=?", "000010" + "a".repeat(41) + "b", a);
        jdbc.update("UPDATE tasks SET backlog_rank='000020' WHERE id=?", c);
        assertThat(featureJson("PATCH", rank, actor, Map.of("taskId", c, "previousTaskId", b, "nextTaskId", a), 200)
                .path("rebalanced").asBoolean()).isTrue();
        assertThat(List.of(rankOf(b), rankOf(c), rankOf(a))).containsExactly("000010", "000020", "000030");

        jdbc.update("UPDATE tasks SET backlog_rank=NULL WHERE id=?", a);
        assertThat(featureJson("PATCH", rank, actor, Map.of("taskId", c, "previousTaskId", b, "nextTaskId", a), 200)
                .path("rebalanced").asBoolean()).isTrue();
        assertThat(rankOf(b)).isLessThan(rankOf(c));
        assertThat(rankOf(c)).isLessThan(rankOf(a));
        jdbc.update("UPDATE tasks SET backlog_rank=NULL WHERE id=?", a);
        assertThat(featureJson("PATCH", rank, actor, Map.of("taskId", c, "previousTaskId", a), 200)
                .path("rebalanced").asBoolean()).isTrue();
        assertThat(rankOf(a)).isLessThan(rankOf(c));
    }

    @Test
    void sprintLifecycleMovesUnfinishedWorkOnceAndPublishesNoDomainEvent() throws Exception {
        UUID actor = UUID.randomUUID();
        var scrum = scrumBoard("Sprint lifecycle", WORKSPACE, actor);
        UUID done = scrumTask(scrum.todo(), "Done Feature", 5, actor);
        UUID bug = scrumTask(scrum.todo(), "Open Bug", 3, actor);
        UUID chore = scrumTask(scrum.todo(), "Open Chore", 8, actor);
        String sprints = scrum.boardPath() + "/sprints";

        var created = featureCall("POST", sprints, actor, Map.of("name", "  Sprint   1 ", "goal", "Deliver",
                "startDate", "2026-12-01", "endDate", "2026-12-14"), 201);
        UUID first = responseId(json(created));
        assertThat(created.headers().firstValue("Location")).contains("/api/v1/sprints/" + first);
        assertThat(json(created).path("name").asText()).isEqualTo("Sprint 1");
        assertThat(json(created).path("status").asText()).isEqualTo("PLANNED");
        assertThat(json(created).path("createdBy").asText()).isEqualTo(actor.toString());
        UUID second = responseId(featureJson("POST", sprints, actor, Map.of("name", "Sprint 2"), 201));
        String one = "/api/v1/sprints/" + first;
        String two = "/api/v1/sprints/" + second;

        var patched = featureJson("PATCH", one, actor, Map.of("name", "Sprint 1 Core", "goal", "Ship"), 200);
        assertThat(patched.path("name").asText()).isEqualTo("Sprint 1 Core");
        assertThat(patched.path("goal").asText()).isEqualTo("Ship");

        long events = outboxRows();
        var assigned = featureJson("POST", one + "/tasks", actor, Map.of("taskIds", List.of(done, bug, chore)), 200);
        assertThat(assigned.path("totalTaskCount").asInt()).isEqualTo(3);
        assertThat(assigned.path("totalStoryPoints").asInt()).isEqualTo(16);
        long hints = hintCount(scrum.boardId(), "SPRINT_UPDATED");
        featureJson("POST", one + "/tasks", actor, Map.of("taskIds", List.of(done, bug, chore)), 200);
        assertThat(hintCount(scrum.boardId(), "SPRINT_UPDATED")).isEqualTo(hints);
        assertThat(featureJson("GET", scrum.boardPath() + "/backlog", actor, null, 200).path("totalCount").asInt()).isZero();

        assertThat(featureJson("DELETE", one + "/tasks", actor, Map.of("taskIds", List.of(chore)), 200)
                .path("totalTaskCount").asInt()).isEqualTo(2);
        assertThat(ids(featureJson("GET", scrum.boardPath() + "/backlog", actor, null, 200).path("items")))
                .containsExactly(chore);
        assertThat(rankOf(chore)).isNotBlank();
        featureJson("POST", one + "/tasks", actor, Map.of("taskIds", List.of(chore)), 200);
        assertThat(featureJson("DELETE", one + "/tasks/" + chore, actor, null, 200)
                .path("totalTaskCount").asInt()).isEqualTo(2);
        // Removing a card that is already out of the sprint is a no-op.
        hints = hintCount(scrum.boardId(), "SPRINT_UPDATED");
        featureJson("DELETE", one + "/tasks/" + chore, actor, null, 200);
        assertThat(hintCount(scrum.boardId(), "SPRINT_UPDATED")).isEqualTo(hints);
        featureJson("POST", one + "/tasks", actor, Map.of("taskIds", List.of(chore)), 200);

        var started = featureJson("POST", one + "/start", actor, null, 200);
        assertThat(started.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(started.path("startedAt").asText()).isNotBlank();
        rejectFeature("POST", one + "/start", actor, null, 409, "INVALID_SPRINT_STATE");
        rejectFeature("POST", two + "/start", actor, null, 409, "ACTIVE_SPRINT_EXISTS");
        rejectFeature("POST", two + "/complete", actor, Map.of("unfinishedAction", "MOVE_TO_BACKLOG"),
                409, "INVALID_SPRINT_STATE");
        var listed = featureJson("GET", sprints, actor, null, 200);
        assertThat(ids(listed)).containsExactly(first, second);
        assertThat(listed.get(0).path("tasks")).hasSize(3);
        assertThat(outboxRows()).isEqualTo(events);

        UUID finished = UUID.fromString(createColumn(scrum.boardPath() + "/columns", "Done", "DONE", actor));
        featureJson("PATCH", "/api/v1/tasks/" + done + "/move", actor, Map.of("columnId", finished, "position", 0), 200);
        assertThat(taskEvents(done)).containsExactly("task.created", "task.status_changed");
        events = outboxRows();

        var next = Map.of("unfinishedAction", "MOVE_TO_NEXT_SPRINT", "targetSprintId", second);
        var completed = featureJson("POST", one + "/complete", actor, next, 200);
        assertThat(completed.path("sprint").path("status").asText()).isEqualTo("COMPLETED");
        assertThat(completed.path("completedTaskCount").asInt()).isEqualTo(1);
        assertThat(completed.path("completedStoryPoints").asInt()).isEqualTo(5);
        assertThat(completed.path("movedTaskCount").asInt()).isEqualTo(2);
        assertThat(completed.path("movedStoryPoints").asInt()).isEqualTo(11);
        assertThat(completed.path("targetSprintId").asText()).isEqualTo(second.toString());
        assertThat(sprintOf(done)).isEqualTo(first);
        assertThat(List.of(sprintOf(bug), sprintOf(chore))).containsOnly(second);
        rejectFeature("POST", one + "/complete", actor, next, 409, "INVALID_SPRINT_STATE");
        rejectFeature("PATCH", one, actor, Map.of("name", "Late"), 409, "INVALID_SPRINT_STATE");
        rejectFeature("POST", two + "/tasks", actor, Map.of("taskIds", List.of(done)), 409, "INVALID_SPRINT_STATE");
        rejectFeature("DELETE", two + "/tasks", actor, Map.of("taskIds", List.of(done)), 409, "INVALID_SPRINT_STATE");
        assertThat(ids(featureJson("GET", sprints, actor, null, 200))).containsExactly(second, first);

        featureJson("POST", two + "/start", actor, Map.of("startDate", "2026-12-15", "goal", "Next"), 200);
        var returned = featureJson("POST", two + "/complete", actor, Map.of("unfinishedAction", "MOVE_TO_BACKLOG"), 200);
        assertThat(returned.path("completedTaskCount").asInt()).isZero();
        assertThat(returned.path("movedTaskCount").asInt()).isEqualTo(2);
        assertThat(sprintOf(bug)).isNull();
        assertThat(sprintOf(chore)).isNull();
        var backlog = featureJson("GET", scrum.boardPath() + "/backlog", actor, null, 200);
        assertThat(backlog.path("totalCount").asInt()).isEqualTo(2);
        assertThat(backlog.path("totalStoryPoints").asInt()).isEqualTo(11);
        assertThat(outboxRows()).isEqualTo(events);
        assertNoAutomation(scrum.boardId());
        var meters = owner.getBean(io.micrometer.core.instrument.MeterRegistry.class);
        assertThat(meters.counter("devflow.board.sprints", "action", "start", "outcome", "conflict").count())
                .isGreaterThanOrEqualTo(1.0);
        assertThat(meters.counter("devflow.board.sprints", "action", "complete", "outcome", "success").count())
                .isGreaterThanOrEqualTo(2.0);
    }

    @Test
    void sprintAndBacklogValidationErrorsMatchTheMonolith() throws Exception {
        UUID actor = UUID.randomUUID();
        var scrum = scrumBoard("Sprint validation", WORKSPACE, actor);
        UUID a = scrumTask(scrum.todo(), "Task A", 3, actor);
        UUID b = scrumTask(scrum.todo(), "Task B", 5, actor);
        UUID c = scrumTask(scrum.todo(), "Task C", 2, actor);
        String sprints = scrum.boardPath() + "/sprints";
        String rank = scrum.boardPath() + "/backlog/rank";

        rejectFeature("PATCH", rank, actor, Map.of("taskId", a, "previousTaskId", b, "nextTaskId", b),
                400, "INVALID_ANCHOR");
        rejectFeature("PATCH", rank, actor, Map.of("taskId", a, "previousTaskId", c, "nextTaskId", b),
                400, "INVALID_ANCHOR");
        rejectFeature("PATCH", rank, actor, Map.of("taskId", a), 400, "INVALID_ANCHOR");
        rejectFeature("POST", sprints, actor, Map.of("name", "Inverted", "startDate", "2026-12-20",
                "endDate", "2026-12-10"), 400, "INVALID_DATE_RANGE");
        rejectRaw("POST", sprints, actor, "{\"name\":\"Numeric\",\"startDate\":12345}", 400, "INVALID_REQUEST");
        rejectRaw("POST", sprints, actor, "{\"name\":\"Array\",\"startDate\":[2026,12,1]}", 400, "INVALID_REQUEST");
        rejectRaw("POST", sprints, actor,
                "{\"name\":\"Year\",\"startDate\":\"+10000-01-01\",\"endDate\":\"+10000-01-14\"}",
                400, "INVALID_DATE_RANGE");
        rejectFeature("POST", sprints, actor, Map.of("name", " "), 400, "VALIDATION_FAILED");
        UUID first = responseId(featureJson("POST", sprints, actor, Map.of("name", "Sprint 1"), 201));
        UUID second = responseId(featureJson("POST", sprints, actor, Map.of("name", "Sprint 2"), 201));
        String one = "/api/v1/sprints/" + first;
        rejectFeature("PATCH", one, actor, Map.of(), 400, "EMPTY_PATCH");
        rejectFeature("PATCH", one, actor, Map.of("status", "ACTIVE"), 400, "UNKNOWN_FIELDS");
        rejectRaw("PATCH", one, actor, "{\"endDate\":[2026,12,14]}", 400, "INVALID_REQUEST");
        rejectRaw("POST", one + "/start", actor, "{\"startDate\":12345}", 400, "INVALID_REQUEST");

        featureJson("POST", one + "/tasks", actor, Map.of("taskIds", List.of(a, b)), 200);
        rejectFeature("PATCH", rank, actor, Map.of("taskId", a, "nextTaskId", c), 409, "TASK_NOT_IN_BACKLOG");
        featureJson("POST", one + "/start", actor, null, 200);
        rejectRaw("PATCH", one, actor, "{\"startDate\":null}", 400, "INVALID_DATE_RANGE");
        rejectRaw("PATCH", one, actor, "{\"endDate\":null}", 400, "INVALID_DATE_RANGE");
        rejectRaw("POST", one + "/complete", actor, "{\"unfinishedAction\":0}", 400, "INVALID_REQUEST");
        rejectFeature("POST", one + "/complete", actor, Map.of("unfinishedAction", "MOVE_TO_NEXT_SPRINT"),
                400, "TARGET_SPRINT_REQUIRED");
        rejectFeature("POST", one + "/complete", actor,
                Map.of("unfinishedAction", "MOVE_TO_NEXT_SPRINT", "targetSprintId", first),
                400, "INVALID_TARGET_SPRINT");
        rejectFeature("POST", one + "/complete", actor,
                Map.of("unfinishedAction", "MOVE_TO_BACKLOG", "targetSprintId", second), 400, "INVALID_TARGET_SPRINT");

        String cPath = "/api/v1/tasks/" + c;
        call(gateway, "PUT", cPath + "/archive", actor, null, etag(cPath, actor), 200);
        rejectFeature("PATCH", rank, actor, Map.of("taskId", c), 409, "TASK_ARCHIVED");
        rejectFeature("POST", one + "/tasks", actor, Map.of("taskIds", List.of(c)), 409, "TASK_ARCHIVED");
        rejectFeature("DELETE", one + "/tasks", actor, Map.of("taskIds", List.of(c)), 409, "TASK_ARCHIVED");

        // A restored card leaves a sprint that was completed while the card was archived.
        String aPath = "/api/v1/tasks/" + a;
        var archived = call(gateway, "PUT", aPath + "/archive", actor, null, etag(aPath, actor), 200);
        featureJson("POST", one + "/complete", actor, Map.of("unfinishedAction", "MOVE_TO_BACKLOG"), 200);
        var restored = json(call(gateway, "DELETE", aPath + "/archive", actor, null,
                archived.headers().firstValue("ETag").orElseThrow(), 200));
        assertThat(restored.path("sprintId").isNull() || restored.path("sprintId").isMissingNode()).isTrue();
        assertThat(restored.path("backlogRank").asText()).isNotBlank();
        featureJson("POST", "/api/v1/sprints/" + second + "/start", actor, null, 200);
        rejectFeature("POST", "/api/v1/sprints/" + second + "/complete", actor,
                Map.of("unfinishedAction", "MOVE_TO_NEXT_SPRINT", "targetSprintId", first),
                409, "INVALID_TARGET_SPRINT");

        rejectFeature("POST", sprints, actor, Map.of("name", "Big", "goal", "x".repeat(70_000)),
                413, "PAYLOAD_TOO_LARGE");
        rejectFeature("PATCH", rank, actor, Map.of("padding", "x".repeat(70_000)), 413, "PAYLOAD_TOO_LARGE");
        featureCall("PATCH", scrum.boardPath(), USER, Map.of("archived", true), 200);
        rejectFeature("POST", sprints, actor, Map.of("name", "Blocked"), 409, "BOARD_ARCHIVED");
        rejectFeature("PATCH", rank, actor, Map.of("taskId", b, "nextTaskId", a), 409, "BOARD_ARCHIVED");
        rejectFeature("PATCH", "/api/v1/sprints/" + second, actor, Map.of("name", "No"), 409, "BOARD_ARCHIVED");
    }

    @Test
    void sprintAndBacklogIdsCannotCrossBoardOrWorkspaceBoundaries() throws Exception {
        UUID actor = UUID.randomUUID();
        var local = scrumBoard("Sprint isolation", WORKSPACE, actor);
        var other = scrumBoard("Sprint isolation neighbour", WORKSPACE, actor);
        var foreign = scrumBoard("Sprint isolation foreign", FOREIGN_WORKSPACE, FOREIGN_USER);
        UUID own = scrumTask(local.todo(), "Own", 1, actor);
        UUID sibling = scrumTask(local.todo(), "Sibling", 1, actor);
        UUID sprint = responseId(featureJson("POST", local.boardPath() + "/sprints", actor,
                Map.of("name", "Local"), 201));
        String path = "/api/v1/sprints/" + sprint;
        featureJson("POST", path + "/tasks", actor, Map.of("taskIds", List.of(own)), 200);
        featureJson("POST", path + "/start", actor, null, 200);

        for (var source : List.of(other, foreign)) {
            UUID admin = source.equals(foreign) ? FOREIGN_USER : actor;
            UUID task = scrumTask(source.todo(), "Elsewhere", 1, admin);
            UUID theirs = responseId(featureJson("POST", source.boardPath() + "/sprints", admin,
                    Map.of("name", "Elsewhere"), 201));
            var before = boardState(local.boardId(), source.boardId());
            rejectFeature("POST", path + "/tasks", actor, Map.of("taskIds", List.of(sibling, task)),
                    404, "RESOURCE_NOT_FOUND");
            rejectFeature("DELETE", path + "/tasks", actor, Map.of("taskIds", List.of(own, task)),
                    404, "RESOURCE_NOT_FOUND");
            rejectFeature("DELETE", path + "/tasks/" + task, actor, null, 404, "RESOURCE_NOT_FOUND");
            for (var body : List.of(Map.of("taskId", task, "nextTaskId", sibling),
                    Map.of("taskId", sibling, "previousTaskId", task),
                    Map.of("taskId", sibling, "nextTaskId", task))) {
                rejectFeature("PATCH", local.boardPath() + "/backlog/rank", actor, body, 404, "RESOURCE_NOT_FOUND");
            }
            rejectFeature("POST", path + "/complete", actor,
                    Map.of("unfinishedAction", "MOVE_TO_NEXT_SPRINT", "targetSprintId", theirs),
                    404, "RESOURCE_NOT_FOUND");
            assertThat(boardState(local.boardId(), source.boardId())).isEqualTo(before);
        }

        // Every foreign resource answers exactly like an unknown one.
        UUID theirTask = scrumTask(foreign.todo(), "Hidden", 1, FOREIGN_USER);
        UUID hidden = responseId(featureJson("POST", foreign.boardPath() + "/sprints", FOREIGN_USER,
                Map.of("name", "Hidden"), 201));
        var before = boardState(local.boardId(), foreign.boardId());
        for (UUID id : List.of(hidden, UUID.randomUUID())) {
            String masked = "/api/v1/sprints/" + id;
            rejectFeature("PATCH", masked, actor, Map.of("name", "Taken"), 404, "RESOURCE_NOT_FOUND");
            rejectFeature("POST", masked + "/tasks", actor, Map.of("taskIds", List.of(sibling)), 404, "RESOURCE_NOT_FOUND");
            rejectFeature("DELETE", masked + "/tasks", actor, Map.of("taskIds", List.of(theirTask)),
                    404, "RESOURCE_NOT_FOUND");
            rejectFeature("DELETE", masked + "/tasks/" + theirTask, actor, null, 404, "RESOURCE_NOT_FOUND");
            rejectFeature("POST", masked + "/start", actor, null, 404, "RESOURCE_NOT_FOUND");
            rejectFeature("POST", masked + "/complete", actor, Map.of("unfinishedAction", "MOVE_TO_BACKLOG"),
                    404, "RESOURCE_NOT_FOUND");
        }
        rejectFeature("GET", foreign.boardPath() + "/sprints", actor, null, 404, "RESOURCE_NOT_FOUND");
        rejectFeature("GET", foreign.boardPath() + "/backlog", actor, null, 404, "RESOURCE_NOT_FOUND");
        rejectFeature("GET", foreign.boardPath() + "/schedule", actor, null, 404, "RESOURCE_NOT_FOUND");
        assertThat(boardState(local.boardId(), foreign.boardId())).isEqualTo(before);
    }

    @Test
    void sprintRoutesRequireLiveMembershipAndWriteNothingOnAuthFailure() throws Exception {
        UUID actor = UUID.randomUUID();
        var scrum = scrumBoard("Sprint authorization", WORKSPACE, actor);
        UUID task = scrumTask(scrum.todo(), "Guarded", 1, actor);
        UUID loose = scrumTask(scrum.todo(), "Loose", 1, actor);
        UUID sprint = responseId(featureJson("POST", scrum.boardPath() + "/sprints", actor, Map.of("name", "Guarded"), 201));
        String path = "/api/v1/sprints/" + sprint;
        featureJson("POST", path + "/tasks", actor, Map.of("taskIds", List.of(task)), 200);
        String board = scrum.boardPath();
        String taskTag = etag("/api/v1/tasks/" + task, actor);
        record Request(String method, String path, Object body) {}
        var routes = List.of(
                new Request("GET", board + "/backlog", null),
                new Request("PATCH", board + "/backlog/rank", Map.of("taskId", loose)),
                new Request("GET", board + "/schedule", null),
                new Request("GET", board + "/sprints", null),
                new Request("POST", board + "/sprints", Map.of("name", "Refused")),
                new Request("PATCH", path, Map.of("name", "Refused")),
                new Request("POST", path + "/tasks", Map.of("taskIds", List.of(loose))),
                new Request("DELETE", path + "/tasks", Map.of("taskIds", List.of(task))),
                new Request("DELETE", path + "/tasks/" + task, null),
                new Request("POST", path + "/start", null),
                new Request("POST", path + "/complete", Map.of("unfinishedAction", "MOVE_TO_BACKLOG")),
                new Request("PATCH", "/api/v1/tasks/" + task + "/schedule", Map.of("dueDate", "2026-12-20T00:00:00Z")));
        var before = boardState(scrum.boardId(), scrum.boardId());
        for (var route : routes) {
            featureCall(route.method(), route.path(), null, route.body(), 401);
            for (UUID refused : List.of(OUTSIDER, FOREIGN_USER)) {
                assertCode(route.method(), route.path(), refused,
                        route.body() == null ? null : JSON.writeValueAsString(route.body()), taskTag,
                        404, "RESOURCE_NOT_FOUND");
            }
        }
        ACCESS_AVAILABLE.set(false);
        try {
            for (var route : routes) {
                assertCode(route.method(), route.path(), actor,
                        route.body() == null ? null : JSON.writeValueAsString(route.body()), taskTag,
                        503, "PERMISSION_CHECK_UNAVAILABLE");
            }
        } finally {
            ACCESS_AVAILABLE.set(true);
        }
        assertThat(boardState(scrum.boardId(), scrum.boardId())).isEqualTo(before);
    }

    @Test
    void concurrentSprintTransitionsHaveExactlyOneWinner() throws Exception {
        UUID actor = UUID.randomUUID();
        var scrum = scrumBoard("Sprint races", WORKSPACE, actor);
        UUID a = scrumTask(scrum.todo(), "Race A", 1, actor);
        UUID b = scrumTask(scrum.todo(), "Race B", 1, actor);
        UUID c = scrumTask(scrum.todo(), "Race C", 1, actor);
        String sprints = scrum.boardPath() + "/sprints";
        UUID first = responseId(featureJson("POST", sprints, actor, Map.of("name", "One"), 201));
        UUID second = responseId(featureJson("POST", sprints, actor, Map.of("name", "Two"), 201));

        var starts = race(scrum.boardId(), actor,
                new Racing("POST", "/api/v1/sprints/" + first + "/start", null),
                new Racing("POST", "/api/v1/sprints/" + second + "/start", null));
        assertThat(starts).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 409);
        assertThat(starts).filteredOn(response -> response.statusCode() == 409)
                .allSatisfy(response -> assertThat(json(response).path("code").asText())
                        .isEqualTo("ACTIVE_SPRINT_EXISTS"));
        assertThat(count("SELECT count(*) FROM sprints WHERE board_id=? AND status='ACTIVE'", scrum.boardId())).isEqualTo(1);

        UUID active = jdbc.queryForObject("SELECT id FROM sprints WHERE board_id=? AND status='ACTIVE'",
                UUID.class, scrum.boardId());
        featureJson("POST", "/api/v1/sprints/" + active + "/tasks", actor, Map.of("taskIds", List.of(a)), 200);
        long audits = count("SELECT count(*) FROM board_audit_events WHERE resource_id=?", scrum.boardId());
        var finish = new Racing("POST", "/api/v1/sprints/" + active + "/complete",
                "{\"unfinishedAction\":\"MOVE_TO_BACKLOG\"}");
        var completions = race(scrum.boardId(), actor, finish, finish);
        assertThat(completions).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 409);
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE resource_id=?", scrum.boardId()))
                .isEqualTo(audits + 1);
        assertThat(sprintOf(a)).isNull();

        String rank = scrum.boardPath() + "/backlog/rank";
        var reorders = race(scrum.boardId(), actor,
                new Racing("PATCH", rank, JSON.writeValueAsString(Map.of("taskId", a, "nextTaskId", b))),
                new Racing("PATCH", rank, JSON.writeValueAsString(Map.of("taskId", c, "nextTaskId", b))));
        assertThat(reorders).extracting(HttpResponse::statusCode).containsExactly(200, 200);
        assertThat(List.of(rankOf(a), rankOf(b), rankOf(c))).doesNotHaveDuplicates();
        assertThat(rankOf(a)).isLessThan(rankOf(b));
        assertThat(rankOf(c)).isLessThan(rankOf(b));
    }

    @Test
    void scheduleWindowAndSchedulePatchKeepTheMonolithContract() throws Exception {
        UUID actor = UUID.randomUUID();
        var scrum = scrumBoard("Schedule", WORKSPACE, actor);
        UUID span = scheduled(scrum.todo(), actor, "Span", "2026-11-25T00:00:00Z", "2026-12-03T12:00:00Z");
        UUID inside = scheduled(scrum.todo(), actor, "Inside", "2026-12-05T08:00:00Z", "2026-12-10T18:00:00Z");
        UUID milestone = scheduled(scrum.todo(), actor, "Milestone", null, "2026-12-15T00:00:00Z");
        scheduled(scrum.todo(), actor, "Later", "2027-01-01T00:00:00Z", "2027-01-05T00:00:00Z");
        UUID unscheduled = scrumTask(scrum.todo(), "Unscheduled", 1, actor);
        featureJson("POST", "/api/v1/tasks/" + span + "/links", actor,
                Map.of("direction", "BLOCKS", "targetTaskId", inside), 201);
        featureJson("PATCH", "/api/v1/columns/" + scrum.todo(), actor, Map.of("wipLimit", 2), 200);
        String schedule = scrum.boardPath() + "/schedule";
        String december = schedule + "?from=2026-12-01&to=2026-12-31";

        long events = outboxRows();
        var window = featureJson("GET", december, actor, null, 200);
        assertThat(window.path("boardId").asText()).isEqualTo(scrum.boardId().toString());
        assertThat(window.path("from").asText()).isEqualTo("2026-12-01");
        assertThat(window.path("unscheduledCount").asInt()).isEqualTo(1);
        assertThat(window.path("truncated").asBoolean()).isFalse();
        assertThat(ids(window.path("tasks"))).containsExactly(span, inside, milestone);
        assertThat(window.path("tasks").get(1).path("blocked").asBoolean()).isTrue();
        assertThat(window.path("tasks").get(1).path("blockedByTaskIds").get(0).asText()).isEqualTo(span.toString());
        assertThat(window.path("columns").get(0).path("activeTaskCount").asInt()).isEqualTo(5);
        assertThat(window.path("columns").get(0).path("wipExceeded").asBoolean()).isTrue();
        featureCall("GET", schedule, actor, null, 200);
        featureCall("GET", schedule + "?from=2024-01-01&to=2024-12-31", actor, null, 200);
        for (String range : List.of("from=2026-01-01&to=2027-01-02", "from=2026-12-20&to=2026-12-10",
                "from=2026-02-30&to=2026-03-01", "from=not-a-date&to=2026-12-31")) {
            rejectFeature("GET", schedule + "?" + range, actor, null, 400, "INVALID_DATE_RANGE");
        }

        String task = "/api/v1/tasks/" + unscheduled;
        String patch = task + "/schedule";
        String start = "{\"startDate\":\"2026-12-06T09:00:00Z\",\"dueDate\":\"2026-12-14T18:00:00Z\"}";
        assertCode("PATCH", patch, actor, start, null, 428, "PRECONDITION_REQUIRED");
        String stale = etag(task, actor);
        long hints = hintCount(scrum.boardId(), "CARD_UPDATED");
        var updated = call(gateway, "PATCH", patch, actor, start, stale, 200);
        assertThat(updated.headers().firstValue("ETag").orElseThrow()).isNotEqualTo(stale);
        assertThat(json(updated).path("startDate").asText()).isEqualTo("2026-12-06T09:00:00Z");
        assertThat(json(updated).path("dueDate").asText()).isEqualTo("2026-12-14T18:00:00Z");
        assertThat(hintCount(scrum.boardId(), "CARD_UPDATED")).isEqualTo(hints + 1);
        assertCode("PATCH", patch, actor, start, stale, 412, "TASK_CHANGED");
        String current = updated.headers().firstValue("ETag").orElseThrow();
        assertCode("PATCH", patch, actor, "{}", current, 400, "EMPTY_PATCH");
        assertCode("PATCH", patch, actor, "{\"title\":\"Injected\"}", current, 400, "UNKNOWN_FIELDS");
        assertCode("PATCH", patch, actor, "{\"startDate\":\"2026-12-20T00:00:00Z\"}", current,
                400, "INVALID_DATE_RANGE");
        var cleared = call(gateway, "PATCH", patch, actor, "{\"startDate\":null}", current, 200);
        assertThat(json(cleared).path("startDate").asText("")).isEmpty();
        assertThat(json(cleared).path("dueDate").asText()).isEqualTo("2026-12-14T18:00:00Z");
        String archived = call(gateway, "PUT", task + "/archive", actor, null,
                cleared.headers().firstValue("ETag").orElseThrow(), 200).headers().firstValue("ETag").orElseThrow();
        assertCode("PATCH", patch, actor, "{\"dueDate\":null}", archived, 409, "TASK_ARCHIVED");
        assertThat(outboxRows()).isEqualTo(events);

        // The schedule read has its own per-actor budget.
        UUID throttled = UUID.randomUUID();
        HttpResponse<String> limited = null;
        for (int attempt = 0; attempt < 140 && limited == null; attempt++) {
            var request = HttpRequest.newBuilder(URI.create(base(gateway) + december))
                    .header("Authorization", "Bearer " + throttled).GET().build();
            var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 429) limited = response;
        }
        assertThat(limited).isNotNull();
        assertThat(limited.headers().firstValue("Retry-After")).isPresent();
        assertThat(json(limited).path("code").asText()).isEqualTo("RATE_LIMIT_EXCEEDED");
        assertThat(json(limited).path("retryAfterSeconds").isNumber()).isTrue();
    }

    @Test
    void aReviewedPlanIsCreatedTogetherAndOnlyOnce() throws Exception {
        UUID actor = UUID.randomUUID();
        var scrum = scrumBoard("Planning", WORKSPACE, actor);
        String path = scrum.boardPath() + "/planned-tasks";
        UUID sprint = seedSprint(scrum.boardId(), "Sprint 1", "PLANNED", null, null);
        var plan = plan(scrum.todo(), plannedTask("Create the order", Map.of("assigneeId", MEMBER, "sprintId", sprint,
                "storyPoints", 3, "dueDate", "2027-02-01T09:00:00Z", "checklist", List.of("Sign", "Send"))),
                plannedTask("Refund", Map.of("description", "")));

        var created = featureJson("POST", path, actor, plan, 201);

        assertThat(created.path("replayed").asBoolean()).isFalse();
        assertThat(created.path("tasks").findValuesAsText("title")).containsExactly("Create the order", "Refund");
        var ids = ids(created.path("tasks"));
        assertThat(sprintOf(ids.get(0))).isEqualTo(sprint);
        assertThat(count("SELECT count(*) FROM task_checklist_items WHERE task_id=?", ids.get(0))).isEqualTo(2);
        assertThat(taskEvents(ids.get(0))).containsExactlyInAnyOrder("task.created", "task.assigned");
        assertThat(taskEvents(ids.get(1))).containsExactly("task.created");

        var replayed = featureJson("POST", path, actor, plan, 200);
        assertThat(replayed.path("replayed").asBoolean()).isTrue();
        assertThat(replayed.path("tasks")).isEqualTo(created.path("tasks"));
        var changed = new LinkedHashMap<>(plan);
        changed.put("tasks", List.of(plannedTask("Other", Map.of())));
        rejectFeature("POST", path, actor, changed, 409, "PLAN_CONFLICT");

        String body = JSON.writeValueAsString(plan(scrum.todo(), plannedTask("Raced", Map.of())));
        var answers = race(scrum.boardId(), actor, new Racing("POST", path, body), new Racing("POST", path, body));
        assertThat(answers).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 201);
        assertThat(json(answers.get(0)).path("tasks")).isEqualTo(json(answers.get(1)).path("tasks"));

        // A repeat is answered even if the plan could not be created any more.
        jdbc.update("DELETE FROM sprints WHERE id=?", sprint);
        jdbc.update("UPDATE boards SET is_archived=true WHERE id=?", scrum.boardId());
        assertThat(featureJson("POST", path, actor, plan, 200).path("tasks")).isEqualTo(created.path("tasks"));
        rejectFeature("POST", path, actor, plan(scrum.todo(), plannedTask("New", Map.of())), 409, "BOARD_ARCHIVED");
        assertThat(count("SELECT count(*) FROM tasks WHERE column_id=?", scrum.todo())).isEqualTo(3);
    }

    @Test
    void aRefusedPlanWritesNothing() throws Exception {
        UUID actor = UUID.randomUUID();
        var scrum = scrumBoard("Refused plans", WORKSPACE, actor);
        var other = scrumBoard("Other plans", WORKSPACE, actor);
        var foreign = scrumBoard("Foreign plans", FOREIGN_WORKSPACE, FOREIGN_USER);
        String path = scrum.boardPath() + "/planned-tasks";
        var good = plannedTask("Good", Map.of("checklist", List.of("Step")));
        var plan = plan(scrum.todo(), good);
        var before = boardState(scrum.boardId(), other.boardId());

        featureCall("POST", path, null, plan, 401);
        for (UUID refused : List.of(OUTSIDER, FOREIGN_USER)) {
            rejectFeature("POST", path, refused, plan, 404, "RESOURCE_NOT_FOUND");
        }
        rejectFeature("POST", foreign.boardPath() + "/planned-tasks", actor, plan(foreign.todo(), good), 404,
                "RESOURCE_NOT_FOUND");
        for (UUID column : List.of(other.todo(), foreign.todo())) {
            rejectFeature("POST", path, actor, plan(column, good), 404, "RESOURCE_NOT_FOUND");
        }
        var stranger = featureJson("POST", path, actor,
                plan(scrum.todo(), good, plannedTask("Bad", Map.of("assigneeId", OUTSIDER))), 400);
        assertThat(stranger.path("code").asText()).isEqualTo("INVALID_ASSIGNEE");
        assertThat(stranger.path("detail").asText()).startsWith("tasks[1]: ");
        var invalid = featureJson("POST", path, actor, plan(scrum.todo(), good, plannedTask(" ", Map.of())), 400);
        assertThat(invalid.path("code").asText()).isEqualTo("VALIDATION_FAILED");
        assertThat(invalid.path("errors").has("tasks[1].title")).isTrue();
        ACCESS_AVAILABLE.set(false);
        try {
            rejectFeature("POST", path, actor, plan, 503, "PERMISSION_CHECK_UNAVAILABLE");
        } finally {
            ACCESS_AVAILABLE.set(true);
        }

        assertThat(boardState(scrum.boardId(), other.boardId())).isEqualTo(before);
        assertThat(count("SELECT count(*) FROM board_plan_receipts WHERE board_id=?", scrum.boardId())).isZero();
    }

    /** Six tasks with ten steps each, in a column that is almost full, within the two seconds of one request. */
    @Test
    void theLargestPlanFitsTheBudget() throws Exception {
        UUID actor = UUID.randomUUID();
        var scrum = scrumBoard("Largest plan", WORKSPACE, actor);
        UUID sprint = seedSprint(scrum.boardId(), "Sprint 1", "PLANNED", null, null);
        jdbc.update("INSERT INTO tasks (column_id, title, \"position\") SELECT ?, 'Card ' || n, n - 1"
                + " FROM generate_series(1, 990) n", scrum.todo());
        var steps = java.util.stream.IntStream.range(0, 10).mapToObj(step -> "Step " + step).toList();
        var tasks = java.util.stream.IntStream.range(0, 6).mapToObj(task -> plannedTask("Task " + task,
                Map.of("description", "d".repeat(4_000), "assigneeId", MEMBER, "sprintId", sprint,
                        "checklist", steps))).toArray(Map[]::new);

        var created = featureJson("POST", scrum.boardPath() + "/planned-tasks", actor, plan(scrum.todo(), tasks), 201);

        assertThat(created.path("tasks")).hasSize(6);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM task_checklist_items i JOIN tasks t ON t.id=i.task_id WHERE t.column_id=?
                """, Long.class, scrum.todo())).isEqualTo(60);
    }

    @SafeVarargs
    private static Map<String, Object> plan(UUID column, Map<String, Object>... tasks) {
        return Map.of("planId", UUID.randomUUID(), "columnId", column, "tasks", List.of(tasks));
    }

    private static Map<String, Object> plannedTask(String title, Map<String, Object> fields) {
        var task = new LinkedHashMap<String, Object>(fields);
        task.put("title", title);
        return task;
    }

    private record ScrumBoard(String boardPath, UUID boardId, UUID todo) {}

    private static ScrumBoard scrumBoard(String name, UUID workspace, UUID actor) throws Exception {
        UUID board = responseId(featureJson("POST", "/api/v1/boards", actor,
                Map.of("workspaceId", workspace, "name", name), 201));
        String path = "/api/v1/boards/" + board;
        return new ScrumBoard(path, board, UUID.fromString(createColumn(path + "/columns", "To do", "TODO", actor)));
    }

    private static UUID scrumTask(UUID column, String title, int points, UUID actor) throws Exception {
        return responseId(featureJson("POST", "/api/v1/columns/" + column + "/tasks", actor,
                Map.of("title", title, "storyPoints", points), 201));
    }

    private static UUID scheduled(UUID column, UUID actor, String title, String start, String due) throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("title", title);
        if (start != null) body.put("startDate", start);
        if (due != null) body.put("dueDate", due);
        return responseId(featureJson("POST", "/api/v1/columns/" + column + "/tasks", actor, body, 201));
    }

    private static List<UUID> ids(JsonNode items) {
        var ids = new java.util.ArrayList<UUID>();
        items.forEach(item -> ids.add(responseId(item)));
        return ids;
    }

    private static String rankOf(UUID task) {
        return jdbc.queryForObject("SELECT backlog_rank FROM tasks WHERE id=?", String.class, task);
    }

    private static UUID sprintOf(UUID task) {
        return jdbc.queryForObject("SELECT sprint_id FROM tasks WHERE id=?", UUID.class, task);
    }

    private static long outboxRows() {
        return jdbc.queryForObject("SELECT count(*) FROM split_transport_outbox", Long.class);
    }

    private static long hintCount(UUID board, String type) {
        return HINTS.stream().filter(hint -> hint.boardId().equals(board) && hint.type().name().equals(type)).count();
    }

    /** Everything a sprint, backlog or schedule write on either board could change. */
    private static List<Object> boardState(UUID first, UUID second) {
        var state = new java.util.ArrayList<Object>();
        for (UUID board : List.of(first, second)) {
            state.add(jdbc.queryForList("""
                    SELECT t.id, t.sprint_id, t.backlog_rank, t.start_date, t.due_date, t.version, t.is_archived
                    FROM tasks t JOIN columns c ON c.id=t.column_id WHERE c.board_id=? ORDER BY t.id
                    """, board));
            state.add(jdbc.queryForList(
                    "SELECT id, name, goal, status, start_date, end_date FROM sprints WHERE board_id=? ORDER BY id", board));
        }
        state.add(jdbc.queryForObject("SELECT count(*) FROM board_audit_events", Long.class));
        state.add(outboxRows());
        return state;
    }

    private static String etag(String path, UUID actor) throws Exception {
        return call(gateway, "GET", path, actor, null, null, 200).headers().firstValue("ETag").orElseThrow();
    }

    private static void rejectRaw(String method, String path, UUID actor, String body, int status, String code)
            throws Exception {
        assertCode(method, path, actor, body, null, status, code);
    }

    private record Racing(String method, String path, String body) {}

    /** Holds the board lock until both requests are in flight, so they contend for it. */
    private static List<HttpResponse<String>> race(UUID board, UUID actor, Racing first, Racing second)
            throws Exception {
        try (var lock = runtime.getConnection()) {
            lock.setAutoCommit(false);
            try (var statement = lock.prepareStatement("SELECT id FROM boards WHERE id=? FOR UPDATE")) {
                statement.setObject(1, board);
                statement.executeQuery();
            }
            var pending = java.util.stream.Stream.of(first, second).map(racing -> {
                var request = HttpRequest.newBuilder(URI.create(base(gateway) + racing.path()))
                        .header("Authorization", "Bearer " + actor)
                        .method(racing.method(), racing.body() == null ? HttpRequest.BodyPublishers.noBody()
                                : HttpRequest.BodyPublishers.ofString(racing.body()));
                if (racing.body() != null) request.header("Content-Type", "application/json");
                return HTTP.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString());
            }).toList();
            long end = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(1500);
            int waiting = 0;
            while (waiting < 2 && System.nanoTime() < end) {
                waiting = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock'"
                        + " AND datname=current_database()", Integer.class);
                Thread.sleep(10);
            }
            assertThat(waiting).as("requests that wait for the board lock").isEqualTo(2);
            assertThat(pending).noneMatch(CompletableFuture::isDone);
            lock.rollback();
            return List.of(pending.get(0).get(), pending.get(1).get());
        }
    }

    private static final List<String> REPORT_ROUTES = List.of("/export/csv", "/export/pdf", "/progress",
            "/reports/burndown", "/reports/cfd", "/reports/cycle-time", "/reports/lead-time", "/reports/workload");

    @Test
    void reportsAndProgressMatchTheMonolithFiguresAndNameMembersLive() throws Exception {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate d8 = today.minusDays(8);
        LocalDate d6 = today.minusDays(6);
        LocalDate d5 = today.minusDays(5);
        LocalDate d4 = today.minusDays(4);
        LocalDate d3 = today.minusDays(3);
        LocalDate d2 = today.minusDays(2);
        LocalDate d1 = today.minusDays(1);
        LocalDate endFuture = today.plusDays(2);
        UUID devA = UUID.randomUUID();
        UUID devB = UUID.randomUUID();

        var fixture = scrumBoard("Deterministic reports", WORKSPACE, devA);
        UUID todo = fixture.todo();
        String columns = fixture.boardPath() + "/columns";
        UUID inProgress = UUID.fromString(createColumn(columns, "Doing", "IN_PROGRESS", devA));
        UUID inReview = UUID.fromString(createColumn(columns, "Review", "IN_REVIEW", devA));
        UUID done = UUID.fromString(createColumn(columns, "Done", "DONE", devA));
        UUID sprint = seedSprint(fixture.boardId(), "Sprint 42", "ACTIVE", d4, endFuture);
        var foreign = scrumBoard("Foreign reports", FOREIGN_WORKSPACE, FOREIGN_USER);
        UUID foreignSprint = seedSprint(foreign.boardId(), "Foreign Sprint", "PLANNED", d4, endFuture);

        UUID t1 = seedTask(done, "Task 1", 3, devA, sprint, null, at(d4, 8));
        seedHistory(fixture.boardId(), t1, "TODO", at(d4, 8), "IN_PROGRESS", at(d4, 10), "DONE", at(d4, 16));
        UUID t2 = seedTask(done, "Task 2", 2, devA, sprint, null, at(d4, 9));
        seedHistory(fixture.boardId(), t2, "TODO", at(d4, 9), "IN_PROGRESS", at(d3, 9),
                "IN_REVIEW", at(d2, 9), "DONE", at(d2, 21));
        UUID t3 = seedTask(done, "Task 3", 3, devB, sprint, null, at(d4, 12));
        seedHistory(fixture.boardId(), t3, "TODO", at(d4, 12), "IN_PROGRESS", at(d4, 14), "DONE", at(d1, 14));
        UUID t4 = seedTask(done, "Task 4 Direct Done", null, devB, sprint, null, at(d3, 10));
        seedHistory(fixture.boardId(), t4, "TODO", at(d3, 10), "DONE", at(d3, 12));
        UUID t5 = seedTask(inProgress, "Task 5 Overdue", 8, devA, sprint, at(d1, 12), at(d4, 8));
        seedHistory(fixture.boardId(), t5, "TODO", at(d4, 8), "IN_PROGRESS", at(d2, 10));
        UUID t6 = seedTask(inReview, "Task 6 Review", 8, devA, sprint, at(endFuture, 12), at(d4, 8));
        seedHistory(fixture.boardId(), t6, "TODO", at(d4, 8), "IN_PROGRESS", at(d3, 15), "IN_REVIEW", at(d1, 10));
        UUID t7 = seedTask(todo, "Task 7 Legacy Backlog", 3, devB, null, null, at(d8, 10));
        seedHistory(fixture.boardId(), t7, "TODO", at(d8, 10));
        UUID t8 = seedTask(todo, "Task 8 Unassigned Overdue", 5, null, null, at(d1, 0), at(d2, 8));
        seedHistory(fixture.boardId(), t8, "TODO", at(d2, 8));
        UUID archived = seedTask(done, "Archived Done Task", 13, devB, sprint, null, at(d4, 7));
        jdbc.update("UPDATE tasks SET is_archived = TRUE, archived_at = ? WHERE id = ?",
                Timestamp.from(at(d1, 18)), archived);
        seedHistory(fixture.boardId(), archived, "TODO", at(d4, 7), "IN_PROGRESS", at(d4, 9), "DONE", at(d4, 15));

        String reports = fixture.boardPath() + "/reports";
        var cycle = featureJson("GET", reports + "/cycle-time?days=7", devA, null, 200);
        assertDurations(cycle, 3, 38.0, 36.0, 61.2, 0, 1, 1, 1, 0);
        var lead = featureJson("GET", reports + "/lead-time?days=7", devA, null, 200);
        assertDurations(lead, 4, 36.0, 34.0, 67.7, 1, 1, 1, 1, 0);

        var cfd = featureJson("GET", reports + "/cfd?days=7", devA, null, 200).path("series");
        assertThat(cfd).hasSize(7);
        assertFlow(cfd.get(0), d6, 1, 0, 0, 0);
        assertFlow(cfd.get(1), d5, 1, 0, 0, 0);
        assertFlow(cfd.get(2), d4, 4, 1, 0, 1);
        assertFlow(cfd.get(3), d3, 2, 3, 0, 2);
        assertFlow(cfd.get(4), d2, 2, 3, 0, 3);
        assertFlow(cfd.get(5), d1, 2, 1, 1, 4);
        assertFlow(cfd.get(6), today, 2, 1, 1, 4);

        var burndown = featureJson("GET", reports + "/burndown", devA, null, 200);
        assertThat(burndown.path("sprintId").asText()).isEqualTo(sprint.toString());
        assertThat(burndown.path("sprintName").asText()).isEqualTo("Sprint 42");
        assertThat(burndown.path("totalTasks").asInt()).isEqualTo(6);
        assertThat(burndown.path("completedTasks").asInt()).isEqualTo(4);
        assertThat(burndown.path("totalStoryPoints").asInt()).isEqualTo(24);
        assertThat(burndown.path("completedStoryPoints").asInt()).isEqualTo(8);
        var series = burndown.path("series");
        assertThat(series).hasSize(7);
        assertRemaining(series.get(0), d4, 24.0, 21, 6.0, 5);
        assertRemaining(series.get(1), d3, 20.0, 21, 5.0, 4);
        assertRemaining(series.get(2), d2, 16.0, 19, 4.0, 3);
        assertRemaining(series.get(3), d1, 12.0, 16, 3.0, 2);
        assertRemaining(series.get(4), today, 8.0, 16, 2.0, 2);
        assertRemaining(series.get(5), today.plusDays(1), 4.0, null, 1.0, null);
        assertRemaining(series.get(6), endFuture, 0.0, null, 0.0, null);

        FULL_NAMES.set(Map.of(devA.toString(), "Lê Viết Xuân", devB.toString(), "Trần Thị B"));
        try {
            var workload = featureJson("GET", reports + "/workload", devA, null, 200);
            assertThat(workload.path("maxTasksThreshold").asInt()).isEqualTo(5);
            assertThat(workload.path("maxPointsThreshold").asInt()).isEqualTo(13);
            assertThat(workload.path("totalActiveTasks").asInt()).isEqualTo(4);
            assertThat(workload.path("totalActiveStoryPoints").asInt()).isEqualTo(24);
            assertThat(workload.path("unassignedTaskCount").asInt()).isEqualTo(1);
            assertThat(workload.path("unassignedStoryPoints").asInt()).isEqualTo(5);
            assertThat(workload.path("unassignedOverdueCount").asInt()).isEqualTo(1);
            assertThat(workload.path("overloadedMemberCount").asInt()).isEqualTo(1);
            var members = workload.path("members");
            assertThat(members).hasSize(2);
            assertThat(members.get(0).path("assigneeId").asText()).isEqualTo(devA.toString());
            assertThat(members.get(0).path("assigneeName").asText()).isEqualTo("Lê Viết Xuân");
            assertThat(members.get(0).path("taskCount").asInt()).isEqualTo(2);
            assertThat(members.get(0).path("storyPoints").asInt()).isEqualTo(16);
            assertThat(members.get(0).path("overdueCount").asInt()).isEqualTo(1);
            assertThat(members.get(0).path("overloaded").asBoolean()).isTrue();
            assertThat(members.get(1).path("assigneeName").asText()).isEqualTo("Trần Thị B");
            assertThat(members.get(1).path("taskCount").asInt()).isEqualTo(1);
            assertThat(members.get(1).path("storyPoints").asInt()).isEqualTo(3);
            assertThat(members.get(1).path("overloaded").asBoolean()).isFalse();
        } finally {
            FULL_NAMES.set(Map.of());
        }
        var scoped = featureJson("GET", reports + "/workload?sprintId=" + sprint + "&maxTasks=1&maxPoints=20",
                devA, null, 200);
        assertThat(scoped.path("totalActiveTasks").asInt()).isEqualTo(2);
        assertThat(scoped.path("unassignedTaskCount").asInt()).isZero();
        assertThat(scoped.path("members")).hasSize(1);
        assertThat(scoped.path("members").get(0).path("overloaded").asBoolean()).isTrue();

        var progress = featureJson("GET", fixture.boardPath() + "/progress?days=7", devA, null, 200);
        assertThat(progress.path("totalTasks").asInt()).isEqualTo(8);
        assertThat(progress.path("columns")).hasSize(4);
        assertThat(progress.path("priorities")).hasSize(4);
        assertThat(progress.path("dailySeries")).hasSize(7);

        rejectFeature("GET", reports + "/cycle-time?days=3", devA, null, 400, "INVALID_WINDOW_DAYS");
        rejectFeature("GET", reports + "/workload?maxPoints=0", devA, null, 400, "INVALID_WORKLOAD_THRESHOLD");
        rejectFeature("GET", reports + "/burndown?sprintId=" + foreignSprint, devA, null, 404, "RESOURCE_NOT_FOUND");
        rejectFeature("GET", fixture.boardPath() + "/progress?days=3", devA, null, 400, "INVALID_WINDOW_DAYS");
        rejectFeature("GET", fixture.boardPath() + "/export/csv?days=95", devA, null, 400, "INVALID_WINDOW_DAYS");
        rejectFeature("GET", fixture.boardPath() + "/export/pdf?days=3", devA, null, 400, "INVALID_WINDOW_DAYS");
    }

    @Test
    void emptyBoardsAndSprintsReportZerosAndReopenedOrUnestimatedTasksStayOutOfTheTotals() throws Exception {
        UUID member = UUID.randomUUID();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate d2 = today.minusDays(2);
        LocalDate d1 = today.minusDays(1);
        var fixture = scrumBoard("Empty reports", WORKSPACE, member);
        String reports = fixture.boardPath() + "/reports";
        for (String report : List.of("/cycle-time?days=7", "/lead-time?days=7")) {
            var empty = featureJson("GET", reports + report, member, null, 200);
            assertThat(empty.path("completedCount").asInt()).isZero();
            assertThat(empty.path("averageHours").asDouble()).isZero();
        }
        assertThat(featureJson("GET", reports + "/cfd?days=7", member, null, 200).path("series")).hasSize(7);
        var noSprint = featureJson("GET", reports + "/burndown", member, null, 200);
        assertThat(noSprint.hasNonNull("sprintId")).isFalse();
        assertThat(noSprint.path("series")).isEmpty();
        assertThat(featureJson("GET", reports + "/workload", member, null, 200).path("members")).isEmpty();
        var progress = featureJson("GET", fixture.boardPath() + "/progress?days=7", member, null, 200);
        assertThat(progress.path("totalTasks").asInt()).isZero();
        assertThat(progress.path("completionRatePercent").asInt()).isZero();
        featureCall("GET", fixture.boardPath() + "/export/csv", member, null, 200);
        featureCall("GET", fixture.boardPath() + "/export/pdf", member, null, 200);

        UUID planned = seedSprint(fixture.boardId(), "Empty Sprint", "PLANNED", d2, today);
        var emptySprint = featureJson("GET", reports + "/burndown?sprintId=" + planned, member, null, 200);
        assertThat(emptySprint.path("totalTasks").asInt()).isZero();
        assertThat(emptySprint.path("series")).hasSize(3);

        UUID active = seedSprint(fixture.boardId(), "Unestimated", "ACTIVE", d2, today);
        UUID doing = UUID.fromString(createColumn(fixture.boardPath() + "/columns", "Doing", "IN_PROGRESS", member));
        UUID reopened = seedTask(doing, "Reopened", null, member, active, null, at(d2, 8));
        seedHistory(fixture.boardId(), reopened, "TODO", at(d2, 8), "IN_PROGRESS", at(d2, 10),
                "DONE", at(d1, 10), "IN_PROGRESS", at(d1, 16));
        seedTask(fixture.todo(), "Unestimated", null, member, active, null, at(d2, 9));
        for (String report : List.of("/cycle-time?days=7&sprintId=", "/lead-time?days=7&sprintId=")) {
            assertThat(featureJson("GET", reports + report + active, member, null, 200)
                    .path("completedCount").asInt()).isZero();
        }
        var unestimated = featureJson("GET", reports + "/workload?sprintId=" + active, member, null, 200);
        assertThat(unestimated.path("totalActiveTasks").asInt()).isEqualTo(2);
        assertThat(unestimated.path("totalActiveStoryPoints").asInt()).isZero();
    }

    @Test
    void exportsKeepFormulaSafeBytesHeadersAndVietnameseNamesThroughTheGateway() throws Exception {
        UUID member = UUID.randomUUID();
        UUID board = responseId(featureJson("POST", "/api/v1/boards", member,
                Map.of("workspaceId", WORKSPACE, "name", "Kế hoạch Đợt 1"), 201));
        String path = "/api/v1/boards/" + board;
        String todo = createColumn(path + "/columns", "Cần làm", "TODO", member);
        UUID task = responseId(featureJson("POST", "/api/v1/columns/" + todo + "/tasks", member, Map.of(
                "title", "=HYPERLINK(\"https://evil.com\",\"Click\")", "priority", "URGENT", "issueType", "BUG",
                "storyPoints", 5), 201));
        jdbc.update("INSERT INTO task_assignees (task_id, user_id) VALUES (?, ?)", task, member);
        UUID archived = seedTask(UUID.fromString(todo), "Archived Secret Task", 1, member, null, null, Instant.now());
        jdbc.update("UPDATE tasks SET is_archived = TRUE, archived_at = now() WHERE id = ?", archived);
        String fields = path + "/custom-fields";
        UUID environment = responseId(featureJson("POST", fields, USER,
                Map.of("name", "Environment", "fieldType", "TEXT"), 201));
        UUID delta = responseId(featureJson("POST", fields, USER, Map.of("name", "Delta", "fieldType", "NUMBER"), 201));
        UUID severity = responseId(featureJson("POST", fields, USER,
                Map.of("name", "Severity", "fieldType", "SELECT", "options", List.of("+1+1", "@SUM(A1)")), 201));
        UUID target = responseId(featureJson("POST", fields, USER,
                Map.of("name", "Target Date", "fieldType", "DATE"), 201));
        featureJson("PUT", "/api/v1/tasks/" + task + "/custom-fields", member, Map.of("values", List.of(
                Map.of("fieldId", environment, "value", "Prod, \"AP\"\nLine 2"),
                Map.of("fieldId", delta, "value", -2), Map.of("fieldId", severity, "value", "+1+1"),
                Map.of("fieldId", target, "value", "2026-12-31"))), 200);
        jdbc.update("INSERT INTO task_custom_field_values (task_id, field_id, date_value) VALUES (?, ?, DATE '1200-03-15')",
                archived, target);

        FULL_NAMES.set(Map.of(member.toString(), "Lê Viết Xuân"));
        try {
            var csv = download(path + "/export/csv", member, 200);
            assertDownloadHeaders(csv, "text/csv;charset=UTF-8", "board-ke-hoach-dot-1.csv");
            assertThat(Arrays.copyOf(csv.body(), 3)).containsExactly(0xEF, 0xBB, 0xBF);
            String text = new String(csv.body(), StandardCharsets.UTF_8);
            assertThat(text).contains("Board Progress Summary", "Kế hoạch Đợt 1", "Lê Viết Xuân",
                    "\"'=HYPERLINK(\"\"https://evil.com\"\",\"\"Click\"\")\"", "\"Prod, \"\"AP\"\"\nLine 2\"",
                    "'-2", "'+1+1", "2026-12-31").doesNotContain("Archived Secret Task", "User ");
            assertThat(new String(download(path + "/export/csv?includeArchived=true", member, 200).body(),
                    StandardCharsets.UTF_8)).contains("Archived Secret Task", "1200-03-15");

            var pdf = download(path + "/export/pdf", member, 200);
            assertDownloadHeaders(pdf, "application/pdf", "board-ke-hoach-dot-1.pdf");
            assertThat(new String(pdf.body(), 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
            var reader = new PdfReader(pdf.body());
            try {
                var extractor = new PdfTextExtractor(reader);
                var extracted = new StringBuilder();
                for (int page = 1; page <= reader.getNumberOfPages(); page++) {
                    extracted.append(extractor.getTextFromPage(page)).append('\n');
                }
                assertThat(extracted.toString()).contains("Kế hoạch Đợt 1", "Progress Summary", "Lê Viết Xuân",
                        "Environment", "2026-12-31");
            } finally {
                reader.close();
            }
        } finally {
            FULL_NAMES.set(Map.of());
        }
    }

    @Test
    void reportAndExportRoutesHideForeignBoardsAndFailClosedWithoutAuth() throws Exception {
        UUID member = UUID.randomUUID();
        var fixture = featureBoard("Guarded reports", WORKSPACE, member);
        var foreign = featureBoard("Foreign guarded reports", FOREIGN_WORKSPACE, FOREIGN_USER);
        for (String route : REPORT_ROUTES) {
            String path = fixture.boardPath() + route;
            rejectFeature("GET", foreign.boardPath() + route, member, null, 404, "RESOURCE_NOT_FOUND");
            rejectFeature("GET", "/api/v1/boards/" + UUID.randomUUID() + route, member, null,
                    404, "RESOURCE_NOT_FOUND");
            rejectFeature("GET", path, OUTSIDER, null, 404, "RESOURCE_NOT_FOUND");
            call(gateway, "GET", path, null, null, null, 401);
            try {
                SESSION_REVOKED.set(true);
                rejectFeature("GET", path, member, null, 401, "SESSION_REVOKED");
                SESSION_REVOKED.set(false);
                ACCESS_AVAILABLE.set(false);
                call(gateway, "GET", path, member, null, null, 503);
            } finally {
                SESSION_REVOKED.set(false);
                ACCESS_AVAILABLE.set(true);
            }
        }
    }

    @Test
    void reportsAndExportsFailClosedWhenNamesAreUnavailableOrAccessEndsMidway() throws Exception {
        UUID member = UUID.randomUUID();
        var fixture = featureBoard("Unnamed reports", WORKSPACE, member);
        FULL_NAMES.set(Map.of(member.toString(), "Board Member"));
        seedTask(fixture.columnId(), "Assigned", 3, member, null, null, Instant.now());
        List<String> named = List.of("/export/csv", "/export/pdf", "/reports/workload");
        for (var flag : List.of(NAMES_AVAILABLE, INCOMPLETE_NAMES)) {
            boolean initial = flag.get();
            // An unnamed assignee other than member is what an incomplete answer drops.
            seedTask(fixture.columnId(), "Unnamed", 1, USER, null, null, Instant.now());
            try {
                flag.set(!initial);
                for (String route : named) {
                    var refused = featureCall("GET", fixture.boardPath() + route, member, null, 503);
                    assertThat(json(refused).path("code").asText()).isEqualTo("PERMISSION_CHECK_UNAVAILABLE");
                    assertThat(refused.headers().firstValue("Content-Disposition")).isEmpty();
                }
            } finally {
                flag.set(initial);
            }
        }
        // Exports render for longer than a decision lives, so they ask again before releasing bytes.
        for (String route : List.of("/export/csv", "/export/pdf")) {
            try {
                REVOKE_AFTER_NAMES.set(true);
                var refused = featureCall("GET", fixture.boardPath() + route, member, null, 401);
                assertThat(refused.body()).doesNotContain("Assigned", "Board Member");
                assertThat(refused.headers().firstValue("Content-Disposition")).isEmpty();
            } finally {
                REVOKE_AFTER_NAMES.set(false);
                SESSION_REVOKED.set(false);
            }
            try {
                REMOVE_AFTER_NAMES.set(true);
                var refused = featureCall("GET", fixture.boardPath() + route, member, null, 404);
                assertThat(refused.body()).doesNotContain("Assigned", "Board Member");
                assertThat(refused.headers().firstValue("Content-Disposition")).isEmpty();
            } finally {
                REMOVE_AFTER_NAMES.set(false);
                REMOVED_MEMBER.set(null);
            }
        }
        FULL_NAMES.set(Map.of());
    }

    @Test
    void reportAndExportReadsChangeNothingAndExportsAreLimitedPerUser() throws Exception {
        UUID reader = UUID.randomUUID();
        var fixture = featureBoard("Read only reports", WORKSPACE, reader);
        List<Object> before = readState(fixture.boardId());
        for (String route : REPORT_ROUTES) {
            featureCall("GET", fixture.boardPath() + route, reader, null, 200);
        }
        assertThat(readState(fixture.boardId())).isEqualTo(before);

        HttpResponse<byte[]> limited = null;
        for (int attempt = 0; attempt < 13 && limited == null; attempt++) {
            var response = rawDownload(fixture.boardPath() + "/export/csv", reader);
            if (response.statusCode() == 429) limited = response;
            else assertThat(response.statusCode()).isEqualTo(200);
        }
        assertThat(limited).isNotNull();
        assertThat(JSON.readTree(limited.body()).path("code").asText()).isEqualTo("RATE_LIMIT_EXCEEDED");
        assertThat(limited.headers().firstValue("Retry-After")).isPresent();
    }

    @Test
    void exportsGetALongerBudgetThanOtherReads() throws Exception {
        UUID member = UUID.randomUUID();
        var fixture = featureBoard("Slow export", WORKSPACE, member);
        FULL_NAMES.set(Map.of(member.toString(), "Board Member"));
        seedTask(fixture.columnId(), "Assigned", 3, member, null, null, Instant.now());
        try {
            // Three workspace calls of 1.1 s each: access, names, then access again before release.
            ACCESS_DELAY_MS.set(1_100);
            var csv = download(fixture.boardPath() + "/export/csv", member, 200);
            assertThat(new String(csv.body(), StandardCharsets.UTF_8)).contains("Board Member");
            var pdf = download(fixture.boardPath() + "/export/pdf", member, 200);
            assertThat(pdf.body()).isNotEmpty();
            // Other reads keep the two second budget.
            call(gateway, "GET", fixture.boardPath() + "/reports/workload", member, null, null, 503);
        } finally {
            FULL_NAMES.set(Map.of());
            ACCESS_DELAY_MS.set(0);
        }
    }

    @Test
    void largestExportableBoardFitsTheBudgetAndHeavierOnesAreRefused() throws Exception {
        UUID member = UUID.randomUUID();
        var fixture = featureBoard("Largest export", WORKSPACE, member);
        String fields = fixture.boardPath() + "/custom-fields";
        var ids = new ArrayList<UUID>();
        for (int index = 0; index < 4; index++) {
            ids.add(responseId(featureJson("POST", fields, USER,
                    Map.of("name", "Notes " + index, "fieldType", "TEXT"), 201)));
        }
        // 5,000 tasks with about 2,000 exported characters each: just under the ceiling.
        jdbc.update("""
                INSERT INTO tasks (column_id, title, "position")
                SELECT ?, rpad('Kế hoạch triển khai ' || n || ' ', 200, 'đợt '), n
                FROM generate_series(1, 4999) n
                """, fixture.columnId());
        for (UUID field : ids) {
            jdbc.update("""
                    INSERT INTO task_custom_field_values (task_id, field_id, text_value)
                    SELECT id, ?, rpad('Ghi chú ', 450, 'nội dung ') FROM tasks WHERE column_id = ? AND title LIKE 'Kế%'
                    """, field, fixture.columnId());
        }

        var csv = download(fixture.boardPath() + "/export/csv", member, 200);
        assertThat(csv.body().length).isGreaterThan(10_000_000);
        var pdf = download(fixture.boardPath() + "/export/pdf", member, 200);
        assertThat(new String(pdf.body(), 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");

        var parallel = new ArrayList<CompletableFuture<HttpResponse<byte[]>>>();
        // Different users, so that they compete for the one permit.
        for (UUID reader : List.of(member, MEMBER, USER)) {
            parallel.add(HTTP.sendAsync(downloadRequest(fixture.boardPath() + "/export/"
                    + (reader == MEMBER ? "csv" : "pdf"), reader), HttpResponse.BodyHandlers.ofByteArray()));
        }
        var statuses = parallel.stream().map(CompletableFuture::join)
                .map(HttpResponse::statusCode).toList();
        assertThat(statuses).contains(200).allMatch(status -> status == 200 || status == 429);

        // As many characters, but an emoji takes four bytes in the heap and four more in the document.
        String notes = jdbc.queryForObject("SELECT max(text_value) FROM task_custom_field_values WHERE field_id = ?",
                String.class, ids.getFirst());
        jdbc.update("UPDATE task_custom_field_values SET text_value = repeat('😀', 450) WHERE field_id = ?",
                ids.getFirst());
        rejectFeature("GET", fixture.boardPath() + "/export/csv", member, null, 413, "EXPORT_TOO_LARGE");
        jdbc.update("UPDATE task_custom_field_values SET text_value = ? WHERE field_id = ?", notes, ids.getFirst());

        for (UUID field : ids) {
            jdbc.update("""
                    UPDATE task_custom_field_values SET text_value = rpad('Ghi chú ', 500, 'nội dung ')
                    WHERE field_id = ? AND task_id IN (SELECT id FROM tasks WHERE column_id = ? AND "position" <= 2600)
                    """, field, fixture.columnId());
        }
        UUID extra = responseId(featureJson("POST", fields, USER, Map.of("name", "Extra", "fieldType", "TEXT"), 201));
        jdbc.update("""
                INSERT INTO task_custom_field_values (task_id, field_id, text_value)
                SELECT id, ?, rpad('Ghi chú ', 500, 'nội dung ') FROM tasks
                WHERE column_id = ? AND title LIKE 'Kế%'
                """, extra, fixture.columnId());
        for (String route : List.of("/export/csv", "/export/pdf")) {
            var refused = featureCall("GET", fixture.boardPath() + route, member, null, 413);
            assertThat(json(refused).path("code").asText()).isEqualTo("EXPORT_TOO_LARGE");
            assertThat(refused.headers().firstValue("Content-Disposition")).isEmpty();
        }
        // Archived tasks only count when the export includes them.
        jdbc.update("""
                UPDATE tasks SET is_archived = TRUE, archived_at = now() WHERE column_id = ? AND "position" <= 2000
                """, fixture.columnId());
        download(fixture.boardPath() + "/export/csv", member, 200);
        rejectFeature("GET", fixture.boardPath() + "/export/csv?includeArchived=true", member, null,
                413, "EXPORT_TOO_LARGE");
        // The reports of the same board stay available.
        featureCall("GET", fixture.boardPath() + "/progress", member, null, 200);
    }

    @Test
    void oneExportRendersAtATimeAndOneUserCannotQueueSeveral() throws Exception {
        var live = new AtomicReference<>(200);
        var permit = new BoardExportPermit(request -> live.get() == 200
                ? (SplitRuntimeEndpoints.OwnerDecision) request.getAttribute(BoardOwnerAccess.SESSION)
                : SplitRuntimeEndpoints.OwnerDecision.denied(live.get(), "SESSION_REVOKED"), JSON);
        UUID busy = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        var holding = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var holder = CompletableFuture.supplyAsync(() -> export(permit, busy, () -> {
            holding.countDown();
            release.await(30, TimeUnit.SECONDS);
        }));
        try {
            assertThat(holding.await(5, TimeUnit.SECONDS)).isTrue();
            // The same user is refused at once, another one waits for a turn and is then told to retry.
            long start = System.nanoTime();
            assertRateLimited(export(permit, busy, () -> fail("a second export of one user ran")));
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
            assertRateLimited(export(permit, other, () -> fail("two exports ran at once")));

            var ran = new AtomicBoolean();
            var waiter = CompletableFuture.supplyAsync(() -> export(permit, other, () -> ran.set(true)));
            Thread.sleep(200);
            assertThat(ran).isFalse();
            release.countDown();
            assertThat(waiter.get(10, TimeUnit.SECONDS).getStatus()).isEqualTo(200);
            assertThat(ran).isTrue();
        } finally {
            release.countDown();
            holder.get(10, TimeUnit.SECONDS);
        }

        // A session that ended while waiting renders nothing, and gives its turn back.
        live.set(401);
        var refused = export(permit, busy, () -> fail("a revoked session ran an export"));
        assertThat(refused.getStatus()).isEqualTo(401);
        assertThat(JSON.readTree(refused.getContentAsByteArray()).path("code").asText()).isEqualTo("SESSION_REVOKED");
        live.set(200);
        assertThat(export(permit, busy, () -> {}).getStatus()).isEqualTo(200);
    }

    private interface Rendering {
        void run() throws Exception;
    }

    private static MockHttpServletResponse export(BoardExportPermit permit, UUID actor, Rendering rendering) {
        var request = new MockHttpServletRequest("GET", "/api/v1/boards/" + BOARD + "/export/csv");
        request.setAttribute(BoardOwnerAccess.SESSION, new SplitRuntimeEndpoints.OwnerDecision(
                actor, Instant.now().plusSeconds(2), null, 200, null));
        var response = new MockHttpServletResponse();
        try {
            permit.doFilter(request, response, (ignored, alsoIgnored) -> {
                try {
                    rendering.run();
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            });
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
        return response;
    }

    private static void assertRateLimited(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isEqualTo("2");
        assertThat(JSON.readTree(response.getContentAsByteArray()).path("code").asText())
                .isEqualTo("RATE_LIMIT_EXCEEDED");
    }

    private static Instant at(LocalDate date, int hour) {
        return date.atTime(hour, 0).toInstant(ZoneOffset.UTC);
    }

    private static UUID seedSprint(UUID board, String name, String status, LocalDate start, LocalDate end) {
        return jdbc.queryForObject("""
                INSERT INTO sprints (board_id, name, status, start_date, end_date, started_at)
                VALUES (?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, board, name, status, start, end,
                "ACTIVE".equals(status) ? Timestamp.from(at(start, 0)) : null);
    }

    private static UUID seedTask(UUID column, String title, Integer points, UUID assignee, UUID sprint,
            Instant due, Instant created) {
        UUID task = jdbc.queryForObject("""
                INSERT INTO tasks (column_id, title, "position", story_points, assignee_id, sprint_id, due_date,
                                   created_at, updated_at)
                VALUES (?, ?, 100, ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, column, title, points, assignee, sprint,
                due == null ? null : Timestamp.from(due), Timestamp.from(created), Timestamp.from(created));
        if (assignee != null) {
            jdbc.update("INSERT INTO task_assignees (task_id, user_id) VALUES (?, ?)", task, assignee);
        }
        return task;
    }

    private static void seedHistory(UUID board, UUID task, Object... steps) {
        String previous = null;
        for (int step = 0; step < steps.length; step += 2) {
            jdbc.update("""
                    INSERT INTO task_status_transitions (board_id, task_id, from_category, to_category, occurred_at)
                    VALUES (?, ?, ?, ?, ?)
                    """, board, task, previous, steps[step], Timestamp.from((Instant) steps[step + 1]));
            previous = (String) steps[step];
        }
    }

    private static void assertDurations(JsonNode report, int completed, double average, double median, double p85,
            int... histogram) {
        assertThat(report.path("completedCount").asInt()).isEqualTo(completed);
        assertThat(report.path("averageHours").asDouble()).isEqualTo(average);
        assertThat(report.path("medianHours").asDouble()).isEqualTo(median);
        assertThat(report.path("p85Hours").asDouble()).isEqualTo(p85);
        for (int bucket = 0; bucket < histogram.length; bucket++) {
            assertThat(report.path("histogram").get(bucket).path("count").asInt()).isEqualTo(histogram[bucket]);
        }
    }

    private static void assertFlow(JsonNode point, LocalDate date, int todo, int doing, int review, int done) {
        assertThat(point.path("date").asText()).isEqualTo(date.toString());
        assertThat(point.path("todoCount").asInt()).isEqualTo(todo);
        assertThat(point.path("inProgressCount").asInt()).isEqualTo(doing);
        assertThat(point.path("inReviewCount").asInt()).isEqualTo(review);
        assertThat(point.path("doneCount").asInt()).isEqualTo(done);
    }

    private static void assertRemaining(JsonNode point, LocalDate date, double idealPoints, Integer points,
            double idealTasks, Integer tasks) {
        assertThat(point.path("date").asText()).isEqualTo(date.toString());
        assertThat(point.path("idealRemainingPoints").asDouble()).isEqualTo(idealPoints);
        assertThat(point.path("idealRemainingTasks").asDouble()).isEqualTo(idealTasks);
        if (points == null) {
            assertThat(point.hasNonNull("actualRemainingPoints")).isFalse();
            assertThat(point.hasNonNull("actualRemainingTasks")).isFalse();
        } else {
            assertThat(point.path("actualRemainingPoints").asInt()).isEqualTo(points);
            assertThat(point.path("actualRemainingTasks").asInt()).isEqualTo(tasks);
        }
    }

    private static List<Object> readState(UUID board) {
        return List.of(
                count("SELECT count(*) FROM board_audit_events WHERE workspace_id=?", WORKSPACE),
                count("SELECT count(*) FROM task_status_transitions WHERE board_id=?", board),
                outboxRows(), HINTS.size(),
                jdbc.queryForList("""
                        SELECT t.id, t.version, t.updated_at FROM tasks t JOIN columns c ON c.id = t.column_id
                        WHERE c.board_id = ? ORDER BY t.id
                        """, board),
                jdbc.queryForList("SELECT * FROM boards WHERE id = ?", board));
    }

    private static HttpRequest downloadRequest(String path, UUID actor) {
        return HttpRequest.newBuilder(URI.create(base(gateway) + path))
                .header("Authorization", "Bearer " + actor).build();
    }

    private static HttpResponse<byte[]> rawDownload(String path, UUID actor) throws Exception {
        return HTTP.send(downloadRequest(path, actor), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static HttpResponse<byte[]> download(String path, UUID actor, int status) throws Exception {
        var response = rawDownload(path, actor);
        assertThat(response.statusCode()).as("GET %s %s", path,
                response.statusCode() == status ? "" : new String(response.body(), StandardCharsets.UTF_8))
                .isEqualTo(status);
        return response;
    }

    private static void assertDownloadHeaders(HttpResponse<byte[]> response, String type, String filename) {
        assertThat(response.headers().firstValue("Content-Type")).contains(type);
        assertThat(response.headers().firstValue("Content-Disposition"))
                .contains("attachment; filename=\"" + filename + "\"");
        assertThat(String.join(", ", response.headers().allValues("Cache-Control")))
                .contains("no-store", "private");
        // X-Content-Type-Options is not asserted: the gateway relays a fixed header list without it, and the TLS
        // edge (deploy/split/nginx-tls.conf) adds nosniff to every response.
    }

    private record FeatureBoard(String boardPath, UUID boardId, UUID columnId, UUID taskId) {
        String taskPath() {
            return "/api/v1/tasks/" + taskId;
        }

        String columnTasks() {
            return "/api/v1/columns/" + columnId + "/tasks";
        }
    }

    private static FeatureBoard featureBoard(String name, UUID workspace, UUID actor) throws Exception {
        UUID board = responseId(featureJson("POST", "/api/v1/boards", actor,
                Map.of("workspaceId", workspace, "name", name), 201));
        String path = "/api/v1/boards/" + board;
        UUID column = UUID.fromString(createColumn(path + "/columns", "To do", "TODO", actor));
        UUID task = responseId(featureJson("POST", "/api/v1/columns/" + column + "/tasks", actor,
                Map.of("title", "Existing task"), 201));
        return new FeatureBoard(path, board, column, task);
    }

    private static HttpResponse<String> featureCall(String method, String path, UUID actor, Object body, int status)
            throws Exception {
        return call(gateway, method, path, actor, body == null ? null : JSON.writeValueAsString(body), null, status);
    }

    private static JsonNode featureJson(String method, String path, UUID actor, Object body, int status) throws Exception {
        return json(featureCall(method, path, actor, body, status));
    }

    private static void rejectFeature(String method, String path, UUID actor, Object body, int status, String code)
            throws Exception {
        assertThat(featureJson(method, path, actor, body, status).path("code").asText()).isEqualTo(code);
    }

    private static UUID responseId(JsonNode response) {
        return UUID.fromString(response.path("id").asText());
    }

    private static Map<String, Object> preset(String name, String scope) {
        return Map.of("name", name, "scope", scope, "criteria", Map.of("priority", "HIGH"));
    }

    private static Map<String, Object> fieldValue(UUID fieldId, Object value) {
        var entry = new LinkedHashMap<String, Object>();
        entry.put("fieldId", fieldId);
        entry.put("value", value);
        return Map.of("values", List.of(entry));
    }

    private static JsonNode withoutTimestamps(JsonNode response) {
        var copy = response.deepCopy();
        copy.findParents("updatedAt").forEach(node -> ((com.fasterxml.jackson.databind.node.ObjectNode) node).remove("updatedAt"));
        return copy;
    }

    private static List<String> taskEvents(UUID task) {
        return jdbc.queryForList("SELECT event_type FROM split_transport_outbox WHERE aggregate_id=? ORDER BY created_at",
                String.class, task);
    }

    private static void assertNoAutomation(UUID board) {
        assertThat(count("SELECT count(*) FROM board_automation_rules WHERE board_id=?", board)).isZero();
        assertThat(count("SELECT count(*) FROM board_automation_executions WHERE board_id=?", board)).isZero();
    }

    @Test
    void labelCatalogAndAssignmentsKeepTheMonolithContract() throws Exception {
        UUID actor = UUID.randomUUID();
        String board = createBoard("Label catalog", actor);
        String column = createColumn(board + "/columns", "Label queue", "TODO");
        UUID task = createTask(column, "Label card");
        String taskPath = "/api/v1/tasks/" + task;
        String catalog = board + "/labels";
        var response = call(gateway, "POST", catalog, actor,
                "{\"name\":\"  Backend  \",\"color\":\"#4f46e5\"}", null, 201);
        var label = json(response);
        String id = label.path("id").asText();
        String labelPath = catalog + "/" + id;
        assertThat(response.headers().firstValue("Location")).contains(labelPath);
        assertThat(label.path("boardId").asText()).isEqualTo(board.substring(board.lastIndexOf('/') + 1));
        assertThat(label.path("name").asText()).isEqualTo("Backend");
        assertThat(label.path("color").asText()).isEqualTo("#4F46E5");
        var labels = json(call(gateway, "GET", catalog, actor, null, null, 200));
        assertThat(labels).hasSize(1);
        assertThat(labels.get(0).path("id").asText()).isEqualTo(id);
        assertCode("POST", catalog, actor, "{\"name\":\"backend\",\"color\":\"#654321\"}",
                null, 409, "LABEL_NAME_TAKEN");
        assertCode("POST", catalog, actor, "{\"name\":\"   \",\"color\":\"#123456\"}",
                null, 400, "VALIDATION_FAILED");
        call(gateway, "POST", catalog, actor, "{\"name\":\"Bad color\",\"color\":\"blue\"}", null, 400);
        var changed = json(call(gateway, "PATCH", labelPath, actor,
                "{\"name\":\"API\",\"color\":\"#00aa00\"}", null, 200));
        assertThat(changed.path("name").asText()).isEqualTo("API");
        assertThat(changed.path("color").asText()).isEqualTo("#00AA00");

        String otherCatalog = createBoard("Other label catalog", actor) + "/labels";
        String otherLabel = json(call(gateway, "POST", otherCatalog, actor,
                "{\"name\":\"Other\",\"color\":\"#654321\"}", null, 201)).path("id").asText();
        assertCode("PUT", taskPath + "/labels/" + otherLabel, actor, null, null, 404, "RESOURCE_NOT_FOUND");
        String assignment = taskPath + "/labels/" + id;
        for (int attempt = 0; attempt < 2; attempt++) call(gateway, "PUT", assignment, actor, null, null, 204);
        assertThat(count("SELECT count(*) FROM task_tag_mappings WHERE task_id=?", task)).isEqualTo(1);
        for (String path : List.of(taskPath, "/api/v1/columns/" + column + "/tasks")) {
            var view = json(call(gateway, "GET", path, actor, null, null, 200));
            var card = view.has("items") ? view.path("items").get(0) : view;
            assertThat(card.path("labels").get(0).path("id").asText()).isEqualTo(id);
        }
        for (int attempt = 0; attempt < 2; attempt++) call(gateway, "DELETE", assignment, actor, null, null, 204);
        assertThat(json(call(gateway, "GET", taskPath, actor, null, null, 200)).path("labels")).isEmpty();
        call(gateway, "PUT", assignment, actor, null, null, 204);
        call(gateway, "DELETE", labelPath, actor, null, null, 204);
        assertThat(count("SELECT count(*) FROM task_tag_mappings WHERE task_id=?", task)).isZero();
    }

    @Test
    void labelsKeepTheirCapsAndArchivedGuards() throws Exception {
        UUID actor = UUID.randomUUID();
        String board = createBoard("Label limits", actor);
        UUID boardId = UUID.fromString(board.substring(board.lastIndexOf('/') + 1));
        String column = createColumn(board + "/columns", "Label limit queue", "TODO");
        UUID task = createTask(column, "Label limit card");
        for (int index = 0; index < 50; index++) {
            UUID tag = jdbc.queryForObject("""
                    INSERT INTO task_tags (board_id, name, color) VALUES (?, ?, '#123456') RETURNING id
                    """, UUID.class, boardId, "Capped label " + index);
            if (index < 10) {
                jdbc.update("INSERT INTO task_tag_mappings (task_id, tag_id) VALUES (?, ?)", task, tag);
            }
        }
        UUID eleventh = jdbc.queryForObject("SELECT id FROM task_tags WHERE board_id=? AND name='Capped label 10'",
                UUID.class, boardId);
        String catalog = board + "/labels";
        String assignment = "/api/v1/tasks/" + task + "/labels/" + eleventh;
        String body = "{\"name\":\"Extra\",\"color\":\"#654321\"}";
        assertCode("POST", catalog, actor, body, null, 409, "LABEL_LIMIT_REACHED");
        assertCode("PUT", assignment, actor, null, null, 409, "TASK_LABEL_LIMIT_REACHED");
        assertThat(count("SELECT count(*) FROM task_tag_mappings WHERE task_id=?", task)).isEqualTo(10);
        jdbc.update("UPDATE tasks SET is_archived=true, archived_at=now(), archived_by=? WHERE id=?", actor, task);
        assertCode("PUT", assignment, actor, null, null, 409, "TASK_ARCHIVED");
        assertCode("DELETE", assignment, actor, null, null, 409, "TASK_ARCHIVED");
        jdbc.update("UPDATE boards SET is_archived=true WHERE id=?", boardId);
        assertThat(json(call(gateway, "GET", catalog, actor, null, null, 200))).hasSize(50);
        assertCode("POST", catalog, actor, body, null, 409, "BOARD_ARCHIVED");
        assertCode("PUT", assignment, actor, null, null, 409, "BOARD_ARCHIVED");
    }

    @Test
    void taskLinksAreDirectionalAndRejectCyclesDuplicatesAndOtherBoards() throws Exception {
        UUID actor = UUID.randomUUID();
        String board = createBoard("Task links", actor);
        String todo = createColumn(board + "/columns", "Link queue", "TODO");
        String doing = createColumn(board + "/columns", "Link work", "IN_PROGRESS");
        UUID blocker = createTask(todo, "Blocker");
        UUID blocked = createTask(doing, "Blocked");
        UUID tail = createTask(doing, "Third");
        String other = createColumn(createBoard("Other link board", actor) + "/columns", "Other queue", "TODO");
        UUID otherTask = createTask(other, "Same workspace, other board");
        String from = "/api/v1/tasks/" + blocker + "/links";
        String to = "/api/v1/tasks/" + blocked + "/links";
        String end = "/api/v1/tasks/" + tail + "/links";
        assertCode("POST", from, actor, linkBody("BLOCKS", blocker), null, 400, "TASK_SELF_LINK");
        assertCode("POST", from, actor, linkBody("BLOCKS", otherTask), null, 404, "RESOURCE_NOT_FOUND");

        var created = call(gateway, "POST", from, actor, linkBody("BLOCKS", blocked), null, 201);
        var link = json(created);
        String id = link.path("id").asText();
        assertThat(created.headers().firstValue("Location")).contains(from + "/" + id);
        assertThat(link.path("blockerTaskId").asText()).isEqualTo(blocker.toString());
        assertThat(link.path("blockedTaskId").asText()).isEqualTo(blocked.toString());
        assertThat(link.path("direction").asText()).isEqualTo("BLOCKS");
        assertThat(link.path("target").path("taskId").asText()).isEqualTo(blocked.toString());

        var outgoing = json(call(gateway, "GET", from, actor, null, null, 200));
        assertThat(outgoing.path("blocked").asBoolean()).isFalse();
        assertThat(outgoing.path("blocks").get(0).path("linkId").asText()).isEqualTo(id);
        assertThat(outgoing.path("blocks").get(0).path("taskId").asText()).isEqualTo(blocked.toString());
        var incoming = json(call(gateway, "GET", to, actor, null, null, 200));
        assertThat(incoming.path("blocked").asBoolean()).isTrue();
        assertThat(incoming.path("blockedByCount").asInt()).isEqualTo(1);
        assertThat(incoming.path("blockedBy").get(0).path("taskId").asText()).isEqualTo(blocker.toString());
        assertCode("POST", to, actor, linkBody("BLOCKED_BY", blocker), null, 409, "TASK_LINK_ALREADY_EXISTS");
        assertCode("POST", to, actor, linkBody("BLOCKS", blocker), null, 422, "TASK_DEPENDENCY_CYCLE");
        call(gateway, "POST", end, actor, linkBody("BLOCKED_BY", blocked), null, 201);
        assertCode("POST", end, actor, linkBody("BLOCKS", blocker), null, 422, "TASK_DEPENDENCY_CYCLE");
        assertCode("DELETE", end + "/" + id, actor, null, null, 404, "RESOURCE_NOT_FOUND");
        call(gateway, "DELETE", to + "/" + id, actor, null, null, 204);
        assertCode("DELETE", to + "/" + id, actor, null, null, 404, "RESOURCE_NOT_FOUND");
        assertThat(json(call(gateway, "GET", from, actor, null, null, 200)).path("blocks")).isEmpty();
        assertThat(json(call(gateway, "GET", to, actor, null, null, 200)).path("blockedBy")).isEmpty();
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE resource_id=? AND action='LINK_CREATED'",
                blocker)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE resource_id=? AND action='LINK_DELETED'",
                blocked)).isEqualTo(1);
    }

    @Test
    void taskArchiveKeepsStrongTagsIdempotencyAndStablePages() throws Exception {
        UUID actor = UUID.randomUUID();
        String board = createBoard("Task archive", actor);
        String column = createColumn(board + "/columns", "Archive queue", "TODO");
        UUID first = createTask(column, "Archive first");
        UUID second = createTask(column, "Archive second");
        String task = "/api/v1/tasks/" + first;
        String archive = task + "/archive";
        String drawer = board + "/tasks/archived";
        String original = taskTag(task);
        assertCode("PUT", archive, actor, null, null, 428, "PRECONDITION_REQUIRED");
        assertCode("PUT", archive, actor, null, "*", 400, "INVALID_IF_MATCH");
        assertCode("PUT", archive, actor, null, "\"task-" + first + "-v99\"", 412, "TASK_CHANGED");
        var archived = call(gateway, "PUT", archive, actor, null, original, 200);
        assertThat(json(archived).path("archived").asBoolean()).isTrue();
        String archivedTag = archived.headers().firstValue("ETag").orElseThrow();
        assertThat(call(gateway, "PUT", archive, actor, null, original, 200).headers().firstValue("ETag"))
                .contains(archivedTag);
        assertThat(json(call(gateway, "GET", task, actor, null, null, 200)).path("archived").asBoolean()).isTrue();
        String secondPath = "/api/v1/tasks/" + second;
        String secondTag = call(gateway, "PUT", secondPath + "/archive", actor, null, taskTag(secondPath), 200)
                .headers().firstValue("ETag").orElseThrow();
        jdbc.update("UPDATE tasks SET archived_at=TIMESTAMP '2026-12-12 00:00:00' WHERE column_id=?",
                UUID.fromString(column));
        var order = List.of(first.toString(), second.toString()).stream().sorted().toList();
        for (int page = 0; page < 2; page++) {
            var result = json(call(gateway, "GET", drawer + "?page=" + page + "&size=1", actor, null, null, 200));
            assertThat(result.path("items").get(0).path("id").asText()).isEqualTo(order.get(page));
            assertThat(result.path("totalPages").asInt()).isEqualTo(2);
            assertThat(result.path("restoreAllowed").asBoolean()).isTrue();
        }
        assertCode("GET", drawer + "?page=101&size=100", actor, null, null, 400, "INVALID_PAGE");
        assertThat(json(call(gateway, "GET", "/api/v1/columns/" + column + "/tasks", actor, null, null, 200))
                .path("totalElements").asInt()).isZero();

        call(gateway, "PATCH", board, actor, "{\"archived\":true}", null, 200);
        assertThat(json(call(gateway, "GET", drawer, actor, null, null, 200))
                .path("restoreAllowed").asBoolean()).isFalse();
        assertCode("DELETE", archive, actor, null, archivedTag, 409, "BOARD_ARCHIVED");
        call(gateway, "PATCH", board, actor, "{\"archived\":false}", null, 200);
        assertCode("DELETE", archive, actor, null, original, 412, "TASK_CHANGED");
        call(gateway, "DELETE", secondPath + "/archive", actor, null, secondTag, 200);
        var restored = call(gateway, "DELETE", archive, actor, null, archivedTag, 200);
        assertThat(json(restored).path("archived").asBoolean()).isFalse();
        assertThat(json(restored).path("position").asInt()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT position FROM tasks WHERE id=?", Integer.class, second)).isZero();
        assertThat(call(gateway, "DELETE", archive, actor, null, archivedTag, 200).headers().firstValue("ETag"))
                .isEqualTo(restored.headers().firstValue("ETag"));
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE resource_id=? AND action='ARCHIVE'",
                first)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE resource_id=? AND action='RESTORE'",
                first)).isEqualTo(1);
    }

    @Test
    void openedRoutesRequireSessionAndAccessAndWriteNothingWhenAuthIsDown() throws Exception {
        UUID actor = UUID.randomUUID();
        String board = createBoard("W2A access cases", actor);
        UUID boardId = UUID.fromString(board.substring(board.lastIndexOf('/') + 1));
        UUID taskId = createTask(createColumn(board + "/columns", "Access queue", "TODO"), "Access case");
        String task = "/api/v1/tasks/" + taskId;
        String labelId = UUID.randomUUID().toString();
        String tag = taskTag(task);
        record Request(String method, String path, String body, String ifMatch) {}
        var routes = List.of(
                new Request("GET", board + "/labels", null, null),
                new Request("POST", board + "/labels", "{\"name\":\"Denied\",\"color\":\"#123456\"}", null),
                new Request("PATCH", board + "/labels/" + labelId, "{\"name\":\"Denied\"}", null),
                new Request("DELETE", board + "/labels/" + labelId, null, null),
                new Request("PUT", task + "/labels/" + labelId, null, null),
                new Request("DELETE", task + "/labels/" + labelId, null, null),
                new Request("GET", task + "/links", null, null),
                new Request("POST", task + "/links", linkBody("BLOCKS", UUID.randomUUID()), null),
                new Request("DELETE", task + "/links/" + UUID.randomUUID(), null, null),
                new Request("GET", board + "/tasks/archived", null, null),
                new Request("PUT", task + "/archive", null, tag),
                new Request("DELETE", task + "/archive", null, tag));
        long audits = count("SELECT count(*) FROM board_audit_events WHERE resource_id=?", taskId);
        for (var route : routes) {
            call(gateway, route.method(), route.path(), null, route.body(), route.ifMatch(), 401);
            for (UUID deniedActor : List.of(OUTSIDER, FOREIGN_USER)) {
                assertCode(route.method(), route.path(), deniedActor, route.body(), route.ifMatch(), 404, "RESOURCE_NOT_FOUND");
            }
        }
        ACCESS_AVAILABLE.set(false);
        try {
            for (var route : routes) {
                call(gateway, route.method(), route.path(), actor, route.body(), route.ifMatch(), 503);
            }
        } finally {
            ACCESS_AVAILABLE.set(true);
        }
        assertThat(count("SELECT count(*) FROM task_tags WHERE board_id=?", boardId)).isZero();
        assertThat(count("SELECT count(*) FROM task_links WHERE board_id=?", boardId)).isZero();
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE resource_id=?", taskId)).isEqualTo(audits);
        assertThat(taskTag(task)).isEqualTo(tag);
    }

    private static String linkBody(String direction, UUID target) {
        return "{\"direction\":\"%s\",\"targetTaskId\":\"%s\"}".formatted(direction, target);
    }

    private static String taskTag(String path) throws Exception {
        return call(gateway, "GET", path, MEMBER, null, null, 200).headers().firstValue("ETag").orElseThrow();
    }

    private static void assertCode(String method, String path, UUID actor, String body, String ifMatch,
            int status, String code) throws Exception {
        assertThat(json(call(gateway, method, path, actor, body, ifMatch, status)).path("code").asText())
                .isEqualTo(code);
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
    void aRemovedOrLoweredMemberLosesTheirRightsOnTheNextRequest() throws Exception {
        UUID member = MEMBER;
        var fixture = featureBoard("Leaver", WORKSPACE, member);
        String fields = fixture.boardPath() + "/custom-fields";
        String next = "{\"title\":\"Changed by a leaver\"}";
        try {
            MEMBER_ROLE.set("ADMIN");
            featureCall("POST", fields, member, Map.of("name", "As admin", "fieldType", "TEXT"), 201);
            MEMBER_ROLE.set("MEMBER");
            rejectFeature("POST", fields, member, Map.of("name", "As member", "fieldType", "TEXT"),
                    403, "CUSTOM_FIELD_FORBIDDEN");
            featureCall("GET", fixture.boardPath(), member, null, 200);
            String tag = call(gateway, "GET", fixture.taskPath(), member, null, null, 200).headers()
                    .firstValue("ETag").orElseThrow();

            REMOVED_MEMBER.set(member.toString());
            for (String path : List.of(fixture.boardPath(), fixture.boardPath() + "/presence", fixture.taskPath(),
                    fixture.boardPath() + "/export/csv", fixture.boardPath() + "/export/pdf", fields)) {
                rejectFeature("GET", path, member, null, 404, "RESOURCE_NOT_FOUND");
            }
            call(gateway, "PATCH", fixture.taskPath(), member, next, tag, 404);
            rejectFeature("POST", fixture.columnTasks(), member, Map.of("title", "By a leaver"),
                    404, "RESOURCE_NOT_FOUND");
        } finally {
            MEMBER_ROLE.set("MEMBER");
            REMOVED_MEMBER.set(null);
        }
        assertThat(count("SELECT count(*) FROM board_custom_fields WHERE board_id=?", fixture.boardId())).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM tasks WHERE column_id=? AND title LIKE '%leaver%'", fixture.columnId())).isZero();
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

            // Auth answers at most 100 IDs at once, so the last one needs a second request.
            var many = new ArrayList<>(Stream.generate(UUID::randomUUID).limit(100).toList());
            many.add(MEMBER);
            assertThat(access.findUsers(many)).containsOnlyKeys(MEMBER);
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
        assertThat(json(call(gateway, "GET", "/api/v1/workspaces/" + WORKSPACE + "/boards?size=100",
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

        assertThat(jdbc.queryForObject("SELECT payload_json ->> 'actorId' FROM split_transport_outbox"
                + " WHERE aggregate_id=? AND event_type='task.status_changed'", String.class, taskId))
                .as("so that nobody is alerted about their own move").isEqualTo(USER.toString());
        assertThat(jdbc.queryForObject("SELECT payload_json ->> 'oldStatusCategory' || '>'"
                + " || (payload_json ->> 'newStatusCategory') FROM split_transport_outbox"
                + " WHERE aggregate_id=? AND event_type='task.status_changed'", String.class, taskId))
                .as("so that AI can count completions").matches("[A-Z_]+>[A-Z_]+");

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
    void commentAndWatcherEventsCarryIdsButNeverTheText() throws Exception {
        UUID task = UUID.randomUUID();
        UUID comment = UUID.randomUUID();
        var outbox = owner.getBean(io.devflow.board.internal.BoardRestConfiguration.TaskOutbox.class);
        var commented = new io.devflow.common.event.TaskCommentedEvent(task, BOARD, WORKSPACE, "T-007", comment, comment,
                USER, MEMBER, List.of(MEMBER), "The launch code is 1234", Instant.now());
        var subscribed = new io.devflow.common.event.TaskWatcherSubscribedEvent(UUID.randomUUID(), task, BOARD, WORKSPACE,
                MEMBER, USER, UUID.randomUUID(), Instant.now());
        assertThatExceptionOfType(IllegalStateException.class).isThrownBy(() -> outbox.accept(commented));
        new org.springframework.transaction.support.TransactionTemplate(
                owner.getBean(org.springframework.transaction.PlatformTransactionManager.class))
                .executeWithoutResult(status -> {
                    outbox.accept(commented);
                    outbox.accept(subscribed);
                });

        var payloads = jdbc.queryForList("""
                SELECT e.payload_json::text FROM split_transport_outbox e JOIN split_transport_deliveries d USING (event_id)
                WHERE e.aggregate_id=? AND d.destination='notification' ORDER BY d.sequence_number
                """, String.class, task);
        assertThat(payloads).hasSize(2);
        assertThat(JSON.readTree(payloads.get(0))).isEqualTo(JSON.valueToTree(Map.of("taskId", task, "commentId", comment,
                "taskKey", "T-007", "actorId", USER, "mentionedUserIds", List.of(MEMBER))));
        assertThat(JSON.readTree(payloads.get(1))).isEqualTo(JSON.valueToTree(
                Map.of("taskId", task, "watcherId", MEMBER, "actorId", USER)));
        assertThat(count("SELECT count(*) FROM split_transport_outbox WHERE payload_json::text LIKE '%launch code%'"
                + " AND aggregate_id=?", task)).isZero();
        assertThat(count("SELECT count(*) FROM split_transport_deliveries JOIN split_transport_outbox USING (event_id)"
                + " WHERE aggregate_id=?", task)).as("only Notification receives them").isEqualTo(2);
    }

    @Test
    void commentsKeepTheMonolithContractAndSendNoText() throws Exception {
        UUID author = UUID.randomUUID();
        var fixture = featureBoard("Comments", WORKSPACE, author);
        String comments = fixture.taskPath() + "/comments";
        String typed = "@Member check <b>R&D</b>\nnext";
        var body = Map.of("content", "  @Member check <b>R&D</b>\u0007\r\nnext ", "mentions", List.of(mention(MEMBER, 0, 7)));
        var created = featureCall("POST", comments, author, body, 201);
        UUID comment = responseId(json(created));
        assertThat(created.headers().firstValue("Location")).contains(comments + "/" + comment);
        assertThat(json(created).path("content").asText()).isEqualTo(typed);
        assertThat(json(created).path("mentions").get(0).path("userId").asText()).isEqualTo(MEMBER.toString());
        assertThat(taskEvents(fixture.taskId())).containsExactly("task.created", "task.commented");
        var payload = JSON.readTree(jdbc.queryForObject("SELECT payload_json::text FROM split_transport_outbox"
                + " WHERE aggregate_id=? AND event_type='task.commented'", String.class, fixture.taskId()));
        assertThat(payload).isEqualTo(JSON.valueToTree(Map.of("taskId", fixture.taskId(), "commentId", comment,
                "taskKey", jdbc.queryForObject("SELECT 'T-' || lpad(task_number::text, greatest(3, length(task_number::text)),"
                        + " '0') FROM tasks WHERE id=?", String.class, fixture.taskId()),
                "actorId", author, "mentionedUserIds", List.of(MEMBER))));
        assertThat(hintCount(fixture.boardId(), "CARD_UPDATED")).isEqualTo(1);

        String path = comments + "/" + comment;
        String etag = created.headers().firstValue("ETag").orElseThrow();
        String edit = "{\"content\":\"Changed\"}";
        UUID colleague = UUID.randomUUID();
        assertCode("PATCH", path, colleague, edit, etag, 403, "COMMENT_ACCESS_DENIED");
        call(gateway, "PATCH", path, author, edit, null, 428);
        assertCode("PATCH", path, author, "{\"content\":\" \u200B \"}", etag, 400, "COMMENT_REQUIRED");
        assertCode("PATCH", path, author, JSON.writeValueAsString(Map.of("content", "x".repeat(5001))), etag, 400,
                "COMMENT_TOO_LONG");
        var edited = call(gateway, "PATCH", path, author, edit, etag, 200);
        assertThat(json(edited).path("mentions")).as("an edit drops the ranges").isEmpty();
        String latest = edited.headers().firstValue("ETag").orElseThrow();
        assertThat(latest).isNotEqualTo(etag);
        assertCode("PATCH", path, author, "{\"content\":\"Lost update\"}", etag, 412, "COMMENT_CHANGED");
        assertCode("DELETE", path, author, null, etag, 412, "COMMENT_CHANGED");
        assertCode("DELETE", path, colleague, null, latest, 403, "COMMENT_ACCESS_DENIED");
        assertThat(taskEvents(fixture.taskId())).as("an edit alerts nobody").hasSize(2);
        call(gateway, "DELETE", path, author, null, latest, 204);
        call(gateway, "DELETE", path, author, null, latest, 404);

        // Two equal requests are two comments, as in the monolith.
        var plain = Map.of("content", "Same text");
        UUID first = responseId(featureJson("POST", comments, author, plain, 201));
        UUID second = responseId(featureJson("POST", comments, author, plain, 201));
        assertThat(first).isNotEqualTo(second);
        try {
            MEMBER_ROLE.set("ADMIN");
            assertCode("PATCH", comments + "/" + first, MEMBER, edit, commentTag(first), 403, "COMMENT_ACCESS_DENIED");
            call(gateway, "DELETE", comments + "/" + first, MEMBER, null, commentTag(first), 204);
        } finally {
            MEMBER_ROLE.set("MEMBER");
        }
        call(gateway, "DELETE", comments + "/" + second, USER, null, commentTag(second), 204);
        assertThat(count("SELECT count(*) FROM task_comments WHERE task_id=?", fixture.taskId())).isZero();
        assertThat(jdbc.queryForList("SELECT comment_operation FROM board_audit_events WHERE resource_id=?"
                + " AND comment_operation IS NOT NULL ORDER BY comment_operation", String.class, fixture.taskId()))
                .containsExactly("DELETE", "DELETE", "DELETE", "EDIT");
    }

    @Test
    void aRefusedCommentStoresNothingAndTellsNobody() throws Exception {
        UUID author = UUID.randomUUID();
        var fixture = featureBoard("Refused comments", WORKSPACE, author);
        String comments = fixture.taskPath() + "/comments";
        String text = "@Member and @Other hello";
        var foreign = Map.of("content", text, "mentions", List.of(mention(MEMBER, 0, 7), mention(FOREIGN_USER, 12, 18)));
        rejectFeature("POST", comments, author, foreign, 400, "INVALID_MENTION");
        String known = featureJson("POST", comments, author, foreign, 400).path("detail").asText();
        assertThat(featureJson("POST", comments, author, Map.of("content", text, "mentions",
                List.of(mention(UUID.randomUUID(), 0, 7))), 400).path("detail").asText())
                .as("an unknown user looks like a member of another workspace").isEqualTo(known);

        int lookups = ASSIGNEE_LOOKUPS.get();
        var eleven = java.util.stream.Stream.generate(() -> mention(UUID.randomUUID(), 0, 7)).limit(11).toList();
        var nobody = new java.util.HashMap<String, Object>(Map.of("start", 0, "end", 7));
        nobody.put("userId", null);
        for (var mentions : List.<List<?>>of(eleven, List.of(mention(MEMBER, 0, 7), mention(MEMBER, 12, 18)), List.of(nobody))) {
            rejectFeature("POST", comments, author, Map.of("content", text, "mentions", mentions), 400, "INVALID_MENTION");
        }
        assertThat(ASSIGNEE_LOOKUPS.get()).as("a list that is refused anyway is not sent to Auth").isEqualTo(lookups);
        rejectFeature("POST", comments, author, Map.of("content", text, "mentions", List.of(mention(MEMBER, 1, 7))), 400,
                "INVALID_MENTION");
        rejectFeature("POST", comments, author, Map.of("content", "x".repeat(5001)), 400, "COMMENT_TOO_LONG");
        rejectFeature("POST", comments, author, Map.of("content", "\u00A0\u2003\u200B\n"), 400, "COMMENT_REQUIRED");
        featureCall("POST", comments, author, Map.of("content", "x".repeat(200_000)), 413);

        var valid = Map.of("content", text, "mentions", List.of(mention(MEMBER, 0, 7)));
        try {
            ASSIGNEE_ACCESS_AVAILABLE.set(false);
            rejectFeature("POST", comments, author, valid, 503, "PERMISSION_CHECK_UNAVAILABLE");
        } finally {
            ASSIGNEE_ACCESS_AVAILABLE.set(true);
        }
        jdbc.execute("ALTER TABLE split_transport_outbox ADD CONSTRAINT reject_test_comment"
                + " CHECK (event_type <> 'task.commented' OR aggregate_id <> '" + fixture.taskId() + "') NOT VALID");
        try {
            featureCall("POST", comments, author, valid, 409);
        } finally {
            jdbc.execute("ALTER TABLE split_transport_outbox DROP CONSTRAINT reject_test_comment");
        }
        assertThat(count("SELECT count(*) FROM task_comments WHERE task_id=?", fixture.taskId())).isZero();
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE resource_id=?", fixture.taskId())).isEqualTo(1);
        assertThat(taskEvents(fixture.taskId())).containsExactly("task.created");
        assertThat(hintCount(fixture.boardId(), "CARD_UPDATED")).isZero();
    }

    @Test
    void reactionsAreIdempotentPerUserAndEmoji() throws Exception {
        UUID actor = UUID.randomUUID();
        var fixture = featureBoard("Reactions", WORKSPACE, actor);
        String comments = fixture.taskPath() + "/comments";
        String comment = comments + "/" + responseId(featureJson("POST", comments, actor, Map.of("content", "Ship it"), 201));
        String reactions = comment + "/reactions";
        var thumbs = Map.of("emoji", "THUMBS_UP");
        featureCall("POST", reactions, actor, thumbs, 201);
        assertThat(featureJson("POST", reactions, actor, thumbs, 200).path("reactions").get(0).path("count").asInt()).isOne();
        assertThat(featureJson("POST", reactions, UUID.randomUUID(), thumbs, 201).path("reactions").get(0).path("count").asInt())
                .isEqualTo(2);
        assertThat(hintCount(fixture.boardId(), "CARD_UPDATED")).as("one comment and two reactions").isEqualTo(3);
        for (Object refused : List.of(Map.of("emoji", "FIRE"), Map.of("emoji", 0))) {
            rejectFeature("POST", reactions, actor, refused, 400, "INVALID_REACTION_EMOJI");
        }
        rejectFeature("POST", reactions, actor, Map.of("emoji", "HEART", "extra", 1), 400, "UNKNOWN_FIELDS");
        rejectFeature("POST", reactions, actor, Map.of("emoji", "HEART", "pad", "x".repeat(70_000)), 413, "PAYLOAD_TOO_LARGE");
        rejectFeature("DELETE", reactions + "/thumbs_up", actor, null, 400, "INVALID_REACTION_EMOJI");
        for (int attempt = 0; attempt < 2; attempt++) {
            var left = featureJson("DELETE", reactions + "/THUMBS_UP", actor, null, 200).path("reactions").get(0);
            assertThat(left.path("count").asInt()).isOne();
            assertThat(left.path("reactedByMe").asBoolean()).isFalse();
        }
        assertThat(taskEvents(fixture.taskId())).as("reactions alert nobody").containsExactly("task.created", "task.commented");

        jdbc.update("UPDATE tasks SET is_archived=true, archived_at=now() WHERE id=?", fixture.taskId());
        rejectFeature("POST", reactions, actor, thumbs, 409, "TASK_ARCHIVED");
        rejectFeature("POST", comments, actor, Map.of("content", "Late"), 409, "TASK_ARCHIVED");
        jdbc.update("UPDATE tasks SET is_archived=false, archived_at=NULL WHERE id=?", fixture.taskId());
        jdbc.update("UPDATE boards SET is_archived=true WHERE id=?", fixture.boardId());
        rejectFeature("POST", reactions, actor, thumbs, 409, "BOARD_ARCHIVED");
        assertThat(count("SELECT count(*) FROM task_comment_reactions WHERE comment_id=?",
                UUID.fromString(comment.substring(comment.lastIndexOf('/') + 1)))).isOne();
    }

    /** The Board half of {@code TaskWatcherAndNotificationH2IntegrationTest}. */
    @Test
    void watchersSubscribeOncePerUserWithOneEvent() throws Exception {
        UUID watcher = UUID.randomUUID();
        var fixture = featureBoard("Watchers", WORKSPACE, watcher);
        String watchers = fixture.taskPath() + "/watchers";
        var empty = featureJson("GET", watchers, watcher, null, 200);
        assertThat(empty.path("watcherCount").asInt()).isZero();
        assertThat(empty.path("watching").asBoolean()).isFalse();

        jdbc.execute("ALTER TABLE split_transport_outbox ADD CONSTRAINT reject_test_watcher"
                + " CHECK (event_type <> 'task.watcher_subscribed' OR aggregate_id <> '" + fixture.taskId() + "') NOT VALID");
        try {
            featureCall("POST", watchers, watcher, null, 409);
        } finally {
            jdbc.execute("ALTER TABLE split_transport_outbox DROP CONSTRAINT reject_test_watcher");
        }
        assertThat(count("SELECT count(*) FROM task_watchers WHERE task_id=?", fixture.taskId())).isZero();

        var subscribe = new Racing("POST", watchers, null);
        assertThat(race(fixture.boardId(), watcher, subscribe, subscribe).stream().map(HttpResponse::statusCode))
                .containsExactlyInAnyOrder(201, 200);
        var watching = featureJson("POST", watchers, watcher, null, 200);
        assertThat(watching.path("watcherIds")).hasSize(1);
        assertThat(watching.path("watcherIds").get(0).asText()).isEqualTo(watcher.toString());
        assertThat(watching.path("watching").asBoolean()).isTrue();
        assertThat(featureJson("GET", watchers, MEMBER, null, 200).path("watching").asBoolean()).isFalse();
        assertThat(taskEvents(fixture.taskId())).containsExactly("task.created", "task.watcher_subscribed");
        assertThat(jdbc.queryForObject("SELECT payload_json ->> 'watcherId' FROM split_transport_outbox"
                + " WHERE aggregate_id=? AND event_type='task.watcher_subscribed'", String.class, fixture.taskId()))
                .isEqualTo(watcher.toString());
        featureCall("DELETE", watchers, watcher, null, 204);
        featureCall("DELETE", watchers, watcher, null, 204);
        assertThat(count("SELECT count(*) FROM task_watchers WHERE task_id=?", fixture.taskId())).isZero();

        jdbc.update("UPDATE tasks SET is_archived=true, archived_at=now() WHERE id=?", fixture.taskId());
        rejectFeature("POST", watchers, watcher, null, 409, "TASK_ARCHIVED");
        jdbc.update("UPDATE tasks SET is_archived=false, archived_at=NULL WHERE id=?", fixture.taskId());
        jdbc.update("UPDATE boards SET is_archived=true WHERE id=?", fixture.boardId());
        rejectFeature("POST", watchers, watcher, null, 409, "BOARD_ARCHIVED");
        jdbc.update("UPDATE boards SET is_archived=false WHERE id=?", fixture.boardId());
        jdbc.update("INSERT INTO task_watchers(task_id, user_id) SELECT ?, gen_random_uuid() FROM generate_series(1, 100)",
                fixture.taskId());
        rejectFeature("POST", watchers, watcher, null, 409, "WATCHER_LIMIT_REACHED");
        assertThat(taskEvents(fixture.taskId())).hasSize(2);
    }

    @Test
    void watcherChangesAreRateLimited() throws Exception {
        UUID burst = UUID.randomUUID();
        var fixture = featureBoard("Watcher limit", WORKSPACE, burst);
        String watchers = fixture.taskPath() + "/watchers";
        HttpResponse<String> last = null;
        for (int attempt = 0; attempt <= 60 && (last == null || last.statusCode() != 429); attempt++) {
            last = HTTP.send(HttpRequest.newBuilder(URI.create(base(gateway) + watchers))
                    .header("Authorization", "Bearer " + burst).POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofString());
        }
        assertThat(last.statusCode()).isEqualTo(429);
        assertThat(last.headers().firstValue("Retry-After")).isPresent();
        assertThat(json(last).path("code").asText()).isEqualTo("RATE_LIMIT_EXCEEDED");
        assertThat(count("SELECT count(*) FROM task_watchers WHERE task_id=?", fixture.taskId())).isOne();
    }

    @Test
    void commentRoutesRequireLiveMembershipAndTheRightTask() throws Exception {
        UUID actor = UUID.randomUUID();
        var fixture = featureBoard("Comment access", WORKSPACE, actor);
        UUID other = responseId(featureJson("POST", fixture.columnTasks(), actor, Map.of("title", "Other task"), 201));
        UUID comment = responseId(featureJson("POST", fixture.taskPath() + "/comments", actor, Map.of("content", "Private"), 201));
        record Request(String method, String path, Object body) {}
        java.util.function.Function<UUID, List<Request>> onTask = task -> {
            String path = "/api/v1/tasks/" + task;
            String item = path + "/comments/" + comment;
            return List.of(
                    new Request("PATCH", item, Map.of("content", "Changed")),
                    new Request("DELETE", item, null),
                    new Request("POST", item + "/reactions", Map.of("emoji", "HEART")),
                    new Request("DELETE", item + "/reactions/HEART", null),
                    new Request("POST", path + "/comments", Map.of("content", "Hello")),
                    new Request("GET", path + "/watchers", null),
                    new Request("POST", path + "/watchers", null),
                    new Request("DELETE", path + "/watchers", null));
        };
        long audits = count("SELECT count(*) FROM board_audit_events WHERE workspace_id=?", WORKSPACE);
        long events = count("SELECT count(*) FROM split_transport_outbox WHERE workspace_id=?", WORKSPACE);
        for (var route : onTask.apply(fixture.taskId())) {
            String body = route.body() == null ? null : JSON.writeValueAsString(route.body());
            call(gateway, route.method(), route.path(), null, body, commentTag(comment), 401);
            for (UUID refused : List.of(OUTSIDER, FOREIGN_USER)) {
                assertCode(route.method(), route.path(), refused, body, commentTag(comment), 404, "RESOURCE_NOT_FOUND");
            }
            ACCESS_AVAILABLE.set(false);
            try {
                assertCode(route.method(), route.path(), actor, body, commentTag(comment), 503, "PERMISSION_CHECK_UNAVAILABLE");
            } finally {
                ACCESS_AVAILABLE.set(true);
            }
        }
        // A comment is only reachable through its own task, and an unknown task answers the same.
        for (UUID wrong : List.of(other, UUID.randomUUID())) {
            for (var route : onTask.apply(wrong).subList(0, 4)) {
                assertCode(route.method(), route.path(), actor, route.body() == null ? null
                        : JSON.writeValueAsString(route.body()), commentTag(comment), 404, "RESOURCE_NOT_FOUND");
            }
        }
        assertThat(jdbc.queryForObject("SELECT content FROM task_comments WHERE id=?", String.class, comment)).isEqualTo("Private");
        assertThat(count("SELECT count(*) FROM task_comments WHERE task_id=?", fixture.taskId())).isOne();
        assertThat(count("SELECT count(*) FROM task_comment_reactions WHERE comment_id=?", comment)).isZero();
        assertThat(count("SELECT count(*) FROM task_watchers WHERE task_id=?", fixture.taskId())).isZero();
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE workspace_id=?", WORKSPACE)).isEqualTo(audits);
        assertThat(count("SELECT count(*) FROM split_transport_outbox WHERE workspace_id=?", WORKSPACE)).isEqualTo(events);
    }

    private static Map<String, Object> mention(UUID user, int start, int end) {
        return Map.of("userId", user, "start", start, "end", end);
    }

    private static String commentTag(UUID comment) {
        return "\"comment-" + comment + "-v0\"";
    }

    @Test
    void deletingAnEmptyColumnClosesTheGapAndTouchesNothingElse() throws Exception {
        UUID member = UUID.randomUUID();
        var kept = featureBoard("Column deletion", WORKSPACE, member);
        var other = featureBoard("Untouched board", WORKSPACE, member);
        UUID doomed = UUID.fromString(createColumn(kept.boardPath() + "/columns", "Doomed", "IN_PROGRESS", member));
        UUID last = UUID.fromString(createColumn(kept.boardPath() + "/columns", "Last", "DONE", member));
        for (UUID column : List.of(doomed, last)) {
            featureCall("POST", kept.boardPath() + "/recurring-tasks", USER,
                    Map.of("columnId", column, "cadence", "DAILY", "intervalValue", 1, "title", "Stand-up"), 201);
        }
        var untouched = boardRows(other.boardId());
        var card = jdbc.queryForMap("SELECT * FROM tasks WHERE id=?", kept.taskId());
        long events = outboxRows();
        int hints = HINTS.size();

        featureCall("DELETE", "/api/v1/columns/" + doomed, member, null, 204);

        assertThat(jdbc.queryForList("SELECT id FROM columns WHERE board_id=? ORDER BY \"position\"", UUID.class,
                kept.boardId())).containsExactly(kept.columnId(), last);
        assertThat(jdbc.queryForList("SELECT \"position\" FROM columns WHERE board_id=? ORDER BY \"position\"",
                Integer.class, kept.boardId())).containsExactly(0, 1);
        assertThat(jdbc.queryForList("SELECT column_id FROM board_recurring_tasks WHERE board_id=?", UUID.class,
                kept.boardId())).containsExactly(last);
        assertThat(jdbc.queryForMap("SELECT * FROM tasks WHERE id=?", kept.taskId())).isEqualTo(card);
        assertThat(jdbc.queryForList("SELECT action || ' ' || resource_type || ' ' || actor_id FROM board_audit_events"
                + " WHERE resource_id=? AND action='DELETE'", String.class, doomed))
                .containsExactly("DELETE COLUMN " + member);
        assertThat(outboxRows()).isEqualTo(events);
        assertThat(HINTS.subList(hints, HINTS.size())).singleElement().satisfies(hint -> {
            assertThat(hint.type().name()).isEqualTo("COLUMN_DELETED");
            assertThat(hint.boardId()).isEqualTo(kept.boardId());
        });
        assertThat(boardRows(other.boardId())).isEqualTo(untouched);
        // A repeated click finds nothing.
        rejectFeature("DELETE", "/api/v1/columns/" + doomed, member, null, 404, "RESOURCE_NOT_FOUND");
    }

    @Test
    void aColumnWithCardsOrOnAnArchivedBoardStays() throws Exception {
        UUID member = UUID.randomUUID();
        var fixture = featureBoard("Column refusal", WORKSPACE, member);
        UUID empty = UUID.fromString(createColumn(fixture.boardPath() + "/columns", "Empty", "DONE", member));
        String column = "/api/v1/columns/" + fixture.columnId();

        var before = boardRows(fixture.boardId());
        var refused = featureJson("DELETE", column, member, null, 409);
        assertThat(refused.path("code").asText()).isEqualTo("COLUMN_NOT_EMPTY");
        assertThat(refused.path("detail").asText()).contains("archived");
        assertThat(boardRows(fixture.boardId())).isEqualTo(before);

        call(gateway, "PUT", fixture.taskPath() + "/archive", member, null, etag(fixture.taskPath(), member), 200);
        before = boardRows(fixture.boardId());
        rejectFeature("DELETE", column, member, null, 409, "COLUMN_NOT_EMPTY");
        assertThat(boardRows(fixture.boardId())).isEqualTo(before);

        jdbc.update("UPDATE boards SET is_archived=true WHERE id=?", fixture.boardId());
        before = boardRows(fixture.boardId());
        rejectFeature("DELETE", "/api/v1/columns/" + empty, member, null, 409, "BOARD_ARCHIVED");
        assertThat(boardRows(fixture.boardId())).isEqualTo(before);
        assertThat(hintCount(fixture.boardId(), "COLUMN_DELETED")).isZero();
    }

    @Test
    void columnDeletionNeedsASessionAccessAndALiveDecision() throws Exception {
        UUID member = UUID.randomUUID();
        var fixture = featureBoard("Column access", WORKSPACE, member);
        UUID empty = UUID.fromString(createColumn(fixture.boardPath() + "/columns", "Empty", "DONE", member));
        assertDeletionRefused(fixture.boardId(), "/api/v1/columns/" + empty, "/api/v1/columns/" + UUID.randomUUID(),
                member);
    }

    @Test
    void deletingACardRemovesItsRowsAndRecordsOneRemovalForGitCiAndAi() throws Exception {
        UUID member = UUID.randomUUID();
        var fixture = featureBoard("Card deletion", WORKSPACE, member);
        var other = featureBoard("Untouched by a card deletion", WORKSPACE, member);
        UUID doomed = responseId(featureJson("POST", fixture.columnTasks(), member, Map.of("title", "Doomed"), 201));
        UUID last = responseId(featureJson("POST", fixture.columnTasks(), member, Map.of("title", "Last"), 201));
        for (UUID task : List.of(fixture.taskId(), doomed, last, other.taskId())) dress(task);
        featureCall("POST", "/api/v1/tasks/" + doomed + "/links", member,
                Map.of("direction", "BLOCKS", "targetTaskId", last), 201);
        var untouched = boardRows(other.boardId());
        var kept = List.of(cardRows(fixture.taskId()), cardRows(last));
        long events = outboxRows();
        int hints = HINTS.size();

        featureCall("DELETE", "/api/v1/tasks/" + doomed, member, null, 204);

        assertThat(cardRows(doomed).values()).allSatisfy(rows -> assertThat((List<?>) rows).isEmpty());
        assertThat(count("SELECT count(*) FROM task_links WHERE blocker_task_id=?", doomed)).isZero();
        assertThat(List.of(cardRows(fixture.taskId()), cardRows(last))).isEqualTo(kept);
        assertThat(jdbc.queryForList("SELECT id || ' ' || \"position\" FROM tasks WHERE column_id=? ORDER BY \"position\"",
                String.class, fixture.columnId())).containsExactly(fixture.taskId() + " 0", last + " 1");
        // The log of the automation outlives its card.
        assertThat(jdbc.queryForList("SELECT trigger_task_id FROM board_automation_executions WHERE board_id=?",
                UUID.class, fixture.boardId())).containsExactlyInAnyOrder(fixture.taskId(), last, null);
        assertThat(jdbc.queryForList("SELECT action || ' ' || resource_type || ' ' || actor_id FROM board_audit_events"
                + " WHERE resource_id=? AND action='DELETE'", String.class, doomed))
                .containsExactly("DELETE TASK " + member);
        assertThat(outboxRows()).isEqualTo(events + 1);
        assertThat(removals(doomed)).containsExactly(List.of(doomed));
        assertThat(jdbc.queryForList("SELECT d.destination FROM split_transport_deliveries d"
                + " JOIN split_transport_outbox o USING (event_id) WHERE o.aggregate_id=? AND o.event_type=?"
                + " ORDER BY 1", String.class, doomed, "task.references_removed")).containsExactly("ai", "gitci");
        assertThat(jdbc.queryForMap("SELECT workspace_id, producer, payload_json - 'taskIds' = '{}' AS only_ids"
                + " FROM split_transport_outbox WHERE aggregate_id=? AND event_type='task.references_removed'", doomed))
                .isEqualTo(Map.of("workspace_id", WORKSPACE, "producer", "board", "only_ids", true));
        assertThat(HINTS.subList(hints, HINTS.size())).singleElement().satisfies(hint -> {
            assertThat(hint.type().name()).isEqualTo("CARD_DELETED");
            assertThat(hint.boardId()).isEqualTo(fixture.boardId());
        });
        assertThat(boardRows(other.boardId())).isEqualTo(untouched);

        // A repeated click finds nothing and tells nobody.
        rejectFeature("DELETE", "/api/v1/tasks/" + doomed, member, null, 404, "RESOURCE_NOT_FOUND");
        assertThat(outboxRows()).isEqualTo(events + 1);
    }

    @Test
    void anArchivedCardOrACardOfAnArchivedBoardStays() throws Exception {
        UUID member = UUID.randomUUID();
        var fixture = featureBoard("Card refusal", WORKSPACE, member);
        UUID archived = responseId(featureJson("POST", fixture.columnTasks(), member, Map.of("title", "Old"), 201));
        String path = "/api/v1/tasks/" + archived;
        call(gateway, "PUT", path + "/archive", member, null, etag(path, member), 200);
        var before = boardRows(fixture.boardId());
        long events = outboxRows();
        rejectFeature("DELETE", path, member, null, 409, "TASK_ARCHIVED");
        assertThat(boardRows(fixture.boardId())).isEqualTo(before);

        jdbc.update("UPDATE boards SET is_archived=true WHERE id=?", fixture.boardId());
        before = boardRows(fixture.boardId());
        rejectFeature("DELETE", fixture.taskPath(), member, null, 409, "BOARD_ARCHIVED");
        assertThat(boardRows(fixture.boardId())).isEqualTo(before);
        assertThat(outboxRows()).isEqualTo(events);
        assertThat(hintCount(fixture.boardId(), "CARD_DELETED")).isZero();
    }

    @Test
    void cardAndBoardDeletionNeedASessionAccessAndALiveDecision() throws Exception {
        UUID member = UUID.randomUUID();
        var fixture = featureBoard("Deletion access", WORKSPACE, member);
        dress(fixture.taskId());
        assertDeletionRefused(fixture.boardId(), fixture.taskPath(), "/api/v1/tasks/" + UUID.randomUUID(), member);
        assertDeletionRefused(fixture.boardId(), fixture.boardPath(), "/api/v1/boards/" + UUID.randomUUID(), member);
    }

    @Test
    void aDeletionWhoseRemovalEventCannotBeStoredChangesNothing() throws Exception {
        UUID member = UUID.randomUUID();
        var fixture = featureBoard("Deletion rollback", WORKSPACE, member);
        dress(fixture.taskId());
        seedCards(fixture.columnId(), 100);
        var before = boardRows(fixture.boardId());
        long audits = count("SELECT count(*) FROM board_audit_events WHERE workspace_id=?", WORKSPACE);
        long events = outboxRows();
        int hints = HINTS.size();
        // The board has two batches. The first one is stored before the second one fails.
        jdbc.execute("ALTER TABLE split_transport_outbox ADD CONSTRAINT reject_removal CHECK (event_type <>"
                + " 'task.references_removed' OR jsonb_array_length(payload_json -> 'taskIds') > 1) NOT VALID");
        try {
            for (String path : List.of(fixture.taskPath(), fixture.boardPath())) {
                assertThat(call(gateway, "DELETE", path, member, null, null, 409).body()).doesNotContain("reject_removal");
                assertThat(boardRows(fixture.boardId())).isEqualTo(before);
            }
        } finally {
            jdbc.execute("ALTER TABLE split_transport_outbox DROP CONSTRAINT reject_removal");
        }
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE workspace_id=?", WORKSPACE)).isEqualTo(audits);
        assertThat(outboxRows()).isEqualTo(events);
        assertThat(count("SELECT count(*) FROM split_transport_sequences WHERE aggregate_id=?", fixture.boardId())).isZero();
        assertThat(HINTS).hasSize(hints);
    }

    @ParameterizedTest
    @CsvSource({"0,0", "1,1", "100,1", "101,2"})
    void deletingABoardNamesEveryCardInOneBatch(int cards, int batches) throws Exception {
        UUID member = UUID.randomUUID();
        var other = featureBoard("Untouched by a board deletion", WORKSPACE, member);
        var fixture = featureBoard("Board deletion", WORKSPACE, member);
        dress(other.taskId());
        jdbc.update("DELETE FROM tasks WHERE id=?", fixture.taskId());
        seedCards(fixture.columnId(), cards);
        var tasks = jdbc.queryForList("SELECT id FROM tasks WHERE column_id=?", UUID.class, fixture.columnId());
        assertThat(tasks).hasSize(cards);
        if (cards > 0) dress(tasks.get(0));
        // An archived board can go, and its archived cards go with it.
        jdbc.update("UPDATE boards SET is_archived=? WHERE id=?", cards == 101, fixture.boardId());
        var untouched = boardRows(other.boardId());
        long events = outboxRows();
        int hints = HINTS.size();

        featureCall("DELETE", fixture.boardPath(), member, null, 204);

        assertThat(boardRows(fixture.boardId()).values()).allSatisfy(rows -> assertThat((List<?>) rows).isEmpty());
        if (cards > 0) {
            assertThat(cardRows(tasks.get(0)).values()).allSatisfy(rows -> assertThat((List<?>) rows).isEmpty());
        }
        var removed = removals(fixture.boardId());
        assertThat(removed).hasSize(batches).allSatisfy(batch -> assertThat(batch).hasSizeBetween(1, 100));
        assertThat(removed.stream().flatMap(List::stream)).containsExactlyInAnyOrderElementsOf(tasks);
        assertThat(outboxRows()).isEqualTo(events + batches);
        assertThat(jdbc.queryForList("SELECT action || ' ' || resource_type || ' ' || actor_id FROM board_audit_events"
                + " WHERE resource_id=? AND action='DELETE'", String.class, fixture.boardId()))
                .containsExactly("DELETE BOARD " + member);
        assertThat(HINTS.subList(hints, HINTS.size())).singleElement().satisfies(hint -> {
            assertThat(hint.type().name()).isEqualTo("BOARD_DELETED");
            assertThat(hint.boardId()).isEqualTo(fixture.boardId());
        });
        assertThat(boardRows(other.boardId())).isEqualTo(untouched);
        rejectFeature("DELETE", fixture.boardPath(), member, null, 404, "RESOURCE_NOT_FOUND");
        assertThat(outboxRows()).isEqualTo(events + batches);
    }

    /**
     * A slower deletion would need a route budget of its own. The gateway allows two seconds.
     * One board only: the tests share a workspace, which has 9,999 task numbers.
     */
    @Test
    void aBoardWith2000CardsAndFilesIsDeletedWithinTheNormalBudget() throws Exception {
        UUID member = UUID.randomUUID();
        var fixture = featureBoard("Large board", WORKSPACE, member);
        seedCards(fixture.columnId(), 1_999);
        String cards = " FROM tasks t JOIN columns c ON c.id=t.column_id WHERE c.board_id=?";
        jdbc.update("INSERT INTO task_attachments (task_id, workspace_id, object_key, original_filename, content_type,"
                + " byte_size, status, uploader_id) SELECT t.id, ?, 'large/' || gen_random_uuid(), 'a.png', 'image/png',"
                + " 1, 'READY', t.id" + cards, WORKSPACE, fixture.boardId());
        jdbc.update("INSERT INTO task_comments (task_id, author_id, content) SELECT t.id, t.id, 'Text'" + cards,
                fixture.boardId());
        jdbc.update("INSERT INTO task_status_transitions (board_id, task_id, to_category) SELECT c.board_id, t.id, 'TODO'"
                + cards, fixture.boardId());
        jdbc.execute("ANALYZE");
        long files = jdbc.queryForObject("SELECT count(*) FROM attachment_deletion_outbox", Long.class);

        long start = System.nanoTime();
        featureCall("DELETE", fixture.boardPath(), member, null, 204);
        System.out.printf("Deleted 2,000 cards with files in %d ms%n",
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));

        assertThat(removals(fixture.boardId())).hasSize(20);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM attachment_deletion_outbox", Long.class))
                .isEqualTo(files + 2_000);
    }

    @RepeatedTest(4)
    void aCardCreatedOrDeletedWhileItsBoardGoesIsNamedExactlyOnce() throws Exception {
        UUID member = UUID.randomUUID();
        var fixture = featureBoard("Board race", WORKSPACE, member);
        UUID second = responseId(featureJson("POST", fixture.columnTasks(), member, Map.of("title", "Second"), 201));
        var board = new Racing("DELETE", fixture.boardPath(), null);

        var answers = race(fixture.boardId(), member, new Racing("DELETE", fixture.taskPath(), null), board);

        assertThat(answers.get(1).statusCode()).isEqualTo(204);
        assertThat(answers.get(0).statusCode()).isIn(204, 404);
        var named = new ArrayList<UUID>();
        for (UUID aggregate : List.of(fixture.taskId(), fixture.boardId())) removals(aggregate).forEach(named::addAll);
        assertThat(named).containsExactlyInAnyOrder(fixture.taskId(), second);
        assertThat(boardRows(fixture.boardId()).values()).allSatisfy(rows -> assertThat((List<?>) rows).isEmpty());

        var late = featureBoard("Board race with a new card", WORKSPACE, member);
        answers = race(late.boardId(), member, new Racing("POST", late.columnTasks(), "{\"title\":\"New\"}"),
                new Racing("DELETE", late.boardPath(), null));
        assertThat(answers.get(1).statusCode()).isEqualTo(204);
        assertThat(answers.get(0).statusCode()).isIn(201, 404);
        var expected = new ArrayList<>(List.of(late.taskId()));
        if (answers.get(0).statusCode() == 201) expected.add(responseId(json(answers.get(0))));
        assertThat(removals(late.boardId()).stream().flatMap(List::stream)).containsExactlyInAnyOrderElementsOf(expected);
    }

    /** One row for the card in every table that names it, except its links. */
    private static void dress(UUID task) {
        UUID board = jdbc.queryForObject("SELECT c.board_id FROM tasks t JOIN columns c ON c.id=t.column_id WHERE t.id=?",
                UUID.class, task);
        UUID comment = insertComment(task);
        jdbc.update("INSERT INTO task_comment_reactions (comment_id, user_id, emoji) VALUES (?, ?, 'HEART')", comment, USER);
        jdbc.update("INSERT INTO task_checklist_items (task_id, title, \"position\") VALUES (?, 'Step', 0)", task);
        jdbc.update("INSERT INTO task_watchers (task_id, user_id) VALUES (?, ?) ON CONFLICT DO NOTHING", task, USER);
        jdbc.update("INSERT INTO task_assignees (task_id, user_id) VALUES (?, ?) ON CONFLICT DO NOTHING", task, USER);
        jdbc.update("INSERT INTO task_status_transitions (board_id, task_id, to_category) VALUES (?, ?, 'TODO')", board, task);
        jdbc.update("INSERT INTO board_automation_executions (board_id, trigger_task_id, status) VALUES (?, ?, 'SUCCEEDED')",
                board, task);
        UUID tag = jdbc.queryForObject("INSERT INTO task_tags (board_id, name, color) VALUES (?, ?, '#112233') RETURNING id",
                UUID.class, board, "Tag " + task);
        jdbc.update("INSERT INTO task_tag_mappings (task_id, tag_id) VALUES (?, ?)", task, tag);
        UUID field = jdbc.queryForObject("INSERT INTO board_custom_fields (board_id, name, field_type, created_by)"
                + " VALUES (?, ?, 'TEXT', ?) RETURNING id", UUID.class, board, "Field " + task, USER);
        jdbc.update("INSERT INTO task_custom_field_values (task_id, field_id, text_value) VALUES (?, ?, 'x')", task, field);
        jdbc.update("INSERT INTO task_attachments (task_id, workspace_id, object_key, original_filename, content_type,"
                + " byte_size, status, uploader_id) VALUES (?, ?, ?, 'a.png', 'image/png', 1, 'READY', ?)",
                task, WORKSPACE, "test/" + UUID.randomUUID(), USER);
    }

    /** What {@link #dress} added to the card. */
    private static Map<String, Object> cardRows(UUID task) {
        var rows = new LinkedHashMap<String, Object>();
        for (String table : List.of("task_comments", "task_checklist_items", "task_watchers", "task_assignees",
                "task_status_transitions", "task_tag_mappings", "task_custom_field_values", "task_attachments")) {
            rows.put(table, jdbc.queryForList("SELECT t::text FROM " + table + " t WHERE task_id=? ORDER BY 1",
                    String.class, task));
        }
        rows.put("task", jdbc.queryForList("SELECT title FROM tasks WHERE id=?", String.class, task));
        return rows;
    }

    /** Every second card is archived. */
    private static void seedCards(UUID column, int cards) {
        jdbc.update("INSERT INTO tasks (column_id, title, \"position\", is_archived, archived_at)"
                + " SELECT ?, 'Card ' || n, n, n % 2 = 0, CASE WHEN n % 2 = 0 THEN now() END"
                + " FROM generate_series(1, ?) n", column, cards);
    }

    private static List<List<UUID>> removals(UUID aggregate) throws IOException {
        var batches = new ArrayList<List<UUID>>();
        for (String payload : jdbc.queryForList("SELECT payload_json::text FROM split_transport_outbox"
                + " WHERE aggregate_id=? AND event_type='task.references_removed'", String.class, aggregate)) {
            var ids = new ArrayList<UUID>();
            JSON.readTree(payload).path("taskIds").forEach(id -> ids.add(UUID.fromString(id.asText())));
            batches.add(ids);
        }
        return batches;
    }

    /** No session, no access, no such resource, Auth down and a decision that expires behind the board lock. */
    private static void assertDeletionRefused(UUID board, String path, String missing, UUID member) throws Exception {
        var before = boardRows(board);
        long audits = count("SELECT count(*) FROM board_audit_events WHERE workspace_id=?", WORKSPACE);
        long events = outboxRows();
        int hints = HINTS.size();

        call(gateway, "DELETE", path, null, null, null, 401);
        String unknown = call(gateway, "DELETE", missing, member, null, null, 404).body();
        for (UUID denied : List.of(OUTSIDER, FOREIGN_USER)) {
            assertThat(json(call(gateway, "DELETE", path, denied, null, null, 404)).path("code"))
                    .isEqualTo(JSON.readTree(unknown).path("code"));
        }
        ACCESS_AVAILABLE.set(false);
        try {
            call(gateway, "DELETE", path, member, null, null, 503);
        } finally {
            ACCESS_AVAILABLE.set(true);
        }
        SESSION_REVOKED.set(true);
        try {
            call(gateway, "DELETE", path, member, null, null, 401);
        } finally {
            SESSION_REVOKED.set(false);
        }
        assertThat(deleteBehindBoardLock(board, path, member).statusCode()).isEqualTo(503);

        assertThat(boardRows(board)).isEqualTo(before);
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE workspace_id=?", WORKSPACE)).isEqualTo(audits);
        assertThat(outboxRows()).isEqualTo(events);
        assertThat(HINTS).hasSize(hints);
    }

    /** Sends the request to the owner with a two second deadline and holds the board until that has passed. */
    private static HttpResponse<String> deleteBehindBoardLock(UUID board, String path, UUID actor) throws Exception {
        try (var lock = POSTGRES.createConnection("")) {
            lock.setAutoCommit(false);
            try (var statement = lock.prepareStatement("SELECT id FROM boards WHERE id=? FOR UPDATE")) {
                statement.setObject(1, board);
                statement.executeQuery().close();
            }
            Instant deadline = Instant.now().plusSeconds(2);
            var headers = Map.of("Authorization", "Bearer " + actor);
            var request = HttpRequest.newBuilder(URI.create(base(owner) + path)).DELETE();
            headers.forEach(request::header);
            RequestSignature.sign(KEY, "gateway", "DELETE", path, deadline, "127.0.0.1",
                    name -> headers.containsKey(name) ? List.of(headers.get(name)) : List.of(), new byte[0])
                    .forEach(request::header);
            var pending = HTTP.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString());
            boolean waiting = false;
            while (Instant.now().isBefore(deadline)) {
                waiting |= jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock'",
                        Long.class) > 0;
                Thread.sleep(25);
            }
            lock.rollback();
            assertThat(waiting).as("the deletion waited for the board").isTrue();
            return pending.get(6, TimeUnit.SECONDS);
        }
    }

    /** Every row of the board in every table that names it, a column, or a task of it. */
    private static Map<String, Object> boardRows(UUID board) {
        var rows = new LinkedHashMap<String, Object>();
        rows.put("boards", jdbc.queryForList("SELECT * FROM boards WHERE id=?", board));
        for (String table : jdbc.queryForList("""
                SELECT table_name FROM information_schema.columns
                WHERE table_schema='public' AND column_name='board_id' ORDER BY table_name
                """, String.class)) {
            rows.put(table, jdbc.queryForList("SELECT t::text FROM " + table + " t WHERE board_id=? ORDER BY 1",
                    String.class, board));
        }
        rows.put("tasks", jdbc.queryForList("SELECT t::text FROM tasks t WHERE column_id IN "
                + "(SELECT id FROM columns WHERE board_id=?) ORDER BY 1", String.class, board));
        for (String table : jdbc.queryForList("""
                SELECT table_name FROM information_schema.columns
                WHERE table_schema='public' AND column_name='task_id' ORDER BY table_name
                """, String.class)) {
            rows.put(table + " by task", jdbc.queryForList("SELECT t::text FROM " + table + " t WHERE task_id IN "
                    + "(SELECT id FROM tasks WHERE column_id IN (SELECT id FROM columns WHERE board_id=?)) ORDER BY 1",
                    String.class, board));
        }
        return rows;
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
        // The only Board route that stays closed.
        assertThat(json(call(owner, "GET", "/api/v1/boards/health", USER, null, null, 403))
                .path("code").asText()).isEqualTo("ROUTE_CLOSED");
        // from-draft is served since W2B.3, so its service is now present.
        assertThat(owner.getBeanNamesForType(io.devflow.board.internal.BoardDraftSaveService.class)).hasSize(1);
        // The rule and bulk routes are served since W2B.2, BoardAutomationSplitIntegrationTest covers them.
        assertThat(owner.getBeanNamesForType(io.devflow.board.internal.BoardAutomationService.class)).hasSize(1);
        assertThat(owner.getBeanNamesForType(io.devflow.board.internal.AccountCleanupProcessor.class)).isEmpty();
    }

    @Test
    void keepsPersistenceClosedOutsideLocalTransactions() {
        assertThat(owner.getBeanNamesForType(OpenEntityManagerInViewInterceptor.class)).isEmpty();
    }

    private static String createColumn(String path, String name, String category) throws Exception {
        return createColumn(path, name, category, MEMBER);
    }

    private static String createColumn(String path, String name, String category, UUID actor) throws Exception {
        return json(call(gateway, "POST", path, actor,
                """
                {"name":"%s","statusCategory":"%s"}
                """.formatted(name, category), null, 201)).path("id").asText();
    }

    private static String createBoard(String name, UUID actor) throws Exception {
        var request = JSON.writeValueAsString(Map.of("workspaceId", WORKSPACE, "name", name));
        return "/api/v1/boards/" + json(call(gateway, "POST", "/api/v1/boards", actor, request, null, 201))
                .path("id").asText();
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
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (actor != null) request.header("Authorization", "Bearer " + actor);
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
                    HINTS.add(message);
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
            var fields = path.split("/");
            if (fields.length > 5 && path.startsWith("/internal/auth/workspaces/")) pause(ACCESS_DELAY_MS.get());
            String expires = Instant.now().plusSeconds(3).toString();
            if (fields.length > 5 && path.startsWith("/internal/auth/workspaces/")) {
                if (!ACCESS_AVAILABLE.get()) {
                    respond(exchange, 503, Map.of("code", "AUTH_DEPENDENCY_UNAVAILABLE"));
                    return;
                }
                if (actor.equals(OUTSIDER) || actor.toString().equals(REMOVED_MEMBER.get()) || !membership.toString().equals(fields[4])) {
                    respond(exchange, 403, Map.of("code", "FORBIDDEN"));
                    return;
                }
                if ("names".equals(fields[5])) {
                    if (!NAMES_AVAILABLE.get()) {
                        respond(exchange, 503, Map.of("code", "AUTH_DEPENDENCY_UNAVAILABLE"));
                        return;
                    }
                    if (REVOKE_AFTER_NAMES.get()) SESSION_REVOKED.set(true);
                    if (REMOVE_AFTER_NAMES.get()) REMOVED_MEMBER.set(actor.toString());
                    var names = new LinkedHashMap<String, String>();
                    for (String id : fields[6].split(",")) {
                        if (FULL_NAMES.get().containsKey(id)) names.put(id, FULL_NAMES.get().get(id));
                        else if (id.equals(MEMBER.toString())) names.put(id, "Board Member");
                        else if (!INCOMPLETE_NAMES.get()) names.put(id, null);
                    }
                    respond(exchange, 200, Map.of("actorUserId", actor, "expiresAt", expires, "names", names));
                    return;
                }
                if ("members".equals(fields[5])) {
                    ASSIGNEE_LOOKUPS.incrementAndGet();
                    if (!ASSIGNEE_ACCESS_AVAILABLE.get()) {
                        respond(exchange, 503, Map.of("code", "AUTH_DEPENDENCY_UNAVAILABLE"));
                        return;
                    }
                }
                Object decision = "members".equals(fields[5])
                        ? Map.of("actorUserId", actor, "expiresAt", expires, "members",
                                Arrays.stream(fields[6].split(",")).collect(Collectors.toMap(id -> id,
                                        id -> id.equals(USER.toString()) || id.equals(MEMBER.toString()))))
                        : Map.of("actorUserId", actor, "expiresAt", expires, "role", fixtureRole(actor));
                respond(exchange, 200, decision);
            } else if ("/internal/auth/me/workspaces".equals(path)) {
                respond(exchange, 200, Map.of("actorUserId", actor, "expiresAt", expires,
                        "workspaces", List.of(Map.of("id", membership, "name", "Development", "role", fixtureRole(actor)))));
            } else {
                respond(exchange, 200, Map.of("id", actor, "actorUserId", actor, "expiresAt", expires));
            }
        }
    }

    private static void pause(int millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static String fixtureRole(UUID actor) {
        if (actor.equals(USER) || actor.equals(FOREIGN_USER)) return "OWNER";
        return actor.equals(MEMBER) ? MEMBER_ROLE.get() : "MEMBER";
    }

    private static void respond(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
