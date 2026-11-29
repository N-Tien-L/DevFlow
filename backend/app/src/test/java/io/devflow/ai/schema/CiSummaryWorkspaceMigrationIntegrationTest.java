package io.devflow.ai.schema;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-035 (design D3, D7): {@code ai_ci_summaries} records the workspace a summary belongs to, so the MCP
 * {@code lookupCiFailure} tool can be scoped by workspace. Additive: legacy rows keep {@code workspace_id = NULL}.
 */
@Testcontainers
@DisplayName("ai_ci_summaries.workspace_id migration (PostgreSQL 17)")
class CiSummaryWorkspaceMigrationIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow")
            .withUsername("devflow")
            .withPassword("devflow");

    private final JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));

    private String schema;

    @BeforeEach
    void migrate() {
        schema = "ai_t035_" + UUID.randomUUID().toString().replace("-", "");
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .schemas(schema)
                .defaultSchema(schema)
                .load()
                .migrate();
    }

    @Test
    void addsANullableWorkspaceIdColumn() {
        Map<String, Object> column = jdbc.queryForMap("SELECT data_type, is_nullable FROM information_schema.columns "
                + "WHERE table_schema = ? AND table_name = 'ai_ci_summaries' AND column_name = 'workspace_id'", schema);

        assertThat(column).containsEntry("data_type", "uuid").containsEntry("is_nullable", "YES");
    }

    @Test
    void indexesWorkspaceThenPipeline() {
        String definition = jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE schemaname = ? "
                        + "AND tablename = 'ai_ci_summaries' AND indexname = 'idx_ai_ci_summaries_workspace_pipeline'",
                String.class, schema);

        assertThat(definition).contains("(workspace_id, pipeline_id)");
    }

    @Test
    void recordsTheProviderRunIdAndAttempt() {
        Map<String, Object> runId = jdbc.queryForMap("SELECT data_type, is_nullable FROM information_schema.columns "
                + "WHERE table_schema = ? AND table_name = 'ai_ci_summaries' AND column_name = 'provider_run_id'", schema);
        Map<String, Object> attempt = jdbc.queryForMap("SELECT data_type, is_nullable FROM information_schema.columns "
                + "WHERE table_schema = ? AND table_name = 'ai_ci_summaries' AND column_name = 'run_attempt'", schema);
        String definition = jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE schemaname = ? "
                        + "AND tablename = 'ai_ci_summaries' AND indexname = 'idx_ai_ci_summaries_workspace_run'",
                String.class, schema);

        assertThat(runId).containsEntry("data_type", "character varying").containsEntry("is_nullable", "YES");
        assertThat(attempt).containsEntry("data_type", "integer").containsEntry("is_nullable", "YES");
        assertThat(definition).contains("(workspace_id, provider_run_id)");
    }

    @Test
    void legacyAndScopedRowsCoexist() {
        UUID workspaceId = UUID.randomUUID();
        jdbc.update("INSERT INTO " + schema + ".ai_ci_summaries (pipeline_id, summary_markdown) VALUES ('legacy', 's')");
        jdbc.update("INSERT INTO " + schema + ".ai_ci_summaries (pipeline_id, summary_markdown, workspace_id) "
                + "VALUES ('scoped', 's', ?)", workspaceId);

        assertThat(jdbc.queryForObject("SELECT workspace_id FROM " + schema + ".ai_ci_summaries "
                + "WHERE pipeline_id = 'legacy'", UUID.class)).isNull();
        assertThat(jdbc.queryForObject("SELECT workspace_id FROM " + schema + ".ai_ci_summaries "
                + "WHERE pipeline_id = 'scoped'", UUID.class)).isEqualTo(workspaceId);
    }
}
