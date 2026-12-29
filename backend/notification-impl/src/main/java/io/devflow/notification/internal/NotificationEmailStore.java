package io.devflow.notification.internal;

import static io.devflow.notification.internal.NotificationPreferenceStore.instant;
import static io.devflow.notification.internal.NotificationPreferenceStore.timestamp;

import io.devflow.notification.api.NotificationPreferences.Category;
import io.devflow.notification.api.NotificationPreferences.EmailMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class NotificationEmailStore {
    static final int MAX_ATTEMPTS = 5;
    private static final int PAGE_SIZE = 100;

    enum Status { PENDING, PROCESSING, SENT, CANCELLED, FAILED }

    enum Queue {
        IMMEDIATE("notification_email_outbox", "mode = 'IMMEDIATE' AND "),
        DIGEST("notification_digest_runs", "");

        private final String table;
        private final String filter;

        Queue(String table, String filter) {
            this.table = table;
            this.filter = filter;
        }
    }

    record Intent(UUID id, UUID recipient, UUID workspace, UUID board, UUID task, Category category,
            EmailMode mode, Instant occurredAt, Instant receivedAt, UUID correlation) {}

    record Claim(Queue queue, UUID id, UUID recipient, UUID token, UUID correlation, int attempts,
            Instant queuedAt, Instant expiresAt) {}

    private final JdbcTemplate jdbc;

    NotificationEmailStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    boolean receipt(UUID event, UUID recipient, Instant receivedAt) {
        return jdbc.update("""
                INSERT INTO notification_receipts (event_id, recipient_id, received_at)
                VALUES (?, ?, ?) ON CONFLICT DO NOTHING
                """, event, recipient, timestamp(receivedAt)) == 1;
    }

    boolean hasReceipt(UUID event, UUID recipient) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM notification_receipts WHERE event_id = ? AND recipient_id = ?)
                """, Boolean.class, event, recipient));
    }

    void enqueue(UUID event, Intent item) {
        jdbc.update("""
                INSERT INTO notification_email_outbox (id, event_id, recipient_id, workspace_id, board_id, task_id,
                    category, mode, occurred_at, received_at, correlation_id, status, attempts, next_attempt_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', 0, ?)
                """, item.id(), event, item.recipient(), item.workspace(), item.board(), item.task(),
                item.category().name(), item.mode().name(), timestamp(item.occurredAt()), timestamp(item.receivedAt()),
                item.correlation(), timestamp(item.receivedAt()));
    }

    boolean digestExists(UUID user, LocalDate date) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM notification_digest_runs WHERE recipient_id = ? AND local_date = ?)
                """, Boolean.class, user, date));
    }

    void createDigest(UUID run, UUID user, LocalDate date, String zone, Instant cutoff, Instant now, UUID correlation) {
        jdbc.update("""
                INSERT INTO notification_digest_runs (id, recipient_id, local_date, zone_id, cutoff_at, correlation_id,
                    status, attempts, next_attempt_at)
                VALUES (?, ?, ?, ?, ?, ?, 'PENDING', 0, ?)
                """, run, user, date, zone, timestamp(cutoff), correlation, timestamp(now));
    }

    List<Intent> dailyBatch(UUID user, Instant cutoff, Instant before, Intent after) {
        return page("""
                recipient_id = ? AND mode = 'DAILY' AND status = 'PENDING'
                AND digest_run_id IS NULL AND received_at >= ? AND received_at < ?
                """, after, user, timestamp(cutoff), timestamp(before));
    }

    List<Intent> digestBatch(UUID run, Intent after) {
        return page("digest_run_id = ? AND status = 'PENDING'", after, run);
    }

    private List<Intent> page(String filter, Intent after, Object... values) {
        var arguments = new java.util.ArrayList<>(java.util.Arrays.asList(values));
        String cursor = "";
        if (after != null) {
            cursor = " AND (received_at, id) > (?, ?)";
            arguments.add(timestamp(after.receivedAt()));
            arguments.add(after.id());
        }
        arguments.add(PAGE_SIZE);
        return jdbc.query("SELECT * FROM notification_email_outbox WHERE " + filter + cursor
                + " ORDER BY received_at, id LIMIT ?", NotificationEmailStore::intent, arguments.toArray());
    }

    void attach(UUID run, List<UUID> items) {
        jdbc.batchUpdate("""
                UPDATE notification_email_outbox SET digest_run_id = ? WHERE id = ? AND status = 'PENDING'
                """, items.stream().map(id -> new Object[]{run, id}).toList());
    }

    Optional<Intent> immediate(Claim job) {
        return jdbc.query("""
                SELECT * FROM notification_email_outbox
                WHERE id = ? AND status = 'PROCESSING' AND claim_token = ? AND mode = 'IMMEDIATE'
                """, NotificationEmailStore::intent, job.id(), job.token()).stream().findFirst();
    }

    void cancelMode(UUID user, Category category, EmailMode mode, Instant now) {
        jdbc.update("""
                UPDATE notification_email_outbox
                SET status = 'CANCELLED', next_attempt_at = ?, claim_token = NULL, lease_until = NULL
                WHERE recipient_id = ? AND category = ? AND mode <> ? AND status IN ('PENDING', 'PROCESSING')
                """, timestamp(now), user, category.name(), mode.name());
    }

    List<UUID> pendingTasks(UUID user, UUID workspace, UUID after) {
        return jdbc.queryForList("""
                SELECT DISTINCT task_id FROM notification_email_outbox
                WHERE recipient_id = ? AND workspace_id = ? AND status IN ('PENDING', 'PROCESSING')
                    AND (CAST(? AS uuid) IS NULL OR task_id > ?)
                ORDER BY task_id LIMIT ?
                """, UUID.class, user, workspace, after, after, PAGE_SIZE);
    }

    void cancelTask(UUID user, UUID workspace, UUID task, Instant now) {
        cancelTasks(user, workspace, List.of(task), now);
    }

    void cancelTasks(UUID user, UUID workspace, List<UUID> tasks, Instant now) {
        if (tasks.isEmpty()) return;
        new NamedParameterJdbcTemplate(jdbc).update("""
                UPDATE notification_email_outbox
                SET status = 'CANCELLED', next_attempt_at = :now, claim_token = NULL, lease_until = NULL
                WHERE recipient_id = :user AND workspace_id = :workspace AND task_id IN (:tasks)
                    AND status IN ('PENDING', 'PROCESSING')
                """, Map.of("now", timestamp(now), "user", user, "workspace", workspace, "tasks", tasks));
    }

    void cancelPending(UUID id, Instant now) {
        jdbc.update("""
                UPDATE notification_email_outbox SET status = 'CANCELLED', next_attempt_at = ?
                WHERE id = ? AND status = 'PENDING'
                """, timestamp(now), id);
    }

    Optional<Claim> claim(Queue queue, Instant now, Instant expires) {
        // Queue table and filter come only from the enum. Each claim locks at most one dispatch row.
        String claimSql = """
                SELECT id, recipient_id, correlation_id, attempts, %s AS queued_at FROM %s
                WHERE %s ((status = 'PENDING' AND next_attempt_at <= ?) OR
                    (status = 'PROCESSING' AND lease_until <= ?))
                ORDER BY next_attempt_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
                """.formatted(queue == Queue.IMMEDIATE ? "received_at" : "next_attempt_at", queue.table, queue.filter);
        UUID token = UUID.randomUUID();
        var next = jdbc.query(claimSql, (row, index) -> new Claim(queue, row.getObject("id", UUID.class),
                row.getObject("recipient_id", UUID.class), token, row.getObject("correlation_id", UUID.class),
                row.getInt("attempts") + 1, instant(row, "queued_at"), expires), timestamp(now), timestamp(now))
                .stream().findFirst();
        next.ifPresent(job -> {
            if (job.attempts() > MAX_ATTEMPTS) {
                jdbc.update("UPDATE " + queue.table + " " + """
                        SET status = 'FAILED', next_attempt_at = ?, claim_token = NULL, lease_until = NULL WHERE id = ?
                        """, timestamp(now), job.id());
                finishDigestItems(job, Status.FAILED, now);
            } else {
                jdbc.update("UPDATE " + queue.table + " " + """
                        SET status = 'PROCESSING', attempts = ?, claim_token = ?, lease_until = ? WHERE id = ?
                        """, job.attempts(), token, timestamp(expires), job.id());
            }
        });
        // Return exhausted rows too so the worker records their terminal outcome after commit.
        return next;
    }

    boolean current(Claim job, Instant now) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM " + job.queue().table + " " + """
                    WHERE id = ? AND claim_token = ? AND status = 'PROCESSING' AND lease_until > ?)
                """, Boolean.class, job.id(), job.token(), timestamp(now)));
    }

    boolean finish(Claim job, Status status, Instant nextAttempt, Instant now, boolean refundAttempt) {
        int update = jdbc.update("UPDATE " + job.queue().table + " " + """
                SET status = ?, attempts = ?, next_attempt_at = ?, claim_token = NULL, lease_until = NULL
                WHERE id = ? AND claim_token = ? AND status = 'PROCESSING' AND lease_until > ?
                """, status.name(), job.attempts() - (refundAttempt ? 1 : 0), timestamp(nextAttempt),
                job.id(), job.token(), timestamp(now));
        if (update == 1 && status != Status.PENDING) {
            finishDigestItems(job, status, now);
        }
        return update == 1;
    }

    private void finishDigestItems(Claim job, Status status, Instant now) {
        if (job.queue() == Queue.DIGEST) {
            jdbc.update("""
                    UPDATE notification_email_outbox SET status = ?, next_attempt_at = ?
                    WHERE digest_run_id = ? AND status = 'PENDING'
                    """, status.name(), timestamp(now), job.id());
        }
    }

    private static Intent intent(ResultSet row, int index) throws SQLException {
        return new Intent(row.getObject("id", UUID.class), row.getObject("recipient_id", UUID.class),
                row.getObject("workspace_id", UUID.class), row.getObject("board_id", UUID.class),
                row.getObject("task_id", UUID.class), Category.valueOf(row.getString("category")),
                EmailMode.valueOf(row.getString("mode")), instant(row, "occurred_at"), instant(row, "received_at"),
                row.getObject("correlation_id", UUID.class));
    }
}
