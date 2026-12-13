package io.devflow.board.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.board.internal.AccountCleanupProcessor;
import io.devflow.board.internal.entity.AccountCleanupKind;
import io.devflow.common.event.DeletedUser;
import java.sql.SQLException;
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
 * T-068: Verifies PostgreSQL 17 schema migration, Hibernate validation, constraints, partial
 * case-insensitive unique indexes, board cascade delete, and GDPR user cleanup for
 * {@code board_filter_presets}.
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
class BoardFilterPresetMigrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t068_schema")
            .withUsername("devflow")
            .withPassword("devflow_t068");

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private AccountCleanupProcessor accountCleanupProcessor;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void enforcesFilterPresetConstraintsPartialUniqueIndexesAndBoardCascadeDelete() {
        UUID workspaceId = UUID.randomUUID();
        UUID userA = UUID.randomUUID();
        UUID userB = UUID.randomUUID();
        UUID boardId = insertBoard(workspaceId, "Filter Presets Board");
        UUID secondBoardId = insertBoard(workspaceId, "Second Board");

        // Invalid scope rejected (SQLState 23514).
        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO board_filter_presets(board_id, owner_user_id, scope, name, criteria_json)
                VALUES (?, ?, 'WORKSPACE', 'Bad Scope', '{}')
                """, boardId, userA));

        // Blank name rejected (SQLState 23514).
        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO board_filter_presets(board_id, owner_user_id, scope, name, criteria_json)
                VALUES (?, ?, 'USER', '   ', '{}')
                """, boardId, userA));

        // Missing board FK rejected (SQLState 23503).
        assertSqlState("23503", () -> jdbc.update("""
                INSERT INTO board_filter_presets(board_id, owner_user_id, scope, name, criteria_json)
                VALUES (?, ?, 'USER', 'Orphan', '{}')
                """, UUID.randomUUID(), userA));

        // USER scope: case-insensitive unique per (board_id, owner_user_id).
        UUID userAPreset = jdbc.queryForObject("""
                INSERT INTO board_filter_presets(board_id, owner_user_id, scope, name, criteria_json)
                VALUES (?, ?, 'USER', 'My Urgent', '{"priority":"URGENT"}') RETURNING id
                """, UUID.class, boardId, userA);
        assertThat(userAPreset).isNotNull();

        // Same user, same board, same name differing in case -> 23505.
        assertSqlState("23505", () -> jdbc.update("""
                INSERT INTO board_filter_presets(board_id, owner_user_id, scope, name, criteria_json)
                VALUES (?, ?, 'USER', 'my urgent', '{}')
                """, boardId, userA));

        // Different user on the same board MAY reuse the same USER preset name.
        UUID userBPreset = jdbc.queryForObject("""
                INSERT INTO board_filter_presets(board_id, owner_user_id, scope, name, criteria_json)
                VALUES (?, ?, 'USER', 'My Urgent', '{}') RETURNING id
                """, UUID.class, boardId, userB);
        assertThat(userBPreset).isNotNull();

        // BOARD scope: same name as a USER preset is allowed, but duplicate BOARD name (case-insensitive) across ANY creator fails.
        UUID boardPreset = jdbc.queryForObject("""
                INSERT INTO board_filter_presets(board_id, owner_user_id, scope, name, criteria_json)
                VALUES (?, ?, 'BOARD', 'My Urgent', '{"priority":"HIGH"}') RETURNING id
                """, UUID.class, boardId, userA);
        assertThat(boardPreset).isNotNull();

        assertSqlState("23505", () -> jdbc.update("""
                INSERT INTO board_filter_presets(board_id, owner_user_id, scope, name, criteria_json)
                VALUES (?, ?, 'BOARD', 'MY URGENT', '{}')
                """, boardId, userB));

        // Different board may reuse the same BOARD preset name.
        UUID secondBoardPreset = jdbc.queryForObject("""
                INSERT INTO board_filter_presets(board_id, owner_user_id, scope, name, criteria_json)
                VALUES (?, ?, 'BOARD', 'My Urgent', '{}') RETURNING id
                """, UUID.class, secondBoardId, userA);
        assertThat(secondBoardPreset).isNotNull();

        // Verify defaults and indexes.
        assertThat(jdbc.queryForMap(
                "SELECT created_at, updated_at FROM board_filter_presets WHERE id = ?", userAPreset))
                .hasEntrySatisfying("created_at", value -> assertThat(value).isNotNull())
                .hasEntrySatisfying("updated_at", value -> assertThat(value).isNotNull());

        List<String> indexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public' AND tablename = 'board_filter_presets'",
                String.class);
        assertThat(indexes).contains(
                "uq_board_filter_presets_user",
                "uq_board_filter_presets_board",
                "idx_board_filter_presets_board_scope_owner",
                "idx_board_filter_presets_owner");

        // Deleting board cascades all presets belonging to that board without affecting other boards.
        jdbc.update("DELETE FROM boards WHERE id = ?", boardId);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM board_filter_presets WHERE board_id = ?", Long.class, boardId)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM board_filter_presets WHERE board_id = ?", Long.class, secondBoardId))
                .isEqualTo(1L);
    }

    @Test
    void gdprUserCleanupDeletesPersonalPresetsAndAnonymizesBoardPresets() {
        UUID workspaceId = UUID.randomUUID();
        UUID deletedUser = UUID.randomUUID();
        UUID survivingUser = UUID.randomUUID();
        UUID boardId = insertBoard(workspaceId, "GDPR Filter Presets Board");

        UUID deletedPersonal = jdbc.queryForObject("""
                INSERT INTO board_filter_presets(board_id, owner_user_id, scope, name, criteria_json)
                VALUES (?, ?, 'USER', 'Personal Only', '{"text":"secret"}') RETURNING id
                """, UUID.class, boardId, deletedUser);
        UUID deletedShared = jdbc.queryForObject("""
                INSERT INTO board_filter_presets(board_id, owner_user_id, scope, name, criteria_json)
                VALUES (?, ?, 'BOARD', 'Shared Triage', '{"priority":"URGENT"}') RETURNING id
                """, UUID.class, boardId, deletedUser);
        UUID survivorPersonal = jdbc.queryForObject("""
                INSERT INTO board_filter_presets(board_id, owner_user_id, scope, name, criteria_json)
                VALUES (?, ?, 'USER', 'Survivor Filter', '{}') RETURNING id
                """, UUID.class, boardId, survivingUser);
        UUID survivorShared = jdbc.queryForObject("""
                INSERT INTO board_filter_presets(board_id, owner_user_id, scope, name, criteria_json)
                VALUES (?, ?, 'BOARD', 'Team Sprint', '{}') RETURNING id
                """, UUID.class, boardId, survivingUser);

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                accountCleanupProcessor.enqueue(AccountCleanupKind.USER, deletedUser, deletedUser));
        accountCleanupProcessor.runNow(AccountCleanupKind.USER, deletedUser);

        // Deleted user's USER preset is removed.
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM board_filter_presets WHERE id = ?", Long.class, deletedPersonal)).isZero();

        // Deleted user's BOARD preset survives with owner_user_id anonymized to DeletedUser.ID.
        assertThat(jdbc.queryForObject(
                "SELECT owner_user_id FROM board_filter_presets WHERE id = ?", UUID.class, deletedShared))
                .isEqualTo(DeletedUser.ID);
        assertThat(jdbc.queryForObject(
                "SELECT name FROM board_filter_presets WHERE id = ?", String.class, deletedShared))
                .isEqualTo("Shared Triage");

        // Surviving user's presets remain completely intact.
        assertThat(jdbc.queryForObject(
                "SELECT owner_user_id FROM board_filter_presets WHERE id = ?", UUID.class, survivorPersonal))
                .isEqualTo(survivingUser);
        assertThat(jdbc.queryForObject(
                "SELECT owner_user_id FROM board_filter_presets WHERE id = ?", UUID.class, survivorShared))
                .isEqualTo(survivingUser);

        // Idempotent re-run leaves state intact.
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                accountCleanupProcessor.enqueue(AccountCleanupKind.USER, deletedUser, deletedUser));
        accountCleanupProcessor.runNow(AccountCleanupKind.USER, deletedUser);
        assertThat(jdbc.queryForObject(
                "SELECT owner_user_id FROM board_filter_presets WHERE id = ?", UUID.class, deletedShared))
                .isEqualTo(DeletedUser.ID);
    }

    private UUID insertBoard(UUID workspaceId, String name) {
        return jdbc.queryForObject(
                "INSERT INTO boards(workspace_id, name) VALUES (?, ?) RETURNING id",
                UUID.class, workspaceId, name);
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
