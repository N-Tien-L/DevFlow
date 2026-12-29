package io.devflow.board.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.board.internal.AccountCleanupProcessor;
import io.devflow.board.internal.entity.AccountCleanupKind;
import io.devflow.common.event.DeletedUser;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-076 PostgreSQL 17 schema migration tests verifying {@code board_custom_fields} and
 * {@code task_custom_field_values} constraints, case-insensitive unique index, cascade deletes,
 * Hibernate schema validation, and GDPR cleanup in {@link AccountCleanupProcessor}.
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
class BoardCustomFieldsMigrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t076_schema")
            .withUsername("devflow")
            .withPassword("devflow_t076");

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private AccountCleanupProcessor accountCleanupProcessor;
    @Autowired private PlatformTransactionManager transactionManager;

    @Test
    void enforcesCustomFieldConstraintsUniqueIndexesTypedValuesAndCascades() {
        UUID workspaceId = UUID.randomUUID();
        UUID creatorId = UUID.randomUUID();
        UUID boardA = insertBoard(workspaceId, "Custom Fields Board A");
        UUID boardB = insertBoard(workspaceId, "Custom Fields Board B");
        UUID colA = insertColumn(boardA, "To Do");
        UUID taskA1 = insertTask(colA, "Task A1", 0);
        UUID taskA2 = insertTask(colA, "Task A2", 1);

        // Invalid field type rejected (23514).
        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO board_custom_fields(board_id, name, field_type, created_by)
                VALUES (?, 'Bad Type', 'BOOLEAN', ?)
                """, boardA, creatorId));

        // Blank name rejected (23514).
        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO board_custom_fields(board_id, name, field_type, created_by)
                VALUES (?, '   ', 'TEXT', ?)
                """, boardA, creatorId));

        // Negative position rejected (23514).
        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO board_custom_fields(board_id, name, field_type, position, created_by)
                VALUES (?, 'Neg Pos', 'TEXT', -1, ?)
                """, boardA, creatorId));

        // SELECT without options_json or non-SELECT with options_json rejected (23514).
        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO board_custom_fields(board_id, name, field_type, options_json, created_by)
                VALUES (?, 'Select Missing Options', 'SELECT', NULL, ?)
                """, boardA, creatorId));
        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO board_custom_fields(board_id, name, field_type, options_json, created_by)
                VALUES (?, 'Text With Options', 'TEXT', '["a"]', ?)
                """, boardA, creatorId));

        // Missing board FK rejected (23503).
        assertSqlState("23503", () -> jdbc.update("""
                INSERT INTO board_custom_fields(board_id, name, field_type, created_by)
                VALUES (?, 'Orphan Field', 'TEXT', ?)
                """, UUID.randomUUID(), creatorId));

        // Valid definitions across all 4 types persist with defaults.
        UUID textField = jdbc.queryForObject("""
                INSERT INTO board_custom_fields(board_id, name, field_type, position, created_by)
                VALUES (?, 'Environment', 'TEXT', 0, ?) RETURNING id
                """, UUID.class, boardA, creatorId);
        UUID numberField = jdbc.queryForObject("""
                INSERT INTO board_custom_fields(board_id, name, field_type, position, created_by)
                VALUES (?, 'Budget', 'NUMBER', 1, ?) RETURNING id
                """, UUID.class, boardA, creatorId);
        UUID selectField = jdbc.queryForObject("""
                INSERT INTO board_custom_fields(board_id, name, field_type, options_json, required, position, created_by)
                VALUES (?, 'Severity', 'SELECT', '["P1","P2"]', true, 2, ?) RETURNING id
                """, UUID.class, boardA, creatorId);
        UUID dateField = jdbc.queryForObject("""
                INSERT INTO board_custom_fields(board_id, name, field_type, position, created_by)
                VALUES (?, 'Target Date', 'DATE', 3, ?) RETURNING id
                """, UUID.class, boardA, creatorId);

        assertThat(jdbc.queryForMap(
                "SELECT required, created_at, updated_at FROM board_custom_fields WHERE id = ?", textField))
                .containsEntry("required", false)
                .hasEntrySatisfying("created_at", value -> assertThat(value).isNotNull())
                .hasEntrySatisfying("updated_at", value -> assertThat(value).isNotNull());

        // Case-insensitive unique name per board (23505), but same name allowed on a different board.
        assertSqlState("23505", () -> jdbc.update("""
                INSERT INTO board_custom_fields(board_id, name, field_type, created_by)
                VALUES (?, 'environment', 'TEXT', ?)
                """, boardA, creatorId));
        UUID boardBField = jdbc.queryForObject("""
                INSERT INTO board_custom_fields(board_id, name, field_type, created_by)
                VALUES (?, 'Environment', 'TEXT', ?) RETURNING id
                """, UUID.class, boardB, creatorId);
        assertThat(boardBField).isNotNull();

        // Single-typed-column check rejects all-null or mixed-type rows (23514).
        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO task_custom_field_values(task_id, field_id)
                VALUES (?, ?)
                """, taskA1, textField));
        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO task_custom_field_values(task_id, field_id, text_value, number_value)
                VALUES (?, ?, 'prod', 42.5)
                """, taskA1, textField));

        // Valid typed values persist and enforce unique (task_id, field_id) (23505).
        jdbc.update("INSERT INTO task_custom_field_values(task_id, field_id, text_value) VALUES (?, ?, ?)",
                taskA1, textField, "Production");
        jdbc.update("INSERT INTO task_custom_field_values(task_id, field_id, number_value) VALUES (?, ?, ?)",
                taskA1, numberField, new BigDecimal("1250.5000"));
        jdbc.update("INSERT INTO task_custom_field_values(task_id, field_id, select_value) VALUES (?, ?, ?)",
                taskA1, selectField, "P1");
        jdbc.update("INSERT INTO task_custom_field_values(task_id, field_id, date_value) VALUES (?, ?, ?)",
                taskA1, dateField, LocalDate.of(2026, 12, 31));
        jdbc.update("INSERT INTO task_custom_field_values(task_id, field_id, text_value) VALUES (?, ?, ?)",
                taskA2, textField, "Staging");

        assertSqlState("23505", () -> jdbc.update(
                "INSERT INTO task_custom_field_values(task_id, field_id, text_value) VALUES (?, ?, ?)",
                taskA1, textField, "Duplicate"));

        // Verify expected indexes exist.
        List<String> fieldIndexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public' AND tablename = 'board_custom_fields'",
                String.class);
        assertThat(fieldIndexes).contains(
                "uq_board_custom_fields_board_name",
                "idx_board_custom_fields_board_position",
                "idx_board_custom_fields_created_by");

        List<String> valueIndexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public' AND tablename = 'task_custom_field_values'",
                String.class);
        assertThat(valueIndexes).contains(
                "uq_task_custom_field_value",
                "idx_task_custom_field_values_task",
                "idx_task_custom_field_values_field");

        // Deleting a field cascades its task values.
        jdbc.update("DELETE FROM board_custom_fields WHERE id = ?", dateField);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_custom_field_values WHERE field_id = ?", Long.class, dateField)).isZero();

        // Deleting a task cascades its custom field values without touching other tasks.
        jdbc.update("DELETE FROM tasks WHERE id = ?", taskA1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_custom_field_values WHERE task_id = ?", Long.class, taskA1)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_custom_field_values WHERE task_id = ?", Long.class, taskA2)).isEqualTo(1L);

        // Deleting a board cascades its custom fields and values without affecting other boards.
        jdbc.update("DELETE FROM boards WHERE id = ?", boardA);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM board_custom_fields WHERE board_id = ?", Long.class, boardA)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_custom_field_values WHERE task_id = ?", Long.class, taskA2)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM board_custom_fields WHERE board_id = ?", Long.class, boardB)).isEqualTo(1L);
    }

    @Test
    void gdprUserCleanupAnonymizesCustomFieldCreatorAndWorkspaceCleanupRemovesBoardFields() {
        UUID workspaceId = UUID.randomUUID();
        UUID deletedUser = UUID.randomUUID();
        UUID survivingUser = UUID.randomUUID();
        UUID boardId = insertBoard(workspaceId, "GDPR Custom Fields Board");

        UUID fieldByDeleted = jdbc.queryForObject("""
                INSERT INTO board_custom_fields(board_id, name, field_type, created_by)
                VALUES (?, 'Release', 'TEXT', ?) RETURNING id
                """, UUID.class, boardId, deletedUser);
        UUID fieldBySurvivor = jdbc.queryForObject("""
                INSERT INTO board_custom_fields(board_id, name, field_type, created_by)
                VALUES (?, 'Owner Note', 'TEXT', ?) RETURNING id
                """, UUID.class, boardId, survivingUser);

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                accountCleanupProcessor.enqueue(AccountCleanupKind.USER, deletedUser, deletedUser));
        accountCleanupProcessor.runNow(AccountCleanupKind.USER, deletedUser);

        assertThat(jdbc.queryForObject(
                "SELECT created_by FROM board_custom_fields WHERE id = ?", UUID.class, fieldByDeleted))
                .isEqualTo(DeletedUser.ID);
        assertThat(jdbc.queryForObject(
                "SELECT name FROM board_custom_fields WHERE id = ?", String.class, fieldByDeleted))
                .isEqualTo("Release");
        assertThat(jdbc.queryForObject(
                "SELECT created_by FROM board_custom_fields WHERE id = ?", UUID.class, fieldBySurvivor))
                .isEqualTo(survivingUser);

        // Workspace deletion removes board and its custom fields cleanly.
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                accountCleanupProcessor.enqueue(AccountCleanupKind.WORKSPACE, workspaceId, survivingUser));
        accountCleanupProcessor.runNow(AccountCleanupKind.WORKSPACE, workspaceId);

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM board_custom_fields WHERE board_id = ?", Long.class, boardId)).isZero();
    }

    private UUID insertBoard(UUID workspaceId, String name) {
        return jdbc.queryForObject(
                "INSERT INTO boards(workspace_id, name) VALUES (?, ?) RETURNING id",
                UUID.class, workspaceId, name);
    }

    private UUID insertColumn(UUID boardId, String name) {
        return jdbc.queryForObject(
                "INSERT INTO columns(board_id, name, position, status_category) VALUES (?, ?, 0, 'TODO') RETURNING id",
                UUID.class, boardId, name);
    }

    private UUID insertTask(UUID columnId, String title, int position) {
        return jdbc.queryForObject(
                "INSERT INTO tasks(column_id, title, position) VALUES (?, ?, ?) RETURNING id",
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
            if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
            cause = cause.getCause();
        }
        return null;
    }
}
