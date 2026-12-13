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
 * T-075 PostgreSQL 17 migration and schema tests verifying {@code board_automation_rules},
 * {@code board_automation_executions}, {@code board_task_templates}, {@code board_recurring_tasks},
 * and {@code board_recurring_task_runs} ({@code uq_recurring_task_run}), check constraints,
 * cascades, and GDPR cleanup in {@link AccountCleanupProcessor} without hardcoding the migration number.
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
class BoardAutomationAndTemplatesMigrationIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t075_schema")
            .withUsername("devflow")
            .withPassword("devflow_t075");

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
    void migratesSchemaEnforcesConstraintsUniqueReceiptsAndCascadesCleanly() {
        String schema = "t075_mig_" + UUID.randomUUID().toString().replace("-", "");
        migration(schema, MigrationVersion.fromVersion("34")).migrate();
        JdbcTemplate jdbc = jdbc(schema);

        UUID workspaceId = UUID.randomUUID();
        UUID creatorId = UUID.randomUUID();
        UUID boardA = insertBoard(jdbc, schema, workspaceId, "Board A");
        UUID boardB = insertBoard(jdbc, schema, workspaceId, "Board B");
        UUID colA = insertColumn(jdbc, schema, boardA, "To Do", 0, "TODO");
        UUID colB = insertColumn(jdbc, schema, boardB, "To Do", 0, "TODO");
        UUID taskA = insertTask(jdbc, schema, colA, "Task A");

        Flyway latest = migration(schema, null);
        latest.migrate();
        latest.migrate();
        latest.validate();

        // 1. board_automation_rules constraints & defaults
        UUID ruleA = jdbc.queryForObject(
                "INSERT INTO " + schema + ".board_automation_rules(board_id, name, trigger_type, action_type, created_by) "
                        + "VALUES (?, 'Auto Prioritize', 'TASK_CREATED', 'SET_PRIORITY', ?) RETURNING id",
                UUID.class, boardA, creatorId);
        assertThat(jdbc.queryForObject(
                "SELECT enabled FROM " + schema + ".board_automation_rules WHERE id = ?", Boolean.class, ruleA))
                .isTrue();
        assertSqlState("23514", () -> jdbc.update(
                "INSERT INTO " + schema + ".board_automation_rules(board_id, name, trigger_type, action_type, created_by) "
                        + "VALUES (?, '   ', 'TASK_CREATED', 'SET_PRIORITY', ?)", boardA, creatorId));
        assertSqlState("23514", () -> jdbc.update(
                "INSERT INTO " + schema + ".board_automation_rules(board_id, name, trigger_type, action_type, created_by) "
                        + "VALUES (?, 'Bad Trigger', 'UNKNOWN', 'SET_PRIORITY', ?)", boardA, creatorId));
        assertSqlState("23514", () -> jdbc.update(
                "INSERT INTO " + schema + ".board_automation_rules(board_id, name, trigger_type, action_type, created_by) "
                        + "VALUES (?, 'Bad Action', 'TASK_CREATED', 'WEBHOOK', ?)", boardA, creatorId));

        // 2. board_automation_executions constraints & SET NULL on rule/task delete
        UUID execId = jdbc.queryForObject(
                "INSERT INTO " + schema + ".board_automation_executions(board_id, rule_id, trigger_task_id, depth, status, reason) "
                        + "VALUES (?, ?, ?, 1, 'SKIPPED_DEPTH_LIMIT', 'MAX_DEPTH_EXCEEDED') RETURNING id",
                UUID.class, boardA, ruleA, taskA);
        assertSqlState("23514", () -> jdbc.update(
                "INSERT INTO " + schema + ".board_automation_executions(board_id, depth, status) VALUES (?, -1, 'SUCCEEDED')",
                boardA));
        assertSqlState("23514", () -> jdbc.update(
                "INSERT INTO " + schema + ".board_automation_executions(board_id, depth, status) VALUES (?, 0, 'BOGUS')",
                boardA));

        jdbc.update("DELETE FROM " + schema + ".board_automation_rules WHERE id = ?", ruleA);
        assertThat(jdbc.queryForObject(
                "SELECT rule_id FROM " + schema + ".board_automation_executions WHERE id = ?", UUID.class, execId))
                .isNull();

        // 3. board_task_templates constraints & case-insensitive unique name per board
        UUID tplA = jdbc.queryForObject(
                "INSERT INTO " + schema + ".board_task_templates(board_id, name, default_issue_type, default_priority, default_story_points, created_by) "
                        + "VALUES (?, 'Release Checklist', 'CHORE', 'HIGH', 5, ?) RETURNING id",
                UUID.class, boardA, creatorId);
        // Case-insensitive duplicate name on same board rejected (23505)
        assertSqlState("23505", () -> jdbc.update(
                "INSERT INTO " + schema + ".board_task_templates(board_id, name, created_by) VALUES (?, '  release checklist ', ?)",
                boardA, creatorId));
        // Same name allowed on distinct board
        jdbc.update("INSERT INTO " + schema + ".board_task_templates(board_id, name, created_by) VALUES (?, 'Release Checklist', ?)",
                boardB, creatorId);
        // Non-Fibonacci story points rejected (23514)
        assertSqlState("23514", () -> jdbc.update(
                "INSERT INTO " + schema + ".board_task_templates(board_id, name, default_story_points, created_by) "
                        + "VALUES (?, 'Bad Points', 4, ?)", boardA, creatorId));

        // 4. board_recurring_tasks cadence/interval/day checks & board_recurring_task_runs uq_recurring_task_run
        Instant slot = Instant.parse("2026-12-15T09:00:00Z");
        UUID recA = jdbc.queryForObject(
                "INSERT INTO " + schema + ".board_recurring_tasks(board_id, column_id, template_id, title, cadence, interval_value, day_of_week, next_run_at, created_by) "
                        + "VALUES (?, ?, ?, 'Weekly Triage', 'WEEKLY', 1, 1, ?, ?) RETURNING id",
                UUID.class, boardA, colA, tplA, Timestamp.from(slot), creatorId);
        // Invalid recurrence configs rejected (23514)
        assertSqlState("23514", () -> jdbc.update(
                "INSERT INTO " + schema + ".board_recurring_tasks(board_id, column_id, title, cadence, interval_value, day_of_week, next_run_at, created_by) "
                        + "VALUES (?, ?, 'Bad Daily', 'DAILY', 1, 2, ?, ?)", boardA, colA, Timestamp.from(slot), creatorId));
        assertSqlState("23514", () -> jdbc.update(
                "INSERT INTO " + schema + ".board_recurring_tasks(board_id, column_id, title, cadence, interval_value, day_of_month, next_run_at, created_by) "
                        + "VALUES (?, ?, 'Bad Monthly', 'MONTHLY', 1, 31, ?, ?)", boardA, colA, Timestamp.from(slot), creatorId));
        assertSqlState("23514", () -> jdbc.update(
                "INSERT INTO " + schema + ".board_recurring_tasks(board_id, column_id, title, cadence, interval_value, next_run_at, created_by) "
                        + "VALUES (?, ?, 'Missing DayOfWeek', 'WEEKLY', 1, ?, ?)", boardA, colA, Timestamp.from(slot), creatorId));
        assertSqlState("23514", () -> jdbc.update(
                "INSERT INTO " + schema + ".board_recurring_tasks(board_id, column_id, title, cadence, interval_value, next_run_at, created_by) "
                        + "VALUES (?, ?, 'Missing DayOfMonth', 'MONTHLY', 1, ?, ?)", boardA, colA, Timestamp.from(slot), creatorId));

        // Unique receipt uq_recurring_task_run allows first insert and rejects duplicate (recurring_task_id, scheduled_for)
        jdbc.update(
                "INSERT INTO " + schema + ".board_recurring_task_runs(recurring_task_id, scheduled_for, task_id) VALUES (?, ?, ?)",
                recA, Timestamp.from(slot), taskA);
        assertSqlState("23505", () -> jdbc.update(
                "INSERT INTO " + schema + ".board_recurring_task_runs(recurring_task_id, scheduled_for) VALUES (?, ?)",
                recA, Timestamp.from(slot)));

        // Deleting task sets task_id = NULL on execution log & run receipt
        jdbc.update("DELETE FROM " + schema + ".tasks WHERE id = ?", taskA);
        assertThat(jdbc.queryForObject(
                "SELECT trigger_task_id FROM " + schema + ".board_automation_executions WHERE id = ?", UUID.class, execId))
                .isNull();
        assertThat(jdbc.queryForObject(
                "SELECT task_id FROM " + schema + ".board_recurring_task_runs WHERE recurring_task_id = ?", UUID.class, recA))
                .isNull();

        // Deleting template sets template_id = NULL on recurring schedule
        jdbc.update("DELETE FROM " + schema + ".board_task_templates WHERE id = ?", tplA);
        assertThat(jdbc.queryForObject(
                "SELECT template_id FROM " + schema + ".board_recurring_tasks WHERE id = ?", UUID.class, recA))
                .isNull();

        // Expected indexes exist
        List<String> runIndexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = ? AND tablename = 'board_recurring_task_runs'",
                String.class, schema);
        assertThat(runIndexes).contains("uq_recurring_task_run", "idx_board_recurring_task_runs_schedule_created");

        // Deleting board cascades cleanly across all 5 tables
        UUID ruleB = jdbc.queryForObject(
                "INSERT INTO " + schema + ".board_automation_rules(board_id, name, trigger_type, action_type, created_by) "
                        + "VALUES (?, 'Rule B', 'TASK_CREATED', 'SET_PRIORITY', ?) RETURNING id",
                UUID.class, boardB, creatorId);
        jdbc.update("INSERT INTO " + schema + ".board_automation_executions(board_id, rule_id, depth, status) VALUES (?, ?, 0, 'SUCCEEDED')",
                boardB, ruleB);
        UUID recB = jdbc.queryForObject(
                "INSERT INTO " + schema + ".board_recurring_tasks(board_id, column_id, title, cadence, interval_value, next_run_at, created_by) "
                        + "VALUES (?, ?, 'Daily Standup', 'DAILY', 1, ?, ?) RETURNING id",
                UUID.class, boardB, colB, Timestamp.from(slot), creatorId);
        jdbc.update("INSERT INTO " + schema + ".board_recurring_task_runs(recurring_task_id, scheduled_for) VALUES (?, ?)",
                recB, Timestamp.from(slot));

        jdbc.update("DELETE FROM " + schema + ".boards WHERE id = ?", boardB);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + ".board_automation_rules WHERE board_id = ?", Long.class, boardB)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + ".board_automation_executions WHERE board_id = ?", Long.class, boardB)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + ".board_task_templates WHERE board_id = ?", Long.class, boardB)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + ".board_recurring_tasks WHERE board_id = ?", Long.class, boardB)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + ".board_recurring_task_runs WHERE recurring_task_id = ?", Long.class, recB)).isZero();
    }

    @Test
    void gdprUserCleanupAnonymizesCreatorsScrubsRuleAssigneesAndClearsRecurringAssignees() {
        UUID workspaceId = UUID.randomUUID();
        UUID deletedUser = UUID.randomUUID();
        UUID survivingUser = UUID.randomUUID();
        UUID boardId = appJdbc.queryForObject(
                "INSERT INTO boards(workspace_id, name) VALUES (?, 'GDPR Automation Board') RETURNING id",
                UUID.class, workspaceId);
        UUID colId = appJdbc.queryForObject(
                "INSERT INTO columns(board_id, name, position, status_category) VALUES (?, 'To Do', 0, 'TODO') RETURNING id",
                UUID.class, boardId);

        UUID ruleByDeleted = appJdbc.queryForObject(
                "INSERT INTO board_automation_rules(board_id, name, enabled, trigger_type, trigger_config_json, action_type, action_config_json, created_by) "
                        + "VALUES (?, 'Assign Deleted', true, 'TASK_ASSIGNED', ?, 'ASSIGN_USER', ?, ?) RETURNING id",
                UUID.class,
                boardId,
                "{\"assigneeId\":\"" + deletedUser + "\"}",
                "{\"assigneeId\":\"" + deletedUser + "\"}",
                deletedUser);
        UUID ruleTriggerOnlyDeleted = appJdbc.queryForObject(
                "INSERT INTO board_automation_rules(board_id, name, enabled, trigger_type, trigger_config_json, action_type, action_config_json, created_by) "
                        + "VALUES (?, 'On Assigned Deleted Set Priority', true, 'TASK_ASSIGNED', ?, 'SET_PRIORITY', '{\"priority\":\"HIGH\"}', ?) RETURNING id",
                UUID.class,
                boardId,
                "{\"assigneeId\":\"" + deletedUser + "\"}",
                survivingUser);
        UUID ruleBySurvivor = appJdbc.queryForObject(
                "INSERT INTO board_automation_rules(board_id, name, enabled, trigger_type, action_type, created_by) "
                        + "VALUES (?, 'Survivor Rule', true, 'TASK_CREATED', 'SET_PRIORITY', ?) RETURNING id",
                UUID.class, boardId, survivingUser);

        UUID tplByDeleted = appJdbc.queryForObject(
                "INSERT INTO board_task_templates(board_id, name, created_by) VALUES (?, 'Deleted User Tpl', ?) RETURNING id",
                UUID.class, boardId, deletedUser);
        UUID tplBySurvivor = appJdbc.queryForObject(
                "INSERT INTO board_task_templates(board_id, name, created_by) VALUES (?, 'Survivor Tpl', ?) RETURNING id",
                UUID.class, boardId, survivingUser);

        Instant nextRun = Instant.parse("2026-12-20T09:00:00Z");
        UUID recByDeleted = appJdbc.queryForObject(
                "INSERT INTO board_recurring_tasks(board_id, column_id, title, assignee_id, cadence, interval_value, next_run_at, created_by) "
                        + "VALUES (?, ?, 'Weekly Sync', ?, 'DAILY', 1, ?, ?) RETURNING id",
                UUID.class, boardId, colId, deletedUser, Timestamp.from(nextRun), deletedUser);
        UUID recBySurvivorAssignedToDeleted = appJdbc.queryForObject(
                "INSERT INTO board_recurring_tasks(board_id, column_id, title, assignee_id, cadence, interval_value, next_run_at, created_by) "
                        + "VALUES (?, ?, 'Daily Check', ?, 'DAILY', 1, ?, ?) RETURNING id",
                UUID.class, boardId, colId, deletedUser, Timestamp.from(nextRun), survivingUser);

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                accountCleanupProcessor.enqueue(AccountCleanupKind.USER, deletedUser, deletedUser));
        accountCleanupProcessor.runNow(AccountCleanupKind.USER, deletedUser);

        // Creators anonymized to DeletedUser.ID; survivor untouched
        assertThat(appJdbc.queryForObject("SELECT created_by FROM board_automation_rules WHERE id = ?", UUID.class, ruleByDeleted))
                .isEqualTo(DeletedUser.ID);
        assertThat(appJdbc.queryForObject("SELECT enabled FROM board_automation_rules WHERE id = ?", Boolean.class, ruleByDeleted))
                .isFalse();
        assertThat(appJdbc.queryForObject("SELECT trigger_config_json FROM board_automation_rules WHERE id = ?", String.class, ruleByDeleted))
                .doesNotContain(deletedUser.toString());
        assertThat(appJdbc.queryForObject("SELECT action_config_json FROM board_automation_rules WHERE id = ?", String.class, ruleByDeleted))
                .doesNotContain(deletedUser.toString());
        assertThat(appJdbc.queryForObject("SELECT created_by FROM board_automation_rules WHERE id = ?", UUID.class, ruleBySurvivor))
                .isEqualTo(survivingUser);
        // Trigger-only TASK_ASSIGNED(deletedUser) rule MUST be disabled so GDPR scrub never widens it to wildcard
        assertThat(appJdbc.queryForObject("SELECT created_by FROM board_automation_rules WHERE id = ?", UUID.class, ruleTriggerOnlyDeleted))
                .isEqualTo(survivingUser);
        assertThat(appJdbc.queryForObject("SELECT enabled FROM board_automation_rules WHERE id = ?", Boolean.class, ruleTriggerOnlyDeleted))
                .isFalse();
        assertThat(appJdbc.queryForObject("SELECT trigger_config_json FROM board_automation_rules WHERE id = ?", String.class, ruleTriggerOnlyDeleted))
                .doesNotContain(deletedUser.toString());

        assertThat(appJdbc.queryForObject("SELECT created_by FROM board_task_templates WHERE id = ?", UUID.class, tplByDeleted))
                .isEqualTo(DeletedUser.ID);
        assertThat(appJdbc.queryForObject("SELECT created_by FROM board_task_templates WHERE id = ?", UUID.class, tplBySurvivor))
                .isEqualTo(survivingUser);

        assertThat(appJdbc.queryForObject("SELECT created_by FROM board_recurring_tasks WHERE id = ?", UUID.class, recByDeleted))
                .isEqualTo(DeletedUser.ID);
        assertThat(appJdbc.queryForObject("SELECT assignee_id FROM board_recurring_tasks WHERE id = ?", UUID.class, recByDeleted))
                .isNull();
        assertThat(appJdbc.queryForObject("SELECT created_by FROM board_recurring_tasks WHERE id = ?", UUID.class, recBySurvivorAssignedToDeleted))
                .isEqualTo(survivingUser);
        assertThat(appJdbc.queryForObject("SELECT assignee_id FROM board_recurring_tasks WHERE id = ?", UUID.class, recBySurvivorAssignedToDeleted))
                .isNull();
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
                "INSERT INTO " + schema + ".columns(board_id, name, position, status_category) VALUES (?, ?, ?, ?) RETURNING id",
                UUID.class, boardId, name, pos, category);
    }

    private static UUID insertTask(JdbcTemplate jdbc, String schema, UUID columnId, String title) {
        return jdbc.queryForObject(
                "INSERT INTO " + schema + ".tasks(column_id, title, position) VALUES (?, ?, 0) RETURNING id",
                UUID.class, columnId, title);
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
