package io.devflow.notification.internal;

import static io.devflow.notification.internal.NotificationPreferenceStore.timestamp;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Durable store for {@code chat_webhook_deliveries} (T-063 Tasks 4.1/4.2, design D8).
 *
 * <p>Mechanics mirror {@code NotificationEmailStore}: a claim locks exactly one due row with
 * {@code FOR UPDATE SKIP LOCKED}, takes a UUID {@code claim_token} and a two-minute lease, and every
 * completion is fenced on {@code (id, claim_token, status = 'PROCESSING')} so a worker that lost its
 * lease cannot overwrite another worker's outcome. Enqueue deduplicates on
 * {@code UNIQUE (destination_id, event_id)} with a target-less {@code ON CONFLICT DO NOTHING}, which
 * PostgreSQL 17 and H2 in PostgreSQL mode both accept.
 */
@Repository
class ChatWebhookDeliveryStore {
    static final int MAX_ATTEMPTS = 5;

    enum Status { PENDING, PROCESSING, SENT, CANCELLED, FAILED }

    /**
     * One claimed row. {@code attempts} already includes this attempt and {@code token} is the fencing
     * value every completion write must present.
     */
    record Claim(UUID id, UUID token, UUID destinationId, UUID workspaceId, ChatWebhookPlatform platform,
            String eventType, UUID eventId, UUID correlationId, int attempts, Instant leaseUntil, String payload) {
        @Override
        public String toString() {
            return "Claim[id=" + id + ", destinationId=" + destinationId + ", attempts=" + attempts + "]";
        }
    }

    /** Destination state the delivery path needs; carries the ciphertext but never a raw URL. */
    record Destination(UUID id, UUID workspaceId, ChatWebhookPlatform platform, String ciphertext, int keyVersion,
            boolean enabled) {
        @Override
        public String toString() {
            return "Destination[id=" + id + ", platform=" + platform + "]";
        }
    }

    /** An enabled destination subscribed to one event family, resolved at enqueue time. */
    record Target(UUID id, ChatWebhookPlatform platform) {
    }

    private final JdbcTemplate jdbc;

    ChatWebhookDeliveryStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Inserts one delivery unless the destination already holds that event. Returns true when a row was
     * created, so a duplicated replay never inflates queued work.
     */
    boolean enqueue(UUID destinationId, UUID workspaceId, UUID eventId, String eventType, UUID taskId,
            UUID correlationId, String payload, Instant now) {
        return jdbc.update("""
                INSERT INTO chat_webhook_deliveries
                    (destination_id, workspace_id, event_id, event_type, task_id, correlation_id, payload,
                     status, attempts, next_attempt_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', 0, ?) ON CONFLICT DO NOTHING
                """, destinationId, workspaceId, eventId, eventType, taskId, correlationId, payload,
                timestamp(now)) == 1;
    }

    /** Enabled destinations of one workspace subscribed to {@code family} (design D9 subset rule). */
    List<Target> targets(UUID workspaceId, ChatWebhookEventFamily family) {
        return jdbc.query("""
                SELECT d.id, d.platform FROM chat_webhook_destinations d
                JOIN chat_webhook_destination_events e ON e.destination_id = d.id
                WHERE d.workspace_id = ? AND d.enabled = TRUE AND e.event_type = ?
                ORDER BY d.id
                """, (row, index) -> new Target(row.getObject("id", UUID.class),
                        ChatWebhookPlatform.of(row.getString("platform")).orElseThrow(
                                ChatWebhookDeliveryStore::unsupportedPlatform)), workspaceId, family.name());
    }

    Optional<Destination> destination(UUID id) {
        return jdbc.query("""
                SELECT id, workspace_id, platform, url_ciphertext, url_key_version, enabled
                FROM chat_webhook_destinations WHERE id = ?
                """, (row, index) -> new Destination(row.getObject("id", UUID.class),
                        row.getObject("workspace_id", UUID.class),
                        ChatWebhookPlatform.of(row.getString("platform")).orElseThrow(
                                ChatWebhookDeliveryStore::unsupportedPlatform),
                        row.getString("url_ciphertext"), row.getInt("url_key_version"),
                        row.getBoolean("enabled")), id).stream().findFirst();
    }

    /**
     * Claims one due {@code PENDING} row or one {@code PROCESSING} row whose lease expired.
     *
     * @return the claim, or empty when nothing is due
     */
    Optional<Claim> claim(Instant now, Instant leaseUntil) {
        UUID token = java.util.UUID.randomUUID();
        var next = jdbc.query("""
                SELECT d.id, d.destination_id, d.workspace_id, d.event_type, d.event_id, d.correlation_id,
                       d.attempts, d.payload, c.platform
                FROM chat_webhook_deliveries d
                JOIN chat_webhook_destinations c ON c.id = d.destination_id
                WHERE (d.status = 'PENDING' AND d.next_attempt_at <= ?)
                   OR (d.status = 'PROCESSING' AND d.lease_until <= ?)
                ORDER BY d.next_attempt_at, d.id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (row, index) -> new Claim(row.getObject("id", UUID.class), token,
                        row.getObject("destination_id", UUID.class), row.getObject("workspace_id", UUID.class),
                        ChatWebhookPlatform.of(row.getString("platform")).orElseThrow(
                                ChatWebhookDeliveryStore::unsupportedPlatform),
                        row.getString("event_type"), row.getObject("event_id", UUID.class),
                        row.getObject("correlation_id", UUID.class), row.getInt("attempts") + 1, leaseUntil,
                        row.getString("payload")), timestamp(now), timestamp(now)).stream().findFirst();
        if (next.isEmpty()) {
            return Optional.empty();
        }
        Claim job = next.get();
        if (job.attempts() > MAX_ATTEMPTS) {
            // Safety net: a row left over budget becomes terminal instead of looping forever.
            jdbc.update("""
                    UPDATE chat_webhook_deliveries
                    SET status = 'FAILED', last_outcome = 'failed', finished_at = ?, next_attempt_at = ?,
                        claim_token = NULL, lease_until = NULL
                    WHERE id = ? AND status IN ('PENDING', 'PROCESSING')
                    """, timestamp(now), timestamp(now), job.id());
            return Optional.empty();
        }
        jdbc.update("""
                UPDATE chat_webhook_deliveries
                SET status = 'PROCESSING', attempts = ?, claim_token = ?, lease_until = ?
                WHERE id = ? AND (status = 'PENDING' OR (status = 'PROCESSING' AND lease_until <= ?))
                """, job.attempts(), token, timestamp(leaseUntil), job.id(), timestamp(now));
        return Optional.of(job);
    }

    /**
     * Fenced completion: only the worker that still holds the claim may write the outcome. A refunded
     * attempt (breaker open, key unavailable) restores the previous {@code attempts} value so a call
     * that never reached the provider does not consume retry budget.
     */
    boolean finish(Claim job, Status status, String outcome, Instant nextAttempt, Instant now, boolean refundAttempt) {
        int updated = jdbc.update("""
                UPDATE chat_webhook_deliveries
                SET status = ?, attempts = ?, next_attempt_at = ?, claim_token = NULL, lease_until = NULL,
                    last_outcome = ?, finished_at = ?
                WHERE id = ? AND claim_token = ? AND status = 'PROCESSING'
                """, status.name(), Math.max(0, job.attempts() - (refundAttempt ? 1 : 0)), timestamp(nextAttempt),
                outcome, status == Status.PENDING ? null : timestamp(now), job.id(), job.token());
        return updated == 1;
    }

    /**
     * Disabling or deleting a destination cancels queued work exactly once, so a later re-enable does
     * not replay old alerts. A row already {@code PROCESSING} is cancelled by the worker on claim.
     */
    int cancelPending(UUID destinationId, Instant now) {
        return jdbc.update("""
                UPDATE chat_webhook_deliveries
                SET status = 'CANCELLED', last_outcome = 'cancelled', finished_at = ?, next_attempt_at = ?
                WHERE destination_id = ? AND status = 'PENDING'
                """, timestamp(now), timestamp(now), destinationId);
    }

    /** Every destination id of a workspace, used to evict cached breakers on workspace deletion. */
    List<UUID> destinationIds(UUID workspaceId) {
        return jdbc.queryForList("SELECT id FROM chat_webhook_destinations WHERE workspace_id = ?",
                UUID.class, workspaceId);
    }

    /** Deletes this workspace's deliveries first, then its destinations (events cascade). */
    void removeWorkspace(UUID workspaceId) {
        jdbc.update("DELETE FROM chat_webhook_deliveries WHERE workspace_id = ?", workspaceId);
        jdbc.update("DELETE FROM chat_webhook_destinations WHERE workspace_id = ?", workspaceId);
    }

    /**
     * One bounded retention batch: terminal rows only, oldest first. Rows still awaiting an attempt
     * ({@code PENDING}/{@code PROCESSING}) are never selected.
     */
    int purgeTerminal(Instant cutoff, int batchSize) {
        return jdbc.update("""
                DELETE FROM chat_webhook_deliveries WHERE id IN (
                    SELECT id FROM chat_webhook_deliveries
                    WHERE status IN ('SENT','FAILED','CANCELLED')
                        AND COALESCE(finished_at, next_attempt_at) < ?
                    ORDER BY COALESCE(finished_at, next_attempt_at), id LIMIT ?)
                """, timestamp(cutoff), batchSize);
    }

    private static IllegalStateException unsupportedPlatform() {
        return new IllegalStateException("Stored chat webhook platform is not supported.");
    }
}
