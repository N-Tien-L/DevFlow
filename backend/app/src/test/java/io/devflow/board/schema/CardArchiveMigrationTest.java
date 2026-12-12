package io.devflow.board.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class CardArchiveMigrationTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    @Test
    void upgradesExistingCardsAndCommentsAndRetainsAuditAfterCommentRemoval() {
        var dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        Flyway.configure().dataSource(dataSource).target("24").load().migrate();
        UUID workspace = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID board = jdbc.queryForObject("""
                INSERT INTO boards(workspace_id,name) VALUES (?,'Board') RETURNING id
                """, UUID.class, workspace);
        UUID column = jdbc.queryForObject("""
                INSERT INTO columns(board_id,name,position,status_category) VALUES (?,'Todo',0,'TODO') RETURNING id
                """, UUID.class, board);
        UUID task = jdbc.queryForObject("""
                INSERT INTO tasks(column_id,title,position) VALUES (?,'Card',0) RETURNING id
                """, UUID.class, column);
        UUID comment = jdbc.queryForObject("""
                INSERT INTO task_comments(task_id,author_id,content) VALUES (?,?,'Original') RETURNING id
                """, UUID.class, task, actor);

        var migration = Flyway.configure().dataSource(dataSource).load();
        migration.migrate();
        migration.validate();

        assertThat(jdbc.queryForMap("SELECT is_archived,archived_at,archived_by FROM tasks WHERE id=?", task))
                .containsEntry("is_archived", false).containsEntry("archived_at", null)
                .containsEntry("archived_by", null);
        assertThat(jdbc.queryForMap("SELECT content,edited_at,version FROM task_comments WHERE id=?", comment))
                .containsEntry("content", "Original").containsEntry("edited_at", null).containsEntry("version", 0L);
        assertThatThrownBy(() -> jdbc.update("UPDATE tasks SET is_archived=true WHERE id=?", task))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE tasks SET archived_by=? WHERE id=?", actor, task))
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update("UPDATE tasks SET is_archived=true,archived_at=now(),archived_by=? WHERE id=?", actor, task);
        jdbc.update("UPDATE tasks SET archived_by=NULL WHERE id=?", task);
        assertThat(jdbc.queryForObject("SELECT is_archived FROM tasks WHERE id=?", Boolean.class, task)).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT indexdef FROM pg_indexes WHERE schemaname='public' AND indexname='idx_tasks_archived_list'
                """, String.class)).contains("(column_id, archived_at DESC, id)", "WHERE is_archived");

        String insertAudit = """
                INSERT INTO board_audit_events(actor_id, action, resource_type, resource_id, workspace_id, correlation_id,
                                               changed_fields, comment_id, comment_operation)
                VALUES (?,'UPDATE','TASK',?,?,?,'["comments"]',?,?)
                """;
        assertThatThrownBy(() -> jdbc.update(insertAudit, actor, task, workspace, UUID.randomUUID(), comment, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update(insertAudit, actor, task, workspace, UUID.randomUUID(), comment, "DELETE");
        jdbc.update("DELETE FROM task_comments WHERE id=?", comment);
        assertThat(jdbc.queryForObject("""
                SELECT resource_id FROM board_audit_events WHERE comment_id=? AND comment_operation='DELETE'
                """, UUID.class, comment)).isEqualTo(task);
    }
}
