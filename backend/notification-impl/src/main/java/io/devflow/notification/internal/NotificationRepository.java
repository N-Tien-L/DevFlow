package io.devflow.notification.internal;

import io.devflow.notification.api.NotificationResponse;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** All reads and mutations are scoped by the authenticated recipient. */
@Repository
public class NotificationRepository {
    private final JdbcTemplate jdbc;
    public NotificationRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public boolean insert(UUID recipientId, NotificationResponse notification) {
        return jdbc.update("""
                INSERT INTO notifications
                    (id, event_id, recipient_id, workspace_id, type, title, content, reference_id, created_at, details)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                ON CONFLICT (event_id, recipient_id) DO NOTHING
                """, notification.id(), notification.eventId(), recipientId, notification.workspaceId(),
                notification.type(), notification.title(), notification.content(), notification.referenceId(),
                Timestamp.from(notification.createdAt()), NotificationDetailsJson.write(notification.details())) == 1;
    }
    public List<NotificationResponse> list(UUID recipientId, int page, int size) {
        return jdbc.query("""
                SELECT * FROM notifications WHERE recipient_id = ?
                ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?
                """, NotificationRepository::map, recipientId, size + 1, (long) page * size);
    }
    public long unreadCount(UUID recipientId) {
        return jdbc.queryForObject("SELECT count(*) FROM notifications WHERE recipient_id = ? AND read_at IS NULL",
                Long.class, recipientId);
    }
    public Optional<NotificationResponse> find(UUID recipientId, UUID id) {
        return jdbc.query("SELECT * FROM notifications WHERE recipient_id = ? AND id = ?",
                NotificationRepository::map, recipientId, id).stream().findFirst();
    }
    public void markRead(UUID recipientId, UUID id, Instant now) {
        jdbc.update("UPDATE notifications SET read_at = ? WHERE recipient_id = ? AND id = ? AND read_at IS NULL",
                Timestamp.from(now), recipientId, id);
    }
    public int markAllRead(UUID recipientId, Instant now) {
        return jdbc.update("UPDATE notifications SET read_at = ? WHERE recipient_id = ? AND read_at IS NULL",
                Timestamp.from(now), recipientId);
    }
    public int deleteOwned(UUID recipientId, UUID id) {
        return jdbc.update("DELETE FROM notifications WHERE recipient_id = ? AND id = ?", recipientId, id);
    }
    /** The workspaces that an item names: its own, and those of the tasks in a collected deadline alert. */
    private static final String NAMED = """
            (SELECT workspace_id AS named UNION ALL SELECT (task->>'workspaceId')::uuid
             FROM jsonb_array_elements(coalesce(details->'tasks', '[]'::jsonb)) task)""";
    // The split owner limits every inbox operation to the workspaces the recipient can still access.
    private static final String ACCESSIBLE = " AND NOT EXISTS (SELECT 1 FROM " + NAMED
            + " workspaces WHERE named IS NOT NULL AND NOT named = ANY(string_to_array(?, ',')::uuid[]))";

    List<UUID> workspacesOf(UUID recipientId) {
        return jdbc.queryForList("SELECT DISTINCT named FROM notifications, LATERAL " + NAMED
                + " workspaces WHERE recipient_id = ? AND named IS NOT NULL", UUID.class, recipientId);
    }
    /** Empty when the item is not the recipient's; an item without a workspace yields a null element. */
    List<UUID> workspacesOf(UUID recipientId, UUID id) {
        return jdbc.queryForList("SELECT named FROM notifications, LATERAL " + NAMED
                + " workspaces WHERE recipient_id = ? AND id = ?", UUID.class, recipientId, id);
    }
    List<NotificationResponse> listAccessible(UUID recipientId, String workspaces, int page, int size) {
        return jdbc.query("SELECT * FROM notifications WHERE recipient_id = ?" + ACCESSIBLE
                + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?",
                NotificationRepository::map, recipientId, workspaces, size + 1, (long) page * size);
    }
    long unreadCountAccessible(UUID recipientId, String workspaces) {
        return jdbc.queryForObject("SELECT count(*) FROM notifications WHERE recipient_id = ? AND read_at IS NULL"
                + ACCESSIBLE, Long.class, recipientId, workspaces);
    }
    Optional<NotificationResponse> findAccessible(UUID recipientId, String workspaces, UUID id) {
        return jdbc.query("SELECT * FROM notifications WHERE recipient_id = ?" + ACCESSIBLE + " AND id = ?",
                NotificationRepository::map, recipientId, workspaces, id).stream().findFirst();
    }
    void markReadAccessible(UUID recipientId, String workspaces, UUID id, Instant now) {
        jdbc.update("UPDATE notifications SET read_at = ? WHERE recipient_id = ?" + ACCESSIBLE
                + " AND id = ? AND read_at IS NULL", Timestamp.from(now), recipientId, workspaces, id);
    }
    int markAllReadAccessible(UUID recipientId, String workspaces, Instant now) {
        return jdbc.update("UPDATE notifications SET read_at = ? WHERE recipient_id = ?" + ACCESSIBLE
                + " AND read_at IS NULL", Timestamp.from(now), recipientId, workspaces);
    }
    int deleteAccessible(UUID recipientId, String workspaces, UUID id) {
        return jdbc.update("DELETE FROM notifications WHERE recipient_id = ?" + ACCESSIBLE + " AND id = ?",
                recipientId, workspaces, id);
    }
    public int deleteBatch(Instant cutoff, int limit) {
        return jdbc.update("""
                DELETE FROM notifications WHERE id IN
                    (SELECT id FROM notifications WHERE created_at < ? ORDER BY created_at, id LIMIT ?)
                """, Timestamp.from(cutoff), limit);
    }
    public int deleteByWorkspaceId(UUID workspaceId) {
        return jdbc.update("DELETE FROM notifications WHERE workspace_id = ?", workspaceId);
    }
    private static NotificationResponse map(ResultSet rs, int row) throws SQLException {
        Timestamp readAt = rs.getTimestamp("read_at");
        return new NotificationResponse(rs.getObject("id", UUID.class), rs.getObject("event_id", UUID.class),
                rs.getObject("workspace_id", UUID.class), rs.getString("type"), rs.getString("title"),
                rs.getString("content"), rs.getObject("reference_id", UUID.class), readAt != null,
                rs.getTimestamp("created_at").toInstant(), readAt == null ? null : readAt.toInstant(),
                NotificationDetailsJson.read(rs.getString("details")));
    }
}
