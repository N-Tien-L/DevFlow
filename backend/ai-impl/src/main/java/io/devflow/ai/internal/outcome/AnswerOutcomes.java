package io.devflow.ai.internal.outcome;

import io.devflow.ai.internal.AiWorkspaceWriteFence;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.annotation.PreDestroy;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Remembers that an AI answer was given and what a person reported about it. A row names the workspace, the feature and
 * the model, never a prompt, an answer, a task or a user. Its random ID goes only to the person who asked.
 *
 * <p>Off unless {@code devflow.ai.outcomes.enabled} is true. Rows that exist are still purged while it is off.
 */
@Component
public class AnswerOutcomes {

    private static final Logger log = LoggerFactory.getLogger(AnswerOutcomes.class);

    /** The longest an answer waits for its record. */
    static final Duration STORE_LIMIT = Duration.ofSeconds(1);
    static final Duration RETENTION = Duration.ofDays(90);
    static final int REPORTS_PER_MINUTE = 30;
    private static final Set<String> REPORTED = Set.of("ACCEPTED", "CHANGED", "REJECTED");

    private static final int REPORT_TIMEOUT_SECONDS = 2;
    private static final int PURGE_TIMEOUT_SECONDS = 10;
    private static final int PURGE_BATCH = 1_000;
    /** The rest of a larger backlog waits for the next day. */
    private static final int MAX_PURGE_BATCHES = 100;

    private final DataSource data;
    private final TransactionTemplate storing;
    private final Consumer<UUID> writeFence;
    private final WorkspaceMembershipChecker membership;
    private final boolean enabled;
    private final MeterRegistry registry;
    private final Clock clock;
    /** Its own budget: a report calls no model, so it must not use up the AI quota. */
    private final AiRateLimiter limiter;
    /** Waiting for a connection can take longer than the limit, so an answer must not do it itself. */
    private final ThreadPoolExecutor writer;

    @Autowired
    public AnswerOutcomes(DataSource data, PlatformTransactionManager transactions, AiWorkspaceWriteFence writeFence,
            WorkspaceMembershipChecker membership, @Value("${devflow.ai.outcomes.enabled:false}") boolean enabled,
            ObjectProvider<MeterRegistry> registry, ObjectProvider<Clock> clock) {
        this(data, transactions, writeFence::require, membership, enabled,
                registry.getIfAvailable(SimpleMeterRegistry::new), clock.getIfAvailable(Clock::systemUTC));
    }

    /**
     * @param data       may be null while the record is off
     * @param writeFence runs in the storing transaction and throws when the workspace is deleted
     */
    public AnswerOutcomes(DataSource data, PlatformTransactionManager transactions, Consumer<UUID> writeFence,
            WorkspaceMembershipChecker membership, boolean enabled, MeterRegistry registry, Clock clock) {
        this.data = data;
        this.storing = new TransactionTemplate();
        this.storing.setTransactionManager(transactions);
        this.storing.setTimeout((int) STORE_LIMIT.toSeconds());
        this.writeFence = writeFence;
        this.membership = membership;
        this.enabled = enabled;
        this.registry = registry;
        this.clock = clock;
        this.limiter = new AiRateLimiter(REPORTS_PER_MINUTE, Duration.ofMinutes(1), registry);
        this.writer = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32), task -> {
            var thread = new Thread(task, "ai-answer-outcome");
            thread.setDaemon(true);
            return thread;
        });
        this.writer.allowCoreThreadTimeOut(true);
    }

    /** The time {@link #shown} may add to an answer. */
    public Duration longestDelay() {
        return enabled ? STORE_LIMIT : Duration.ZERO;
    }

    /**
     * Records that a validated answer is about to go out. Never throws.
     *
     * @return the ID for a later report, or null when the record is off or could not be stored in time
     */
    public UUID shown(AiFeature feature, UUID workspaceId, String model) {
        if (!enabled) {
            return null;
        }
        UUID id = UUID.randomUUID();
        var givenUp = new AtomicBoolean();
        Future<?> stored = null;
        try {
            stored = writer.submit(() -> store(id, feature, workspaceId, model, givenUp));
            stored.get(STORE_LIMIT.toMillis(), TimeUnit.MILLISECONDS);
            count(feature.tag(), "shown");
            return id;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            lost(feature, workspaceId, interrupted);
        } catch (ExecutionException failure) {
            lost(feature, workspaceId, failure.getCause());
        } catch (TimeoutException | RejectedExecutionException late) {
            lost(feature, workspaceId, late);
        }
        givenUp.set(true);
        if (stored != null) {
            stored.cancel(true);
        }
        return null;
    }

    private void store(UUID id, AiFeature feature, UUID workspaceId, String model, AtomicBoolean givenUp) {
        storing.executeWithoutResult(transaction -> {
            writeFence.accept(workspaceId);
            jdbc((int) STORE_LIMIT.toSeconds()).update("""
                    INSERT INTO ai_answer_outcomes (id, workspace_id, feature, model, outcome, shown_at)
                    VALUES (?, ?, ?, ?, 'SHOWN', ?)
                    """, id, workspaceId, feature.tag(), model, Timestamp.from(clock.instant()));
            if (givenUp.get()) {
                transaction.setRollbackOnly();
            }
        });
    }

    private void lost(AiFeature feature, UUID workspaceId, Throwable reason) {
        count(feature.tag(), "lost");
        log.warn("AI answer record lost feature={} workspaceId={} exceptionType={}", feature.tag(), workspaceId,
                reason.getClass().getSimpleName());
    }

    /**
     * Stores what a member says became of an answer. The latest report counts, and a repeated one changes nothing.
     *
     * @throws AiApiException 400/401/403/404/429/503
     */
    public void report(UUID userId, UUID workspaceId, UUID answerId, String outcome) {
        if (userId == null) {
            throw AiApiException.authenticationRequired();
        }
        limiter.check(userId, "answer_outcome");
        if (outcome == null || !REPORTED.contains(outcome)) {
            throw AiApiException.badRequest("AI_OUTCOME_INVALID", "outcome must be ACCEPTED, CHANGED or REJECTED.");
        }
        membership.requireMember(userId, workspaceId);
        if (!enabled) {
            throw answerNotFound();
        }
        try {
            update(workspaceId, answerId, outcome);
        } catch (DataAccessException unavailable) {
            log.error("AI answer report failed workspaceId={} answerId={} exceptionType={}", workspaceId, answerId,
                    unavailable.getClass().getSimpleName());
            throw AiApiException.serviceUnavailable("AI_OUTCOME_UNAVAILABLE",
                    "The report could not be saved. Please try again later.");
        }
    }

    private void update(UUID workspaceId, UUID answerId, String outcome) {
        record Known(String feature, String outcome) {
        }
        var jdbc = jdbc(REPORT_TIMEOUT_SECONDS);
        Instant now = clock.instant();
        List<Known> found = jdbc.query("""
                SELECT feature, outcome FROM ai_answer_outcomes WHERE id = ? AND workspace_id = ? AND shown_at >= ?
                """, (row, index) -> new Known(row.getString("feature"), row.getString("outcome")),
                answerId, workspaceId, Timestamp.from(now.minus(RETENTION)));
        if (found.isEmpty()) {
            throw answerNotFound();
        }
        if (found.getFirst().outcome().equals(outcome)) {
            return;
        }
        int updated = jdbc.update("""
                UPDATE ai_answer_outcomes SET outcome = ?, reported_at = ? WHERE id = ? AND workspace_id = ?
                """, outcome, Timestamp.from(now), answerId, workspaceId);
        if (updated == 0) {
            throw answerNotFound();
        }
        count(found.getFirst().feature(), outcome.toLowerCase(Locale.ROOT));
    }

    /** Deletes the records older than 90 days in short batches; returns how many were deleted. */
    public int purgeExpired(Instant now) {
        var jdbc = jdbc(PURGE_TIMEOUT_SECONDS);
        Timestamp oldest = Timestamp.from(now.minus(RETENTION));
        int total = 0;
        for (int batch = 0; batch < MAX_PURGE_BATCHES; batch++) {
            int deleted = jdbc.update("""
                    DELETE FROM ai_answer_outcomes WHERE id IN (
                        SELECT id FROM ai_answer_outcomes WHERE shown_at < ? LIMIT ?)
                    """, oldest, PURGE_BATCH);
            total += deleted;
            if (deleted < PURGE_BATCH) {
                break;
            }
        }
        return total;
    }

    @PreDestroy
    void shutdown() {
        writer.shutdownNow();
    }

    private JdbcTemplate jdbc(int timeoutSeconds) {
        var jdbc = new JdbcTemplate(data);
        jdbc.setQueryTimeout(timeoutSeconds);
        return jdbc;
    }

    private void count(String feature, String outcome) {
        registry.counter("devflow.ai.answer_outcomes", "feature", feature, "outcome", outcome).increment();
    }

    private static AiApiException answerNotFound() {
        return AiApiException.notFound("AI_ANSWER_NOT_FOUND", "No AI answer with this id can be reported on.");
    }
}
