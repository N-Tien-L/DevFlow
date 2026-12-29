package io.devflow.split.transport;

import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.EventClassification;
import io.devflow.split.contract.transport.ReplayAuthorization;
import io.devflow.split.contract.transport.ReplayResult;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * PostgreSQL 17 JDBC persistence for local split transport tables (V55–V58, design.md §3–§4).
 *
 * <p>Implements:
 * - Attempt-fenced destination confirms (stale workers cannot confirm after lease expiry)
 * - Serialized parent completion via {@code SELECT ... FOR UPDATE} on {@code split_transport_outbox}
 * - Stream cursor initialization + row locking before sequence checks (prevents seq-2 park race)
 * - Redacted poison payloads in quarantine and atomic replay audit of actual outcomes
 */
public final class JdbcSplitTransportStore {

    public static final String REDACTED_POISON_PAYLOAD = "{\"redacted\":true,\"reason\":\"FORBIDDEN_PAYLOAD_REDACTED\"}";
    private static final String MALFORMED_JSON_PAYLOAD = "{\"malformedJson\":true,\"reason\":\"INVALID_JSON_SYNTAX\"}";

    public record ClaimedDelivery(
            UUID deliveryId,
            String leaseOwner,
            int attemptCount,
            Instant leaseExpiresAt,
            SplitEventEnvelope envelope) {
    }

    /** The owner's normal consumer, which applies its effect through {@link #consumeInTransaction}. */
    @FunctionalInterface
    public interface Redelivery {
        ConsumerDeliveryOutcome deliver(SplitEventEnvelope envelope, Instant now) throws SQLException;
    }

    private static final class ActiveReplay {
        private final String consumer;
        private final UUID eventId;
        private final ReplayAuthorization auth;
        private ReplayResult result;

        private ActiveReplay(String consumer, UUID eventId, ReplayAuthorization auth) {
            this.consumer = consumer;
            this.eventId = eventId;
            this.auth = auth;
        }

        private boolean matches(String consumer, UUID eventId) {
            return this.consumer.equals(consumer) && this.eventId.equals(eventId);
        }
    }

    private final DataSource dataSource;
    private final String expectedOperatorToken;
    private final ThreadLocal<ActiveReplay> activeReplay = new ThreadLocal<>();

    public JdbcSplitTransportStore(DataSource dataSource, String expectedOperatorToken) {
        this.dataSource = dataSource;
        this.expectedOperatorToken = (expectedOperatorToken == null || expectedOperatorToken.isBlank())
                ? null
                : expectedOperatorToken.trim();
    }

    /**
     * Atomically writes outbox parent, monotonic sequence per destination, and per-destination PENDING rows
     * using the caller's existing SQL transaction connection.
     */
    public List<SplitEventEnvelope> enqueueInTransaction(
            Connection conn,
            String producer,
            String eventType,
            UUID workspaceId,
            UUID aggregateId,
            UUID correlationId,
            UUID causationId,
            String payloadJson,
            Instant occurredAt) throws SQLException {
        EventClassification classification = TransportBrokerAcl.requirePublishAuthorized(producer, eventType);
        UUID eventId = UUID.randomUUID();
        List<SplitEventEnvelope> envelopes = new ArrayList<>();

        for (String destination : classification.destinations()) {
            long seq = classification.isDurableBrokerEvent()
                    ? nextSequence(conn, producer, workspaceId, aggregateId, destination)
                    : 0L;
            SplitEventEnvelope envelope = new SplitEventEnvelope(
                    eventId,
                    classification.wireName(),
                    SplitEventEnvelope.CURRENT_SCHEMA_VERSION,
                    occurredAt,
                    correlationId,
                    causationId,
                    workspaceId,
                    aggregateId,
                    producer,
                    destination,
                    seq,
                    payloadJson);
            if (envelope.containsForbiddenPayloadContent()) {
                throw new IllegalArgumentException("Forbidden payload content: " + envelope.redactedSummary());
            }
            envelopes.add(envelope);
        }

        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO split_transport_outbox (
                    event_id, event_type, schema_version, occurred_at,
                    correlation_id, causation_id, workspace_id, aggregate_id,
                    producer, payload_json, status
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, 'PENDING')
                """)) {
            ps.setObject(1, eventId);
            ps.setString(2, classification.wireName());
            ps.setInt(3, SplitEventEnvelope.CURRENT_SCHEMA_VERSION);
            ps.setTimestamp(4, Timestamp.from(occurredAt));
            ps.setObject(5, correlationId);
            ps.setObject(6, causationId);
            ps.setObject(7, workspaceId);
            ps.setObject(8, aggregateId);
            ps.setString(9, producer);
            ps.setString(10, payloadJson);
            ps.executeUpdate();
        }

        for (SplitEventEnvelope envelope : envelopes) {
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO split_transport_deliveries (
                        event_id, destination, sequence_number, status
                    ) VALUES (?, ?, ?, 'PENDING')
                    """)) {
                ps.setObject(1, eventId);
                ps.setString(2, envelope.destination());
                ps.setLong(3, envelope.sequenceNumber());
                ps.executeUpdate();
            }
        }
        return List.copyOf(envelopes);
    }

    private static long nextSequence(
            Connection conn, String producer, UUID workspaceId, UUID aggregateId, String destination)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO split_transport_sequences (producer, workspace_id, aggregate_id, destination, last_sequence)
                VALUES (?, ?, ?, ?, 1)
                ON CONFLICT (producer, workspace_id, aggregate_id, destination)
                DO UPDATE SET last_sequence = split_transport_sequences.last_sequence + 1
                RETURNING last_sequence
                """)) {
            ps.setString(1, producer);
            ps.setObject(2, workspaceId);
            ps.setObject(3, aggregateId);
            ps.setString(4, destination);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    /**
     * Claims pending deliveries with attempt fencing metadata.
     */
    public List<ClaimedDelivery> claimPendingDeliveryAttempts(
            String workerId, Instant now, Duration leaseDuration, String destinationFilter) throws SQLException {
        return claimPendingDeliveryAttempts(workerId, now, leaseDuration, destinationFilter, Integer.MAX_VALUE);
    }

    List<ClaimedDelivery> claimPendingDeliveryAttempts(
            String workerId, Instant now, Duration leaseDuration, String destinationFilter, int limit) throws SQLException {
        List<ClaimedDelivery> claimed = new ArrayList<>();
        Instant expiresAt = now.plus(leaseDuration);
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                String sql = """
                        SELECT d.id, d.attempt_count, o.event_id, o.event_type, o.schema_version, o.occurred_at,
                               o.correlation_id, o.causation_id, o.workspace_id, o.aggregate_id,
                               o.producer, d.destination, d.sequence_number, o.payload_json::text
                        FROM split_transport_deliveries d
                        JOIN split_transport_outbox o ON o.event_id = d.event_id
                        WHERE d.status = 'PENDING'
                          AND (d.lease_expires_at IS NULL OR d.lease_expires_at <= ?)
                          AND (CAST(? AS text) IS NULL OR d.destination = ?)
                        ORDER BY d.sequence_number ASC, d.created_at ASC
                        FOR UPDATE OF d SKIP LOCKED
                        LIMIT ?
                        """;
                try (PreparedStatement ps = conn.prepareStatement(sql)) {
                    ps.setTimestamp(1, Timestamp.from(now));
                    ps.setString(2, destinationFilter);
                    ps.setString(3, destinationFilter);
                    ps.setInt(4, limit);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            UUID deliveryId = rs.getObject(1, UUID.class);
                            int nextAttempt = rs.getInt(2) + 1;
                            SplitEventEnvelope env = new SplitEventEnvelope(
                                    rs.getObject(3, UUID.class),
                                    rs.getString(4),
                                    rs.getInt(5),
                                    rs.getTimestamp(6).toInstant(),
                                    rs.getObject(7, UUID.class),
                                    rs.getObject(8, UUID.class),
                                    rs.getObject(9, UUID.class),
                                    rs.getObject(10, UUID.class),
                                    rs.getString(11),
                                    rs.getString(12),
                                    rs.getLong(13),
                                    rs.getString(14));
                            claimed.add(new ClaimedDelivery(deliveryId, workerId, nextAttempt, expiresAt, env));
                        }
                    }
                }
                try (PreparedStatement upd = conn.prepareStatement("""
                        UPDATE split_transport_deliveries
                        SET lease_owner = ?, lease_expires_at = ?, attempt_count = ?
                        WHERE id = ?
                        """)) {
                    for (ClaimedDelivery item : claimed) {
                        upd.setString(1, item.leaseOwner());
                        upd.setTimestamp(2, Timestamp.from(item.leaseExpiresAt()));
                        upd.setInt(3, item.attemptCount());
                        upd.setObject(4, item.deliveryId());
                        upd.addBatch();
                    }
                    upd.executeBatch();
                }
                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        }
        return claimed;
    }

    boolean recordPublishFailure(
            ClaimedDelivery claim, String reason, Instant now, Instant retryAt) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT event_id FROM split_transport_outbox WHERE event_id = ? FOR UPDATE
                        """)) {
                    ps.setObject(1, claim.envelope().eventId());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            conn.rollback();
                            return false;
                        }
                    }
                }
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE split_transport_deliveries
                        SET status = ?, last_error = ?, lease_owner = NULL, lease_expires_at = ?
                        WHERE id = ? AND status = 'PENDING' AND lease_owner = ?
                              AND attempt_count = ? AND lease_expires_at > ?
                        """)) {
                    ps.setString(1, retryAt == null ? "QUARANTINED" : "PENDING");
                    ps.setString(2, reason);
                    ps.setTimestamp(3, retryAt == null ? null : Timestamp.from(retryAt));
                    ps.setObject(4, claim.deliveryId());
                    ps.setString(5, claim.leaseOwner());
                    ps.setInt(6, claim.attemptCount());
                    ps.setTimestamp(7, Timestamp.from(now));
                    if (ps.executeUpdate() != 1) {
                        conn.rollback();
                        return false;
                    }
                }
                if (retryAt == null) {
                    try (PreparedStatement ps = conn.prepareStatement("""
                            UPDATE split_transport_outbox SET status = 'FAILED' WHERE event_id = ?
                            """)) {
                        ps.setObject(1, claim.envelope().eventId());
                        ps.executeUpdate();
                    }
                }
                conn.commit();
                return true;
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    /**
     * Marks a single destination CONFIRMED only if the caller still holds the live lease and attempt fence.
     * Serializes parent completion via {@code FOR UPDATE} on {@code split_transport_outbox}.
     *
     * @return true if this live attempt confirmed the delivery; false if fenced out (stale lease/attempt)
     */
    public boolean markDestinationConfirmed(ClaimedDelivery claim, Instant now) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                // Lock parent outbox first to serialize concurrent last-destination confirms cleanly
                try (PreparedStatement lockParent = conn.prepareStatement(
                        "SELECT status FROM split_transport_outbox WHERE event_id = ? FOR UPDATE")) {
                    lockParent.setObject(1, claim.envelope().eventId());
                    try (ResultSet rs = lockParent.executeQuery()) {
                        if (!rs.next()) {
                            conn.rollback();
                            return false;
                        }
                    }
                }

                int updated;
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE split_transport_deliveries
                        SET status = 'CONFIRMED', confirmed_at = ?, last_error = NULL
                        WHERE id = ?
                          AND status = 'PENDING'
                          AND lease_owner = ?
                          AND attempt_count = ?
                          AND lease_expires_at > ?
                        """)) {
                    ps.setTimestamp(1, Timestamp.from(now));
                    ps.setObject(2, claim.deliveryId());
                    ps.setString(3, claim.leaseOwner());
                    ps.setInt(4, claim.attemptCount());
                    ps.setTimestamp(5, Timestamp.from(now));
                    updated = ps.executeUpdate();
                }
                if (updated != 1) {
                    conn.rollback();
                    return false;
                }

                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE split_transport_outbox
                        SET status = 'COMPLETE', completed_at = ?
                        WHERE event_id = ?
                          AND NOT EXISTS (
                              SELECT 1 FROM split_transport_deliveries
                              WHERE event_id = ? AND status <> 'CONFIRMED'
                          )
                        """)) {
                    ps.setTimestamp(1, Timestamp.from(now));
                    ps.setObject(2, claim.envelope().eventId());
                    ps.setObject(3, claim.envelope().eventId());
                    ps.executeUpdate();
                }
                conn.commit();
                return true;
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    public boolean isOutboxComplete(UUID eventId) throws SQLException {
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement(
                        "SELECT status FROM split_transport_outbox WHERE event_id = ?")) {
            ps.setObject(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && "COMPLETE".equals(rs.getString(1));
            }
        }
    }

    public List<String> pendingDestinations(UUID eventId) throws SQLException {
        List<String> pending = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement("""
                        SELECT destination FROM split_transport_deliveries
                        WHERE event_id = ? AND status <> 'CONFIRMED'
                        ORDER BY destination ASC
                        """)) {
            ps.setObject(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    pending.add(rs.getString(1));
                }
            }
        }
        return pending;
    }

    public long countOutboxRows() throws SQLException {
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement("SELECT count(*) FROM split_transport_outbox");
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    @FunctionalInterface
    public interface EffectHandler {
        void apply(Connection conn, SplitEventEnvelope envelope) throws SQLException;
    }

    /**
     * Consumer-side single-transaction receipt + initialized/locked cursor + gap parking/draining + effect callback.
     */
    public ConsumerDeliveryOutcome consumeInTransaction(
            String consumer,
            SplitEventEnvelope envelope,
            Instant now,
            EffectHandler effectHandler) throws SQLException {
        ActiveReplay active = activeReplay.get();
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                if (active != null && active.matches(consumer, envelope.eventId())) {
                    active.result = replay(conn, consumer, envelope.eventId(), active.auth, now, effectHandler);
                    conn.commit();
                    return active.result.replayed()
                            ? ConsumerDeliveryOutcome.COMMITTED_AND_ACKED : ConsumerDeliveryOutcome.QUARANTINED;
                }
                ConsumerDeliveryOutcome outcome = consume(conn, consumer, envelope, now, effectHandler, true);
                conn.commit();
                return outcome;
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    private ConsumerDeliveryOutcome consume(
            Connection conn, String consumer, SplitEventEnvelope envelope, Instant now,
            EffectHandler effectHandler, boolean parkOnGap) throws SQLException {
        if (!TransportBrokerAcl.isConsumeAuthorized(consumer, envelope)
                || envelope.schemaVersion() != SplitEventEnvelope.CURRENT_SCHEMA_VERSION
                || envelope.containsForbiddenPayloadContent()) {
            quarantine(conn, consumer, envelope, "INVALID_OR_POISON_ENVELOPE", 1, now);
            return ConsumerDeliveryOutcome.QUARANTINED;
        }
        if (ErasedWorkspaces.contains(conn, envelope.workspaceId())) {
            return ConsumerDeliveryOutcome.STALE_SUPPRESSED;
        }

        long cursor = initAndLockCursor(conn, consumer, envelope.producer(),
                envelope.workspaceId(), envelope.aggregateId(), now);
        if (hasReceipt(conn, consumer, envelope.eventId())) {
            return ConsumerDeliveryOutcome.DUPLICATE_SUPPRESSED;
        }
        if (envelope.sequenceNumber() > 0 && envelope.sequenceNumber() <= cursor) {
            return ConsumerDeliveryOutcome.STALE_SUPPRESSED;
        }
        if (envelope.sequenceNumber() > cursor + 1) {
            if (parkOnGap) {
                parkMessage(conn, consumer, envelope, now);
            }
            return ConsumerDeliveryOutcome.GAP_PARKED;
        }

        applyAndAdvance(conn, consumer, envelope, now, effectHandler);
        if (envelope.sequenceNumber() > 0) {
            for (long nextSeq = envelope.sequenceNumber() + 1; ; nextSeq++) {
                SplitEventEnvelope parkedEnv = popParked(conn, consumer, envelope.producer(),
                        envelope.workspaceId(), envelope.aggregateId(), nextSeq);
                if (parkedEnv == null) {
                    break;
                }
                if (!hasReceipt(conn, consumer, parkedEnv.eventId())) {
                    applyAndAdvance(conn, consumer, parkedEnv, now, effectHandler);
                }
            }
        }
        return ConsumerDeliveryOutcome.COMMITTED_AND_ACKED;
    }

    private void applyAndAdvance(
            Connection conn, String consumer, SplitEventEnvelope envelope, Instant now, EffectHandler handler)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO split_transport_receipts (
                    consumer, event_id, event_type, workspace_id, aggregate_id, sequence_number, processed_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """)) {
            ps.setString(1, consumer);
            ps.setObject(2, envelope.eventId());
            ps.setString(3, envelope.eventType());
            ps.setObject(4, envelope.workspaceId());
            ps.setObject(5, envelope.aggregateId());
            ps.setLong(6, envelope.sequenceNumber());
            ps.setTimestamp(7, Timestamp.from(now));
            ps.executeUpdate();
        }
        if (handler != null) {
            handler.apply(conn, envelope);
        }
        if (envelope.sequenceNumber() > 0) {
            try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE split_transport_cursors
                    SET last_sequence = ?, updated_at = ?
                    WHERE consumer = ? AND producer = ? AND workspace_id = ? AND aggregate_id = ?
                    """)) {
                ps.setLong(1, envelope.sequenceNumber());
                ps.setTimestamp(2, Timestamp.from(now));
                ps.setString(3, consumer);
                ps.setString(4, envelope.producer());
                ps.setObject(5, envelope.workspaceId());
                ps.setObject(6, envelope.aggregateId());
                ps.executeUpdate();
            }
        }
    }

    public boolean hasPendingQuarantine(String consumer, UUID eventId) throws SQLException {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT 1 FROM split_transport_quarantine
                     WHERE consumer = ? AND event_id = ? AND replayed_at IS NULL
                     """)) {
            ps.setString(1, consumer);
            ps.setObject(2, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Whether Auth deleted the workspace for good. Its events have no effect and need no read from another service. */
    public boolean isErased(UUID workspace) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            return ErasedWorkspaces.contains(conn, workspace);
        }
    }

    public ConsumerDeliveryOutcome recordConsumerFailure(String consumer, SplitEventEnvelope envelope, Instant now)
            throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                int attempts;
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO split_transport_consumer_retries (consumer, event_id, attempts)
                        VALUES (?, ?, 1)
                        ON CONFLICT (consumer, event_id) DO UPDATE
                        SET attempts = LEAST(split_transport_consumer_retries.attempts + 1, 5)
                        RETURNING attempts
                        """)) {
                    ps.setString(1, consumer);
                    ps.setObject(2, envelope.eventId());
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        attempts = rs.getInt(1);
                    }
                }
                boolean exhausted = attempts == 5;
                if (exhausted) {
                    quarantine(conn, consumer, envelope, "CONSUMER_RETRY_EXHAUSTED", attempts, now);
                    clearConsumerRetry(conn, consumer, envelope.eventId());
                }
                conn.commit();
                return exhausted ? ConsumerDeliveryOutcome.QUARANTINED : ConsumerDeliveryOutcome.RETRY_SCHEDULED;
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    public void clearConsumerRetry(String consumer, UUID eventId) throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            clearConsumerRetry(conn, consumer, eventId);
        }
    }

    private static void clearConsumerRetry(Connection conn, String consumer, UUID eventId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                DELETE FROM split_transport_consumer_retries WHERE consumer = ? AND event_id = ?
                """)) {
            ps.setString(1, consumer);
            ps.setObject(2, eventId);
            ps.executeUpdate();
        }
    }

    /**
     * Persists a quarantined envelope with poison payload redaction (never stores forbidden content verbatim).
     */
    public void quarantine(String consumer, SplitEventEnvelope envelope, String reason, int attempts, Instant now)
            throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            quarantine(conn, consumer, envelope, reason, attempts, now);
        }
    }

    private static void quarantine(
            Connection conn, String consumer, SplitEventEnvelope envelope, String reason, int attempts, Instant now)
            throws SQLException {
        // The copy would keep data of a deleted workspace.
        if (ErasedWorkspaces.contains(conn, envelope.workspaceId())) return;
        String safePayload = envelope.containsForbiddenPayloadContent()
                ? REDACTED_POISON_PAYLOAD
                : envelope.payloadJson();
        try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO split_transport_quarantine (
                            consumer, destination, event_id, event_type, workspace_id, aggregate_id, producer,
                            sequence_number, correlation_id, causation_id, schema_version,
                            occurred_at, payload_json, reason, attempts, quarantined_at
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                            (CASE WHEN pg_input_is_valid(?, 'jsonb') THEN CAST(? AS text) ELSE CAST(? AS text) END)::jsonb,
                            ?, ?, ?)
                        ON CONFLICT (consumer, event_id) DO NOTHING
                        """)) {
            ps.setString(1, consumer);
            ps.setString(2, envelope.destination());
            ps.setObject(3, envelope.eventId());
            ps.setString(4, envelope.eventType());
            ps.setObject(5, envelope.workspaceId());
            ps.setObject(6, envelope.aggregateId());
            ps.setString(7, envelope.producer());
            ps.setLong(8, envelope.sequenceNumber());
            ps.setObject(9, envelope.correlationId());
            ps.setObject(10, envelope.causationId());
            ps.setInt(11, envelope.schemaVersion());
            ps.setTimestamp(12, Timestamp.from(envelope.occurredAt()));
            ps.setString(13, safePayload);
            ps.setString(14, safePayload);
            ps.setString(15, MALFORMED_JSON_PAYLOAD);
            ps.setString(16, reason);
            ps.setInt(17, attempts);
            ps.setTimestamp(18, Timestamp.from(now));
            ps.executeUpdate();
        }
    }

    /**
     * Operator-authenticated replay with atomic audit of the actual outcome.
     * Refuses replay if no operator token is provisioned or if the replayed envelope re-quarantines.
     */
    public ReplayResult replayFromQuarantine(
            String consumer, UUID eventId, ReplayAuthorization auth, Instant now, EffectHandler effectHandler)
            throws SQLException {
        ReplayResult denied = refuse(consumer, eventId, auth);
        if (denied != null) {
            return denied;
        }
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                ReplayResult result = replay(conn, consumer, eventId, auth, now, effectHandler);
                conn.commit();
                return result;
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    /**
     * Replays through the owner's consumer so preflight checks and effects match live delivery. The
     * consumer must use this store instance; its transaction then also marks the record and audits.
     */
    public ReplayResult replayThrough(
            String consumer, UUID eventId, ReplayAuthorization auth, Instant now, Redelivery redelivery)
            throws SQLException {
        ReplayResult denied = refuse(consumer, eventId, auth);
        if (denied != null) {
            return denied;
        }
        SplitEventEnvelope envelope;
        try (Connection conn = dataSource.getConnection()) {
            QuarantinedEnvelope record = loadQuarantined(conn, consumer, eventId);
            if (record == null) {
                insertReplayAudit(conn, consumer, eventId, auth, "NOT_FOUND_404");
                return ReplayResult.denied(404, "QUARANTINE_RECORD_NOT_FOUND", eventId);
            }
            if (record.redacted() || record.malformed()) {
                String reason = record.redacted() ? "REPLAY_REDACTED_BLOCKED" : "REPLAY_MALFORMED_BLOCKED";
                insertReplayAudit(conn, consumer, eventId, auth, reason);
                return ReplayResult.denied(422, reason, eventId);
            }
            envelope = record.envelope();
        }
        ActiveReplay active = new ActiveReplay(consumer, eventId, auth);
        activeReplay.set(active);
        try {
            redelivery.deliver(envelope, now);
        } catch (SQLException | RuntimeException unavailable) {
            // Nothing was committed: the record stays quarantined for a later attempt.
            recordReplayAudit(consumer, eventId, auth, "REPLAY_UNAVAILABLE_503");
            return ReplayResult.denied(503, "REPLAY_UNAVAILABLE", eventId);
        } finally {
            activeReplay.remove();
        }
        if (active.result == null) {
            recordReplayAudit(consumer, eventId, auth, "REQUARANTINED_422");
            return ReplayResult.denied(422, "REPLAY_REQUARANTINED", eventId);
        }
        return active.result;
    }

    private ReplayResult refuse(String consumer, UUID eventId, ReplayAuthorization auth) throws SQLException {
        if (expectedOperatorToken == null) {
            recordReplayAudit(consumer, eventId, identified(auth), "DENIED_NOT_CONFIGURED_403");
            return ReplayResult.denied(403, "OPERATOR_REPLAY_NOT_CONFIGURED", eventId);
        }
        if (auth == null || !auth.isComplete()) {
            recordReplayAudit(consumer, eventId, identified(auth), "DENIED_INCOMPLETE_401");
            return ReplayResult.denied(401, "MISSING_OPERATOR_AUTHORIZATION", eventId);
        }
        if (!MessageDigest.isEqual(
                expectedOperatorToken.getBytes(StandardCharsets.UTF_8),
                auth.operatorToken().getBytes(StandardCharsets.UTF_8))) {
            recordReplayAudit(consumer, eventId, auth, "DENIED_403");
            return ReplayResult.denied(403, "INVALID_OPERATOR_TOKEN", eventId);
        }
        return null;
    }

    /** Fills what an incomplete request left out, so that the refusal can still be audited. */
    private static ReplayAuthorization identified(ReplayAuthorization auth) {
        boolean named = auth != null && auth.operatorId() != null && !auth.operatorId().isBlank();
        boolean explained = auth != null && auth.reason() != null && !auth.reason().isBlank();
        return new ReplayAuthorization(named ? auth.operatorId() : "unidentified", null,
                explained ? auth.reason() : "not provided",
                auth == null || auth.correlationId() == null ? UUID.randomUUID() : auth.correlationId(),
                auth == null || auth.requestedAt() == null ? Instant.now() : auth.requestedAt());
    }

    private ReplayResult replay(
            Connection conn, String consumer, UUID eventId, ReplayAuthorization auth, Instant now,
            EffectHandler effectHandler) throws SQLException {
        QuarantinedEnvelope record = loadQuarantined(conn, consumer, eventId);
        if (record == null) {
            insertReplayAudit(conn, consumer, eventId, auth, "NOT_FOUND_404");
            return ReplayResult.denied(404, "QUARANTINE_RECORD_NOT_FOUND", eventId);
        }
        SplitEventEnvelope env = record.envelope();
        if (!consumer.equals(env.destination())) {
            insertReplayAudit(conn, consumer, eventId, auth, "DESTINATION_SCOPE_MISMATCH");
            return ReplayResult.denied(403, "DESTINATION_SCOPE_MISMATCH", eventId);
        }
        if (record.redacted() || record.malformed()) {
            String reason = record.redacted() ? "REPLAY_REDACTED_BLOCKED" : "REPLAY_MALFORMED_BLOCKED";
            insertReplayAudit(conn, consumer, eventId, auth, reason);
            return ReplayResult.denied(422, reason, eventId);
        }
        ConsumerDeliveryOutcome outcome = consume(conn, consumer, env, now, effectHandler, false);
        if (outcome == ConsumerDeliveryOutcome.QUARANTINED) {
            insertReplayAudit(conn, consumer, eventId, auth, "REQUARANTINED_422");
            return ReplayResult.denied(422, "REPLAY_REQUARANTINED", eventId);
        }
        if (outcome == ConsumerDeliveryOutcome.GAP_PARKED) {
            insertReplayAudit(conn, consumer, eventId, auth, "REPLAY_SEQUENCE_GAP");
            return ReplayResult.denied(409, "REPLAY_SEQUENCE_GAP", eventId);
        }
        if (outcome == ConsumerDeliveryOutcome.STALE_SUPPRESSED) {
            // Later events moved the cursor on and no receipt exists, so the effect was never applied.
            insertReplayAudit(conn, consumer, eventId, auth, "REPLAY_STALE_WITHOUT_RECEIPT");
            return ReplayResult.denied(409, "REPLAY_STALE_WITHOUT_RECEIPT", eventId);
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                UPDATE split_transport_quarantine SET replayed_at = ?
                WHERE consumer = ? AND event_id = ?
                """)) {
            ps.setTimestamp(1, Timestamp.from(now));
            ps.setString(2, consumer);
            ps.setObject(3, eventId);
            ps.executeUpdate();
        }
        clearConsumerRetry(conn, consumer, eventId);
        insertReplayAudit(conn, consumer, eventId, auth, "REPLAYED_" + outcome.name());
        return ReplayResult.accepted(env.eventId(), env.sequenceNumber());
    }

    private void recordReplayAudit(String consumer, UUID eventId, ReplayAuthorization auth, String outcome)
            throws SQLException {
        try (Connection conn = dataSource.getConnection()) {
            insertReplayAudit(conn, consumer, eventId, auth, outcome);
        }
    }

    private static void insertReplayAudit(
            Connection conn, String consumer, UUID eventId, ReplayAuthorization auth, String outcome)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO split_transport_replay_audit (
                    consumer, event_id, operator_id, reason, correlation_id, outcome, requested_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """)) {
            ps.setString(1, consumer);
            ps.setObject(2, eventId);
            ps.setString(3, auth.operatorId());
            ps.setString(4, auth.reason());
            ps.setObject(5, auth.correlationId());
            ps.setString(6, outcome);
            ps.setTimestamp(7, Timestamp.from(auth.requestedAt()));
            ps.executeUpdate();
        }
    }

    private record QuarantinedEnvelope(SplitEventEnvelope envelope, boolean redacted, boolean malformed) {
    }

    private static QuarantinedEnvelope loadQuarantined(Connection conn, String consumer, UUID eventId)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT event_id, event_type, schema_version, occurred_at, correlation_id, causation_id,
                               workspace_id, aggregate_id, producer, destination, sequence_number, payload_json::text,
                               payload_json = ?::jsonb, payload_json = ?::jsonb
                        FROM split_transport_quarantine
                        WHERE consumer = ? AND event_id = ?
                        FOR UPDATE
                        """)) {
            ps.setString(1, REDACTED_POISON_PAYLOAD);
            ps.setString(2, MALFORMED_JSON_PAYLOAD);
            ps.setString(3, consumer);
            ps.setObject(4, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                SplitEventEnvelope envelope = new SplitEventEnvelope(
                        rs.getObject(1, UUID.class),
                        rs.getString(2),
                        rs.getInt(3),
                        rs.getTimestamp(4).toInstant(),
                        rs.getObject(5, UUID.class),
                        rs.getObject(6, UUID.class),
                        rs.getObject(7, UUID.class),
                        rs.getObject(8, UUID.class),
                        rs.getString(9),
                        rs.getString(10),
                        rs.getLong(11),
                        rs.getString(12));
                return new QuarantinedEnvelope(envelope, rs.getBoolean(13), rs.getBoolean(14));
            }
        }
    }

    private static boolean hasReceipt(Connection conn, String consumer, UUID eventId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT 1 FROM split_transport_receipts WHERE consumer = ? AND event_id = ?")) {
            ps.setString(1, consumer);
            ps.setObject(2, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static long initAndLockCursor(
            Connection conn, String consumer, String producer, UUID workspaceId, UUID aggregateId, Instant now)
            throws SQLException {
        try (PreparedStatement init = conn.prepareStatement("""
                INSERT INTO split_transport_cursors (
                    consumer, producer, workspace_id, aggregate_id, last_sequence, updated_at
                ) VALUES (?, ?, ?, ?, 0, ?)
                ON CONFLICT (consumer, producer, workspace_id, aggregate_id) DO NOTHING
                """)) {
            init.setString(1, consumer);
            init.setString(2, producer);
            init.setObject(3, workspaceId);
            init.setObject(4, aggregateId);
            init.setTimestamp(5, Timestamp.from(now));
            init.executeUpdate();
        }
        try (PreparedStatement lock = conn.prepareStatement("""
                SELECT last_sequence FROM split_transport_cursors
                WHERE consumer = ? AND producer = ? AND workspace_id = ? AND aggregate_id = ?
                FOR UPDATE
                """)) {
            lock.setString(1, consumer);
            lock.setString(2, producer);
            lock.setObject(3, workspaceId);
            lock.setObject(4, aggregateId);
            try (ResultSet rs = lock.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private static void parkMessage(Connection conn, String consumer, SplitEventEnvelope env, Instant now)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO split_transport_parked (
                    consumer, producer, workspace_id, aggregate_id, sequence_number,
                    event_id, event_type, schema_version, occurred_at,
                    correlation_id, causation_id, payload_json, parked_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?)
                ON CONFLICT (consumer, producer, workspace_id, aggregate_id, sequence_number) DO NOTHING
                """)) {
            ps.setString(1, consumer);
            ps.setString(2, env.producer());
            ps.setObject(3, env.workspaceId());
            ps.setObject(4, env.aggregateId());
            ps.setLong(5, env.sequenceNumber());
            ps.setObject(6, env.eventId());
            ps.setString(7, env.eventType());
            ps.setInt(8, env.schemaVersion());
            ps.setTimestamp(9, Timestamp.from(env.occurredAt()));
            ps.setObject(10, env.correlationId());
            ps.setObject(11, env.causationId());
            ps.setString(12, env.payloadJson());
            ps.setTimestamp(13, Timestamp.from(now));
            ps.executeUpdate();
        }
    }

    /** Read a candidate drain without holding cursor locks during consumer preflight. */
    public List<SplitEventEnvelope> previewParkedAfter(String consumer, SplitEventEnvelope envelope) throws SQLException {
        if (envelope.sequenceNumber() == 0) {
            return List.of();
        }
        List<SplitEventEnvelope> parked = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement("""
                        SELECT event_id, event_type, schema_version, occurred_at, correlation_id, causation_id,
                               payload_json::text, sequence_number
                        FROM split_transport_parked
                        WHERE consumer = ? AND producer = ? AND workspace_id = ? AND aggregate_id = ?
                              AND sequence_number > ?
                        ORDER BY sequence_number
                        """)) {
            ps.setString(1, consumer);
            ps.setString(2, envelope.producer());
            ps.setObject(3, envelope.workspaceId());
            ps.setObject(4, envelope.aggregateId());
            ps.setLong(5, envelope.sequenceNumber());
            try (ResultSet rs = ps.executeQuery()) {
                for (long seq = envelope.sequenceNumber() + 1; rs.next() && rs.getLong(8) == seq; seq++) {
                    parked.add(readParked(rs, consumer, envelope.producer(), envelope.workspaceId(), envelope.aggregateId(), seq));
                }
            }
        }
        return List.copyOf(parked);
    }

    private static SplitEventEnvelope popParked(
            Connection conn, String consumer, String producer, UUID workspaceId, UUID aggregateId, long seq)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                DELETE FROM split_transport_parked
                WHERE consumer = ? AND producer = ? AND workspace_id = ? AND aggregate_id = ? AND sequence_number = ?
                RETURNING event_id, event_type, schema_version, occurred_at, correlation_id, causation_id, payload_json::text
                """)) {
            ps.setString(1, consumer);
            ps.setString(2, producer);
            ps.setObject(3, workspaceId);
            ps.setObject(4, aggregateId);
            ps.setLong(5, seq);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return readParked(rs, consumer, producer, workspaceId, aggregateId, seq);
            }
        }
    }

    private static SplitEventEnvelope readParked(
            ResultSet rs, String consumer, String producer, UUID workspaceId, UUID aggregateId, long seq)
            throws SQLException {
        return new SplitEventEnvelope(
                rs.getObject(1, UUID.class),
                rs.getString(2),
                rs.getInt(3),
                rs.getTimestamp(4).toInstant(),
                rs.getObject(5, UUID.class),
                rs.getObject(6, UUID.class),
                workspaceId,
                aggregateId,
                producer,
                consumer,
                seq,
                rs.getString(7));
    }
}
