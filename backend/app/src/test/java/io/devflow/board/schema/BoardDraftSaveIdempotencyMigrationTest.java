package io.devflow.board.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-073 PostgreSQL 17 schema migration test verifying {@code board_draft_save_receipts} primary key,
 * foreign-key cascade on {@code boards}, indexes, and Hibernate schema validation.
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
class BoardDraftSaveIdempotencyMigrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t073_schema")
            .withUsername("devflow")
            .withPassword("devflow_t073");

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    @Autowired private JdbcTemplate jdbc;

    @Test
    void enforcesPrimaryKeyForeignKeyCascadeAndIndexes() {
        UUID workspaceId = UUID.randomUUID();
        UUID actorA = UUID.randomUUID();
        UUID actorB = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        UUID boardA = insertBoard(workspaceId, "Draft Board A");
        UUID boardB = insertBoard(workspaceId, "Draft Board B");
        String fingerprint = "a".repeat(64);
        Timestamp expiresAt = Timestamp.from(Instant.now().plus(24, ChronoUnit.HOURS));

        jdbc.update("""
                INSERT INTO board_draft_save_receipts(
                    workspace_id, actor_id, idempotency_key, request_fingerprint, board_id, expires_at
                ) VALUES (?, ?, ?, ?, ?, ?)
                """, workspaceId, actorA, key, fingerprint, boardA, expiresAt);

        // Duplicate (workspace_id, actor_id, idempotency_key) fails with unique violation (23505).
        assertSqlState("23505", () -> jdbc.update("""
                INSERT INTO board_draft_save_receipts(
                    workspace_id, actor_id, idempotency_key, request_fingerprint, board_id, expires_at
                ) VALUES (?, ?, ?, ?, ?, ?)
                """, workspaceId, actorA, key, fingerprint, boardA, expiresAt));

        // Different actor may reuse the same UUID key independently.
        jdbc.update("""
                INSERT INTO board_draft_save_receipts(
                    workspace_id, actor_id, idempotency_key, request_fingerprint, board_id, expires_at
                ) VALUES (?, ?, ?, ?, ?, ?)
                """, workspaceId, actorB, key, fingerprint, boardB, expiresAt);

        // Missing parent board fails with FK violation (23503).
        assertSqlState("23503", () -> jdbc.update("""
                INSERT INTO board_draft_save_receipts(
                    workspace_id, actor_id, idempotency_key, request_fingerprint, board_id, expires_at
                ) VALUES (?, ?, ?, ?, ?, ?)
                """, workspaceId, actorA, UUID.randomUUID(), fingerprint, UUID.randomUUID(), expiresAt));

        // Expected indexes exist.
        List<String> indexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public' AND tablename = 'board_draft_save_receipts'",
                String.class);
        assertThat(indexes).contains(
                "board_draft_save_receipts_pkey",
                "idx_board_draft_save_receipts_expires",
                "idx_board_draft_save_receipts_board");

        // Deleting boardA cascades only boardA's receipt, leaving boardB intact.
        jdbc.update("DELETE FROM boards WHERE id = ?", boardA);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM board_draft_save_receipts WHERE board_id = ?", Long.class, boardA)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM board_draft_save_receipts WHERE board_id = ?", Long.class, boardB)).isEqualTo(1L);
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
            if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
            cause = cause.getCause();
        }
        return null;
    }
}
