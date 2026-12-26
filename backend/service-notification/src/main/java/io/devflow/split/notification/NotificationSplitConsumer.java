package io.devflow.split.notification;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.TransportBrokerAcl;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTransientException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;

/**
 * T-085 D4 Task 6.3: Durable Notification consumer for Board outbox events.
 *
 * <p>Validates typed JSON payloads strictly (quarantining malformed payloads), leaves unsupported
 * event types pending (never committing receipts for unhandled types), and performs all scoped
 * Auth/Board reads BEFORE opening the local JDBC write transaction.
 */
public final class NotificationSplitConsumer {

    private static final String CONSUMER = "notification";
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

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
     * Consumes one supported Board envelope if running.
     * - Returns {@code null} when stopped or for unsupported event types (leaves delivery pending, no receipt committed).
     * - Quarantines malformed payloads (returns {@link ConsumerDeliveryOutcome#QUARANTINED}, no receipt committed).
     * - Performs scoped cross-service reads BEFORE opening the local JDBC write transaction.
     */
    public ConsumerDeliveryOutcome consume(SplitEventEnvelope envelope, Instant now) throws SQLException {
        if (!running.get()) {
            return null;
        }
        String type = envelope.eventType();
        if (!"task.assigned".equals(type) && !"task.created".equals(type)) {
            // Leave unsupported event types unconsumed / pending; never silently commit receipts
            return null;
        }
        if (!TransportBrokerAcl.isConsumeAuthorized(CONSUMER, envelope)
                || envelope.schemaVersion() != SplitEventEnvelope.CURRENT_SCHEMA_VERSION
                || envelope.containsForbiddenPayloadContent()) {
            return transportStore.consumeInTransaction(CONSUMER, envelope, now, null);
        }

        UUID addedAssignee;
        try {
            addedAssignee = validatedAssignee(envelope);
        } catch (IllegalArgumentException ex) {
            transportStore.quarantine(CONSUMER, envelope, ex.getMessage(), 1, now);
            return ConsumerDeliveryOutcome.QUARANTINED;
        }

        Map<SplitEventEnvelope, UUID> eligibleRecipients = new HashMap<>();
        eligibleRecipients.put(envelope, resolveRecipient(envelope, addedAssignee));
        for (SplitEventEnvelope parked : transportStore.previewParkedAfter(CONSUMER, envelope)) {
            eligibleRecipients.put(parked, resolveRecipient(parked, validatedAssignee(parked)));
        }
        return transportStore.consumeInTransaction(CONSUMER, envelope, now, (conn, env) -> {
            if (!eligibleRecipients.containsKey(env)) {
                // A concurrent delivery parked this event after preflight. Roll back and retry with a fresh view.
                throw new SQLTransientException("Parked notification envelope changed during recipient preflight");
            }
            UUID recipient = eligibleRecipients.get(env);
            if (recipient != null) {
                persistTaskAssignedInbox(conn, env, recipient, now);
            }
        });
    }

    private static UUID validatedAssignee(SplitEventEnvelope envelope) {
        JsonNode payload;
        try {
            payload = MAPPER.readTree(envelope.payloadJson());
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("MALFORMED_JSON_PAYLOAD");
        }
        if (payload == null || !payload.isObject()) {
            throw new IllegalArgumentException("INVALID_PAYLOAD_OBJECT");
        }

        UUID payloadTaskId = parseUuid(payload.path("taskId").asText(null));
        if (payloadTaskId == null || !payloadTaskId.equals(envelope.aggregateId())) {
            throw new IllegalArgumentException("INVALID_OR_MISMATCHED_TASK_ID");
        }
        if ("task.created".equals(envelope.eventType())) {
            return null;
        }
        if (!"task.assigned".equals(envelope.eventType())) {
            throw new IllegalArgumentException("UNSUPPORTED_PARKED_EVENT_TYPE");
        }
        UUID assignee = parseUuid(payload.path("assigneeId").asText(null));
        if (assignee == null) {
            throw new IllegalArgumentException("MISSING_OR_INVALID_ASSIGNEE_ID");
        }
        return assignee;
    }

    private UUID resolveRecipient(SplitEventEnvelope envelope, UUID assignee) {
        if (assignee == null) {
            return null;
        }
        List<UUID> currentAssignees = scopedReadGateway.currentOrderedAssigneeIds(
                envelope.workspaceId(), envelope.aggregateId());
        return currentAssignees != null && currentAssignees.contains(assignee)
                && scopedReadGateway.isWorkspaceMember(envelope.workspaceId(), assignee) ? assignee : null;
    }

    private static void persistTaskAssignedInbox(
            Connection conn, SplitEventEnvelope env, UUID recipientId, Instant now) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO notification_receipts (event_id, recipient_id, received_at)
                VALUES (?, ?, ?)
                ON CONFLICT (event_id, recipient_id) DO NOTHING
                """)) {
            ps.setObject(1, env.eventId());
            ps.setObject(2, recipientId);
            ps.setTimestamp(3, Timestamp.from(now));
            if (ps.executeUpdate() == 0) {
                return;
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

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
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
