package io.devflow.ai.internal.analysis;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.api.CiAnalysisResponse.Analysis;
import io.devflow.ai.internal.analysis.CiAnalysisStore.Row;
import io.devflow.ai.internal.ci.CiFailureSummarizerService;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.fix.SuggestedFixGenerator;
import io.devflow.common.event.CiAnalysisFinishedEvent;
import io.devflow.gitci.api.CiFailureContext;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Works through the stored analyses, one at a time and the same in both runners (ci-ai-flow-redesign D1). No
 * transaction is open while GitCI, Board or the model is asked.
 */
public class CiAnalysisPoller {

    static final Duration GROUPING_WAIT = Duration.ofMinutes(2);
    static final Duration AGAIN = Duration.ofSeconds(10);
    static final Duration SOURCE_WAIT = Duration.ofMinutes(15);

    private static final Logger log = LoggerFactory.getLogger(CiAnalysisPoller.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final CiAnalysisStore store;
    private final CiAnalysisSources sources;
    private final SuggestedFixGenerator generator;
    private final CiAnalysisEvents events;
    private final CiAnalysisFence fence;
    private final AiProperties properties;
    private final MeterRegistry meters;
    private final Clock clock;

    public CiAnalysisPoller(CiAnalysisStore store, CiAnalysisSources sources, SuggestedFixGenerator generator,
            CiAnalysisEvents events, CiAnalysisFence fence, AiProperties properties, MeterRegistry meters,
            Clock clock) {
        this.store = store;
        this.sources = sources;
        this.generator = generator;
        this.events = events;
        this.fence = fence;
        this.properties = properties;
        this.meters = meters;
        this.clock = clock;
    }

    /** One step; false when nothing is due. */
    public boolean runOne() {
        Instant now = clock.instant();
        var expired = store.claimExpired(now);
        if (expired.isPresent()) {
            expire(expired.get());
            return true;
        }
        var requested = store.claimRequested(now);
        if (requested.isPresent()) {
            var row = requested.get();
            generate(row, context(row));
            return true;
        }
        var waiting = store.claimWaiting(now);
        if (waiting.isPresent()) {
            decide(waiting.get());
            return true;
        }
        return false;
    }

    /** The call may have been paid for, so it is never repeated by itself. */
    private void expire(Row row) {
        log.warn("CI analysis lost its lease and is not requested again workspaceId={} pipelineId={}",
                row.workspaceId(), row.pipelineId());
        finish(row, row.announced() ? context(row) : null, "FAILED", () -> store.fail(row, clock.instant()));
    }

    /** Null when GitCI cannot be read. */
    private CiFailureContext context(Row row) {
        try {
            return sources.context(row.workspaceId(), row.pipelineId()).orElse(null);
        } catch (RuntimeException unavailable) {
            log.warn("CI failure context could not be read workspaceId={} pipelineId={} exceptionType={}",
                    row.workspaceId(), row.pipelineId(), unavailable.getClass().getSimpleName());
            return null;
        }
    }

    private void decide(Row row) {
        CiFailureContext context;
        try {
            context = sources.context(row.workspaceId(), row.pipelineId()).orElse(null);
        } catch (RuntimeException unavailable) {
            retry(row, unavailable);
            return;
        }
        Instant now = clock.instant();
        if (context == null || context.taskIds().isEmpty()) {
            end(row, context, "SKIPPED", "NO_TASK", null);
        } else if (context.superseded()) {
            end(row, context, "SKIPPED", "SUPERSEDED", null);
        } else if (!context.groupingFinished() && now.isBefore(row.createdAt().plus(GROUPING_WAIT))) {
            store.waitAgain(row, now.plus(AGAIN), now);
        } else if (context.teamFixFailureId() != null && !context.teamFixFailed()) {
            end(row, context, "TEAM_FIX", null, null);
        } else if (start(row, context)) {
            generate(new Row(row.pipelineId(), row.workspaceId(), context.failureId(), context.groupId(), "RUNNING",
                    null, null, null, null, false, row.attempts(), row.createdAt(), now), context);
        }
    }

    /** Rules 5 to 8, in one transaction so that a group is analysed once and the limit holds. */
    private boolean start(Row row, CiFailureContext context) {
        Outcome outcome = store.inTransaction(() -> {
            // A person's request may have taken the row since the claim. Then nothing is decided and no unit is used.
            if (!fence.writable(row.workspaceId()) || !store.lockClaim(row)) {
                return Outcome.NOTHING;
            }
            Instant now = clock.instant();
            var groupId = context.groupId();
            if (groupId != null) {
                store.lockGroup(row.workspaceId(), groupId);
                var ready = store.readyOfGroup(row.workspaceId(), groupId, row.pipelineId(),
                        context.teamFixFailed());
                if (ready.isPresent()) {
                    return record(row, context, "READY", null,
                            store.decide(row, "READY", null, ready.get(), context.failureId(), groupId, now),
                            "shared");
                }
                if (store.runningInGroup(row.workspaceId(), groupId, row.pipelineId())) {
                    store.waitAgain(row, now.plus(AGAIN), now);
                    return Outcome.NOTHING;
                }
            }
            var settings = store.settings(row.workspaceId());
            String reason = !properties.getAutoAnalysis().isEnabled() || !settings.enabled() ? "OFF" : null;
            if (reason == null && !store.consume(row.workspaceId(), LocalDate.ofInstant(now, ZoneOffset.UTC),
                    settings.dailyLimit())) {
                reason = "LIMIT";
            }
            if (reason != null) {
                return record(row, context, "SKIPPED", reason,
                        store.decide(row, "SKIPPED", reason, null, context.failureId(), groupId, now),
                        reason.toLowerCase(Locale.ROOT));
            }
            return store.decide(row, "RUNNING", null, null, context.failureId(), groupId, now)
                    ? Outcome.CALL : Outcome.NOTHING;
        });
        return outcome == Outcome.CALL;
    }

    private enum Outcome { NOTHING, CALL }

    private Outcome record(Row row, CiFailureContext context, String state, String reason, boolean stored,
            String metric) {
        if (stored) {
            publish(row, context, reason == null ? state : reason);
            count(metric);
        }
        return Outcome.NOTHING;
    }

    /** A decision without a model call. */
    private void end(Row row, CiFailureContext context, String state, String reason, java.util.UUID source) {
        finish(row, "NO_TASK".equals(reason) ? null : context, reason == null ? state : reason,
                () -> store.decide(row, state, reason, source, context == null ? null : context.failureId(),
                        context == null ? null : context.groupId(), clock.instant()));
        count((reason == null ? state : reason).toLowerCase(Locale.ROOT));
    }

    private void retry(Row row, RuntimeException unavailable) {
        Instant now = clock.instant();
        Duration age = Duration.between(row.createdAt(), now);
        if (age.compareTo(SOURCE_WAIT) >= 0) {
            log.warn("CI analysis given up, GitCI stayed unavailable workspaceId={} pipelineId={}",
                    row.workspaceId(), row.pipelineId());
            // The tasks are unknown, so no event: Notification sends its held alert by itself.
            if (store.decide(row, "FAILED", null, null, null, null, now)) {
                count("failed");
            }
            return;
        }
        // Grows with the age of the row, from 10 seconds to 2 minutes.
        long delay = Math.max(10, Math.min(120, age.toSeconds() / 2));
        log.info("CI analysis waits for GitCI workspaceId={} pipelineId={} delaySeconds={} exceptionType={}",
                row.workspaceId(), row.pipelineId(), delay, unavailable.getClass().getSimpleName());
        store.waitAgain(row, now.plusSeconds(delay), now);
    }

    private void generate(Row row, CiFailureContext context) {
        CiFailureContext forEvent = row.announced() ? context : null;
        SuggestedFixGenerator.Generated answer = null;
        try {
            var summary = summary(row);
            if (summary != null) {
                answer = generator.generate(store.settings(row.workspaceId()).language(),
                        task(row, context), summary.repo(), summary.commitSha(), summary.providerRunId(),
                        summary.runAttempt(), summary.markdown());
            }
        } catch (RuntimeException failure) {
            log.warn("CI analysis failed workspaceId={} pipelineId={} exceptionType={}", row.workspaceId(),
                    row.pipelineId(), failure.getClass().getSimpleName());
        }
        if (answer == null) {
            finish(row, forEvent, "FAILED", () -> store.fail(row, clock.instant()));
            count("failed");
            return;
        }
        String content = json(new Analysis(answer.summary(), answer.steps(), answer.diff(), answer.confidence(),
                answer.caveats()));
        String model = answer.model();
        finish(row, forEvent, "READY", () -> store.complete(row, content, model,
                context != null && context.teamFixFailed(), clock.instant()));
        count("ready");
        log.info("CI analysis stored workspaceId={} pipelineId={} steps={} requested={}", row.workspaceId(),
                row.pipelineId(), answer.steps().size(), row.requested());
    }

    /** Null without evidence: the fallback text says nothing about the failure, so the model could only guess. */
    private CiAnalysisStore.Summary summary(Row row) {
        var summary = store.summary(row.workspaceId(), row.pipelineId()).orElse(null);
        if (summary != null && CiFailureSummarizerService.FALLBACK_SUMMARY.equals(summary.markdown())) {
            sources.summarizeAgain(row.workspaceId(), row.pipelineId());
            summary = store.summary(row.workspaceId(), row.pipelineId())
                    .filter(again -> !CiFailureSummarizerService.FALLBACK_SUMMARY.equals(again.markdown()))
                    .orElse(null);
        }
        return summary;
    }

    private CiAnalysisSources.TaskText task(Row row, CiFailureContext context) {
        if (context == null || context.taskIds().isEmpty()) {
            return null;
        }
        try {
            return sources.task(row.workspaceId(), context.taskIds().getFirst()).orElse(null);
        } catch (RuntimeException unavailable) {
            log.warn("Task could not be read for an analysis workspaceId={} pipelineId={} exceptionType={}",
                    row.workspaceId(), row.pipelineId(), unavailable.getClass().getSimpleName());
            return null;
        }
    }

    /** The new state and its event commit together, and neither after the workspace was erased. */
    private void finish(Row row, CiFailureContext context, String result, java.util.function.BooleanSupplier write) {
        store.inTransaction(() -> {
            if (fence.writable(row.workspaceId()) && write.getAsBoolean()) {
                publish(row, context, result);
            }
            return null;
        });
    }

    private void publish(Row row, CiFailureContext context, String result) {
        if (context == null || context.taskIds().isEmpty()) {
            return;
        }
        events.finished(new CiAnalysisFinishedEvent(row.workspaceId(), row.pipelineId(), context.taskIds(), result,
                context.repeated(), clock.instant()));
    }

    private void count(String result) {
        meters.counter("devflow.ai.ci_analysis", "result", result).increment();
    }

    private static String json(Analysis analysis) {
        try {
            return JSON.writeValueAsString(analysis);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("The analysis could not be written");
        }
    }
}
