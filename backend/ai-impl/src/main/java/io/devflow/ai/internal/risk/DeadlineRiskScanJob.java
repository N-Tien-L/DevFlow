package io.devflow.ai.internal.risk;

import io.devflow.ai.internal.config.AiProperties;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodic deadline-risk scan (T-037, design D5, PRODUCT_SPEC 5.2b).
 *
 * <p>Each run reads the most urgent open, assigned tasks through {@link BoardApi} (Pattern B), evaluates them with
 * {@link DeadlineRiskRules} and hands each at-risk task to {@link DeadlineRiskFlagger}, which records and publishes in
 * its own transaction. The run itself is not transactional, so one task's failure never rolls back another's flag.
 *
 * <p>The scheduler only hands the run to the job's own single thread, so a long run never holds the application's
 * shared scheduler thread (which also drives the Git and CI outbox pollers).
 *
 * <p>Bounds: at most {@code max-tasks-per-run} tasks, at most {@code time-budget} of evaluation, and no overlapping
 * runs. A run that leaves tasks unevaluated (cap, budget or a per-task failure) records outcome {@code partial}; the
 * next run starts again from the most urgent tasks. A failed board read records {@code failure} and publishes
 * nothing. Logs carry ids, counts and template names only, under a fresh {@code correlationId} per run.
 *
 * <p>The workspace's completion pace is read only when the LOW rule could still apply (a TODO task that no stronger
 * rule matched), at most once per workspace and run. A failed pace read skips LOW for that workspace and makes the
 * run {@code partial}; HIGH and MEDIUM never depend on it. CI works the same way: after a failed read the rest of the
 * run goes without it and the run is {@code partial}.
 *
 * <p>The workspace's open work for the LOW rule is counted from the candidates read in this run (assigned tasks
 * only, within the cap), so it can only undercount, which makes LOW less likely, never more.
 */
@Component
public class DeadlineRiskScanJob {

    private static final Logger log = LoggerFactory.getLogger(DeadlineRiskScanJob.class);

    private static final String CORRELATION_ID_KEY = "correlationId";

    /** How long shutdown waits for a running scan to finish its current task (one flag transaction and delivery). */
    static final Duration SHUTDOWN_WAIT = Duration.ofSeconds(15);

    /** What a call to {@link #scan()} did. */
    public enum Outcome {
        SUCCESS, PARTIAL, FAILURE, SKIPPED, DISABLED;

        String tag() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    private final BoardApi boardApi;
    private final DeadlineRiskRules rules;
    private final RiskData.Flags flagger;
    private final RiskData.Pace completions;
    private final RiskData.Ci ci;
    private final AiProperties.Risk properties;
    private final ZoneId zone;
    private final ObjectProvider<MeterRegistry> meterRegistry;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean();
    private final ThreadPoolExecutor scanExecutor;
    private volatile boolean stopping;

    @Autowired
    public DeadlineRiskScanJob(BoardApi boardApi, DeadlineRiskRules rules, RiskData.Flags flagger,
            RiskData.Pace completions, RiskData.Ci ci, AiProperties aiProperties,
            ObjectProvider<MeterRegistry> meterRegistry, ObjectProvider<Clock> clock) {
        this(boardApi, rules, flagger, completions, ci, aiProperties.getRisk(), aiProperties.getDefaultTimeZone(),
                meterRegistry,
                clock.getIfAvailable(Clock::systemUTC));
    }

    DeadlineRiskScanJob(BoardApi boardApi, DeadlineRiskRules rules, RiskData.Flags flagger,
            RiskData.Pace completions, RiskData.Ci ci, AiProperties.Risk properties, ZoneId zone,
            ObjectProvider<MeterRegistry> meterRegistry, Clock clock) {
        this.boardApi = boardApi;
        this.rules = rules;
        this.flagger = flagger;
        this.completions = completions;
        this.ci = ci;
        this.zone = zone;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
        this.clock = clock;
        // One worker and no queue: a trigger that arrives while a run is still going is skipped, not queued.
        this.scanExecutor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new SynchronousQueue<>(), runnable -> {
            Thread thread = new Thread(runnable, "ai-risk-scan");
            thread.setDaemon(true);
            return thread;
        }, (runnable, executor) -> {
            if (executor.isShutdown()) {
                return;
            }
            log.warn("Deadline risk scan skipped: the previous run is still going");
            recordOutcome(Outcome.SKIPPED);
        });
    }

    /** Hands the run to the job's own thread and returns at once. */
    @Scheduled(cron = "${devflow.ai.risk.cron:0 15 * * * *}", zone = "UTC")
    public void scheduledScan() {
        if (!properties.isEnabled()) {
            return;
        }
        scanExecutor.execute(() -> {
            try {
                scan();
            } catch (RuntimeException exception) {
                // scan() handles its own failures; this only guards the worker thread.
                log.error("Deadline risk scan crashed exceptionType={}", exception.getClass().getSimpleName());
            }
        });
    }

    /**
     * Lets a running scan finish the task it is on (the loop stops before the next one), so a flag that just
     * committed still reaches Notification before the connection pool closes; interrupts it only after
     * {@link #SHUTDOWN_WAIT}.
     */
    @PreDestroy
    void shutdown() {
        stopping = true;
        scanExecutor.shutdown();
        try {
            if (!scanExecutor.awaitTermination(SHUTDOWN_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
                scanExecutor.shutdownNow();
            }
        } catch (InterruptedException exception) {
            scanExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /** Runs one scan now, unless risk detection is disabled or another scan is still running. */
    public Outcome scan() {
        if (!properties.isEnabled()) {
            return Outcome.DISABLED;
        }
        if (!running.compareAndSet(false, true)) {
            log.warn("Deadline risk scan skipped: the previous run is still going");
            recordOutcome(Outcome.SKIPPED);
            return Outcome.SKIPPED;
        }
        String previousCorrelationId = MDC.get(CORRELATION_ID_KEY);
        MDC.put(CORRELATION_ID_KEY, UUID.randomUUID().toString());
        long startNanos = System.nanoTime();
        Outcome outcome = Outcome.FAILURE;
        try {
            outcome = runScan();
            return outcome;
        } finally {
            running.set(false);
            recordOutcome(outcome);
            recordDuration(outcome, System.nanoTime() - startNanos);
            if (previousCorrelationId == null) {
                MDC.remove(CORRELATION_ID_KEY);
            } else {
                MDC.put(CORRELATION_ID_KEY, previousCorrelationId);
            }
        }
    }

    private Outcome runScan() {
        Instant now = clock.instant();
        // The time budget covers the whole run, including the board read.
        Instant started = now;
        int cap = properties.getMaxTasksPerRun();
        List<TaskDeadlineCandidate> fetched;
        try {
            // One extra row tells a run that hit the cap apart from one that read exactly the cap.
            fetched = boardApi.findOpenAssignedTasksDueBetween(
                    now.minus(properties.getOverdueLookback()), now.plus(properties.getLookAhead()), cap + 1);
        } catch (RuntimeException exception) {
            log.error("Deadline risk scan could not read candidates exceptionType={}",
                    exception.getClass().getSimpleName());
            return Outcome.FAILURE;
        }
        boolean capped = fetched.size() > cap;
        List<TaskDeadlineCandidate> candidates = capped ? fetched.subList(0, cap) : fetched;
        recordCandidates(candidates.size());
        flagger.startRun();

        Map<UUID, Long> openDueInWindow = openDueInWindow(candidates, now);
        Map<UUID, Long> paceByWorkspace = new HashMap<>();
        Set<UUID> paceUnavailable = new HashSet<>();
        Instant paceSince = now.minus(properties.getPaceWindow());
        Duration budget = properties.getTimeBudget();

        int evaluated = 0;
        int flagged = 0;
        int failed = 0;
        int paceFailed = 0;
        var ciStates = new CiStates();
        boolean outOfTime = false;
        boolean stopped = false;
        for (int index = 0; index < candidates.size(); index++) {
            TaskDeadlineCandidate candidate = candidates.get(index);
            if (stopping || Thread.currentThread().isInterrupted()) {
                stopped = true;
                break;
            }
            if (Duration.between(started, clock.instant()).compareTo(budget) >= 0) {
                outOfTime = true;
                break;
            }
            evaluated++;
            try {
                long open = openDueInWindow.getOrDefault(candidate.workspaceId(), 0L);
                RiskInput input = RiskInput.of(candidate);
                // Without pace the rules give every result except LOW; pace is read only if LOW could still apply.
                Optional<DeadlineRiskRules.Assessment> assessment = rules.assess(input, now, zone, 0, open);
                UUID workspace = candidate.workspaceId();
                if (assessment.isEmpty() && open > 0 && candidate.statusCategory() == ColumnStatusCategory.TODO
                        && !paceUnavailable.contains(workspace)) {
                    Long pace = paceByWorkspace.get(workspace);
                    if (pace == null) {
                        try {
                            pace = completions.completionsSince(workspace, paceSince);
                            paceByWorkspace.put(workspace, pace);
                        } catch (RuntimeException exception) {
                            paceUnavailable.add(workspace);
                            paceFailed++;
                            recordFailure("pace");
                            log.warn("Deadline risk pace read failed workspace={} exceptionType={}", workspace,
                                    exception.getClass().getSimpleName());
                        }
                    }
                    if (pace != null) {
                        assessment = rules.assess(input, now, zone, pace, open);
                    }
                }
                if (assessment.isPresent()) {
                    long pace = paceByWorkspace.getOrDefault(workspace, 0L);
                    if (ciStates.failing(candidates.subList(index, candidates.size()),
                            next -> rules.evaluate(RiskInput.of(next), now, zone, pace, open).isPresent())) {
                        assessment = rules.assess(input.withCiFailed(true), now, zone, pace, open);
                    }
                }
                if (assessment.isPresent() && flagger.flag(candidate, assessment.get())) {
                    flagged++;
                    recordFlag(assessment.get());
                    log.info("Deadline risk flagged task={} severity={} reason={}", candidate.taskId(),
                            assessment.get().severity(), assessment.get().reason());
                }
            } catch (RuntimeException exception) {
                failed++;
                recordFailure("flag");
                log.warn("Deadline risk evaluation failed task={} exceptionType={}", candidate.taskId(),
                        exception.getClass().getSimpleName());
            }
        }
        Outcome outcome = capped || outOfTime || stopped || failed > 0 || paceFailed > 0 || ciStates.unavailable
                ? Outcome.PARTIAL : Outcome.SUCCESS;
        log.info("Deadline risk scan outcome={} candidates={} evaluated={} flagged={} failed={} paceFailed={} "
                        + "ciUnavailable={} capped={} outOfTime={} stopped={}", outcome.tag(), candidates.size(), evaluated, flagged,
                failed, paceFailed, ciStates.unavailable, capped, outOfTime, stopped);
        return outcome;
    }

    /**
     * The CI states of one run. They are read in batches per workspace, and only for tasks that are at risk without
     * them, because CI alone is no risk. After a failed read the run goes on without CI.
     */
    private final class CiStates {
        private final Set<UUID> asked = new HashSet<>();
        private final Set<UUID> failing = new HashSet<>();
        private boolean unavailable;

        /** Whether CI fails for the first of {@code rest}. The batch is filled with later tasks at risk. */
        boolean failing(List<TaskDeadlineCandidate> rest, Predicate<TaskDeadlineCandidate> atRisk) {
            TaskDeadlineCandidate first = rest.getFirst();
            if (!unavailable && !asked.contains(first.taskId())) {
                UUID workspace = first.workspaceId();
                List<UUID> batch = Stream.concat(Stream.of(first), rest.stream().skip(1)
                                .filter(task -> workspace.equals(task.workspaceId()) && !asked.contains(task.taskId())
                                        && atRisk.test(task)))
                        .map(TaskDeadlineCandidate::taskId).limit(RiskData.Ci.BATCH).toList();
                try {
                    failing.addAll(ci.failing(workspace, batch));
                    asked.addAll(batch);
                } catch (RuntimeException exception) {
                    unavailable = true;
                    recordFailure("ci");
                    log.warn("Deadline risk CI read failed workspace={} exceptionType={}", workspace,
                            exception.getClass().getSimpleName());
                }
            }
            return failing.contains(first.taskId());
        }
    }

    /** Open candidates per workspace due between now and the look-ahead (overdue ones are not "due in" it). */
    private Map<UUID, Long> openDueInWindow(List<TaskDeadlineCandidate> candidates, Instant now) {
        Instant end = now.plus(properties.getLookAhead());
        Map<UUID, Long> counts = new HashMap<>();
        for (TaskDeadlineCandidate candidate : candidates) {
            if (candidate.dueDate() != null && candidate.workspaceId() != null
                    && !candidate.dueDate().isBefore(now) && !candidate.dueDate().isAfter(end)) {
                counts.merge(candidate.workspaceId(), 1L, Long::sum);
            }
        }
        return counts;
    }

    private void recordFlag(DeadlineRiskRules.Assessment assessment) {
        withRegistry(registry -> registry.counter("devflow.ai.risk_flagged",
                "severity", assessment.severity().name().toLowerCase(java.util.Locale.ROOT)).increment());
    }

    /** Per-task failures, so a run that fails every task is not mistaken for a healthy capped run. */
    private void recordFailure(String stage) {
        withRegistry(registry -> registry.counter("devflow.ai.risk_scan.failures", "stage", stage).increment());
    }

    private void recordOutcome(Outcome outcome) {
        withRegistry(registry -> registry.counter("devflow.ai.risk_scan", "outcome", outcome.tag()).increment());
    }

    private void recordDuration(Outcome outcome, long nanos) {
        withRegistry(registry -> Timer.builder("devflow.ai.risk_scan.duration")
                .description("Duration of one deadline risk scan")
                .tag("outcome", outcome.tag())
                .register(registry)
                .record(nanos, TimeUnit.NANOSECONDS));
    }

    private void recordCandidates(int count) {
        withRegistry(registry -> DistributionSummary.builder("devflow.ai.risk_scan.candidates")
                .description("Candidates read by one deadline risk scan")
                .register(registry)
                .record(count));
    }

    private void withRegistry(java.util.function.Consumer<MeterRegistry> action) {
        try {
            MeterRegistry registry = meterRegistry.getIfAvailable();
            if (registry != null) {
                action.accept(registry);
            }
        } catch (RuntimeException exception) {
            log.warn("Deadline risk metric failed exceptionType={}", exception.getClass().getSimpleName());
        }
    }
}
