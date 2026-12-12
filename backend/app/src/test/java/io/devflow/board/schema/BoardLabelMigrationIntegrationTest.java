package io.devflow.board.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-053: V26 upgrades an existing label catalog in place and enforces the board label invariants.
 * A malformed legacy row aborts the migration before any DDL is applied.
 */
@Testcontainers
class BoardLabelMigrationIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow")
            .withUsername("devflow")
            .withPassword("devflow");

    @Test
    void upgradesExistingRowsAndEnforcesCaseInsensitiveBoardUniqueness() {
        String schema = newSchema();
        migrateTo(schema, MigrationVersion.fromVersion("24"));
        JdbcTemplate jdbc = jdbc();
        UUID boardId = insertBoard(jdbc, schema, UUID.randomUUID());
        UUID otherBoardId = insertBoard(jdbc, schema, UUID.randomUUID());
        UUID columnId = insertColumn(jdbc, schema, boardId);
        UUID taskId = insertTask(jdbc, schema, columnId);
        UUID labelId = insertLabel(jdbc, schema, boardId, "Backend", "#123456");
        insertLabel(jdbc, schema, boardId, "Frontend", "#ABCDEF");
        UUID otherLabelId = insertLabel(jdbc, schema, otherBoardId, "Backend", "#000000");
        jdbc.update("INSERT INTO " + schema + ".task_tag_mappings(task_id, tag_id) VALUES (?, ?)", taskId, labelId);

        Flyway flyway = migration(schema, null);
        flyway.migrate();
        flyway.migrate();

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema
                + ".flyway_schema_history WHERE version = '26' AND success", Long.class)).isEqualTo(1);
        assertSqlState("23505", () -> insertLabel(jdbc, schema, boardId, "backend", "#111111"));
        assertSqlState("23514", () -> jdbc.update("INSERT INTO " + schema
                + ".task_tags(board_id, name, color) VALUES (?, ' padded ', '#111111')", boardId));
        assertSqlState("23514", () -> jdbc.update("INSERT INTO " + schema
                + ".task_tags(board_id, name, color) VALUES (?, '   ', '#111111')", boardId));
        assertSqlState("23514", () -> jdbc.update("INSERT INTO " + schema
                + ".task_tags(board_id, name, color) VALUES (?, 'Malformed', 'blue')", boardId));

        // The same normalized name stays valid on an independent board.
        assertThat(otherLabelId).isNotNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema
                + ".task_tags WHERE board_id = ? AND lower(name) = 'backend'", Long.class, otherBoardId))
                .isEqualTo(1);

        // Breaking a label removes its assignments without touching the task.
        jdbc.update("DELETE FROM " + schema + ".task_tags WHERE id = ?", labelId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + ".task_tag_mappings WHERE task_id = ?",
                Long.class, taskId)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + ".tasks WHERE id = ?",
                Long.class, taskId)).isEqualTo(1);

        // Deleting the board cascades to its labels.
        jdbc.update("DELETE FROM " + schema + ".boards WHERE id = ?", otherBoardId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + ".task_tags WHERE board_id = ?",
                Long.class, otherBoardId)).isZero();
    }

    @Test
    void preflightRejectsDuplicateNormalizedNamesWithoutApplyingV26() {
        String schema = newSchema();
        migrateTo(schema, MigrationVersion.fromVersion("24"));
        JdbcTemplate jdbc = jdbc();
        UUID boardId = insertBoard(jdbc, schema, UUID.randomUUID());
        insertLabel(jdbc, schema, boardId, "Bug", "#123456");
        insertLabel(jdbc, schema, boardId, "bug", "#123456");

        FlywayException failure = org.assertj.core.api.Assertions.catchThrowableOfType(
                migration(schema, null)::migrate, FlywayException.class);

        assertThat(failure).isNotNull();
        assertThat(rootMessage(failure)).contains("T-053 preflight failed").contains("duplicated");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema
                + ".flyway_schema_history WHERE version = '26'", Long.class)).isZero();
    }

    @Test
    void preflightRejectsMalformedLegacyColorsWithoutApplyingV26() {
        String schema = newSchema();
        migrateTo(schema, MigrationVersion.fromVersion("24"));
        JdbcTemplate jdbc = jdbc();
        UUID boardId = insertBoard(jdbc, schema, UUID.randomUUID());
        insertLabel(jdbc, schema, boardId, "Legacy", "blue");

        FlywayException failure = org.assertj.core.api.Assertions.catchThrowableOfType(
                migration(schema, null)::migrate, FlywayException.class);

        assertThat(failure).isNotNull();
        assertThat(rootMessage(failure)).contains("T-053 preflight failed").contains("hex");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema
                + ".flyway_schema_history WHERE version = '26'", Long.class)).isZero();
    }

    @Test
    void preflightRejectsBoardsAboveTheFiftyLabelCapWithoutApplyingV26() {
        String schema = newSchema();
        migrateTo(schema, MigrationVersion.fromVersion("24"));
        JdbcTemplate jdbc = jdbc();
        UUID boardId = insertBoard(jdbc, schema, UUID.randomUUID());
        for (int index = 0; index < 51; index++) {
            insertLabel(jdbc, schema, boardId, "Cap " + index, "#123456");
        }

        FlywayException failure = org.assertj.core.api.Assertions.catchThrowableOfType(
                migration(schema, null)::migrate, FlywayException.class);

        assertThat(failure).isNotNull();
        assertThat(rootMessage(failure)).contains("T-053 preflight failed").contains("more than 50 labels");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema
                + ".flyway_schema_history WHERE version = '26'", Long.class)).isZero();
    }

    @Test
    void preflightRejectsTasksAboveTheTenLabelCapWithoutApplyingV26() {
        String schema = newSchema();
        migrateTo(schema, MigrationVersion.fromVersion("24"));
        JdbcTemplate jdbc = jdbc();
        UUID boardId = insertBoard(jdbc, schema, UUID.randomUUID());
        UUID columnId = insertColumn(jdbc, schema, boardId);
        UUID taskId = insertTask(jdbc, schema, columnId);
        for (int index = 0; index < 11; index++) {
            UUID labelId = insertLabel(jdbc, schema, boardId, "Task cap " + index, "#123456");
            jdbc.update("INSERT INTO " + schema + ".task_tag_mappings(task_id, tag_id) VALUES (?, ?)",
                    taskId, labelId);
        }

        FlywayException failure = org.assertj.core.api.Assertions.catchThrowableOfType(
                migration(schema, null)::migrate, FlywayException.class);

        assertThat(failure).isNotNull();
        assertThat(rootMessage(failure)).contains("T-053 preflight failed").contains("more than 10 labels");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema
                + ".flyway_schema_history WHERE version = '26'", Long.class)).isZero();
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

    private JdbcTemplate jdbc() {
        // Unqualified references inside V15 trigger functions resolve through currentSchema.
        String url = POSTGRES.getJdbcUrl() + (POSTGRES.getJdbcUrl().contains("?") ? "&" : "?")
                + "currentSchema=" + currentSchema;
        return new JdbcTemplate(new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    private String currentSchema;

    private String newSchema() {
        currentSchema = "board_label_test_" + UUID.randomUUID().toString().replace("-", "");
        return currentSchema;
    }

    private static UUID insertBoard(JdbcTemplate jdbc, String schema, UUID workspaceId) {
        return jdbc.queryForObject("INSERT INTO " + schema
                + ".boards(workspace_id, name) VALUES (?, 'Label board') RETURNING id", UUID.class, workspaceId);
    }

    private static UUID insertColumn(JdbcTemplate jdbc, String schema, UUID boardId) {
        return jdbc.queryForObject("INSERT INTO " + schema
                + ".columns(board_id, name, position, status_category) VALUES (?, 'To Do', 0, 'TODO') RETURNING id",
                UUID.class, boardId);
    }

    private static UUID insertTask(JdbcTemplate jdbc, String schema, UUID columnId) {
        return jdbc.queryForObject("INSERT INTO " + schema
                + ".tasks(column_id, title, position) VALUES (?, 'Task', 0) RETURNING id", UUID.class, columnId);
    }

    private static UUID insertLabel(JdbcTemplate jdbc, String schema, UUID boardId, String name, String color) {
        return jdbc.queryForObject("INSERT INTO " + schema
                + ".task_tags(board_id, name, color) VALUES (?, ?, ?) RETURNING id", UUID.class, boardId, name, color);
    }

    private void assertSqlState(String expectedState, Runnable action) {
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

    private static String rootMessage(Throwable error) {
        StringBuilder message = new StringBuilder();
        Throwable cause = error;
        while (cause != null) {
            if (cause.getMessage() != null) {
                message.append(cause.getMessage()).append('\n');
            }
            cause = cause.getCause();
        }
        return message.toString();
    }
}