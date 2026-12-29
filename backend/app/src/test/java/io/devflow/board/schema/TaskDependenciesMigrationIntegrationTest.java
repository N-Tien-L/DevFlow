package io.devflow.board.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-066 schema migration tests: verifies additive task estimation columns, Fibonacci check
 * constraint, task_links edge invariants, cascade deletes, indexes, and audit action constraints
 * without hardcoding the migration number.
 */
@Testcontainers
class TaskDependenciesMigrationIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t066_schema")
            .withUsername("devflow")
            .withPassword("devflow_t066");

    @Test
    void upgradesExistingTasksWithDefaultsAndEnforcesEstimationAndDependencyConstraints() {
        String schema = newSchema();
        migrateTo(schema, MigrationVersion.fromVersion("29"));
        JdbcTemplate jdbc = jdbc(schema);

        UUID workspaceId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID boardId = insertBoard(jdbc, schema, workspaceId);
        UUID otherBoardId = insertBoard(jdbc, schema, workspaceId);
        UUID columnId = insertColumn(jdbc, schema, boardId);
        UUID otherColumnId = insertColumn(jdbc, schema, otherBoardId);
        UUID legacyTaskA = insertTask(jdbc, schema, columnId, "Legacy Task A", 0);
        UUID legacyTaskB = insertTask(jdbc, schema, columnId, "Legacy Task B", 1);
        UUID otherBoardTask = insertTask(jdbc, schema, otherColumnId, "Other Board Task", 0);

        Flyway latest = migration(schema, null);
        latest.migrate();
        latest.migrate();
        latest.validate();

        // Legacy rows automatically receive issue_type='TASK' and story_points=NULL.
        assertThat(jdbc.queryForMap(
                "SELECT issue_type, story_points FROM " + schema + ".tasks WHERE id = ?", legacyTaskA))
                .containsEntry("issue_type", "TASK")
                .containsEntry("story_points", null);

        // New raw SQL insert omitting issue_type and story_points gets the SQL default 'TASK' / NULL.
        UUID insertedTask = insertTask(jdbc, schema, columnId, "Fresh Task", 2);
        assertThat(jdbc.queryForMap(
                "SELECT issue_type, story_points FROM " + schema + ".tasks WHERE id = ?", insertedTask))
                .containsEntry("issue_type", "TASK")
                .containsEntry("story_points", null);

        // All allowed issue types and Fibonacci story point values are accepted.
        for (String issueType : List.of("TASK", "BUG", "FEATURE", "CHORE")) {
            jdbc.update("UPDATE " + schema + ".tasks SET issue_type = ? WHERE id = ?", issueType, legacyTaskA);
        }
        for (Integer points : List.of(1, 2, 3, 5, 8, 13, 21)) {
            jdbc.update("UPDATE " + schema + ".tasks SET story_points = ? WHERE id = ?", points, legacyTaskA);
        }
        jdbc.update("UPDATE " + schema + ".tasks SET story_points = NULL WHERE id = ?", legacyTaskA);

        // Disallowed issue_type and non-Fibonacci story_points fail check constraint (23514).
        assertSqlState("23514", () -> jdbc.update(
                "UPDATE " + schema + ".tasks SET issue_type = 'EPIC' WHERE id = ?", legacyTaskA));
        for (int badPoints : List.of(-1, 0, 4, 6, 34, 100)) {
            assertSqlState("23514", () -> jdbc.update(
                    "UPDATE " + schema + ".tasks SET story_points = ? WHERE id = ?", badPoints, legacyTaskA));
        }

        // task_links enforces uniqueness (23505) and no self-loop (23514).
        UUID linkId = jdbc.queryForObject(
                "INSERT INTO " + schema + ".task_links(board_id, blocker_task_id, blocked_task_id, created_by) "
                        + "VALUES (?, ?, ?, ?) RETURNING id",
                UUID.class, boardId, legacyTaskA, legacyTaskB, actorId);
        assertThat(linkId).isNotNull();

        assertSqlState("23505", () -> jdbc.update(
                "INSERT INTO " + schema + ".task_links(board_id, blocker_task_id, blocked_task_id, created_by) "
                        + "VALUES (?, ?, ?, ?)",
                boardId, legacyTaskA, legacyTaskB, actorId));

        assertSqlState("23514", () -> jdbc.update(
                "INSERT INTO " + schema + ".task_links(board_id, blocker_task_id, blocked_task_id, created_by) "
                        + "VALUES (?, ?, ?, ?)",
                boardId, legacyTaskA, legacyTaskA, actorId));

        // Expected lookup indexes exist on task_links.
        List<String> indexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = ? AND tablename = 'task_links'",
                String.class, schema);
        assertThat(indexes).contains("idx_task_links_board", "idx_task_links_blocked", "idx_task_links_blocker");

        // board_audit_events accepts LINK_CREATED and LINK_DELETED actions.
        jdbc.update("INSERT INTO " + schema + ".board_audit_events(actor_id, action, resource_type, resource_id, "
                + "workspace_id, correlation_id, changed_fields) VALUES (?, 'LINK_CREATED', 'TASK', ?, ?, ?, '[\"links\"]')",
                actorId, legacyTaskA, workspaceId, UUID.randomUUID());
        jdbc.update("INSERT INTO " + schema + ".board_audit_events(actor_id, action, resource_type, resource_id, "
                + "workspace_id, correlation_id, changed_fields) VALUES (?, 'LINK_DELETED', 'TASK', ?, ?, ?, '[\"links\"]')",
                actorId, legacyTaskA, workspaceId, UUID.randomUUID());

        // Deleting a referenced task cascades to its task_links rows.
        jdbc.update("DELETE FROM " + schema + ".tasks WHERE id = ?", legacyTaskB);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + schema + ".task_links WHERE id = ?", Long.class, linkId)).isZero();

        // Deleting a board cascades to its task_links rows.
        UUID otherBoardTask2 = insertTask(jdbc, schema, otherColumnId, "Other Board Task 2", 1);
        jdbc.update("INSERT INTO " + schema + ".task_links(board_id, blocker_task_id, blocked_task_id, created_by) "
                + "VALUES (?, ?, ?, ?)", otherBoardId, otherBoardTask, otherBoardTask2, actorId);
        jdbc.update("DELETE FROM " + schema + ".boards WHERE id = ?", otherBoardId);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + schema + ".task_links WHERE board_id = ?", Long.class, otherBoardId)).isZero();
    }

    private void migrateTo(String schema, MigrationVersion target) {
        migration(schema, target).migrate();
    }

    private Flyway migration(String schema, MigrationVersion target) {
        var configuration = Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .schemas(schema)
                .defaultSchema(schema);
        if (target != null) {
            configuration.target(target);
        }
        return configuration.load();
    }

    private JdbcTemplate jdbc(String schema) {
        String url = POSTGRES.getJdbcUrl() + (POSTGRES.getJdbcUrl().contains("?") ? "&" : "?")
                + "currentSchema=" + schema;
        return new JdbcTemplate(new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    private String newSchema() {
        return "task_links_mig_" + UUID.randomUUID().toString().replace("-", "");
    }

    private static UUID insertBoard(JdbcTemplate jdbc, String schema, UUID workspaceId) {
        return jdbc.queryForObject(
                "INSERT INTO " + schema + ".boards(workspace_id, name) VALUES (?, 'Sprint board') RETURNING id",
                UUID.class, workspaceId);
    }

    private static UUID insertColumn(JdbcTemplate jdbc, String schema, UUID boardId) {
        return jdbc.queryForObject(
                "INSERT INTO " + schema
                        + ".columns(board_id, name, position, status_category) VALUES (?, 'To Do', 0, 'TODO') RETURNING id",
                UUID.class, boardId);
    }

    private static UUID insertTask(JdbcTemplate jdbc, String schema, UUID columnId, String title, int position) {
        return jdbc.queryForObject(
                "INSERT INTO " + schema + ".tasks(column_id, title, position) VALUES (?, ?, ?) RETURNING id",
                UUID.class, columnId, title, position);
    }

    private static void assertSqlState(String expectedState, Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(error -> assertThat(findSqlState(error)).isEqualTo(expectedState));
    }

    private static String findSqlState(Throwable error) {
        Throwable cause = error;
        while (cause != null) {
            if (cause instanceof SQLException sqlException && sqlException.getSQLState() != null) {
                return sqlException.getSQLState();
            }
            cause = cause.getCause();
        }
        return null;
    }
}
