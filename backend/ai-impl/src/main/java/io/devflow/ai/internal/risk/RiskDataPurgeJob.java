package io.devflow.ai.internal.risk;

import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.outcome.AnswerOutcomes;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Daily retention of the AI module's deadline-risk data (T-037, design D3/D4).
 *
 * <ul>
 *   <li>Completion-pace rows older than {@code devflow.ai.risk.pace-retention} (default 30 days).</li>
 *   <li>Flags whose due date is older than {@code devflow.ai.risk.overdue-lookback} plus a one-day margin: the scan
 *       never reads such a task again, so the flag can no longer de-duplicate anything. The margin keeps a flag that a
 *       scan still running (or started just before) may evaluate, so a purge overlapping a scan never lets the same
 *       alert go out twice. This also removes flags left behind by a due-date change, or written for a task or
 *       workspace whose deletion raced a running scan.</li>
 *   <li>Records of AI answers after their fixed 90 days ({@link AnswerOutcomes}).</li>
 * </ul>
 *
 * <p>Each purge runs, fails and is counted on its own ({@code devflow.ai.risk_purge{data, outcome}}), so a failing
 * completion purge never skips the flag purge. The two risk tables stay small (one row per recently completed task,
 * one per open task flagged in the scan window), so each of their purges is a single bounded delete.
 */
@Component
public class RiskDataPurgeJob {

    private static final Logger log = LoggerFactory.getLogger(RiskDataPurgeJob.class);

    private static final String CORRELATION_ID_KEY = "correlationId";

    /** Extra age a flag needs beyond the overdue look-back before it is purged. */
    static final Duration FLAG_PURGE_MARGIN = Duration.ofDays(1);

    private final RiskData.Pace tracker;
    private final RiskData.ExpiredFlags eraser;
    private final AnswerOutcomes outcomes;
    private final AiProperties.Risk properties;
    private final ObjectProvider<MeterRegistry> meterRegistry;
    private final Clock clock;
    private final ThreadPoolExecutor purgeExecutor;

    public RiskDataPurgeJob(RiskData.Pace tracker, RiskData.ExpiredFlags eraser, AnswerOutcomes outcomes,
            AiProperties aiProperties, ObjectProvider<MeterRegistry> meterRegistry, ObjectProvider<Clock> clock) {
        this.tracker = tracker;
        this.eraser = eraser;
        this.outcomes = outcomes;
        this.properties = aiProperties.getRisk();
        this.meterRegistry = meterRegistry;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        // Dedicated single thread with no queue: keeps slow deletes off Spring's shared scheduler thread
        // (which also drives the Git/CI outbox pollers) and skips overlapping triggers.
        this.purgeExecutor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new SynchronousQueue<>(), runnable -> {
            Thread thread = new Thread(runnable, "ai-risk-purge");
            thread.setDaemon(true);
            return thread;
        }, (runnable, executor) -> {
            if (!executor.isShutdown()) {
                log.warn("Deadline risk data purge skipped: the previous run is still going");
            }
        });
    }

    @Scheduled(cron = "${devflow.ai.risk.pace-purge-cron:0 40 3 * * *}", zone = "UTC")
    public void scheduledPurge() {
        purgeExecutor.execute(() -> {
            try {
                purge();
            } catch (RuntimeException exception) {
                log.error("Deadline risk data purge crashed exceptionType={}", exception.getClass().getSimpleName());
            }
        });
    }

    @PreDestroy
    void shutdown() {
        purgeExecutor.shutdown();
        try {
            if (!purgeExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                purgeExecutor.shutdownNow();
            }
        } catch (InterruptedException interrupted) {
            purgeExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /** Deletes expired rows now; returns how many rows were deleted in total. A failed purge counts as 0. */
    public int purge() {
        String previousCorrelation = MDC.get(CORRELATION_ID_KEY);
        MDC.put(CORRELATION_ID_KEY, UUID.randomUUID().toString());
        try {
            Instant now = clock.instant();
            int completions = purgeOne("completions",
                    () -> tracker.purgeOlderThan(now.minus(properties.getPaceRetention())));
            int flags = purgeOne("flags",
                    () -> eraser.purgeFlagsDueBefore(now.minus(properties.getOverdueLookback()).minus(FLAG_PURGE_MARGIN)));
            int answers = purgeOne("answer_outcomes", () -> outcomes.purgeExpired(now));
            log.info("Deadline risk data purge deletedCompletions={} deletedFlags={} deletedAnswerOutcomes={}", completions,
                    flags, answers);
            return completions + flags + answers;
        } finally {
            if (previousCorrelation == null) {
                MDC.remove(CORRELATION_ID_KEY);
            } else {
                MDC.put(CORRELATION_ID_KEY, previousCorrelation);
            }
        }
    }

    private int purgeOne(String data, Supplier<Integer> delete) {
        try {
            int deleted = delete.get();
            record(data, "success");
            return deleted;
        } catch (RuntimeException exception) {
            record(data, "failure");
            log.warn("Deadline risk data purge failed data={} exceptionType={}", data,
                    exception.getClass().getSimpleName());
            return 0;
        }
    }

    private void record(String data, String outcome) {
        try {
            MeterRegistry registry = meterRegistry.getIfAvailable();
            if (registry != null) {
                registry.counter("devflow.ai.risk_purge", "data", data, "outcome", outcome).increment();
            }
        } catch (RuntimeException exception) {
            log.warn("Deadline risk purge metric failed exceptionType={}", exception.getClass().getSimpleName());
        }
    }
}
