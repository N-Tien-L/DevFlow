package io.devflow.ai.internal.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.ai.internal.config.AiProperties;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.board.api.TaskPriority;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Reason;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.ReasonCode;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Severity;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/** T-037 (design D5): the scan job's switch, bounds, failure handling, overlap guard and metrics. */
class DeadlineRiskScanJobTest {

    private static final Instant NOW = Instant.parse("2026-12-02T12:15:00Z");
    private static final UUID WORKSPACE = UUID.randomUUID();

    private final BoardApi boardApi = mock(BoardApi.class);
    private final DeadlineRiskFlagger flagger = mock(DeadlineRiskFlagger.class);
    private final TaskCompletionTracker completions = mock(TaskCompletionTracker.class);
    private final RiskData.Ci ci = mock(RiskData.Ci.class);
    private ZoneId zone = ZoneOffset.UTC;
    private final MeterRegistry registry = new SimpleMeterRegistry();
    private AiProperties.Risk properties;

    @BeforeEach
    void setUp() {
        properties = new AiProperties().getRisk();
        when(flagger.flag(any(), any())).thenReturn(true);
    }

    @Test
    void doesNothingWhenDisabled() {
        properties.setEnabled(false);

        assertThat(job(Clock.fixed(NOW, ZoneOffset.UTC)).scan()).isEqualTo(DeadlineRiskScanJob.Outcome.DISABLED);

        verifyNoInteractions(boardApi, flagger, completions);
        assertThat(registry.find("devflow.ai.risk_scan").counters()).isEmpty();
    }

    @Test
    void theScheduledTriggerDoesNothingWhenDisabled() {
        properties.setEnabled(false);
        DeadlineRiskScanJob job = job(Clock.fixed(NOW, ZoneOffset.UTC));
        try {
            job.scheduledScan();
        } finally {
            job.shutdown();
        }

        verifyNoInteractions(boardApi, flagger, completions);
        assertThat(registry.find("devflow.ai.risk_scan").counters()).isEmpty();
    }

    @Test
    void readsTheWindowAndFlagsAtRiskTasksWithMetrics() {
        TaskDeadlineCandidate high = todo(Duration.ofHours(20));
        TaskDeadlineCandidate medium = candidate(ColumnStatusCategory.IN_REVIEW, Duration.ofHours(20));
        TaskDeadlineCandidate none = candidate(ColumnStatusCategory.IN_PROGRESS, Duration.ofDays(5));
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), anyInt())).thenReturn(List.of(high, medium, none));

        assertThat(job(Clock.fixed(NOW, ZoneOffset.UTC)).scan()).isEqualTo(DeadlineRiskScanJob.Outcome.SUCCESS);

        verify(boardApi).findOpenAssignedTasksDueBetween(NOW.minus(Duration.ofDays(3)), NOW.plus(Duration.ofDays(7)),
                501);
        ArgumentCaptor<DeadlineRiskRules.Assessment> assessments =
                ArgumentCaptor.forClass(DeadlineRiskRules.Assessment.class);
        verify(flagger).flag(eq(high), assessments.capture());
        verify(flagger).flag(eq(medium), assessments.capture());
        verify(flagger, never()).flag(eq(none), any());
        assertThat(assessments.getAllValues()).extracting(DeadlineRiskRules.Assessment::severity)
                .containsExactly(Severity.HIGH, Severity.MEDIUM);
        assertThat(counter("devflow.ai.risk_flagged", "severity", "high")).isEqualTo(1);
        assertThat(counter("devflow.ai.risk_flagged", "severity", "medium")).isEqualTo(1);
        assertThat(counter("devflow.ai.risk_scan", "outcome", "success")).isEqualTo(1);
        assertThat(registry.find("devflow.ai.risk_scan.duration").tag("outcome", "success").timer().count())
                .isEqualTo(1);
        assertThat(registry.find("devflow.ai.risk_scan.candidates").summary().totalAmount()).isEqualTo(3);
    }

    @Test
    void anAlreadyFlaggedTaskIsNotCounted() {
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), anyInt()))
                .thenReturn(List.of(todo(Duration.ofHours(20))));
        when(flagger.flag(any(), any())).thenReturn(false);

        assertThat(job(Clock.fixed(NOW, ZoneOffset.UTC)).scan()).isEqualTo(DeadlineRiskScanJob.Outcome.SUCCESS);

        assertThat(registry.find("devflow.ai.risk_flagged").counters()).isEmpty();
    }

    @Test
    void stopsAtTheTaskCapWithOutcomePartial() {
        properties.setMaxTasksPerRun(2);
        List<TaskDeadlineCandidate> urgentFirst = List.of(
                todo(Duration.ofHours(1)), todo(Duration.ofHours(2)), todo(Duration.ofHours(3)));
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), eq(3))).thenReturn(urgentFirst);

        assertThat(job(Clock.fixed(NOW, ZoneOffset.UTC)).scan()).isEqualTo(DeadlineRiskScanJob.Outcome.PARTIAL);

        assertThat(flaggedInOrder()).as("the most urgent tasks, in Board's order").containsExactly(
                urgentFirst.get(0), urgentFirst.get(1));
        assertThat(counter("devflow.ai.risk_scan", "outcome", "partial")).isEqualTo(1);
    }

    @Test
    void readingExactlyTheCapIsASuccess() {
        properties.setMaxTasksPerRun(2);
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), eq(3)))
                .thenReturn(List.of(todo(Duration.ofHours(1)), todo(Duration.ofHours(2))));

        assertThat(job(Clock.fixed(NOW, ZoneOffset.UTC)).scan()).isEqualTo(DeadlineRiskScanJob.Outcome.SUCCESS);
    }

    @Test
    void stopsAtTheTimeBudgetWithOutcomePartial() {
        properties.setTimeBudget(Duration.ofSeconds(30));
        List<TaskDeadlineCandidate> urgentFirst = List.of(
                todo(Duration.ofHours(1)), todo(Duration.ofHours(2)), todo(Duration.ofHours(3)));
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), anyInt())).thenReturn(urgentFirst);
        // Every clock read advances 12s: the run start (0s), then one read per task check (12s, 24s, 36s).
        Clock ticking = new SteppingClock(NOW, Duration.ofSeconds(12));

        assertThat(job(ticking).scan()).isEqualTo(DeadlineRiskScanJob.Outcome.PARTIAL);

        assertThat(flaggedInOrder()).containsExactly(urgentFirst.get(0), urgentFirst.get(1));
        assertThat(counter("devflow.ai.risk_scan", "outcome", "partial")).isEqualTo(1);
        assertThat(registry.find("devflow.ai.risk_scan.duration").tag("outcome", "partial").timer().count())
                .isEqualTo(1);
    }

    @Test
    void aFailingBoardReadIsAFailureWithNoPublish() {
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), anyInt()))
                .thenThrow(new IllegalStateException("board down"));

        assertThat(job(Clock.fixed(NOW, ZoneOffset.UTC)).scan()).isEqualTo(DeadlineRiskScanJob.Outcome.FAILURE);

        verifyNoInteractions(flagger);
        assertThat(counter("devflow.ai.risk_scan", "outcome", "failure")).isEqualTo(1);
    }

    @Test
    void aFailingTaskDoesNotStopTheOthers() {
        TaskDeadlineCandidate broken = todo(Duration.ofHours(1));
        TaskDeadlineCandidate fine = todo(Duration.ofHours(2));
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), anyInt())).thenReturn(List.of(broken, fine));
        when(flagger.flag(eq(broken), any())).thenThrow(new IllegalStateException("insert failed"));

        assertThat(job(Clock.fixed(NOW, ZoneOffset.UTC)).scan()).isEqualTo(DeadlineRiskScanJob.Outcome.PARTIAL);

        verify(flagger).flag(eq(fine), any());
        assertThat(counter("devflow.ai.risk_flagged", "severity", "high")).isEqualTo(1);
        assertThat(counter("devflow.ai.risk_scan.failures", "stage", "flag")).isEqualTo(1);
    }

    @Test
    void aFailingPaceReadSkipsOnlyLowAndIsTriedOncePerWorkspace() {
        TaskDeadlineCandidate high = todo(Duration.ofHours(1));
        TaskDeadlineCandidate medium = candidate(ColumnStatusCategory.IN_PROGRESS, Duration.ofHours(20));
        TaskDeadlineCandidate slow1 = todo(Duration.ofDays(5));
        TaskDeadlineCandidate slow2 = todo(Duration.ofDays(6));
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), anyInt()))
                .thenReturn(List.of(high, medium, slow1, slow2));
        when(completions.completionsSince(any(), any())).thenThrow(new IllegalStateException("pace down"));

        assertThat(job(Clock.fixed(NOW, ZoneOffset.UTC)).scan()).isEqualTo(DeadlineRiskScanJob.Outcome.PARTIAL);

        assertThat(flaggedInOrder()).as("HIGH and MEDIUM never wait for pace").containsExactly(high, medium);
        verify(completions, times(1)).completionsSince(any(), any());
        assertThat(counter("devflow.ai.risk_scan.failures", "stage", "pace")).isEqualTo(1);
    }

    @Test
    void paceIsNotReadWhenNoTaskCouldBeLow() {
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), anyInt())).thenReturn(List.of(
                todo(Duration.ofHours(1)), todo(Duration.ofHours(50)),
                candidate(ColumnStatusCategory.IN_PROGRESS, Duration.ofDays(5))));

        assertThat(job(Clock.fixed(NOW, ZoneOffset.UTC)).scan()).isEqualTo(DeadlineRiskScanJob.Outcome.SUCCESS);

        verifyNoInteractions(completions);
    }

    @Test
    void openWorkForTheSlowPaceRuleIsCountedPerWorkspaceAndExcludesOverdueTasks() {
        UUID quiet = UUID.randomUUID();
        List<TaskDeadlineCandidate> tasks = new ArrayList<>();
        // The quiet workspace: ten overdue tasks (HIGH, but not "due in" the look-ahead) and one TODO due in 5 days.
        for (int i = 0; i < 10; i++) {
            tasks.add(new TaskDeadlineCandidate(UUID.randomUUID(), quiet, UUID.randomUUID(),
                    NOW.minus(Duration.ofHours(i + 1)), ColumnStatusCategory.IN_PROGRESS));
        }
        TaskDeadlineCandidate quietTodo = new TaskDeadlineCandidate(UUID.randomUUID(), quiet, UUID.randomUUID(),
                NOW.plus(Duration.ofDays(5)), ColumnStatusCategory.TODO);
        tasks.add(quietTodo);
        // The busy workspace: twelve TODO tasks due in 5 days.
        for (int i = 0; i < 12; i++) {
            tasks.add(todo(Duration.ofDays(5)));
        }
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), anyInt())).thenReturn(tasks);
        // 4 completions in 14 days expect 2 in the 7-day look-ahead: 12 open is behind, 1 open is not.
        when(completions.completionsSince(any(), any())).thenReturn(4L);

        job(Clock.fixed(NOW, ZoneOffset.UTC)).scan();

        verify(flagger, never()).flag(eq(quietTodo), any());
        assertThat(counter("devflow.ai.risk_flagged", "severity", "low")).isEqualTo(12);
        assertThat(counter("devflow.ai.risk_flagged", "severity", "high")).isEqualTo(10);
        verify(completions).completionsSince(eq(quiet), any());
        verify(completions).completionsSince(eq(WORKSPACE), any());
    }

    @Test
    void shutdownStopsTheRunBeforeTheNextTask() {
        TaskDeadlineCandidate first = todo(Duration.ofHours(1));
        TaskDeadlineCandidate second = todo(Duration.ofHours(2));
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), anyInt())).thenReturn(List.of(first, second));
        AtomicReference<DeadlineRiskScanJob> job = new AtomicReference<>();
        when(flagger.flag(eq(first), any())).thenAnswer(invocation -> {
            job.get().shutdown(); // as Spring would, while the first task is being flagged
            return true;
        });
        job.set(job(Clock.fixed(NOW, ZoneOffset.UTC)));

        assertThat(job.get().scan()).isEqualTo(DeadlineRiskScanJob.Outcome.PARTIAL);

        verify(flagger, never()).flag(eq(second), any());
    }

    @Test
    void theSlowPaceRuleUsesTheWorkspacePaceOncePerRun() {
        List<TaskDeadlineCandidate> slow = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            slow.add(todo(Duration.ofDays(5)));
        }
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), anyInt())).thenReturn(slow);
        when(completions.completionsSince(WORKSPACE, NOW.minus(Duration.ofDays(14)))).thenReturn(4L);

        job(Clock.fixed(NOW, ZoneOffset.UTC)).scan();

        verify(completions, times(1)).completionsSince(any(), any());
        assertThat(counter("devflow.ai.risk_flagged", "severity", "low")).isEqualTo(12);
    }

    @Test
    void aLargeUrgentTaskIsFlaggedThreeDaysAheadInTheZoneOfTheInstallation() {
        zone = ZoneId.of("Asia/Ho_Chi_Minh");
        // 00:15 on 31 December and 23:59 on 3 January in Vietnam; in UTC it is still the 30th.
        Instant morning = Instant.parse("2026-12-30T17:15:00Z");
        var t017 = new TaskDeadlineCandidate(UUID.randomUUID(), WORKSPACE, UUID.randomUUID(),
                Instant.parse("2027-01-03T16:59:00Z"), ColumnStatusCategory.IN_PROGRESS, TaskPriority.URGENT, 8, false);
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), anyInt())).thenReturn(List.of(t017));
        when(completions.completionsSince(any(), any())).thenReturn(20L);

        assertThat(job(Clock.fixed(morning.minusSeconds(3_600), ZoneOffset.UTC)).scan())
                .isEqualTo(DeadlineRiskScanJob.Outcome.SUCCESS);
        verify(flagger, never()).flag(any(), any());

        assertThat(job(Clock.fixed(morning, ZoneOffset.UTC)).scan()).isEqualTo(DeadlineRiskScanJob.Outcome.SUCCESS);

        var flag = flaggedAs(t017);
        assertThat(flag.severity()).isEqualTo(Severity.MEDIUM);
        assertThat(flag.reasons()).extracting(Reason::code)
                .containsExactly(ReasonCode.NOT_FINISHED, ReasonCode.LARGE, ReasonCode.URGENT);
    }

    @Test
    void aBlockAndAFailedRunRaiseTheSeverityOnceAndAreBothNamed() {
        List<TaskDeadlineCandidate> slow = new ArrayList<>();
        slow.add(new TaskDeadlineCandidate(UUID.randomUUID(), WORKSPACE, UUID.randomUUID(),
                NOW.plus(Duration.ofDays(5)), ColumnStatusCategory.TODO, TaskPriority.MEDIUM, null, true));
        for (int i = 0; i < 11; i++) {
            slow.add(todo(Duration.ofDays(5)));
        }
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), anyInt())).thenReturn(slow);
        when(completions.completionsSince(any(), any())).thenReturn(4L);
        when(ci.failing(eq(WORKSPACE), any())).thenReturn(Set.of(slow.getFirst().taskId()));

        assertThat(job(Clock.fixed(NOW, ZoneOffset.UTC)).scan()).isEqualTo(DeadlineRiskScanJob.Outcome.SUCCESS);

        var flag = flaggedAs(slow.getFirst());
        assertThat(flag.severity()).isEqualTo(Severity.MEDIUM);
        assertThat(flag.reasons()).containsExactly(new Reason(ReasonCode.SLOW_PACE, 120),
                new Reason(ReasonCode.BLOCKED, 120), new Reason(ReasonCode.CI_FAILED, 120));
        assertThat(flaggedAs(slow.getLast()).severity()).isEqualTo(Severity.LOW);
        verify(ci, times(1)).failing(any(), any());
    }

    @Test
    void ciIsReadInBatchesPerWorkspaceAndOnlyForTasksAtRisk() {
        UUID other = UUID.randomUUID();
        List<TaskDeadlineCandidate> tasks = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            tasks.add(todo(Duration.ofHours(1)));
        }
        TaskDeadlineCandidate foreign = new TaskDeadlineCandidate(UUID.randomUUID(), other, UUID.randomUUID(),
                NOW.plus(Duration.ofHours(2)), ColumnStatusCategory.TODO);
        TaskDeadlineCandidate onTime = candidate(ColumnStatusCategory.IN_PROGRESS, Duration.ofDays(5));
        tasks.add(foreign);
        tasks.add(onTime);
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), anyInt())).thenReturn(tasks);
        when(ci.failing(any(), any())).thenReturn(Set.of(onTime.taskId()));

        job(Clock.fixed(NOW, ZoneOffset.UTC)).scan();

        verify(ci).failing(WORKSPACE, tasks.subList(0, 50).stream().map(TaskDeadlineCandidate::taskId).toList());
        verify(ci).failing(WORKSPACE, tasks.subList(50, 60).stream().map(TaskDeadlineCandidate::taskId).toList());
        verify(ci).failing(other, List.of(foreign.taskId()));
        verify(flagger, never()).flag(eq(onTime), any());
    }

    @Test
    void unreadableCiLeavesTheOtherInputsAndIsNotAskedAgainInThatRun() {
        List<TaskDeadlineCandidate> tasks = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            tasks.add(candidate(ColumnStatusCategory.IN_PROGRESS, Duration.ofHours(20)));
        }
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), anyInt())).thenReturn(tasks);
        when(ci.failing(any(), any())).thenThrow(new IllegalStateException("git down"));

        assertThat(job(Clock.fixed(NOW, ZoneOffset.UTC)).scan()).isEqualTo(DeadlineRiskScanJob.Outcome.PARTIAL);

        assertThat(counter("devflow.ai.risk_flagged", "severity", "medium")).isEqualTo(60);
        assertThat(counter("devflow.ai.risk_scan.failures", "stage", "ci")).isEqualTo(1);
        verify(ci, times(1)).failing(any(), any());
    }

    private DeadlineRiskRules.Assessment flaggedAs(TaskDeadlineCandidate task) {
        ArgumentCaptor<DeadlineRiskRules.Assessment> flag = ArgumentCaptor.forClass(DeadlineRiskRules.Assessment.class);
        verify(flagger).flag(eq(task), flag.capture());
        return flag.getValue();
    }

    @Test
    void anOverlappingRunIsSkipped() throws Exception {
        CountDownLatch inFlag = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), anyInt()))
                .thenReturn(List.of(todo(Duration.ofHours(1))));
        when(flagger.flag(any(), any())).thenAnswer(invocation -> {
            inFlag.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return true;
        });
        DeadlineRiskScanJob job = job(Clock.fixed(NOW, ZoneOffset.UTC));
        AtomicReference<DeadlineRiskScanJob.Outcome> first = new AtomicReference<>();

        CompletableFuture<Void> running = CompletableFuture.runAsync(() -> first.set(job.scan()));
        assertThat(inFlag.await(10, TimeUnit.SECONDS)).isTrue();
        DeadlineRiskScanJob.Outcome second = job.scan();
        release.countDown();
        running.get(10, TimeUnit.SECONDS);

        assertThat(second).isEqualTo(DeadlineRiskScanJob.Outcome.SKIPPED);
        assertThat(first.get()).isEqualTo(DeadlineRiskScanJob.Outcome.SUCCESS);
        assertThat(counter("devflow.ai.risk_scan", "outcome", "skipped")).isEqualTo(1);
        assertThat(job.scan()).as("the guard is released after the run").isEqualTo(DeadlineRiskScanJob.Outcome.SUCCESS);
    }

    @Test
    void theScheduledTriggerRunsOffTheSchedulerThreadAndSkipsWhileBusy() throws Exception {
        CountDownLatch inFlag = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<String> flagThread = new AtomicReference<>();
        when(boardApi.findOpenAssignedTasksDueBetween(any(), any(), anyInt()))
                .thenReturn(List.of(todo(Duration.ofHours(1))));
        when(flagger.flag(any(), any())).thenAnswer(invocation -> {
            flagThread.set(Thread.currentThread().getName());
            inFlag.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return true;
        });
        DeadlineRiskScanJob job = job(Clock.fixed(NOW, ZoneOffset.UTC));
        try {
            job.scheduledScan(); // returns while the run is blocked in the flagger
            assertThat(inFlag.await(10, TimeUnit.SECONDS)).isTrue();
            job.scheduledScan(); // the single worker is busy: skipped, not queued

            assertThat(flagThread.get()).isEqualTo("ai-risk-scan");
            assertThat(counter("devflow.ai.risk_scan", "outcome", "skipped")).isEqualTo(1);
        } finally {
            release.countDown();
            job.shutdown();
        }
    }

    private DeadlineRiskScanJob job(Clock clock) {
        var beans = new StaticListableBeanFactory(Map.of("meterRegistry", registry));
        return new DeadlineRiskScanJob(boardApi, new DeadlineRiskRules(properties), flagger, completions, ci, properties, zone,
                beans.getBeanProvider(MeterRegistry.class), clock);
    }

    private List<TaskDeadlineCandidate> flaggedInOrder() {
        ArgumentCaptor<TaskDeadlineCandidate> flagged = ArgumentCaptor.forClass(TaskDeadlineCandidate.class);
        verify(flagger, org.mockito.Mockito.atLeast(0)).flag(flagged.capture(), any());
        return flagged.getAllValues();
    }

    private double counter(String name, String tag, String value) {
        Counter counter = registry.find(name).tag(tag, value).counter();
        return counter == null ? 0 : counter.count();
    }

    private static TaskDeadlineCandidate todo(Duration dueIn) {
        return candidate(ColumnStatusCategory.TODO, dueIn);
    }

    private static TaskDeadlineCandidate candidate(ColumnStatusCategory category, Duration dueIn) {
        return new TaskDeadlineCandidate(UUID.randomUUID(), WORKSPACE, UUID.randomUUID(), NOW.plus(dueIn), category);
    }

    /** A clock whose every read is {@code step} later than the previous one. */
    private static final class SteppingClock extends Clock {
        private Instant next;
        private final Duration step;

        SteppingClock(Instant start, Duration step) {
            this.next = start;
            this.step = step;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public synchronized Instant instant() {
            Instant current = next;
            next = next.plus(step);
            return current;
        }
    }
}
