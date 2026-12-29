package io.devflow.split;

import io.devflow.auth.internal.entity.WorkspaceErasureReceiptEntity;
import io.devflow.auth.internal.workspace.DeferredErasure;
import io.devflow.auth.internal.workspace.WorkspaceDeletionService;
import io.devflow.split.ErasureCalls.Answer;
import io.devflow.split.ErasureCalls.Subject;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Connection;
import java.sql.Date;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Makes the other services erase a deleted workspace or account. The job is stored with the deletion and stays until
 * every service has confirmed two passes. The second one starts after the longest request that was allowed before the
 * deletion must have ended, and removes what such a request still wrote.
 *
 * <p>A call has no end of attempts: the deletion is final, so there is nothing to go back to. No transaction is open
 * during a call. A lease lets another Auth continue after a crash, and a repeated call has no further effect.
 */
final class ErasureJobs implements DeferredErasure, AutoCloseable {

    /** Longer than any request budget; the longest is the two minutes of the AI chat. */
    static final Duration SECOND_PASS_DELAY = Duration.ofMinutes(3);
    static final Duration MAX_RETRY_DELAY = Duration.ofMinutes(5);
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration LEASE = CALL_TIMEOUT.multipliedBy(2);
    private static final long IDLE_MILLIS = 1000;
    private static final long METRICS_EVERY_NANOS = Duration.ofSeconds(15).toNanos();
    private static final List<String> WORKSPACE_PARTICIPANTS = List.of("board", "gitci", "ai", "notification");
    /** AI, and GitCI in its commits, keep what the monolith also keeps, see docs/SPLIT_STACK_LIMITATIONS.md. */
    private static final List<String> USER_PARTICIPANTS = List.of("board", "gitci", "notification");

    private static final Logger log = LoggerFactory.getLogger(ErasureJobs.class);

    @FunctionalInterface
    interface Call {
        Answer erase(String participant, Subject subject, UUID id, Duration timeout);
    }

    private record Step(UUID job, String participant, Subject kind, UUID subject, int passes, int attempts, UUID lease) {}

    private final DataSource data;
    private final JdbcTemplate jdbc;
    private final Call call;
    private final Clock clock;
    private final Duration secondPassDelay;
    private final MeterRegistry meters;
    private final AtomicLong open = new AtomicLong();
    private final AtomicLong oldestMillis = new AtomicLong();
    private final List<Thread> workers = new ArrayList<>();

    ErasureJobs(DataSource data, Call call, Clock clock, Duration secondPassDelay, MeterRegistry meters) {
        this.data = data;
        this.jdbc = new JdbcTemplate(data);
        this.jdbc.setQueryTimeout(2);
        this.call = call;
        this.clock = clock;
        this.secondPassDelay = secondPassDelay;
        this.meters = meters;
        Gauge.builder("devflow.split.erasure.jobs.open", open, AtomicLong::get)
                .description("Deleted workspaces and accounts that a service has not erased completely").register(meters);
        Gauge.builder("devflow.split.erasure.jobs.oldest.age", oldestMillis,
                        since -> since.get() == 0 ? 0 : Math.max(0, clock.millis() - since.get()) / 1000d)
                .description("Age of the oldest open erasure job").baseUnit("seconds").register(meters);
    }

    @Override
    public void workspace(UUID workspaceId) {
        store(Subject.WORKSPACE, workspaceId, WORKSPACE_PARTICIPANTS);
    }

    @Override
    public void user(UUID userId) {
        store(Subject.USER, userId, USER_PARTICIPANTS);
    }

    private void store(Subject kind, UUID subject, List<String> participants) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("An erasure job belongs in the transaction of the deletion");
        }
        UUID job = UUID.randomUUID();
        var now = Timestamp.from(clock.instant());
        jdbc.update("INSERT INTO split_erasure_jobs (id, kind, subject_id, created_at) VALUES (?, ?, ?, ?)",
                job, kind.name(), subject, now);
        for (String participant : participants) {
            jdbc.update("INSERT INTO split_erasure_steps (job_id, participant, next_attempt_at) VALUES (?, ?, ?)",
                    job, participant, now);
        }
    }

    /** One thread for each service, so that a slow one never delays the others. */
    ErasureJobs start() {
        for (String participant : WORKSPACE_PARTICIPANTS) {
            workers.add(Thread.ofPlatform().daemon(true).name("erasure-" + participant).start(() -> work(participant)));
        }
        return this;
    }

    private void work(String participant) {
        long measured = System.nanoTime() - METRICS_EVERY_NANOS;
        while (!Thread.currentThread().isInterrupted()) {
            boolean busy = false;
            try {
                busy = runOne(participant);
                // One of the threads is enough for the gauges.
                if ("board".equals(participant) && System.nanoTime() - measured >= METRICS_EVERY_NANOS) {
                    measure();
                    measured = System.nanoTime();
                }
            } catch (SQLException | RuntimeException failure) {
                log.warn("Erasure jobs for {} are unavailable: {}", participant, ErasureCalls.reason(failure));
            }
            try {
                if (!busy) Thread.sleep(IDLE_MILLIS);
            } catch (InterruptedException stopped) {
                return;
            }
        }
    }

    /** @return whether there was something to do */
    boolean runOne(String participant) throws SQLException {
        Step step = claim(participant);
        if (step == null) return false;
        Answer answer;
        try {
            answer = call.erase(participant, step.kind(), step.subject(), CALL_TIMEOUT);
        } catch (RuntimeException failed) {
            // Neither the message nor the subject: the log must not say more than which service is behind.
            log.warn("{} has not erased a deleted {} yet, attempt {}", participant, step.kind().path(), step.attempts());
            retry(step, "failed");
            return true;
        }
        if (step.passes() == 0 || answer == Answer.ERASED) {
            confirm(step);
        } else {
            log.info("{} still removes files of a deleted {}", participant, step.kind().path());
            retry(step, "pending");
        }
        return true;
    }

    private Step claim(String participant) throws SQLException {
        Instant now = clock.instant();
        UUID lease = UUID.randomUUID();
        try (var conn = data.getConnection(); var claim = conn.prepareStatement("""
                UPDATE split_erasure_steps s SET lease = ?, lease_until = ?, attempts = s.attempts + 1
                FROM split_erasure_jobs j
                WHERE j.id = s.job_id AND s.participant = ? AND s.job_id = (
                    SELECT job_id FROM split_erasure_steps
                    WHERE participant = ? AND passes < 2 AND next_attempt_at <= ?
                      AND (lease_until IS NULL OR lease_until <= ?)
                    ORDER BY next_attempt_at, job_id LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING j.id, j.kind, j.subject_id, s.passes, s.attempts
                """)) {
            claim.setObject(1, lease);
            claim.setTimestamp(2, Timestamp.from(now.plus(LEASE)));
            claim.setString(3, participant);
            claim.setString(4, participant);
            claim.setTimestamp(5, Timestamp.from(now));
            claim.setTimestamp(6, Timestamp.from(now));
            try (var row = claim.executeQuery()) {
                return !row.next() ? null : new Step(row.getObject(1, UUID.class), participant,
                        Subject.valueOf(row.getString(2)), row.getObject(3, UUID.class), row.getInt(4), row.getInt(5), lease);
            }
        }
    }

    private void retry(Step step, String result) {
        count(step, result);
        jdbc.update("""
                UPDATE split_erasure_steps SET lease = NULL, lease_until = NULL, next_attempt_at = ?
                WHERE job_id = ? AND participant = ? AND lease = ?
                """, Timestamp.from(clock.instant().plus(retryDelay(step.attempts()))), step.job(), step.participant(),
                step.lease());
    }

    static Duration retryDelay(int attempts) {
        Duration delay = Duration.ofSeconds(2L << Math.clamp(attempts, 1, 10) - 1);
        return delay.compareTo(MAX_RETRY_DELAY) > 0 ? MAX_RETRY_DELAY : delay;
    }

    private void confirm(Step step) throws SQLException {
        Instant now = clock.instant();
        boolean finished = false;
        try (var conn = data.getConnection()) {
            conn.setAutoCommit(false);
            try {
                // The last two services can confirm at the same time. Only one of them may see that all are done.
                try (var lock = conn.prepareStatement("SELECT 1 FROM split_erasure_jobs WHERE id = ? FOR UPDATE")) {
                    lock.setObject(1, step.job());
                    lock.executeQuery();
                }
                if (advance(conn, step, now)) finished = finish(conn, step, now);
                conn.commit();
            } catch (SQLException | RuntimeException failure) {
                conn.rollback();
                throw failure;
            }
        }
        count(step, "confirmed");
        if (finished) log.info("Every service erased a deleted {}", step.kind().path());
    }

    /** @return false when the lease was lost, so that another worker owns the step */
    private boolean advance(Connection conn, Step step, Instant now) throws SQLException {
        try (var update = conn.prepareStatement("""
                UPDATE split_erasure_steps
                SET passes = passes + 1, attempts = 0, lease = NULL, lease_until = NULL, next_attempt_at = ?
                WHERE job_id = ? AND participant = ? AND lease = ?
                """)) {
            // Counted from here and not from the deletion: a service that hung can only now go on with old requests.
            update.setTimestamp(1, Timestamp.from(now.plus(secondPassDelay)));
            update.setObject(2, step.job());
            update.setString(3, step.participant());
            update.setObject(4, step.lease());
            return update.executeUpdate() == 1;
        }
    }

    private static boolean finish(Connection conn, Step step, Instant now) throws SQLException {
        try (var delete = conn.prepareStatement("""
                DELETE FROM split_erasure_jobs j WHERE id = ?
                  AND NOT EXISTS (SELECT 1 FROM split_erasure_steps s WHERE s.job_id = j.id AND s.passes < 2)
                """)) {
            delete.setObject(1, step.job());
            if (delete.executeUpdate() == 0) return false;
        }
        if (step.kind() == Subject.WORKSPACE) {
            try (var receipt = conn.prepareStatement("""
                    INSERT INTO workspace_erasure_receipts (erased_on_utc, action, expires_at, created_at)
                    VALUES (?, ?, ?, ?)
                    """)) {
                receipt.setDate(1, Date.valueOf(LocalDate.ofInstant(now, ZoneOffset.UTC)));
                receipt.setString(2, WorkspaceErasureReceiptEntity.ACTION_WORKSPACE_DELETED);
                receipt.setTimestamp(3, Timestamp.from(now.plus(WorkspaceDeletionService.RECEIPT_TTL)));
                receipt.setTimestamp(4, Timestamp.from(now));
                receipt.executeUpdate();
            }
        }
        return true;
    }

    private void count(Step step, String result) {
        meters.counter("devflow.split.erasure.calls", "participant", step.participant(), "result", result).increment();
    }

    void measure() {
        jdbc.query("SELECT count(*), min(created_at) FROM split_erasure_jobs", row -> {
            open.set(row.getLong(1));
            oldestMillis.set(row.getTimestamp(2) == null ? 0 : row.getTimestamp(2).getTime());
        });
    }

    @Override
    public void close() throws InterruptedException {
        workers.forEach(Thread::interrupt);
        for (Thread worker : workers) worker.join(Duration.ofSeconds(2));
    }
}
