package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.devflow.board.api.ProjectFacts;
import io.devflow.split.board.BoardSplitJdbcStore;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/** The task reads of the AI features: AI only, one workspace, capped, and never more than the features need. */
class AiTaskReadsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");
    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID FOREIGN_WORKSPACE = UUID.randomUUID();
    private static final UUID BOARD = UUID.randomUUID();
    private static final UUID FIRST_ASSIGNEE = UUID.randomUUID();
    private static final UUID SECOND_ASSIGNEE = UUID.randomUUID();
    private static final UUID AUTHOR = UUID.randomUUID();
    private static JdbcTemplate jdbc;
    private static HttpServer server;
    private static String origin;
    private static UUID task;
    private static UUID plain;
    private static UUID archived;
    private static UUID foreign;

    @BeforeAll
    static void start() throws Exception {
        POSTGRES.start();
        var data = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        jdbc.execute("CREATE EXTENSION pg_trgm");
        Database.configureFlyway(data, "classpath:db/migration").migrate();

        var store = new BoardSplitJdbcStore(data);
        UUID foreignBoard = UUID.randomUUID();
        UUID column = UUID.randomUUID();
        UUID foreignColumn = UUID.randomUUID();
        store.createBoard(BOARD, WORKSPACE, "Current board");
        store.createBoard(foreignBoard, FOREIGN_WORKSPACE, "Foreign board");
        store.createColumn(column, BOARD, "Doing", 0, "IN_PROGRESS");
        store.createColumn(foreignColumn, foreignBoard, "Todo", 0, "TODO");
        task = store.createTask(WORKSPACE, BOARD, column, "Fix checkout", List.of(), new ArrayList<>()).resourceId();
        plain = store.createTask(WORKSPACE, BOARD, column, "No details", List.of(), new ArrayList<>()).resourceId();
        archived = store.createTask(WORKSPACE, BOARD, column, "Archived", List.of(), new ArrayList<>()).resourceId();
        foreign = store.createTask(FOREIGN_WORKSPACE, foreignBoard, foreignColumn, "Foreign secret", List.of(),
                new ArrayList<>()).resourceId();
        jdbc.update("UPDATE tasks SET is_archived=true, archived_at=now() WHERE id=?", archived);
        jdbc.update("UPDATE tasks SET description=?, due_date='2026-12-31T23:30:00Z', assignee_id=? WHERE id=?",
                "d".repeat(12_000), SECOND_ASSIGNEE, plain);
        jdbc.update("UPDATE tasks SET description='Steps to reproduce' WHERE id=?", task);
        jdbc.update("INSERT INTO task_assignees (task_id, user_id, position) VALUES (?,?,1), (?,?,0)",
                task, SECOND_ASSIGNEE, task, FIRST_ASSIGNEE);
        jdbc.update("UPDATE tasks SET priority='URGENT' WHERE id=?", task);
        jdbc.update("INSERT INTO task_links (board_id, blocker_task_id, blocked_task_id) VALUES (?,?,?), (?,?,?)",
                BOARD, plain, task, BOARD, archived, plain);
        for (int i = 0; i < 205; i++) {
            comment(task, "comment " + i, i);
        }
        comment(task, "long " + "x".repeat(9000), 300);
        comment(foreign, "Foreign comment", 1);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        ScopedReads.registerHandler(server, "board", KEY, parts -> BoardApplication.scopedRead(jdbc, parts));
        server.start();
        origin = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
        POSTGRES.stop();
    }

    @Test
    void theHomeOfATaskIsItsWorkspaceAndBoardAndNothingElse() {
        assertEquals(WORKSPACE + ":" + BOARD + ":true", read("task-home/" + task));
        assertEquals(WORKSPACE + ":" + BOARD + ":false", read("task-home/" + archived));
        assertEquals("", read("task-home/" + UUID.randomUUID()));
    }

    @Test
    void theTaskCarriesOnlyWhatThePromptsUse() throws Exception {
        JsonNode found = JSON.readTree(read("ai-task/" + WORKSPACE + "/" + task));

        assertEquals("Fix checkout", found.path("title").asText());
        assertEquals("IN_PROGRESS", found.path("status").asText());
        assertEquals(List.of(FIRST_ASSIGNEE.toString(), SECOND_ASSIGNEE.toString()), texts(found.path("assigneeIds")));
        assertEquals("URGENT", found.path("priority").asText());
        assertTrue(found.path("blocked").asBoolean());
        var other = JSON.readTree(read("ai-task/" + WORKSPACE + "/" + plain));
        assertFalse(other.path("blocked").asBoolean(true), "an archived blocker no longer blocks");
        assertEquals("2026-12-31", other.path("dueDate").asText());
        assertEquals(List.of(SECOND_ASSIGNEE.toString()), texts(other.path("assigneeIds")));
        assertEquals("null", read("ai-task/" + WORKSPACE + "/" + foreign));
        assertEquals("null", read("ai-task/" + WORKSPACE + "/" + UUID.randomUUID()));
    }

    @Test
    void theThreadIsNewestFirstAndCappedInRowsAndCharacters() throws Exception {
        String body = read("ai-thread/" + WORKSPACE + "/" + task);
        JsonNode thread = JSON.readTree(body);

        assertEquals(BOARD.toString(), thread.path("boardId").asText());
        assertEquals("Steps to reproduce", thread.path("description").asText());
        assertTrue(thread.path("active").asBoolean());
        assertEquals(206, thread.path("total").asInt());
        assertEquals(200, thread.path("comments").size());
        assertEquals(5000, thread.path("comments").get(0).path("content").asText().length());
        assertEquals("comment 204", thread.path("comments").get(1).path("content").asText());
        assertEquals(AUTHOR.toString(), thread.path("comments").get(1).path("authorId").asText());
        assertFalse(body.contains("Foreign"));
        assertEquals(10_000, JSON.readTree(read("ai-thread/" + WORKSPACE + "/" + plain)).path("description").asText()
                .length());

        JsonNode old = JSON.readTree(read("ai-thread/" + WORKSPACE + "/" + archived));
        assertFalse(old.path("active").asBoolean());
        assertEquals(0, old.path("comments").size());
    }

    @Test
    void aForeignTaskAnswersLikeAMissingOne() {
        assertEquals("null", read("ai-thread/" + WORKSPACE + "/" + foreign));
        assertEquals("null", read("ai-thread/" + WORKSPACE + "/" + UUID.randomUUID()));
    }

    @Test
    void theProjectListHoldsActiveTasksOfOneWorkspace() throws Exception {
        JsonNode list = JSON.readTree(read("ai-tasks/" + WORKSPACE));

        assertEquals(2, list.path("total").asInt());
        assertEquals(List.of("Fix checkout", "No details"),
                List.of(list.path("tasks").get(0).path("title").asText(),
                        list.path("tasks").get(1).path("title").asText()));
        assertEquals(task.toString(), list.path("tasks").get(0).path("id").asText());
        assertEquals("2026-12-31", list.path("tasks").get(1).path("dueDate").asText());
        assertEquals("{\"total\":0,\"tasks\":[]}", read("ai-tasks/" + UUID.randomUUID()).replace(" ", ""));
    }

    @Test
    void theProjectListCarriesThePlanningFactsThatTheMonolithReads() throws Exception {
        UUID workspace = UUID.randomUUID();
        new TaskPlanningFixture(jdbc, workspace);
        new TaskPlanningFixture(jdbc, UUID.randomUUID());

        var lines = new ArrayList<String>();
        for (JsonNode found : JSON.readTree(read("ai-tasks/" + workspace)).path("tasks")) {
            JsonNode sprint = found.path("sprint");
            lines.add(TaskPlanningFixture.line(text(found, "title"), text(found, "key"),
                    found.has("storyPoints") ? found.path("storyPoints").asInt() : null, text(found, "dueAt"),
                    text(found, "completedAt"), text(sprint, "name"), text(sprint, "status"),
                    text(sprint, "startDate"), text(sprint, "endDate")));
        }

        assertEquals(TaskPlanningFixture.EXPECTED, lines);
        assertFalse(read("ai-task/" + WORKSPACE + "/" + task).contains("key"), "one task alone needs no planning");
    }

    @Test
    void theFactsNameBoardsLabelsBlockersAndRecentChangesOfOneWorkspace() throws Exception {
        UUID label = UUID.randomUUID();
        jdbc.update("INSERT INTO task_tags (id, board_id, name, color) VALUES (?,?,'Payment','#ffffff')", label, BOARD);
        jdbc.update("INSERT INTO task_tag_mappings (task_id, tag_id) VALUES (?,?)", task, label);
        change(task, "UPDATE", "[\"dueDate\"]", 1, WORKSPACE);
        change(plain, "UPDATE", "[]", 20, WORKSPACE);
        change(archived, "UPDATE", "[]", 1, WORKSPACE);
        change(foreign, "UPDATE", "[]", 1, FOREIGN_WORKSPACE);
        change(task, "UPDATE", "[\"labels\"]", 1, WORKSPACE);
        change(task, "LINK_DELETED", "[\"links\"]", 1, WORKSPACE);

        String body = read("ai-facts/" + WORKSPACE);
        var facts = JSON.copy().findAndRegisterModules().readValue(body, ProjectFacts.class);

        assertEquals(2, facts.totalTasks());
        assertEquals(List.of(new ProjectFacts.Board(BOARD, "Current board")), facts.boards());
        var first = facts.tasks().getFirst();
        assertEquals(List.of("Payment"), first.labels());
        assertEquals(List.of(FIRST_ASSIGNEE, SECOND_ASSIGNEE), first.assigneeIds());
        assertEquals(List.of(plain), first.blockers().stream().map(ProjectFacts.Blocker::id).toList());
        var second = facts.tasks().get(1);
        assertEquals(List.of(), second.blockers(), "an archived blocker no longer blocks");
        assertEquals(List.of(SECOND_ASSIGNEE), second.assigneeIds(), "an old task has only the first assignee");
        assertEquals(Instant.parse("2026-12-31T23:30:00Z"), second.dueAt());
        assertEquals(List.of(List.of("dueDate")), facts.changes().stream()
                .filter(change -> "UPDATE".equals(change.action())).map(ProjectFacts.Change::fields).toList());
        assertTrue(facts.changes().stream().noneMatch(change -> "LINK_DELETED".equals(change.action())));
        assertFalse(body.contains("Foreign"));
        assertFalse(body.contains("Steps to reproduce"), "no description");

        var nobody = JSON.copy().findAndRegisterModules()
                .readValue(read("ai-facts/" + UUID.randomUUID()), ProjectFacts.class);
        assertEquals(new ProjectFacts(0, List.of(), List.of(), List.of(), List.of()), nobody);
    }

    @Test
    void theChecklistOfATaskOfTheWorkspaceComesInDisplayOrder() {
        for (var item : List.of(List.of("Second", 2), List.of("First", 1))) {
            jdbc.update("INSERT INTO task_checklist_items (task_id, title, position) VALUES (?, ?, ?)",
                    task, item.get(0), item.get(1));
        }

        assertEquals("[\"First\",\"Second\"]", read("ai-checklist/" + WORKSPACE + "/" + task));
        assertEquals("[]", read("ai-checklist/" + FOREIGN_WORKSPACE + "/" + task));
    }

    @Test
    void theChecklistItemsCarryTickedStateInDisplayOrderAndIgnoreForeignWorkspaces() throws Exception {
        jdbc.update("INSERT INTO task_checklist_items (task_id, title, is_completed, position) VALUES (?, ?, ?, ?)",
                plain, "Third ticked", true, 2);
        jdbc.update("INSERT INTO task_checklist_items (task_id, title, is_completed, position) VALUES (?, ?, ?, ?)",
                plain, "First open", false, 0);
        jdbc.update("INSERT INTO task_checklist_items (task_id, title, is_completed, position) VALUES (?, ?, ?, ?)",
                plain, "Second ticked", true, 1);

        JsonNode items = JSON.readTree(read("ai-checklist-items/" + WORKSPACE + "/" + plain));

        assertEquals(3, items.size());
        assertEquals("First open", items.get(0).path("title").asText());
        assertFalse(items.get(0).path("done").asBoolean());
        assertEquals("Second ticked", items.get(1).path("title").asText());
        assertTrue(items.get(1).path("done").asBoolean());
        assertEquals("Third ticked", items.get(2).path("title").asText());
        assertTrue(items.get(2).path("done").asBoolean());
        assertEquals("[]", read("ai-checklist-items/" + FOREIGN_WORKSPACE + "/" + plain));
        assertEquals("[]", read("ai-checklist-items/" + WORKSPACE + "/" + UUID.randomUUID()));
    }

    private static void change(UUID subject, String action, String fields, int daysAgo, UUID workspace) {
        jdbc.update("""
                INSERT INTO board_audit_events (actor_id, action, resource_type, resource_id, workspace_id,
                    correlation_id, changed_fields, created_at)
                VALUES (?, ?, 'TASK', ?, ?, ?, ?, now() - make_interval(days => ?))
                """, AUTHOR, action, subject, workspace, UUID.randomUUID(), fields, daysAgo);
    }

    @Test
    void onlyAiMayAskAndOnlyWithWellFormedArguments() {
        List<String> reads = List.of("task-home/" + task, "ai-task/" + WORKSPACE + "/" + task,
                "ai-thread/" + WORKSPACE + "/" + task, "ai-tasks/" + WORKSPACE, "ai-facts/" + WORKSPACE,
                "ai-checklist/" + WORKSPACE + "/" + task, "ai-checklist-items/" + WORKSPACE + "/" + task);
        for (String caller : List.of("gateway", "auth", "gitci", "notification", "board")) {
            var other = new ScopedReads(caller, KEY, owner -> origin);
            for (String resource : reads) {
                assertThrows(IllegalStateException.class, () -> other.get("board", resource), caller + resource);
            }
        }
        for (String resource : List.of("task-home/" + WORKSPACE + "/" + task, "ai-task/" + WORKSPACE,
                "ai-thread/" + WORKSPACE + "/not-a-task", "ai-tasks/" + WORKSPACE + "/" + task,
                "ai-facts/" + WORKSPACE + "/" + task, "ai-checklist/" + WORKSPACE,
                "ai-checklist-items/" + WORKSPACE)) {
            assertThrows(IllegalStateException.class, () -> read(resource), resource);
        }
    }

    private static String read(String resource) {
        return new ScopedReads("ai", KEY, owner -> origin).get("board", resource);
    }

    private static String text(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.path(field).asText() : null;
    }

    private static List<String> texts(JsonNode array) {
        var values = new ArrayList<String>();
        array.forEach(value -> values.add(value.asText()));
        return values;
    }

    private static void comment(UUID on, String content, int second) {
        jdbc.update("""
                INSERT INTO task_comments (task_id, author_id, content, created_at)
                VALUES (?,?,?, timestamptz '2026-12-01T00:00:00Z' + make_interval(secs => ?))
                """, on, AUTHOR, content, second);
    }
}
