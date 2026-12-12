package io.devflow.board.schema;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class WorkspaceDiscoveryMigrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    @Test
    void installsTrigramSearchAndActiveAssigneeIndexesWithUsableExtension() throws Exception {
        var dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        Flyway.configure().dataSource(dataSource).target("25").load().migrate();

        UUID workspace = UUID.randomUUID();
        UUID board = jdbc.queryForObject("""
                INSERT INTO boards(workspace_id,name,is_archived) VALUES (?,'Search board',false) RETURNING id
                """, UUID.class, workspace);
        UUID column = jdbc.queryForObject("""
                INSERT INTO columns(board_id,name,position,status_category)
                VALUES (?,'Todo',0,'TODO') RETURNING id
                """, UUID.class, board);
        UUID assignee = UUID.randomUUID();
        UUID task = jdbc.queryForObject("""
                INSERT INTO tasks(column_id,title,description,position,assignee_id,due_date)
                VALUES (?,'Trigram needle card','Description needle',0,?,now()) RETURNING id
                """, UUID.class, column, assignee);

        var migration = Flyway.configure().dataSource(dataSource).load();
        migration.migrate();
        migration.validate();

        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM pg_extension WHERE extname='pg_trgm'
                """, Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT show_trgm('needle') IS NOT NULL", Boolean.class)).isTrue();

        assertThat(jdbc.queryForObject("""
                SELECT indexdef FROM pg_indexes WHERE schemaname='public'
                    AND indexname='idx_tasks_title_trgm_active'
                """, String.class))
                .contains("USING gin", "(lower((title)::text) gin_trgm_ops)", "WHERE (is_archived = false)");
        assertThat(jdbc.queryForObject("""
                SELECT indexdef FROM pg_indexes WHERE schemaname='public'
                    AND indexname='idx_tasks_description_trgm_active'
                """, String.class))
                .contains("USING gin", "lower(description) gin_trgm_ops", "WHERE (is_archived = false)");
        assertThat(jdbc.queryForObject("""
                SELECT indexdef FROM pg_indexes WHERE schemaname='public'
                    AND indexname='idx_tasks_active_assignee_due'
                """, String.class))
                .contains("(assignee_id, due_date, id)", "WHERE ((is_archived = false) AND (assignee_id IS NOT NULL))");

        String titlePlan = explain(dataSource, """
                SELECT t.id FROM tasks t
                WHERE NOT t.is_archived AND lower(t.title) LIKE '%%needle%%'
                """);
        assertThat(titlePlan).contains("idx_tasks_title_trgm_active");

        String assigneePlan = explain(dataSource, """
                SELECT t.id FROM tasks t
                WHERE t.assignee_id='%s' AND NOT t.is_archived
                ORDER BY t.due_date ASC, t.id ASC
                """.formatted(assignee));
        assertThat(assigneePlan).contains("idx_tasks_active_assignee_due");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM tasks WHERE id=?", Integer.class, task)).isEqualTo(1);
    }

    private static String explain(DriverManagerDataSource dataSource, String query) throws Exception {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("SET enable_seqscan = off");
            StringBuilder plan = new StringBuilder();
            try (ResultSet result = statement.executeQuery("EXPLAIN " + query)) {
                while (result.next()) {
                    plan.append(result.getString(1)).append('\n');
                }
            }
            return plan.toString();
        }
    }
}
