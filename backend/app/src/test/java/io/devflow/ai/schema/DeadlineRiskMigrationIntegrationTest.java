package io.devflow.ai.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-037 (design D3, D4, D7): the AI module's completion-pace and deadline-risk flag tables. Both use raw UUIDs and no
 * foreign keys to Board or Auth tables (module-boundaries 3.2).
 */
@Testcontainers
@DisplayName("ai_task_completions / ai_deadline_risk_flags migration (PostgreSQL 17)")
class DeadlineRiskMigrationIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow")
            .withUsername("devflow")
            .withPassword("devflow");

    private final JdbcTemplate admin = new JdbcTemplate(new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));

    private String schema;
    private JdbcTemplate jdbc;

    @BeforeEach
    void migrate() {
        schema = "ai_t037_" + UUID.randomUUID().toString().replace("-", "");
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .schemas(schema)
                .defaultSchema(schema)
                .load()
                .migrate();
        String url = POSTGRES.getJdbcUrl() + (POSTGRES.getJdbcUrl().contains("?") ? "&" : "?") + "currentSchema=" + schema;
        jdbc = new JdbcTemplate(new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    @AfterEach
    void dropSchema() {
        if (schema != null && schema.matches("ai_t037_[0-9a-f]{32}")) {
            admin.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    @Test
    void completionsAreKeyedByTaskAndIndexedForThePaceQuery() {
        assertThat(primaryKeyColumns("ai_task_completions")).containsExactly("task_id");
        assertThat(indexDefinition("ai_task_completions", "idx_ai_task_completions_workspace_completed"))
                .contains("(workspace_id, completed_at)");
        assertThat(notNullColumns("ai_task_completions"))
                .containsExactlyInAnyOrder("task_id", "workspace_id", "completed_at");
    }

    @Test
    void flagsAreKeyedByTaskDueDateAndAssigneeWithAWorkspaceIndex() {
        assertThat(primaryKeyColumns("ai_deadline_risk_flags")).containsExactly("task_id", "due_date", "assignee_id");
        assertThat(indexDefinition("ai_deadline_risk_flags", "idx_ai_deadline_risk_flags_workspace"))
                .contains("(workspace_id)");
        assertThat(notNullColumns("ai_deadline_risk_flags")).containsExactlyInAnyOrder(
                "task_id", "due_date", "assignee_id", "workspace_id", "severity", "severity_rank", "flagged_at");
    }

    @Test
    void severityIsCheckedAndMatchesItsRank() {
        insertFlag("HIGH", 3);
        assertThatThrownBy(() -> insertFlag("CRITICAL", 4)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertFlag("LOW", 3)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void noForeignKeysToOtherModulesTables() {
        Integer foreignKeys = jdbc.queryForObject("SELECT count(*) FROM information_schema.table_constraints "
                + "WHERE table_schema = ? AND constraint_type = 'FOREIGN KEY' "
                + "AND table_name IN ('ai_task_completions', 'ai_deadline_risk_flags')", Integer.class, schema);
        assertThat(foreignKeys).isZero();
    }

    private void insertFlag(String severity, int rank) {
        jdbc.update("INSERT INTO ai_deadline_risk_flags (task_id, due_date, assignee_id, workspace_id, severity, "
                        + "severity_rank, flagged_at) VALUES (?, ?, ?, ?, ?, ?, ?)", UUID.randomUUID(),
                Timestamp.from(Instant.parse("2026-12-03T10:00:00Z")), UUID.randomUUID(), UUID.randomUUID(),
                severity, rank,
                Timestamp.from(Instant.now()));
    }

    private List<String> primaryKeyColumns(String table) {
        return jdbc.queryForList("SELECT kcu.column_name FROM information_schema.table_constraints tc "
                + "JOIN information_schema.key_column_usage kcu ON kcu.constraint_name = tc.constraint_name "
                + "AND kcu.table_schema = tc.table_schema "
                + "WHERE tc.table_schema = ? AND tc.table_name = ? AND tc.constraint_type = 'PRIMARY KEY' "
                + "ORDER BY kcu.ordinal_position", String.class, schema, table);
    }

    private List<String> notNullColumns(String table) {
        return jdbc.queryForList("SELECT column_name FROM information_schema.columns "
                + "WHERE table_schema = ? AND table_name = ? AND is_nullable = 'NO'", String.class, schema, table);
    }

    private String indexDefinition(String table, String index) {
        return jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE schemaname = ? AND tablename = ? "
                + "AND indexname = ?", String.class, schema, table, index);
    }
}
