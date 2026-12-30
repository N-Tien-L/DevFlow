package io.devflow.split;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * One board whose planning facts both runtimes must read alike. The monolith reads them through JPA and the Board
 * service through SQL, so each test compares its own answer with {@link #EXPECTED}.
 */
public final class TaskPlanningFixture {
    /** Title, key, points, due time, completion time, sprint name, status, start and end. */
    public static final List<String> EXPECTED = List.of(
            line("Open", "T-001", 5, "2026-12-29T23:14:00Z", null, "Sprint 5", "ACTIVE", "2026-12-21", "2027-01-03"),
            line("Bare", "T-002", null, null, null, null, null, null, null),
            line("Undated sprint", "T-003", 8, null, null, "Sprint 6", "PLANNED", null, null),
            line("Reopened", "T-004", null, null, null, null, null, null, null),
            line("Finished twice", "T-005", 3, null, "2026-12-28T17:30:00Z", "Sprint 5", "ACTIVE", "2026-12-21",
                    "2027-01-03"),
            line("Done without history", "T-006", null, null, null, null, null, null, null));

    private final JdbcTemplate jdbc;
    private final UUID board = UUID.randomUUID();
    private final UUID todo = UUID.randomUUID();
    private final UUID done = UUID.randomUUID();
    private int position;

    public TaskPlanningFixture(JdbcTemplate jdbc, UUID workspace) {
        this.jdbc = jdbc;
        jdbc.update("INSERT INTO boards (id, workspace_id, name) VALUES (?,?,'Planning')", board, workspace);
        jdbc.update("INSERT INTO columns (id, board_id, name, position, status_category) VALUES (?,?,'To do',0,'TODO'), "
                + "(?,?,'Done',1,'DONE')", todo, board, done, board);
        UUID active = sprint("Sprint 5", "ACTIVE", LocalDate.of(2026, 12, 21), LocalDate.of(2027, 1, 3));
        UUID planned = sprint("Sprint 6", "PLANNED", null, null);
        task(todo, "Open", active, 5, Instant.parse("2026-12-29T23:14:00Z"));
        openTask("Bare");
        task(todo, "Undated sprint", planned, 8, null);
        UUID reopened = openTask("Reopened");
        moved(reopened, "TODO", "DONE", "2026-12-20T09:00:00Z");
        moved(reopened, "DONE", "TODO", "2026-12-21T09:00:00Z");
        UUID twice = task(done, "Finished twice", active, 3, null);
        moved(twice, "TODO", "DONE", "2026-12-20T09:00:00Z");
        moved(twice, "DONE", "IN_PROGRESS", "2026-12-21T09:00:00Z");
        moved(twice, "IN_PROGRESS", "DONE", "2026-12-28T17:30:00Z");
        task(done, "Done without history", null, null, null);
    }

    /** Adds a finished task of a sprint of its own, the most expensive kind to read. */
    public void addFinishedTask(int number) {
        UUID task = task(done, "Extra " + number, sprint("Extra " + number, "PLANNED", null, null), 1, null);
        moved(task, "TODO", "DONE", "2026-12-28T09:00:00Z");
    }

    public static String line(String title, String key, Integer points, String dueAt, String completedAt,
            String sprint, String status, String start, String end) {
        return String.join("|", title, key, String.valueOf(points), String.valueOf(dueAt),
                String.valueOf(completedAt), String.valueOf(sprint), String.valueOf(status), String.valueOf(start),
                String.valueOf(end));
    }

    private UUID openTask(String title) {
        return task(todo, title, null, null, null);
    }

    private UUID task(UUID column, String title, UUID sprint, Integer points, Instant dueAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO tasks (id, column_id, title, position, sprint_id, story_points, due_date) "
                + "VALUES (?,?,?,?,?,?,?::timestamptz)", id, column, title, position++, sprint, points,
                dueAt == null ? null : dueAt.toString());
        return id;
    }

    private UUID sprint(String name, String status, LocalDate start, LocalDate end) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO sprints (id, board_id, name, status, start_date, end_date) VALUES (?,?,?,?,?,?)",
                id, board, name, status, start, end);
        return id;
    }

    private void moved(UUID task, String from, String to, String at) {
        jdbc.update("INSERT INTO task_status_transitions (board_id, task_id, from_category, to_category, occurred_at) "
                + "VALUES (?,?,?,?,?::timestamptz)", board, task, from, to, at);
    }
}
