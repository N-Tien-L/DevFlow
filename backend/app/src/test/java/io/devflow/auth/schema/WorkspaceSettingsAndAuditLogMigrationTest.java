package io.devflow.auth.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Date;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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
 * T-064 PostgreSQL 17 migration tests verifying clean install, constraints, indexes, cascade deletes,
 * and upgrade cleanup of pre-V20 {@code ai_ci_summaries} rows with {@code workspace_id IS NULL}.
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
class WorkspaceSettingsAndAuditLogMigrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t064_schema")
            .withUsername("devflow")
            .withPassword("devflow_t064");

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    @Autowired private JdbcTemplate jdbc;

    @Test
    void enforcesConstraintsIndexesAndCascadesOnCleanInstall() {
        UUID userId = jdbc.queryForObject("""
                INSERT INTO users(email, full_name, password_hash)
                VALUES ('owner-t064@example.com', 'Owner T064', 'hash')
                RETURNING id
                """, UUID.class);
        UUID boardId = UUID.randomUUID();
        UUID workspaceId = jdbc.queryForObject("""
                INSERT INTO workspaces(name, slug, owner_id, default_board_id)
                VALUES ('Acme Workspace', 'acme-t064', ?, ?)
                RETURNING id
                """, UUID.class, userId, boardId);

        assertThat(jdbc.queryForObject(
                "SELECT default_board_id FROM workspaces WHERE id = ?", UUID.class, workspaceId))
                .isEqualTo(boardId);

        // Allowlisted Auth action persists; unlisted action rejected (23514).
        UUID eventId = jdbc.queryForObject("""
                INSERT INTO workspace_security_audit_events(
                    workspace_id, action, resource_type, resource_id, actor_kind, actor_id, changed_fields
                ) VALUES (?, 'WORKSPACE_SETTINGS_UPDATED', 'WORKSPACE', ?, 'USER', ?, 'name')
                RETURNING id
                """, UUID.class, workspaceId, workspaceId, userId);
        assertThat(eventId).isNotNull();

        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO workspace_security_audit_events(
                    workspace_id, action, resource_type, resource_id, actor_kind, actor_id
                ) VALUES (?, 'UNKNOWN_ACTION', 'WORKSPACE', ?, 'USER', ?)
                """, workspaceId, workspaceId, userId));

        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO workspace_security_audit_events(
                    workspace_id, action, resource_type, resource_id, actor_kind, actor_id
                ) VALUES (?, 'WORKSPACE_SETTINGS_UPDATED', 'WORKSPACE', ?, 'SYSTEM_GIT', NULL)
                """, workspaceId, workspaceId));

        // Anonymous 90-day erasure receipt persists; unlisted action rejected (23514).
        Instant now = Instant.now();
        UUID receiptId = jdbc.queryForObject("""
                INSERT INTO workspace_erasure_receipts(erased_on_utc, action, expires_at)
                VALUES (?, 'WORKSPACE_DELETED', ?)
                RETURNING id
                """, UUID.class, Date.valueOf(LocalDate.now(ZoneOffset.UTC)), Timestamp.from(now.plus(90, ChronoUnit.DAYS)));
        assertThat(receiptId).isNotNull();

        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO workspace_erasure_receipts(erased_on_utc, action, expires_at)
                VALUES (?, 'OTHER', ?)
                """, Date.valueOf(LocalDate.now(ZoneOffset.UTC)), Timestamp.from(now.plus(90, ChronoUnit.DAYS))));

        // Expected indexes exist across Auth, Board, and Notification tables.
        assertThat(indexNames("workspace_security_audit_events"))
                .contains("idx_ws_sec_audit_ws_created_id", "idx_ws_sec_audit_actor_id", "idx_ws_sec_audit_subject_id");
        assertThat(indexNames("workspace_erasure_receipts"))
                .contains("idx_ws_erasure_receipts_expires");
        assertThat(indexNames("board_audit_events"))
                .contains("idx_board_audit_workspace_created_id");
        assertThat(indexNames("notifications"))
                .contains("idx_notifications_workspace");

        // Deleting workspace cascades workspace_security_audit_events while preserving anonymous receipt.
        jdbc.update("DELETE FROM workspaces WHERE id = ?", workspaceId);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM workspace_security_audit_events WHERE workspace_id = ?", Long.class, workspaceId))
                .isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM workspace_erasure_receipts WHERE id = ?", Long.class, receiptId))
                .isEqualTo(1L);
    }

    @Test
    void upgradePurgesPreV20NullWorkspaceAiCiSummariesWhilePreservingScopedRows() {
        jdbc.execute("DROP SCHEMA IF EXISTS upgrade_t064 CASCADE");
        jdbc.execute("CREATE SCHEMA upgrade_t064");
        try {
            DriverManagerDataSource ds = new DriverManagerDataSource(
                    POSTGRES.getJdbcUrl() + "&currentSchema=upgrade_t064",
                    POSTGRES.getUsername(),
                    POSTGRES.getPassword());

            Flyway.configure()
                    .dataSource(ds)
                    .schemas("upgrade_t064")
                    .locations("classpath:db/migration")
                    .target("41")
                    .load()
                    .migrate();

            JdbcTemplate upgradeJdbc = new JdbcTemplate(ds);
            UUID scopedWorkspaceId = UUID.randomUUID();
            upgradeJdbc.update("""
                    INSERT INTO ai_ci_summaries(pipeline_id, summary_markdown, workspace_id)
                    VALUES ('legacy-null-ws', 'Legacy pre-V20 summary', NULL)
                    """);
            upgradeJdbc.update("""
                    INSERT INTO ai_ci_summaries(pipeline_id, summary_markdown, workspace_id)
                    VALUES ('scoped-ws', 'Scoped V20+ summary', ?)
                    """, scopedWorkspaceId);

            Flyway.configure()
                    .dataSource(ds)
                    .schemas("upgrade_t064")
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();

            assertThat(upgradeJdbc.queryForObject(
                    "SELECT COUNT(*) FROM ai_ci_summaries WHERE workspace_id IS NULL", Long.class))
                    .isZero();
            assertThat(upgradeJdbc.queryForObject(
                    "SELECT COUNT(*) FROM ai_ci_summaries WHERE pipeline_id = 'scoped-ws'", Long.class))
                    .isEqualTo(1L);
        } finally {
            jdbc.execute("DROP SCHEMA IF EXISTS upgrade_t064 CASCADE");
        }
    }

    private List<String> indexNames(String tableName) {
        return jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public' AND tablename = ?",
                String.class,
                tableName);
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
