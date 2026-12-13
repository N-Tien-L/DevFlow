package io.devflow.board.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-074 PostgreSQL 17 migration and schema tests verifying {@code tasks.start_date} range check,
 * {@code columns.wip_limit} bounds, partial schedule index, Hibernate schema validation parity,
 * and existing-row compatibility without hardcoding the migration number.
 */
@Testcontainers
@SpringBootTest(properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "spring.ai.model.image=none",
        "spring.ai.model.moderation=none",
        "spring.ai.model.audio.speech=none",
        "spring.ai.model.audio.transcription=none"
})
class BoardScheduleAndWipMigrationIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t074_schema")
            .withUsername("devflow")
            .withPassword("devflow_t074");

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    @Test
    void upgradesLegacyRowsAndEnforcesScheduleRangeWipBoundsAndScheduleIndex() {
        String schema = "t074_mig_" + UUID.randomUUID().toString().replace("-", "");
        migration(schema, MigrationVersion.fromVersion("34")).migrate();
        JdbcTemplate jdbc = jdbc(schema);

        UUID workspaceId = UUID.randomUUID();
        UUID boardId = insertBoard(jdbc, schema, workspaceId, "Legacy Board");
        UUID todoCol = insertColumn(jdbc, schema, boardId, "To Do", 0, "TODO");
        UUID progCol = insertColumn(jdbc, schema, boardId, "In Progress", 1, "IN_PROGRESS");

        Instant existingDue = Instant.parse("2026-12-20T12:00:00Z");
        UUID legacyDatedTask = insertTask(jdbc, schema, todoCol, "Legacy Dated", 0, existingDue);
        UUID legacyUndatedTask = insertTask(jdbc, schema, progCol, "Legacy Undated", 0, null);

        Flyway latest = migration(schema, null);
        latest.migrate();
        latest.migrate();
        latest.validate();

        // Legacy rows preserve existing values and receive NULL for additive columns.
        assertThat(jdbc.queryForObject(
                "SELECT start_date FROM " + schema + ".tasks WHERE id = ?", Timestamp.class, legacyDatedTask))
                .isNull();
        assertThat(jdbc.queryForObject(
                "SELECT due_date FROM " + schema + ".tasks WHERE id = ?", Timestamp.class, legacyDatedTask)
                .toInstant())
                .isEqualTo(existingDue);
        assertThat(jdbc.queryForObject(
                "SELECT start_date FROM " + schema + ".tasks WHERE id = ?", Timestamp.class, legacyUndatedTask))
                .isNull();
        assertThat(jdbc.queryForObject(
                "SELECT wip_limit FROM " + schema + ".columns WHERE id = ?", Integer.class, todoCol))
                .isNull();

        // Schedule date check constraint accepts start <= due, start == due, single-date, and NULLs.
        Instant start = Instant.parse("2026-12-10T09:00:00Z");
        jdbc.update("UPDATE " + schema + ".tasks SET start_date = ? WHERE id = ?",
                Timestamp.from(start), legacyDatedTask);
        assertThat(jdbc.queryForObject(
                "SELECT start_date FROM " + schema + ".tasks WHERE id = ?", Timestamp.class, legacyDatedTask)
                .toInstant())
                .isEqualTo(start);

        // Equal start and due is allowed.
        jdbc.update("UPDATE " + schema + ".tasks SET start_date = ?, due_date = ? WHERE id = ?",
                Timestamp.from(existingDue), Timestamp.from(existingDue), legacyDatedTask);

        // Start-only (due_date NULL) is allowed.
        jdbc.update("UPDATE " + schema + ".tasks SET start_date = ? WHERE id = ?",
                Timestamp.from(start), legacyUndatedTask);

        // Inverted range (start_date > due_date) is rejected on UPDATE and INSERT (SQLSTATE 23514).
        Instant afterDue = Instant.parse("2026-12-21T00:00:00Z");
        assertSqlState("23514", () -> jdbc.update(
                "UPDATE " + schema + ".tasks SET start_date = ? WHERE id = ?",
                Timestamp.from(afterDue), legacyDatedTask));
        assertSqlState("23514", () -> jdbc.update(
                "INSERT INTO " + schema
                        + ".tasks(column_id, title, position, start_date, due_date) VALUES (?, 'Bad Range', 1, ?, ?)",
                todoCol, Timestamp.from(afterDue), Timestamp.from(existingDue)));

        // Column WIP limit accepts 1, 500, and NULL.
        jdbc.update("UPDATE " + schema + ".columns SET wip_limit = 1 WHERE id = ?", todoCol);
        assertThat(jdbc.queryForObject(
                "SELECT wip_limit FROM " + schema + ".columns WHERE id = ?", Integer.class, todoCol))
                .isEqualTo(1);
        jdbc.update("UPDATE " + schema + ".columns SET wip_limit = 500 WHERE id = ?", todoCol);
        assertThat(jdbc.queryForObject(
                "SELECT wip_limit FROM " + schema + ".columns WHERE id = ?", Integer.class, todoCol))
                .isEqualTo(500);
        jdbc.update("UPDATE " + schema + ".columns SET wip_limit = NULL WHERE id = ?", todoCol);
        assertThat(jdbc.queryForObject(
                "SELECT wip_limit FROM " + schema + ".columns WHERE id = ?", Integer.class, todoCol))
                .isNull();

        // Column WIP limit rejects 0, -1, and 501 on UPDATE and INSERT (SQLSTATE 23514).
        for (int invalid : new int[]{0, -1, 501}) {
            assertSqlState("23514", () -> jdbc.update(
                    "UPDATE " + schema + ".columns SET wip_limit = ? WHERE id = ?", invalid, progCol));
            assertSqlState("23514", () -> jdbc.update(
                    "INSERT INTO " + schema
                            + ".columns(board_id, name, position, status_category, wip_limit) VALUES (?, 'Invalid', 5, 'TODO', ?)",
                    boardId, invalid));
        }

        // Partial schedule index exists on tasks with is_archived predicate.
        List<String> taskIndexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = ? AND tablename = 'tasks'",
                String.class, schema);
        assertThat(taskIndexes).contains("idx_tasks_schedule_dates");

        String indexDef = jdbc.queryForObject(
                "SELECT indexdef FROM pg_indexes WHERE schemaname = ? AND tablename = 'tasks' AND indexname = 'idx_tasks_schedule_dates'",
                String.class, schema);
        assertThat(indexDef)
                .contains("column_id", "start_date", "due_date")
                .containsIgnoringCase("is_archived");
    }

    private Flyway migration(String schema, MigrationVersion target) {
        var config = Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .schemas(schema)
                .defaultSchema(schema);
        if (target != null) {
            config.target(target);
        }
        return config.load();
    }

    private JdbcTemplate jdbc(String schema) {
        String url = POSTGRES.getJdbcUrl() + (POSTGRES.getJdbcUrl().contains("?") ? "&" : "?")
                + "currentSchema=" + schema;
        return new JdbcTemplate(new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    private static UUID insertBoard(JdbcTemplate jdbc, String schema, UUID workspaceId, String name) {
        return jdbc.queryForObject(
                "INSERT INTO " + schema + ".boards(workspace_id, name) VALUES (?, ?) RETURNING id",
                UUID.class, workspaceId, name);
    }

    private static UUID insertColumn(
            JdbcTemplate jdbc, String schema, UUID boardId, String name, int pos, String category) {
        return jdbc.queryForObject(
                "INSERT INTO " + schema
                        + ".columns(board_id, name, position, status_category) VALUES (?, ?, ?, ?) RETURNING id",
                UUID.class, boardId, name, pos, category);
    }

    private static UUID insertTask(
            JdbcTemplate jdbc, String schema, UUID columnId, String title, int position, Instant dueDate) {
        return jdbc.queryForObject(
                "INSERT INTO " + schema
                        + ".tasks(column_id, title, position, due_date) VALUES (?, ?, ?, ?) RETURNING id",
                UUID.class, columnId, title, position, dueDate == null ? null : Timestamp.from(dueDate));
    }

    private static void assertSqlState(String expectedState, Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(error -> assertThat(findSqlState(error)).isEqualTo(expectedState));
    }

    private static String findSqlState(Throwable error) {
        Throwable cause = error;
        while (cause != null) {
            if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
            cause = cause.getCause();
        }
        return null;
    }
}
