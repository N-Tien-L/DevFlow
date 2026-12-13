package io.devflow.board.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.board.internal.AccountCleanupProcessor;
import io.devflow.board.internal.entity.AccountCleanupKind;
import io.devflow.common.event.DeletedUser;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-069 PostgreSQL 17 migration and schema tests verifying sprints constraints, single-active-sprint
 * partial unique index, backlog_rank and task_status_transitions backfill, indexes, cascade behavior,
 * and GDPR sprints.created_by anonymization without hardcoding the migration number.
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
class BacklogSprintsMigrationIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t069_schema")
            .withUsername("devflow")
            .withPassword("devflow_t069");

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    @Autowired private JdbcTemplate appJdbc;
    @Autowired private AccountCleanupProcessor accountCleanupProcessor;
    @Autowired private PlatformTransactionManager transactionManager;

    @Test
    void upgradesLegacyTasksWithBacklogRanksAndTransitionsAndEnforcesSprintInvariants() {
        String schema = "t069_mig_" + UUID.randomUUID().toString().replace("-", "");
        migration(schema, MigrationVersion.fromVersion("32")).migrate();
        JdbcTemplate jdbc = jdbc(schema);

        UUID workspaceId = UUID.randomUUID();
        UUID creatorId = UUID.randomUUID();
        UUID boardA = insertBoard(jdbc, schema, workspaceId, "Board A");
        UUID boardB = insertBoard(jdbc, schema, workspaceId, "Board B");
        UUID colATodo = insertColumn(jdbc, schema, boardA, "To Do", 0, "TODO");
        UUID colAProg = insertColumn(jdbc, schema, boardA, "In Progress", 1, "IN_PROGRESS");
        UUID colBTodo = insertColumn(jdbc, schema, boardB, "To Do", 0, "TODO");

        Instant t1Created = Instant.parse("2026-12-01T10:00:00Z");
        Instant t2Created = Instant.parse("2026-12-02T11:30:00Z");
        UUID taskA1 = insertTaskWithTimestamp(jdbc, schema, colATodo, "Task A1", 0, t1Created);
        UUID taskA2 = insertTaskWithTimestamp(jdbc, schema, colAProg, "Task A2", 0, t2Created);
        UUID taskB1 = insertTaskWithTimestamp(jdbc, schema, colBTodo, "Task B1", 0, t1Created);

        Flyway latest = migration(schema, null);
        latest.migrate();
        latest.migrate();
        latest.validate();

        // Backfilled spaced LexoRank keys per board in deterministic display order.
        assertThat(jdbc.queryForObject(
                "SELECT backlog_rank FROM " + schema + ".tasks WHERE id = ?", String.class, taskA1))
                .isEqualTo("000010");
        assertThat(jdbc.queryForObject(
                "SELECT backlog_rank FROM " + schema + ".tasks WHERE id = ?", String.class, taskA2))
                .isEqualTo("000020");
        assertThat(jdbc.queryForObject(
                "SELECT backlog_rank FROM " + schema + ".tasks WHERE id = ?", String.class, taskB1))
                .isEqualTo("000010");

        // Backfilled initial (NULL -> status_category, created_at) status transitions.
        Map<String, Object> trA1 = jdbc.queryForMap(
                "SELECT board_id, from_category, to_category, occurred_at FROM " + schema
                        + ".task_status_transitions WHERE task_id = ?",
                taskA1);
        assertThat(trA1.get("board_id")).isEqualTo(boardA);
        assertThat(trA1.get("from_category")).isNull();
        assertThat(trA1.get("to_category")).isEqualTo("TODO");
        assertThat(((Timestamp) trA1.get("occurred_at")).toInstant()).isEqualTo(t1Created);

        Map<String, Object> trA2 = jdbc.queryForMap(
                "SELECT from_category, to_category, occurred_at FROM " + schema
                        + ".task_status_transitions WHERE task_id = ?",
                taskA2);
        assertThat(trA2.get("from_category")).isNull();
        assertThat(trA2.get("to_category")).isEqualTo("IN_PROGRESS");
        assertThat(((Timestamp) trA2.get("occurred_at")).toInstant()).isEqualTo(t2Created);

        // Sprint check constraints: blank name, invalid status, inverted date range rejected (23514).
        assertSqlState("23514", () -> jdbc.update(
                "INSERT INTO " + schema + ".sprints(board_id, name, created_by) VALUES (?, '   ', ?)",
                boardA, creatorId));
        assertSqlState("23514", () -> jdbc.update(
                "INSERT INTO " + schema + ".sprints(board_id, name, status, created_by) VALUES (?, 'Bad', 'CLOSED', ?)",
                boardA, creatorId));
        assertSqlState("23514", () -> jdbc.update(
                "INSERT INTO " + schema
                        + ".sprints(board_id, name, start_date, end_date, created_by) VALUES (?, 'Bad dates', '2026-12-10', '2026-12-05', ?)",
                boardA, creatorId));

        // Partial unique index uq_sprints_one_active_per_board allows multiple PLANNED/COMPLETED,
        // allows one ACTIVE per distinct board, and rejects a second ACTIVE on the same board (23505).
        UUID planned1 = jdbc.queryForObject(
                "INSERT INTO " + schema + ".sprints(board_id, name, status, created_by) VALUES (?, 'S1', 'PLANNED', ?) RETURNING id",
                UUID.class, boardA, creatorId);
        UUID planned2 = jdbc.queryForObject(
                "INSERT INTO " + schema + ".sprints(board_id, name, status, created_by) VALUES (?, 'S2', 'PLANNED', ?) RETURNING id",
                UUID.class, boardA, creatorId);
        jdbc.update(
                "INSERT INTO " + schema + ".sprints(board_id, name, status, created_by) VALUES (?, 'Done1', 'COMPLETED', ?)",
                boardA, creatorId);
        jdbc.update(
                "INSERT INTO " + schema + ".sprints(board_id, name, status, created_by) VALUES (?, 'Done2', 'COMPLETED', ?)",
                boardA, creatorId);

        jdbc.update("UPDATE " + schema + ".sprints SET status = 'ACTIVE' WHERE id = ?", planned1);
        assertSqlState("23505", () -> jdbc.update(
                "UPDATE " + schema + ".sprints SET status = 'ACTIVE' WHERE id = ?", planned2));

        // Distinct board can simultaneously have its own ACTIVE sprint.
        UUID activeBoardB = jdbc.queryForObject(
                "INSERT INTO " + schema + ".sprints(board_id, name, status, created_by) VALUES (?, 'B Active', 'ACTIVE', ?) RETURNING id",
                UUID.class, boardB, creatorId);
        assertThat(activeBoardB).isNotNull();

        // backlog_rank format check rejects uppercase or empty strings.
        assertSqlState("23514", () -> jdbc.update(
                "UPDATE " + schema + ".tasks SET backlog_rank = '00001A' WHERE id = ?", taskA1));
        assertSqlState("23514", () -> jdbc.update(
                "UPDATE " + schema + ".tasks SET backlog_rank = '' WHERE id = ?", taskA1));

        // Expected indexes exist.
        List<String> sprintIndexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = ? AND tablename = 'sprints'",
                String.class, schema);
        assertThat(sprintIndexes).contains("uq_sprints_one_active_per_board", "idx_sprints_board_status_created");

        List<String> transitionIndexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = ? AND tablename = 'task_status_transitions'",
                String.class, schema);
        assertThat(transitionIndexes).contains(
                "idx_task_status_transitions_board_occurred", "idx_task_status_transitions_task_occurred");

        // Deleting a sprint sets tasks.sprint_id = NULL (ON DELETE SET NULL).
        jdbc.update("UPDATE " + schema + ".tasks SET sprint_id = ? WHERE id = ?", planned1, taskA1);
        jdbc.update("DELETE FROM " + schema + ".sprints WHERE id = ?", planned1);
        assertThat(jdbc.queryForObject(
                "SELECT sprint_id FROM " + schema + ".tasks WHERE id = ?", UUID.class, taskA1)).isNull();

        // Deleting a task cascades to task_status_transitions.
        jdbc.update("DELETE FROM " + schema + ".tasks WHERE id = ?", taskA2);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + schema + ".task_status_transitions WHERE task_id = ?",
                Long.class, taskA2)).isZero();

        // Deleting a board cascades to sprints and task_status_transitions.
        jdbc.update("DELETE FROM " + schema + ".boards WHERE id = ?", boardB);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + schema + ".sprints WHERE board_id = ?", Long.class, boardB)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + schema + ".task_status_transitions WHERE board_id = ?",
                Long.class, boardB)).isZero();
    }

    @Test
    void gdprUserCleanupAnonymizesSprintCreatorWhilePreservingSprintHistory() {
        UUID workspaceId = UUID.randomUUID();
        UUID deletedUser = UUID.randomUUID();
        UUID survivingUser = UUID.randomUUID();
        UUID boardId = appJdbc.queryForObject(
                "INSERT INTO boards(workspace_id, name) VALUES (?, 'GDPR Sprint Board') RETURNING id",
                UUID.class, workspaceId);

        UUID sprintByDeleted = appJdbc.queryForObject(
                "INSERT INTO sprints(board_id, name, goal, status, created_by) VALUES (?, 'Sprint 1', 'Ship MVP', 'PLANNED', ?) RETURNING id",
                UUID.class, boardId, deletedUser);
        UUID sprintBySurvivor = appJdbc.queryForObject(
                "INSERT INTO sprints(board_id, name, status, created_by) VALUES (?, 'Sprint 2', 'PLANNED', ?) RETURNING id",
                UUID.class, boardId, survivingUser);

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                accountCleanupProcessor.enqueue(AccountCleanupKind.USER, deletedUser, deletedUser));
        accountCleanupProcessor.runNow(AccountCleanupKind.USER, deletedUser);

        assertThat(appJdbc.queryForObject("SELECT created_by FROM sprints WHERE id = ?", UUID.class, sprintByDeleted))
                .isEqualTo(DeletedUser.ID);
        assertThat(appJdbc.queryForObject("SELECT name FROM sprints WHERE id = ?", String.class, sprintByDeleted))
                .isEqualTo("Sprint 1");
        assertThat(appJdbc.queryForObject("SELECT created_by FROM sprints WHERE id = ?", UUID.class, sprintBySurvivor))
                .isEqualTo(survivingUser);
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

    private static UUID insertTaskWithTimestamp(
            JdbcTemplate jdbc, String schema, UUID columnId, String title, int position, Instant createdAt) {
        return jdbc.queryForObject(
                "INSERT INTO " + schema
                        + ".tasks(column_id, title, position, created_at, updated_at) VALUES (?, ?, ?, ?, ?) RETURNING id",
                UUID.class, columnId, title, position, Timestamp.from(createdAt), Timestamp.from(createdAt));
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
