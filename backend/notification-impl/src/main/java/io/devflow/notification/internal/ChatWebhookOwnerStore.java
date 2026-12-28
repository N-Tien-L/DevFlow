package io.devflow.notification.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The delivery queue of split Notification. On top of the shared queue it
 *
 * <ul>
 *   <li>gives one webhook to one worker at a time and puts off all of its messages while its circuit is open, so that
 *       a receiver that is down does not delay the others,
 *   <li>never sends a message again whose first attempt may have arrived before a crash, and
 *   <li>gives up on a message after {@link #MAX_AGE}, because an open circuit and an outage do not use up attempts.
 * </ul>
 */
class ChatWebhookOwnerStore extends ChatWebhookDeliveryStore {
    static final Duration MAX_AGE = Duration.ofHours(24);
    /** Waiting messages of one webhook. Further events are dropped until some have left. */
    static final int MAX_WAITING = 500;
    /** Longer than one attempt, which has 10 seconds. */
    private static final Duration ATTEMPT = Duration.ofSeconds(20);
    private static final String POSTING = "posting";

    private final JdbcTemplate jdbc;
    private final Clock clock;

    ChatWebhookOwnerStore(JdbcTemplate jdbc, Clock clock) {
        super(jdbc);
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Returns false when the webhook already has this event, or too many messages that wait. */
    boolean enqueueWithin(Target target, UUID workspace, UUID event, String type, UUID task, UUID correlation,
            String payload, Instant now) {
        return jdbc.update("""
                INSERT INTO chat_webhook_deliveries
                    (destination_id, workspace_id, event_id, event_type, task_id, correlation_id, payload,
                     status, attempts, next_attempt_at, created_at)
                SELECT ?, ?, ?, ?, ?, ?, ?, 'PENDING', 0, ?, ?
                WHERE (SELECT count(*) FROM chat_webhook_deliveries
                       WHERE destination_id = ? AND status IN ('PENDING', 'PROCESSING')) < ?
                ON CONFLICT (destination_id, event_id) DO NOTHING
                """, target.id(), workspace, event, type, task, correlation, payload, at(now), at(now), target.id(),
                MAX_WAITING) == 1;
    }

    /** Call inside a transaction. */
    @Override
    Optional<Claim> claim(Instant now, Instant leaseUntil) {
        giveUp(now);
        for (int tries = 0; tries <= ChatWebhookOwnerJobs.THREADS; tries++) {
            var next = candidate(now, leaseUntil);
            if (next.isEmpty() || take(next.get(), now)) {
                return next;
            }
        }
        return Optional.empty();
    }

    private Optional<Claim> candidate(Instant now, Instant leaseUntil) {
        UUID token = UUID.randomUUID();
        return jdbc.query("""
                SELECT d.id, d.destination_id, d.workspace_id, d.event_type, d.event_id, d.correlation_id,
                       d.attempts, d.payload, c.platform
                FROM chat_webhook_deliveries d
                JOIN chat_webhook_destinations c ON c.id = d.destination_id
                WHERE ((d.status = 'PENDING' AND d.next_attempt_at <= ?)
                    OR (d.status = 'PROCESSING' AND d.lease_until <= ?))
                  AND NOT EXISTS (SELECT 1 FROM chat_webhook_deliveries busy
                      WHERE busy.destination_id = d.destination_id AND busy.status = 'PROCESSING'
                        AND busy.lease_until > ?)
                ORDER BY d.next_attempt_at, d.id LIMIT 1
                FOR UPDATE OF d SKIP LOCKED FOR NO KEY UPDATE OF c SKIP LOCKED
                """, (row, index) -> new Claim(row.getObject("id", UUID.class), token,
                        row.getObject("destination_id", UUID.class), row.getObject("workspace_id", UUID.class),
                        ChatWebhookPlatform.of(row.getString("platform")).orElseThrow(),
                        row.getString("event_type"), row.getObject("event_id", UUID.class),
                        row.getObject("correlation_id", UUID.class), row.getInt("attempts") + 1, leaseUntil,
                        row.getString("payload")), at(now), at(now), at(now)).stream().findFirst();
    }

    /**
     * Looks for a busy worker again. The lock on the webhook may have been free only because that worker committed after
     * the first look began. This statement sees its commit, and the lock keeps later workers out.
     */
    private boolean take(Claim job, Instant now) {
        return jdbc.update("""
                UPDATE chat_webhook_deliveries d
                SET status = 'PROCESSING', attempts = ?, claim_token = ?, lease_until = ?, last_outcome = NULL
                WHERE d.id = ? AND NOT EXISTS (SELECT 1 FROM chat_webhook_deliveries busy
                    WHERE busy.destination_id = d.destination_id AND busy.id <> d.id
                      AND busy.status = 'PROCESSING' AND busy.lease_until > ?)
                """, job.attempts(), job.token(), at(job.leaseUntil()), job.id(), at(now)) == 1;
    }

    /** How many webhooks have a message to send now, up to {@code limit}. */
    int webhooksDue(int limit) {
        var now = at(clock.instant());
        return jdbc.queryForObject("""
                SELECT count(*) FROM (SELECT DISTINCT destination_id FROM chat_webhook_deliveries
                    WHERE (status = 'PENDING' AND next_attempt_at <= ?)
                       OR (status = 'PROCESSING' AND lease_until <= ?) LIMIT ?) due
                """, Integer.class, now, now, limit);
    }

    /** Messages that no worker may send any more. Runs before every claim and with the daily cleanup. */
    private void giveUp(Instant now) {
        jdbc.update("""
                UPDATE chat_webhook_deliveries
                SET status = 'FAILED', last_outcome = CASE WHEN last_outcome = ? THEN 'unknown' ELSE 'expired' END,
                    finished_at = ?, claim_token = NULL, lease_until = NULL
                WHERE (status = 'PENDING' AND created_at <= ?)
                   OR (status = 'PROCESSING' AND lease_until <= ? AND (last_outcome = ? OR attempts >= ?))
                """, POSTING, at(now), at(now.minus(MAX_AGE)), at(now), POSTING, MAX_ATTEMPTS);
    }

    /**
     * Written right before the message leaves. A worker that dies after this point may have sent it, so nobody sends
     * it again. Returns false when this worker no longer holds the message for long enough.
     */
    boolean markPosting(Claim job) {
        return jdbc.update("""
                UPDATE chat_webhook_deliveries SET last_outcome = ?
                WHERE id = ? AND claim_token = ? AND status = 'PROCESSING' AND lease_until > ?
                """, POSTING, job.id(), job.token(), at(clock.instant().plus(ATTEMPT))) == 1;
    }

    Optional<UUID> task(Claim job) {
        return jdbc.queryForList("SELECT task_id FROM chat_webhook_deliveries WHERE id = ? AND task_id IS NOT NULL",
                UUID.class, job.id()).stream().findFirst();
    }

    @Override
    boolean finish(Claim job, Status status, String outcome, Instant nextAttempt, Instant now, boolean refundAttempt) {
        boolean finished = super.finish(job, status, outcome, nextAttempt, now, refundAttempt);
        if (finished && "breaker_open".equals(outcome)) {
            jdbc.update("""
                    UPDATE chat_webhook_deliveries SET next_attempt_at = ?
                    WHERE destination_id = ? AND status = 'PENDING' AND next_attempt_at < ?
                    """, at(nextAttempt), job.destinationId(), at(nextAttempt));
        }
        return finished;
    }

    @Override
    int purgeTerminal(Instant cutoff, int batchSize) {
        giveUp(clock.instant());
        return super.purgeTerminal(cutoff, batchSize);
    }

    private static OffsetDateTime at(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
