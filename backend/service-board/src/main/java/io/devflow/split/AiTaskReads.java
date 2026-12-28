package io.devflow.split;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The private task reads of the AI features. Each one names a single workspace, so a foreign task answers like a
 * missing one, and each one is capped in rows and characters. User IDs only: names and addresses belong to Auth.
 */
final class AiTaskReads {
    private static final ObjectMapper JSON = new ObjectMapper();
    /** A project answer counts every task, so a longer list is reported as incomplete and never silently cut. */
    static final int MAX_TASKS = 2_000;
    static final int MAX_COMMENTS = 200;
    /** Board accepts no longer texts. AI removes markup before it cuts, so a text cut here could hide its real end. */
    static final int MAX_DESCRIPTION_CHARS = 10_000;
    static final int MAX_COMMENT_CHARS = 5_000;

    /** The caller gives up after the same time. */
    static final int DUE_TIMEOUT_SECONDS = 5;

    private static final String TASK = """
            FROM tasks t JOIN columns c ON c.id=t.column_id JOIN boards b ON b.id=c.board_id
            """;
    private static final String FIELDS = """
            t.id, t.title, c.status_category, to_char(t.due_date AT TIME ZONE 'UTC', 'YYYY-MM-DD') AS due_date,
            coalesce((SELECT string_agg(a.user_id::text, ',' ORDER BY a.position, a.user_id)
                      FROM task_assignees a WHERE a.task_id=t.id), t.assignee_id::text) AS assignees, t.priority,
            EXISTS (SELECT 1 FROM task_links l JOIN tasks bt ON bt.id=l.blocker_task_id
                    JOIN columns bc ON bc.id=bt.column_id
                    WHERE l.blocked_task_id=t.id AND NOT bt.is_archived AND bc.status_category <> 'DONE') AS blocked
            """;

    private AiTaskReads() {}

    /**
     * The monolith's candidates for the deadline-risk scan, from all workspaces and the earliest first. A timer has no
     * user and no workspace, so the answer holds nothing that a person wrote.
     */
    static String due(JdbcTemplate jdbc, Instant from, Instant to, int limit) {
        var bounded = new JdbcTemplate(jdbc.getDataSource());
        bounded.setQueryTimeout(DUE_TIMEOUT_SECONDS);
        return json(bounded.query("""
                SELECT t.id, b.workspace_id, t.assignee_id, t.due_date, c.status_category
                """ + TASK + """
                 WHERE t.due_date >= ? AND t.due_date <= ? AND t.assignee_id IS NOT NULL
                   AND c.status_category <> 'DONE' AND NOT b.is_archived AND NOT t.is_archived
                 ORDER BY t.due_date, t.id LIMIT ?
                """, (row, index) -> {
                    var task = new LinkedHashMap<String, Object>();
                    task.put("taskId", row.getString("id"));
                    task.put("workspaceId", row.getString("workspace_id"));
                    task.put("assigneeId", row.getString("assignee_id"));
                    task.put("dueDate", row.getTimestamp("due_date").toInstant().toString());
                    task.put("statusCategory", row.getString("status_category"));
                    return task;
                }, Timestamp.from(from), Timestamp.from(to), limit));
    }

    /**
     * The only read about one task that does not name a workspace, because a task route carries none. It answers with
     * the workspace, the board and whether the task is active, and with nothing about the task itself.
     */
    static String home(JdbcTemplate jdbc, UUID task) {
        return jdbc.queryForList("""
                SELECT b.workspace_id::text || ':' || b.id::text || ':' ||
                       (NOT b.is_archived AND NOT t.is_archived)::text
                """ + TASK + " WHERE t.id=?", String.class, task).stream().findFirst().orElse("");
    }

    static String task(JdbcTemplate jdbc, UUID workspace, UUID task) {
        return json(jdbc.query("SELECT " + FIELDS + TASK + " WHERE b.workspace_id=? AND t.id=?",
                (row, index) -> fields(row), workspace, task).stream().findFirst().orElse(null));
    }

    static String tasks(JdbcTemplate jdbc, UUID workspace) {
        var total = new int[1];
        List<Map<String, Object>> tasks = jdbc.query("SELECT count(*) OVER () AS total, " + FIELDS + TASK + """
                 WHERE b.workspace_id=? AND NOT b.is_archived AND NOT t.is_archived
                 ORDER BY b.created_at, b.id, c.position, c.id, t.position, t.id LIMIT ?
                """, (row, index) -> {
                    total[0] = row.getInt("total");
                    return fields(row);
                }, workspace, MAX_TASKS);
        var list = new LinkedHashMap<String, Object>();
        list.put("total", total[0]);
        list.put("tasks", tasks);
        return json(list);
    }

    /** Newest comments first. An archived task answers without its comments, as the monolith does. */
    static String thread(JdbcTemplate jdbc, UUID workspace, UUID task) {
        var found = jdbc.query("""
                SELECT b.id AS board_id, t.title, left(t.description, ?) AS description, c.status_category,
                       NOT b.is_archived AND NOT t.is_archived AS active
                """ + TASK + " WHERE b.workspace_id=? AND t.id=?", (row, index) -> {
                    var thread = new LinkedHashMap<String, Object>();
                    thread.put("boardId", row.getString("board_id"));
                    thread.put("title", row.getString("title"));
                    thread.put("description", row.getString("description"));
                    thread.put("status", row.getString("status_category"));
                    thread.put("active", row.getBoolean("active"));
                    return thread;
                }, MAX_DESCRIPTION_CHARS, workspace, task).stream().findFirst().orElse(null);
        if (found == null) return json(null);
        var total = new int[1];
        List<Map<String, Object>> comments = !(Boolean) found.get("active") ? List.of() : jdbc.query("""
                SELECT count(*) OVER () AS total, id, author_id, left(content, ?) AS content, created_at
                FROM task_comments WHERE task_id=? ORDER BY created_at DESC, id DESC LIMIT ?
                """, (row, index) -> {
                    total[0] = row.getInt("total");
                    var comment = new LinkedHashMap<String, Object>();
                    comment.put("id", row.getString("id"));
                    comment.put("authorId", row.getString("author_id"));
                    comment.put("content", row.getString("content"));
                    comment.put("createdAt", row.getObject("created_at", OffsetDateTime.class).toInstant().toString());
                    return comment;
                }, MAX_COMMENT_CHARS, task, MAX_COMMENTS);
        found.put("total", total[0]);
        found.put("comments", comments);
        return json(found);
    }

    private static Map<String, Object> fields(ResultSet row) throws SQLException {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("id", row.getString("id"));
        fields.put("title", row.getString("title"));
        fields.put("status", row.getString("status_category"));
        fields.put("dueDate", row.getString("due_date"));
        String assignees = row.getString("assignees");
        fields.put("assigneeIds", assignees == null ? List.of() : List.of(assignees.split(",")));
        fields.put("priority", row.getString("priority"));
        fields.put("blocked", row.getBoolean("blocked"));
        return fields;
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
