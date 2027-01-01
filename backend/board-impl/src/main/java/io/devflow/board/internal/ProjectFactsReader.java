package io.devflow.board.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.api.ProjectFacts;
import io.devflow.board.api.TaskChecklistItem;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Reads {@link ProjectFacts} with a handful of set queries. The monolith and the split Board service share it. */
@Component
public class ProjectFactsReader {
    /** A longer project is reported as incomplete through {@link ProjectFacts#totalTasks()}, never cut silently. */
    public static final int MAX_TASKS = 2_000;
    private static final int TIMEOUT_SECONDS = 2;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {
    };
    private static final String LIVE = """
             FROM tasks t JOIN columns c ON c.id=t.column_id JOIN boards b ON b.id=c.board_id
            """;
    private static final String IN_WORKSPACE = " WHERE b.workspace_id=? AND NOT b.is_archived AND NOT t.is_archived ";

    private final JdbcTemplate jdbc;

    public ProjectFactsReader(JdbcTemplate jdbc) {
        this.jdbc = new JdbcTemplate(jdbc.getDataSource());
        this.jdbc.setQueryTimeout(TIMEOUT_SECONDS);
    }

    public ProjectFacts read(UUID workspaceId) {
        var total = new int[1];
        Map<UUID, List<UUID>> assignees = grouped("SELECT t.id, a.user_id AS value" + LIVE
                + " JOIN task_assignees a ON a.task_id=t.id" + IN_WORKSPACE + "ORDER BY a.position, a.user_id",
                workspaceId, row -> row.getObject("value", UUID.class));
        Map<UUID, List<String>> labels = grouped("SELECT t.id, g.name AS value" + LIVE
                + " JOIN task_tag_mappings m ON m.task_id=t.id JOIN task_tags g ON g.id=m.tag_id" + IN_WORKSPACE
                + "ORDER BY lower(g.name), g.id", workspaceId, row -> row.getString("value"));
        Map<UUID, List<ProjectFacts.Blocker>> blockers = grouped("SELECT t.id, k.id AS blocker, k.task_number" + LIVE
                + " JOIN task_links l ON l.blocked_task_id=t.id JOIN tasks k ON k.id=l.blocker_task_id"
                + " JOIN columns kc ON kc.id=k.column_id" + IN_WORKSPACE
                + "AND NOT k.is_archived AND kc.status_category <> 'DONE' ORDER BY k.task_number, k.id", workspaceId,
                row -> new ProjectFacts.Blocker(row.getObject("blocker", UUID.class), key(row)));

        List<ProjectFacts.Task> tasks = jdbc.query("""
                SELECT count(*) OVER () AS total, t.id, t.task_number, t.title, b.id AS board_id, c.status_category,
                       t.assignee_id, t.due_date, t.priority, t.story_points, t.sprint_id,
                       CASE WHEN c.status_category='DONE' THEN (SELECT max(h.occurred_at) FROM task_status_transitions h
                            WHERE h.task_id=t.id AND h.to_category='DONE') END AS completed_at
                """ + LIVE + IN_WORKSPACE + "ORDER BY b.created_at, b.id, c.position, c.id, t.position, t.id LIMIT ?",
                (row, index) -> {
                    total[0] = row.getInt("total");
                    UUID id = row.getObject("id", UUID.class);
                    UUID first = row.getObject("assignee_id", UUID.class);
                    return new ProjectFacts.Task(id, key(row), row.getString("title"),
                            row.getObject("board_id", UUID.class), row.getString("status_category"),
                            assignees.getOrDefault(id, first == null ? List.of() : List.of(first)),
                            instant(row, "due_date"), row.getString("priority"),
                            row.getObject("story_points", Integer.class), row.getObject("sprint_id", UUID.class),
                            instant(row, "completed_at"), labels.getOrDefault(id, List.of()),
                            blockers.getOrDefault(id, List.of()));
                }, workspaceId, MAX_TASKS);
        return new ProjectFacts(total[0], boards(workspaceId), sprints(workspaceId), tasks, changes(workspaceId));
    }

    private List<ProjectFacts.Board> boards(UUID workspaceId) {
        return jdbc.query("SELECT id, name FROM boards WHERE workspace_id=? AND NOT is_archived ORDER BY created_at, id",
                (row, index) -> new ProjectFacts.Board(row.getObject("id", UUID.class), row.getString("name")),
                workspaceId);
    }

    private List<ProjectFacts.Sprint> sprints(UUID workspaceId) {
        return jdbc.query("""
                SELECT s.id, s.board_id, s.name, s.status, s.start_date, s.end_date
                FROM sprints s JOIN boards b ON b.id=s.board_id
                WHERE b.workspace_id=? AND NOT b.is_archived ORDER BY s.start_date NULLS LAST, s.created_at, s.id
                """, (row, index) -> new ProjectFacts.Sprint(row.getObject("id", UUID.class),
                row.getObject("board_id", UUID.class), row.getString("name"), row.getString("status"),
                row.getObject("start_date", LocalDate.class), row.getObject("end_date", LocalDate.class)), workspaceId);
    }

    /** Titles in display order, at most 100. */
    public List<String> checklist(UUID workspaceId, UUID taskId) {
        return jdbc.queryForList("""
                SELECT i.title FROM task_checklist_items i
                JOIN tasks t ON t.id=i.task_id JOIN columns c ON c.id=t.column_id JOIN boards b ON b.id=c.board_id
                WHERE b.workspace_id=? AND t.id=? ORDER BY i.position, i.id LIMIT 100
                """, String.class, workspaceId, taskId);
    }

    /** Titles and ticked state in display order, at most 100. */
    public List<TaskChecklistItem> checklistItems(UUID workspaceId, UUID taskId) {
        return jdbc.query("""
                SELECT i.title, i.is_completed FROM task_checklist_items i
                JOIN tasks t ON t.id=i.task_id JOIN columns c ON c.id=t.column_id JOIN boards b ON b.id=c.board_id
                WHERE b.workspace_id=? AND t.id=? ORDER BY i.position, i.id LIMIT 100
                """, (row, index) -> new TaskChecklistItem(row.getString("title"), row.getBoolean("is_completed")),
                workspaceId, taskId);
    }

    /**
     * Only changes of tasks that still exist, because every entry leads to its task, and only those that an answer can
     * show, so that edits of comments or labels do not push them out.
     */
    private List<ProjectFacts.Change> changes(UUID workspaceId) {
        Instant since = Instant.now().minus(ProjectFacts.CHANGE_DAYS, ChronoUnit.DAYS);
        return jdbc.query("""
                SELECT e.id, e.resource_id, e.action, e.changed_fields, e.created_at,
                       f.status_category AS from_status, d.status_category AS to_status
                FROM board_audit_events e
                JOIN tasks t ON t.id=e.resource_id JOIN columns c ON c.id=t.column_id JOIN boards b ON b.id=c.board_id
                LEFT JOIN columns f ON f.id=e.source_column_id LEFT JOIN columns d ON d.id=e.destination_column_id
                WHERE e.workspace_id=? AND b.workspace_id=e.workspace_id AND e.resource_type='TASK'
                  AND (e.action IN ('CREATE', 'LINK_CREATED')
                       OR e.action = 'MOVE' AND f.status_category IS DISTINCT FROM d.status_category
                       OR e.action = 'UPDATE' AND e.changed_fields LIKE '%"dueDate"%') AND e.created_at >= ?
                  AND NOT b.is_archived AND NOT t.is_archived
                ORDER BY e.created_at DESC, e.id DESC LIMIT ?
                """, (row, index) -> new ProjectFacts.Change(row.getObject("id", UUID.class),
                row.getObject("resource_id", UUID.class), row.getString("action"), row.getString("from_status"),
                row.getString("to_status"), fields(row.getString("changed_fields")), instant(row, "created_at")),
                workspaceId, Timestamp.from(since), ProjectFacts.MAX_CHANGES);
    }

    private <T> Map<UUID, List<T>> grouped(String sql, UUID workspaceId, Value<T> value) {
        var groups = new HashMap<UUID, List<T>>();
        jdbc.query(sql, row -> {
            groups.computeIfAbsent(row.getObject("id", UUID.class), id -> new ArrayList<>()).add(value.of(row));
        }, workspaceId);
        return groups;
    }

    private static String key(ResultSet row) throws SQLException {
        long number = row.getLong("task_number");
        return row.wasNull() ? null : "T-%03d".formatted(number);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        Timestamp value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static List<String> fields(String json) {
        try {
            return json == null || json.isBlank() ? List.of() : JSON.readValue(json, STRINGS);
        } catch (JsonProcessingException old) {
            return List.of();
        }
    }

    private interface Value<T> {
        T of(ResultSet row) throws SQLException;
    }
}
