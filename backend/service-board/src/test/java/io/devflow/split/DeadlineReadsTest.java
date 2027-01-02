package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.devflow.split.board.BoardSplitJdbcStore;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/** The due tasks for AI's deadline-risk scan, and the check that Notification makes before it passes an alert on. */
class DeadlineReadsTest {
    private static final byte[] KEY = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");
    private static final UUID FIRST = UUID.randomUUID();
    private static final UUID SECOND = UUID.randomUUID();
    private static final UUID ASSIGNEE = UUID.randomUUID();
    private static final long FROM = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli();
    private static final long TO = Instant.parse("2026-12-11T00:00:00Z").toEpochMilli();
    private static JdbcTemplate jdbc;
    private static HttpServer server;
    private static String origin;
    private static UUID late;
    private static UUID early;
    private static UUID other;
    private static UUID done;
    private static UUID archived;
    private static UUID onArchivedBoard;
    private static UUID unassigned;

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
        UUID todo = column(store, FIRST, "TODO");
        UUID finished = column(store, FIRST, "DONE");
        UUID foreign = column(store, SECOND, "IN_REVIEW");
        UUID closed = column(store, SECOND, "TODO");
        late = task(store, FIRST, todo, "2026-12-11T00:00:00Z", ASSIGNEE);
        early = task(store, FIRST, todo, "2026-12-01T00:00:00Z", ASSIGNEE);
        other = task(store, SECOND, foreign, "2026-12-05T10:20:30.123456Z", ASSIGNEE);
        done = task(store, FIRST, finished, "2026-12-05T00:00:00Z", ASSIGNEE);
        archived = task(store, FIRST, todo, "2026-12-05T00:00:00Z", ASSIGNEE);
        jdbc.update("UPDATE tasks SET is_archived=true, archived_at=now() WHERE id=?", archived);
        onArchivedBoard = task(store, SECOND, closed, "2026-12-05T00:00:00Z", ASSIGNEE);
        jdbc.update("UPDATE boards SET is_archived=true WHERE id=(SELECT board_id FROM columns WHERE id=?)", closed);
        unassigned = task(store, FIRST, todo, "2026-12-05T00:00:00Z", null);
        task(store, FIRST, todo, "2026-11-30T23:59:59Z", ASSIGNEE);
        task(store, FIRST, todo, "2026-12-11T00:00:01Z", ASSIGNEE);
        task(store, FIRST, todo, null, ASSIGNEE);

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
    void aiGetsTheOpenAssignedTasksOfAllWorkspacesEarliestFirst() throws Exception {
        String body = as("ai", "due-tasks/" + FROM + "/" + TO + "/1001");
        JsonNode due = JSON.readTree(body);

        assertEquals(List.of(early.toString(), other.toString(), late.toString()), values(due, "taskId"));
        assertEquals(List.of(FIRST.toString(), SECOND.toString(), FIRST.toString()), values(due, "workspaceId"));
        assertEquals("2026-12-05T10:20:30.123456Z", due.get(1).path("dueDate").asText());
        assertEquals("IN_REVIEW", due.get(1).path("statusCategory").asText());
        assertEquals(ASSIGNEE.toString(), due.get(1).path("assigneeId").asText());
        // Nothing but what the rules need: no title, no board, no text.
        var fields = new ArrayList<String>();
        due.get(0).fieldNames().forEachRemaining(fields::add);
        assertEquals(Set.of("taskId", "workspaceId", "assigneeId", "dueDate", "statusCategory", "priority",
                "storyPoints", "blocked"), Set.copyOf(fields));
        assertFalse(body.contains("Secret title"));
    }

    @Test
    void aiLearnsThePriorityThePointsAndWhetherAnUnfinishedTaskBlocks() throws Exception {
        UUID board = jdbc.queryForObject(
                "SELECT c.board_id FROM tasks t JOIN columns c ON c.id=t.column_id WHERE t.id=?", UUID.class, early);
        jdbc.update("UPDATE tasks SET priority='URGENT', story_points=8 WHERE id=?", early);
        jdbc.update("INSERT INTO task_links (id, board_id, blocker_task_id, blocked_task_id, created_at)"
                + " VALUES (gen_random_uuid(), ?, ?, ?, now())", board, unassigned, early);
        // Neither a finished nor an archived task holds anybody up.
        for (UUID over : List.of(done, archived)) {
            jdbc.update("INSERT INTO task_links (id, board_id, blocker_task_id, blocked_task_id, created_at)"
                    + " VALUES (gen_random_uuid(), ?, ?, ?, now())", board, over, late);
        }
        try {
            JsonNode due = JSON.readTree(as("ai", "due-tasks/" + FROM + "/" + TO + "/10"));
            assertEquals("URGENT", due.get(0).path("priority").asText());
            assertEquals(8, due.get(0).path("storyPoints").asInt());
            assertEquals(List.of("true", "false", "false"), values(due, "blocked"));
            assertTrue(due.get(1).path("storyPoints").isNull());
        } finally {
            jdbc.update("DELETE FROM task_links");
        }
    }

    @Test
    void aPageIsCappedAndKeepsTheOrder() throws Exception {
        assertEquals(List.of(early.toString(), other.toString()),
                values(JSON.readTree(as("ai", "due-tasks/" + FROM + "/" + TO + "/2")), "taskId"));
        assertEquals("[]", as("ai", "due-tasks/" + (TO + 5000) + "/" + (TO + 6000) + "/5").strip());
    }

    @Test
    void notificationLearnsWhoOwesAnOpenTaskAndWhen() {
        assertEquals(ASSIGNEE + "/2026-12-05T10:20:30.123456Z", as("notification", "task-deadline/" + SECOND + "/" + other));
        for (UUID closed : List.of(done, archived, unassigned, UUID.randomUUID())) {
            assertEquals("", as("notification", "task-deadline/" + FIRST + "/" + closed));
        }
        assertEquals("", as("notification", "task-deadline/" + SECOND + "/" + onArchivedBoard));
        assertEquals("", as("notification", "task-deadline/" + FIRST + "/" + other), "foreign workspace");
    }

    @Test
    void theDigestLearnsWhichTasksAreStillOpenAndWhoMayHearOfThem() throws Exception {
        UUID watcher = UUID.randomUUID();
        jdbc.update("INSERT INTO task_watchers (task_id, user_id) VALUES (?, ?)", early, watcher);
        String ids = String.join(",", List.of(early, done, archived, other, unassigned).stream().map(UUID::toString).toList());

        JsonNode open = JSON.readTree(as("notification", "task-deadlines/" + FIRST + "/" + ids));

        assertEquals(Set.of(early.toString(), unassigned.toString()), Set.copyOf(values(open, "taskId")));
        JsonNode task = open.get(0).path("taskId").asText().equals(early.toString()) ? open.get(0) : open.get(1);
        assertEquals("2026-12-01T00:00:00Z", task.path("dueAt").asText());
        assertTrue(task.path("taskKey").asText().matches("T-[0-9]{3}"));
        assertEquals("Secret title", task.path("title").asText());
        assertEquals("[\"" + ASSIGNEE + "\"]", task.path("assigneeIds").toString());
        assertEquals("[\"" + watcher + "\"]", task.path("watcherIds").toString());
        assertEquals("[]", as("notification", "task-deadlines/" + SECOND + "/" + early).strip());
        assertThrows(IllegalStateException.class, () -> as("ai", "task-deadlines/" + FIRST + "/" + early));
    }

    @Test
    void nobodyElseMayAskAndArgumentsAreChecked() {
        String due = "due-tasks/" + FROM + "/" + TO + "/10";
        String deadline = "task-deadline/" + SECOND + "/" + other;
        for (String caller : List.of("gateway", "auth", "gitci", "board")) {
            assertThrows(IllegalStateException.class, () -> as(caller, due), caller);
            assertThrows(IllegalStateException.class, () -> as(caller, deadline), caller);
        }
        assertThrows(IllegalStateException.class, () -> as("notification", due));
        assertThrows(IllegalStateException.class, () -> as("ai", deadline));
        for (String malformed : List.of("due-tasks/" + FROM + "/" + TO, "due-tasks/" + TO + "/" + FROM + "/10",
                "due-tasks/" + FROM + "/" + TO + "/0", "due-tasks/" + FROM + "/" + TO + "/1002",
                "due-tasks/" + FROM + "/" + TO + "/-1", "due-tasks/x/" + TO + "/10",
                "due-tasks/" + FIRST + "/" + TO + "/10", due + "/" + FIRST)) {
            assertThrows(IllegalStateException.class, () -> as("ai", malformed), malformed);
        }
        assertThrows(IllegalStateException.class, () -> as("notification", "task-deadline/" + SECOND));
    }

    private static UUID column(BoardSplitJdbcStore store, UUID workspace, String category) throws Exception {
        UUID board = UUID.randomUUID();
        UUID column = UUID.randomUUID();
        store.createBoard(board, workspace, "Board");
        store.createColumn(column, board, "Column", 0, category);
        return column;
    }

    private static UUID task(BoardSplitJdbcStore store, UUID workspace, UUID column, String due, UUID assignee)
            throws Exception {
        UUID board = jdbc.queryForObject("SELECT board_id FROM columns WHERE id=?", UUID.class, column);
        UUID task = store.createTask(workspace, board, column, "Secret title", List.of(), new ArrayList<>()).resourceId();
        jdbc.update("UPDATE tasks SET due_date=?::timestamptz, assignee_id=? WHERE id=?", due, assignee, task);
        return task;
    }

    private static String as(String caller, String resource) {
        return new ScopedReads(caller, KEY, owner -> origin).get("board", resource);
    }

    private static List<String> values(JsonNode rows, String field) {
        var values = new ArrayList<String>();
        rows.forEach(row -> values.add(row.path(field).asText()));
        return values;
    }
}
