package io.devflow.split.board;

import io.devflow.auth.api.AuthApi;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * T-085 D4 Task 6.3: Moves all five Board TaskEventPublisher producers into the same atomic
 * PostgreSQL transaction as the Board domain write, enforcing workspace, board, column, and
 * optimistic-version ownership checks before any mutation or outbox enqueue.
 */
public final class BoardAtomicOutboxService {

    private final DataSource boardDataSource;
    private final JdbcSplitTransportStore transportStore;
    private final AuthApi authApi;

    public BoardAtomicOutboxService(DataSource boardDataSource, JdbcSplitTransportStore transportStore) {
        this(boardDataSource, transportStore, null);
    }

    public BoardAtomicOutboxService(DataSource boardDataSource, JdbcSplitTransportStore transportStore, AuthApi authApi) {
        this.boardDataSource = boardDataSource;
        this.transportStore = transportStore;
        this.authApi = authApi;
    }

    public record WriteWithEvents(UUID resourceId, long version, List<SplitEventEnvelope> envelopes) {
    }

    public WriteWithEvents createTaskWithOutbox(
            UUID workspaceId,
            UUID columnId,
            String title,
            UUID actorId,
            List<UUID> orderedAssigneeIds,
            UUID correlationId,
            Instant now) throws SQLException {
        List<UUID> assignees = BoardSplitJdbcStore.distinctNonNull(orderedAssigneeIds);
        requireWorkspaceMembers(workspaceId, assignees);
        try (Connection conn = boardDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                requireColumnOwnedByWorkspace(conn, columnId, workspaceId);
                UUID taskId;
                long version;
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO tasks (column_id, title, "position", assignee_id, version, is_archived)
                        VALUES (?, ?, 0, ?, 1, false)
                        RETURNING id, version
                        """)) {
                    ps.setObject(1, columnId);
                    ps.setString(2, title);
                    ps.setObject(3, assignees.isEmpty() ? null : assignees.getFirst());
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        taskId = rs.getObject(1, UUID.class);
                        version = rs.getLong(2);
                    }
                }
                for (int i = 0; i < assignees.size(); i++) {
                    try (PreparedStatement ps = conn.prepareStatement("""
                            INSERT INTO task_assignees (task_id, user_id, position)
                            VALUES (?, ?, ?)
                            """)) {
                        ps.setObject(1, taskId);
                        ps.setObject(2, assignees.get(i));
                        ps.setInt(3, i);
                        ps.executeUpdate();
                    }
                }
                String payload = "{\"taskId\":\"" + taskId
                        + "\",\"actorId\":\"" + actorId
                        + "\",\"title\":\"" + escapeJson(title) + "\"}";
                List<SplitEventEnvelope> envelopes = new ArrayList<>(transportStore.enqueueInTransaction(
                        conn, "board", "task.created", workspaceId, taskId,
                        correlationId, correlationId, payload, now));
                for (UUID assigneeId : assignees) {
                    envelopes.addAll(enqueueAssigned(conn, workspaceId, taskId, actorId, assigneeId, correlationId, now));
                }
                conn.commit();
                return new WriteWithEvents(taskId, version, List.copyOf(envelopes));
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
        requireWorkspaceMembers(workspaceId, List.of(addedAssigneeId));
        try (Connection conn = boardDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                long version = requireTaskOwnedByWorkspace(conn, taskId, workspaceId).version();
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO task_assignees (task_id, user_id, position)
                        VALUES (?, ?, ?)
                        ON CONFLICT (task_id, user_id) DO NOTHING
                        """)) {
                    ps.setObject(1, taskId);
                    ps.setObject(2, addedAssigneeId);
                    ps.setInt(3, position);
                    if (ps.executeUpdate() == 0) {
                        conn.commit();
                        return new WriteWithEvents(taskId, version, List.of());
                    }
                }
                List<SplitEventEnvelope> envelopes = enqueueAssigned(
                        conn, workspaceId, taskId, actorId, addedAssigneeId, correlationId, now);
                conn.commit();
                return new WriteWithEvents(taskId, version, envelopes);
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    private void requireWorkspaceMembers(UUID workspaceId, List<UUID> assigneeIds) throws SQLException {
        if (!BoardSplitJdbcStore.assigneesAreWorkspaceMembers(authApi, workspaceId, assigneeIds)) {
            throw new SQLException(BoardSplitJdbcStore.CODE_ASSIGNEE_NOT_MEMBER);
        }
    }

    private List<SplitEventEnvelope> enqueueAssigned(
            Connection conn, UUID workspaceId, UUID taskId, UUID actorId, UUID assigneeId,
            UUID correlationId, Instant now) throws SQLException {
        String payload = "{\"taskId\":\"" + taskId
                + "\",\"actorId\":\"" + actorId
                + "\",\"assigneeId\":\"" + assigneeId + "\"}";
        return transportStore.enqueueInTransaction(
                conn, "board", "task.assigned", workspaceId, taskId, correlationId, correlationId, payload, now);
    }

    public WriteWithEvents moveTaskStatusWithOutbox(
            UUID workspaceId,
            UUID taskId,
            UUID targetColumnId,
            long expectedVersion,
            UUID actorId,
            String toStatus,
            UUID correlationId,
            Instant now) throws SQLException {
        try (Connection conn = boardDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                TaskOwnership task = requireTaskOwnedByWorkspace(conn, taskId, workspaceId);
                UUID targetBoardId = requireColumnOwnedByWorkspace(conn, targetColumnId, workspaceId);
                if (!task.boardId().equals(targetBoardId)) {
                    throw new SQLException("Cross-board task move denied");
                }
                if (task.version() != expectedVersion) {
                    throw new SQLException("Optimistic lock conflict: expected version "
                            + expectedVersion + " but found " + task.version());
                }
                long nextVersion;
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE tasks SET column_id = ?, version = version + 1
                        WHERE id = ? AND version = ? AND is_archived = false
                        RETURNING version
                        """)) {
                    ps.setObject(1, targetColumnId);
                    ps.setObject(2, taskId);
                    ps.setLong(3, expectedVersion);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new SQLException("Optimistic lock conflict or missing task: " + taskId);
                        }
                        nextVersion = rs.getLong(1);
                    }
                }
                String payload = "{\"taskId\":\"" + taskId
                        + "\",\"actorId\":\"" + actorId
                        + "\",\"toStatus\":\"" + escapeJson(toStatus) + "\"}";
                List<SplitEventEnvelope> envelopes = transportStore.enqueueInTransaction(
                        conn, "board", "task.status_changed", workspaceId, taskId,
                        correlationId, correlationId, payload, now);
                conn.commit();
                return new WriteWithEvents(taskId, nextVersion, envelopes);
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
                long version = requireTaskOwnedByWorkspace(conn, taskId, workspaceId).version();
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
                return new WriteWithEvents(commentId, version, envelopes);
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
                long version = requireTaskOwnedByWorkspace(conn, taskId, workspaceId).version();
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO task_watchers (task_id, user_id)
                        VALUES (?, ?)
                        ON CONFLICT (task_id, user_id) DO NOTHING
                        """)) {
                    ps.setObject(1, taskId);
                    ps.setObject(2, watcherId);
                    ps.executeUpdate();
                }
                String payload = "{\"taskId\":\"" + taskId
                        + "\",\"watcherId\":\"" + watcherId + "\"}";
                List<SplitEventEnvelope> envelopes = transportStore.enqueueInTransaction(
                        conn, "board", "task.watcher_subscribed", workspaceId, taskId,
                        correlationId, correlationId, payload, now);
                conn.commit();
                return new WriteWithEvents(taskId, version, envelopes);
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    private record TaskOwnership(UUID boardId, long version) {
    }

    private static TaskOwnership requireTaskOwnedByWorkspace(Connection conn, UUID taskId, UUID workspaceId)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT b.id, t.version
                FROM public.tasks t
                JOIN public.columns c ON c.id = t.column_id
                JOIN public.boards b ON b.id = c.board_id
                WHERE t.id = ? AND b.workspace_id = ? AND b.is_archived = false AND t.is_archived = false
                FOR UPDATE OF t
                """)) {
            ps.setObject(1, taskId);
            ps.setObject(2, workspaceId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException("Task not found or foreign workspace denied: " + taskId);
                }
                return new TaskOwnership(rs.getObject(1, UUID.class), rs.getLong(2));
            }
        }
    }

    private static UUID requireColumnOwnedByWorkspace(Connection conn, UUID columnId, UUID workspaceId)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT b.id
                FROM public.columns c
                JOIN public.boards b ON b.id = c.board_id
                WHERE c.id = ? AND b.workspace_id = ? AND b.is_archived = false
                """)) {
            ps.setObject(1, columnId);
            ps.setObject(2, workspaceId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException("Column not found or foreign workspace denied: " + columnId);
                }
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static String escapeJson(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
