package io.devflow.split.notification;

import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;

/**
 * T-085 D4 Task 6.3: Durable Notification consumer for Board outbox events.
 *
 * <p>In one local transaction records transport receipt, cursor, notification_receipts, and
 * notifications inbox rows after rechecking workspace membership and current assignment list.
 * Supports stop()/start() to prove outbox retention and idempotent replay across restarts.
 */
public final class NotificationSplitConsumer {

    private static final Pattern ASSIGNEE_ID_PATTERN = Pattern.compile("\"assigneeId\"\\s*:\\s*\"([0-9a-fA-F-]+)\"");

    private final DataSource notificationDataSource;
    private final JdbcSplitTransportStore transportStore;
    private final NotificationScopedReadGateway scopedReadGateway;
    private final AtomicBoolean running = new AtomicBoolean(true);

    public record InboxItem(UUID id, UUID eventId, UUID recipientId, UUID workspaceId, String type, String title, UUID referenceId) {
    }

    public NotificationSplitConsumer(
            DataSource notificationDataSource,
            JdbcSplitTransportStore transportStore,
            NotificationScopedReadGateway scopedReadGateway) {
        this.notificationDataSource = notificationDataSource;
        this.transportStore = transportStore;
        this.scopedReadGateway = scopedReadGateway;
    }

    public void stop() {
        running.set(false);
    }

    public void start() {
        running.set(true);
    }

    public boolean isRunning() {
        return running.get();
    }

    /**
     * Consumes one Board envelope if the consumer is running; returns null when stopped (unconsumed).
     */
    public ConsumerDeliveryOutcome consume(SplitEventEnvelope envelope, Instant now) throws SQLException {
        if (!running.get()) {
            return null;
        }
        return transportStore.consumeInTransaction("notification", envelope, now, (conn, env) -> {
            if ("task.assigned".equals(env.eventType())) {
                handleTaskAssigned(conn, env, now);
            }
        });
    }

    private void handleTaskAssigned(Connection conn, SplitEventEnvelope env, Instant now) throws SQLException {
        Matcher m = ASSIGNEE_ID_PATTERN.matcher(env.payloadJson());
        if (!m.find()) {
            return;
        }
        UUID addedAssignee = UUID.fromString(m.group(1));

        // Design Appendix A: recheck membership in current ordered assignment list & ignore removed assignees
        List<UUID> currentAssignees = scopedReadGateway.currentOrderedAssigneeIds(env.workspaceId(), env.aggregateId());
        Set<UUID> eligibleRecipients = new LinkedHashSet<>();
        if (currentAssignees.contains(addedAssignee)
                && scopedReadGateway.isWorkspaceMember(env.workspaceId(), addedAssignee)) {
            eligibleRecipients.add(addedAssignee);
        }

        for (UUID recipientId : eligibleRecipients) {
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO notification_receipts (event_id, recipient_id, received_at)
                    VALUES (?, ?, ?)
                    ON CONFLICT (event_id, recipient_id) DO NOTHING
                    """)) {
                ps.setObject(1, env.eventId());
                ps.setObject(2, recipientId);
                ps.setTimestamp(3, Timestamp.from(now));
                int inserted = ps.executeUpdate();
                if (inserted == 0) {
                    continue;
                }
            }
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO notifications (
                        event_id, recipient_id, workspace_id, type, title, content, reference_id, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                ps.setObject(1, env.eventId());
                ps.setObject(2, recipientId);
                ps.setObject(3, env.workspaceId());
                ps.setString(4, "TASK_ASSIGNED");
                ps.setString(5, "Task assigned");
                ps.setString(6, "You were assigned to a task.");
                ps.setObject(7, env.aggregateId());
                ps.setTimestamp(8, Timestamp.from(now));
                ps.executeUpdate();
            }
        }
    }

    public List<InboxItem> listInboxForRecipient(UUID workspaceId, UUID recipientId) throws SQLException {
        List<InboxItem> items = new ArrayList<>();
        try (Connection conn = notificationDataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement("""
                        SELECT id, event_id, recipient_id, workspace_id, type, title, reference_id
                        FROM notifications
                        WHERE workspace_id = ? AND recipient_id = ?
                        ORDER BY created_at ASC
                        """)) {
            ps.setObject(1, workspaceId);
            ps.setObject(2, recipientId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    items.add(new InboxItem(
                            rs.getObject(1, UUID.class),
                            rs.getObject(2, UUID.class),
                            rs.getObject(3, UUID.class),
                            rs.getObject(4, UUID.class),
                            rs.getString(5),
                            rs.getString(6),
                            rs.getObject(7, UUID.class)));
                }
            }
        }
        return items;
    }

    public long countAllNotifications() throws SQLException {
        return countTable("notifications");
    }

    public long countAllReceipts() throws SQLException {
        return countTable("notification_receipts");
    }

    private long countTable(String table) throws SQLException {
        try (Connection conn = notificationDataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement("SELECT count(*) FROM " + table);
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
