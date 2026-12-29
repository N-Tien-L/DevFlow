package io.devflow.ai.internal.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.outcome.AnswerOutcomes;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/** T-037 (design D3/D4): each purge runs, fails and is counted on its own; flags keep a margin past the scan window. */
class RiskDataPurgeJobTest {

    private static final Instant NOW = Instant.parse("2026-12-02T03:40:00Z");

    private final TaskCompletionTracker tracker = mock(TaskCompletionTracker.class);
    private final RiskDataEraser eraser = mock(RiskDataEraser.class);
    private final AnswerOutcomes outcomes = mock(AnswerOutcomes.class);
    private final MeterRegistry registry = new SimpleMeterRegistry();

    @Test
    void purgesBothWithTheirCutoffsAndCountsSuccess() {
        when(tracker.purgeOlderThan(any())).thenReturn(2);
        when(eraser.purgeFlagsDueBefore(any())).thenReturn(3);
        when(outcomes.purgeExpired(NOW)).thenReturn(4);

        assertThat(job().purge()).isEqualTo(9);

        verify(tracker).purgeOlderThan(NOW.minus(Duration.ofDays(30)));
        verify(eraser).purgeFlagsDueBefore(NOW.minus(Duration.ofDays(3)).minus(Duration.ofDays(1)));
        assertThat(counter("completions", "success")).isEqualTo(1);
        assertThat(counter("flags", "success")).isEqualTo(1);
        assertThat(counter("answer_outcomes", "success")).isEqualTo(1);
    }

    @Test
    void aFailingCompletionPurgeStillPurgesFlags() {
        when(tracker.purgeOlderThan(any())).thenThrow(new IllegalStateException("db down"));
        when(eraser.purgeFlagsDueBefore(any())).thenReturn(3);

        assertThat(job().purge()).isEqualTo(3);

        assertThat(counter("completions", "failure")).isEqualTo(1);
        assertThat(counter("flags", "success")).isEqualTo(1);
    }

    @Test
    void scheduledPurgeRunsOnDedicatedThreadWithMdcCorrelationId() throws Exception {
        AtomicReference<String> threadName = new AtomicReference<>();
        AtomicReference<String> correlationDuringRun = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        when(tracker.purgeOlderThan(any())).thenAnswer(inv -> {
            threadName.set(Thread.currentThread().getName());
            correlationDuringRun.set(MDC.get("correlationId"));
            return 1;
        });
        when(eraser.purgeFlagsDueBefore(any())).thenAnswer(inv -> {
            done.countDown();
            return 0;
        });

        RiskDataPurgeJob purgeJob = job();
        try {
            purgeJob.scheduledPurge();
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(threadName.get()).isEqualTo("ai-risk-purge");
            assertThat(correlationDuringRun.get()).isNotBlank();
            assertThat(MDC.get("correlationId")).isNull();
        } finally {
            purgeJob.shutdown();
        }
    }

    private RiskDataPurgeJob job() {
        var beans = new StaticListableBeanFactory(Map.of("meterRegistry", registry, "clock",
                Clock.fixed(NOW, ZoneOffset.UTC)));
        return new RiskDataPurgeJob(tracker, eraser, outcomes, new AiProperties(), beans.getBeanProvider(MeterRegistry.class),
                beans.getBeanProvider(Clock.class));
    }

    private double counter(String data, String outcome) {
        Counter counter = registry.find("devflow.ai.risk_purge").tags("data", data, "outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }
}
