package io.devflow.split.board;

import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * T-085 D4 Task 6.3: Moves all five Board TaskEventPublisher producers into the same atomic
 * PostgreSQL transaction as the Board domain write:
 * 1. task.created (destinations: ai, notification)
 * 2. task.assigned (destination: notification)
 * 3. task.status_changed (destinations: ai, notification)
 * 4. task.commented (destination: notification — mentions only, no raw comment content)
 * 5. task.watcher_subscribed (destination: notification — subscribed watcher only)
 */
public final class BoardAtomicOutboxService {

    private final DataSource boardDataSource;
    private final JdbcSplitTransportStore transportStore;

    public BoardAtomicOutboxService(DataSource boardDataSource, JdbcSplitTransportStore transportStore) {
        this.boardDataSource = boardDataSource;
        this.transportStore = transportStore;
    }

    public record WriteWithEvents(UUID resourceId, List<SplitEventEnvelope> envelopes) {
    }

    public WriteWithEvents createTaskWithOutbox(
            UUID workspaceId,
            UUID columnId,
            String title,
            UUID actorId,
            List<UUID> orderedAssigneeIds,
            UUID correlationId,
            Instant now) throws SQLException {
        try (Connection conn = boardDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                UUID taskId;
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO tasks (column_id, title, "position", assignee_id)
                        VALUES (?, ?, 0, ?)
                        RETURNING id
                        """)) {
                    ps.setObject(1, columnId);
                    ps.setString(2, title);
                    ps.setObject(3, orderedAssigneeIds.isEmpty() ? null : orderedAssigneeIds.getFirst());
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        taskId = rs.getObject(1, UUID.class);
                    }
                }
                for (int i = 0; i < orderedAssigneeIds.size(); i++) {
                    try (PreparedStatement ps = conn.prepareStatement("""
                            INSERT INTO task_assignees (task_id, user_id, position)
                            VALUES (?, ?, ?)
                            """)) {
                        ps.setObject(1, taskId);
                        ps.setObject(2, orderedAssigneeIds.get(i));
                        ps.setInt(3, i);
                        ps.executeUpdate();
                    }
                }
                String payload = "{\"taskId\":\"" + taskId
                        + "\",\"actorId\":\"" + actorId
                        + "\",\"title\":\"" + escapeJson(title) + "\"}";
                List<SplitEventEnvelope> envelopes = transportStore.enqueueInTransaction(
                        conn, "board", "task.created", workspaceId, taskId,
                        correlationId, correlationId, payload, now);
                conn.commit();
                return new WriteWithEvents(taskId, envelopes);
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    public WriteWithEvents assignTaskWithOutbox(
            UUID workspaceId,
            UUID taskId,
            UUID actorId,
            UUID addedAssigneeId,
            int position,
            UUID correlationId,
            Instant now) throws SQLException {
        try (Connection conn = boardDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO task_assignees (task_id, user_id, position)
                        VALUES (?, ?, ?)
                        ON CONFLICT (task_id, user_id) DO UPDATE SET position = EXCLUDED.position
                        """)) {
                    ps.setObject(1, taskId);
                    ps.setObject(2, addedAssigneeId);
                    ps.setInt(3, position);
                    ps.executeUpdate();
                }
                String payload = "{\"taskId\":\"" + taskId
                        + "\",\"actorId\":\"" + actorId
                        + "\",\"assigneeId\":\"" + addedAssigneeId + "\"}";
                List<SplitEventEnvelope> envelopes = transportStore.enqueueInTransaction(
                        conn, "board", "task.assigned", workspaceId, taskId,
                        correlationId, correlationId, payload, now);
                conn.commit();
                return new WriteWithEvents(taskId, envelopes);
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    public WriteWithEvents moveTaskStatusWithOutbox(
            UUID workspaceId,
            UUID taskId,
            UUID targetColumnId,
            UUID actorId,
            String toStatus,
            UUID correlationId,
            Instant now) throws SQLException {
        try (Connection conn = boardDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE tasks SET column_id = ?, version = version + 1
                        WHERE id = ?
                        """)) {
                    ps.setObject(1, targetColumnId);
                    ps.setObject(2, taskId);
                    int updated = ps.executeUpdate();
                    if (updated != 1) {
                        throw new SQLException("Task not found for move: " + taskId);
                    }
                }
                String payload = "{\"taskId\":\"" + taskId
                        + "\",\"actorId\":\"" + actorId
                        + "\",\"toStatus\":\"" + escapeJson(toStatus) + "\"}";
                List<SplitEventEnvelope> envelopes = transportStore.enqueueInTransaction(
                        conn, "board", "task.status_changed", workspaceId, taskId,
                        correlationId, correlationId, payload, now);
                conn.commit();
                return new WriteWithEvents(taskId, envelopes);
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    public WriteWithEvents commentOnTaskWithOutbox(
            UUID workspaceId,
            UUID taskId,
            UUID authorId,
            String content,
            List<UUID> mentionedUserIds,
            UUID correlationId,
            Instant now) throws SQLException {
        try (Connection conn = boardDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                UUID commentId;
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO task_comments (task_id, author_id, content)
                        VALUES (?, ?, ?)
                        RETURNING id
                        """)) {
                    ps.setObject(1, taskId);
                    ps.setObject(2, authorId);
                    ps.setString(3, content);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        commentId = rs.getObject(1, UUID.class);
                    }
                }
                // Appendix C: Scope mentions without exposing comment content
                String mentionsJson = mentionedUserIds.stream()
                        .map(id -> "\"" + id + "\"")
                        .collect(java.util.stream.Collectors.joining(",", "[", "]"));
                String payload = "{\"taskId\":\"" + taskId
                        + "\",\"commentId\":\"" + commentId
                        + "\",\"authorId\":\"" + authorId
                        + "\",\"mentionedUserIds\":" + mentionsJson + "}";
                List<SplitEventEnvelope> envelopes = transportStore.enqueueInTransaction(
                        conn, "board", "task.commented", workspaceId, taskId,
                        correlationId, correlationId, payload, now);
                conn.commit();
                return new WriteWithEvents(commentId, envelopes);
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    public WriteWithEvents subscribeWatcherWithOutbox(
            UUID workspaceId,
            UUID taskId,
            UUID watcherId,
            UUID correlationId,
            Instant now) throws SQLException {
        try (Connection conn = boardDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO task_watchers (task_id, user_id)
                        VALUES (?, ?)
                        ON CONFLICT (task_id, user_id) DO NOTHING
                        """)) {
                    ps.setObject(1, taskId);
                    ps.setObject(2, watcherId);
                    ps.executeUpdate();
                }
                // Appendix C: Do not expose other watchers
                String payload = "{\"taskId\":\"" + taskId
                        + "\",\"watcherId\":\"" + watcherId + "\"}";
                List<SplitEventEnvelope> envelopes = transportStore.enqueueInTransaction(
                        conn, "board", "task.watcher_subscribed", workspaceId, taskId,
                        correlationId, correlationId, payload, now);
                conn.commit();
                return new WriteWithEvents(taskId, envelopes);
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    private static String escapeJson(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
