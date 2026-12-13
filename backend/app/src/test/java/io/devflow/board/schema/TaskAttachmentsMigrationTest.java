package io.devflow.board.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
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
class TaskAttachmentsMigrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    @Test
    void installsTaskAttachmentsAndDeletionOutboxWithConstraintsIndexesAndCascades() {
        var dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);

        var migration = Flyway.configure().dataSource(dataSource).load();
        migration.migrate();
        migration.validate();

        UUID workspaceId = UUID.randomUUID();
        UUID uploaderId = UUID.randomUUID();
        UUID boardId = jdbc.queryForObject("""
                INSERT INTO boards(workspace_id, name) VALUES (?, 'Attachments board') RETURNING id
                """, UUID.class, workspaceId);
        UUID columnId = jdbc.queryForObject("""
                INSERT INTO columns(board_id, name, position, status_category)
                VALUES (?, 'Todo', 0, 'TODO') RETURNING id
                """, UUID.class, boardId);
        UUID taskId = jdbc.queryForObject("""
                INSERT INTO tasks(column_id, title, position) VALUES (?, 'Task with files', 0) RETURNING id
                """, UUID.class, columnId);

        UUID attachmentId = UUID.randomUUID();
        String objectKey = "workspaces/" + workspaceId + "/tasks/" + taskId + "/" + attachmentId;
        Instant expiresAt = Instant.now().plusSeconds(300);
        jdbc.update("""
                INSERT INTO task_attachments(
                    id, task_id, workspace_id, object_key, original_filename,
                    content_type, byte_size, status, uploader_id, expires_at
                ) VALUES (?, ?, ?, ?, 'diagram.png', 'image/png', 2048, 'PENDING', ?, ?)
                """, attachmentId, taskId, workspaceId, objectKey, uploaderId, Timestamp.from(expiresAt));

        assertThat(jdbc.queryForMap("""
                SELECT original_filename, content_type, byte_size, status, created_at
                FROM task_attachments WHERE id = ?
                """, attachmentId))
                .containsEntry("original_filename", "diagram.png")
                .containsEntry("content_type", "image/png")
                .containsEntry("byte_size", 2048L)
                .containsEntry("status", "PENDING")
                .hasEntrySatisfying("created_at", value -> assertThat(value).isNotNull());

        // Unique object_key enforcement (SQLState 23505)
        assertSqlState("23505", () -> jdbc.update("""
                INSERT INTO task_attachments(
                    id, task_id, workspace_id, object_key, original_filename,
                    content_type, byte_size, status, uploader_id
                ) VALUES (?, ?, ?, ?, 'dup.png', 'image/png', 1024, 'READY', ?)
                """, UUID.randomUUID(), taskId, workspaceId, objectKey, uploaderId));

        // Positive byte_size check (SQLState 23514)
        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO task_attachments(
                    id, task_id, workspace_id, object_key, original_filename,
                    content_type, byte_size, status, uploader_id
                ) VALUES (?, ?, ?, ?, 'zero.png', 'image/png', 0, 'READY', ?)
                """, UUID.randomUUID(), taskId, workspaceId, objectKey + "-zero", uploaderId));
        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO task_attachments(
                    id, task_id, workspace_id, object_key, original_filename,
                    content_type, byte_size, status, uploader_id
                ) VALUES (?, ?, ?, ?, 'neg.png', 'image/png', -5, 'READY', ?)
                """, UUID.randomUUID(), taskId, workspaceId, objectKey + "-neg", uploaderId));

        // Allowed status values check (SQLState 23514)
        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO task_attachments(
                    id, task_id, workspace_id, object_key, original_filename,
                    content_type, byte_size, status, uploader_id
                ) VALUES (?, ?, ?, ?, 'bad.png', 'image/png', 100, 'DELETED', ?)
                """, UUID.randomUUID(), taskId, workspaceId, objectKey + "-bad", uploaderId));

        // Missing task FK rejected (SQLState 23503)
        assertSqlState("23503", () -> jdbc.update("""
                INSERT INTO task_attachments(
                    id, task_id, workspace_id, object_key, original_filename,
                    content_type, byte_size, status, uploader_id
                ) VALUES (?, ?, ?, ?, 'orphan.png', 'image/png', 100, 'READY', ?)
                """, UUID.randomUUID(), UUID.randomUUID(), workspaceId, objectKey + "-orphan", uploaderId));

        // Verify expected indexes exist
        assertThat(jdbc.queryForObject("""
                SELECT indexdef FROM pg_indexes
                WHERE schemaname = 'public' AND indexname = 'idx_task_attachments_task_status_created'
                """, String.class)).contains("(task_id, status, created_at, id)");
        assertThat(jdbc.queryForObject("""
                SELECT indexdef FROM pg_indexes
                WHERE schemaname = 'public' AND indexname = 'idx_task_attachments_workspace_status'
                """, String.class)).contains("(workspace_id, status)");
        assertThat(jdbc.queryForObject("""
                SELECT indexdef FROM pg_indexes
                WHERE schemaname = 'public' AND indexname = 'idx_task_attachments_pending_expires'
                """, String.class)).contains("(status, expires_at)", "PENDING");

        // Verify attachment_deletion_outbox defaults, constraints, and index
        UUID outboxId = jdbc.queryForObject("""
                INSERT INTO attachment_deletion_outbox(object_key, workspace_id)
                VALUES (?, ?) RETURNING id
                """, UUID.class, objectKey, workspaceId);
        assertThat(jdbc.queryForMap("""
                SELECT attempts, next_attempt_at, last_error, created_at
                FROM attachment_deletion_outbox WHERE id = ?
                """, outboxId))
                .containsEntry("attempts", 0)
                .containsEntry("last_error", null)
                .hasEntrySatisfying("next_attempt_at", value -> assertThat(value).isNotNull())
                .hasEntrySatisfying("created_at", value -> assertThat(value).isNotNull());
        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO attachment_deletion_outbox(object_key, workspace_id, attempts)
                VALUES (?, ?, -1)
                """, objectKey + "-neg-attempts", workspaceId));
        assertThat(jdbc.queryForObject("""
                SELECT indexdef FROM pg_indexes
                WHERE schemaname = 'public' AND indexname = 'idx_attachment_deletion_outbox_due'
                """, String.class)).contains("(next_attempt_at, created_at)");

        // Deleting task cascades task_attachments rows while retaining deletion outbox entries
        jdbc.update("DELETE FROM tasks WHERE id = ?", taskId);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM task_attachments WHERE task_id = ?", Long.class, taskId)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM attachment_deletion_outbox WHERE id = ?", Long.class, outboxId)).isEqualTo(1L);
    }

    private static void assertSqlState(String expectedState, Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(error -> {
                    Throwable cause = error;
                    String state = null;
                    while (cause != null) {
                        if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                            state = sql.getSQLState();
                            break;
                        }
                        cause = cause.getCause();
                    }
                    assertThat(state).isEqualTo(expectedState);
                });
    }
}
