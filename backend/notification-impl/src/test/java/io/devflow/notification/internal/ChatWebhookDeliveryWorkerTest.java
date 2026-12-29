package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.notification.internal.ChatWebhookDeliverySender.Kind;
import io.devflow.notification.internal.ChatWebhookDeliverySender.Result;
import io.devflow.notification.internal.ChatWebhookDeliveryStore.Claim;
import io.devflow.notification.internal.ChatWebhookDeliveryStore.Status;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * T-063 Task 4.1: durable delivery worker mechanics with a fixed clock and a stubbed sender.
 *
 * <p>Covers the five-attempt budget with jittered exponential backoff, terminal failure on exhaustion
 * and on permanent rejection, the breaker-open refund, the disabled-destination cancel, the fail-closed
 * behaviour when no encryption key is configured, and destination isolation. The stubbed outbound call
 * also asserts it runs outside a database transaction (backend skill: no outbound I/O inside one).
 */
class ChatWebhookDeliveryWorkerTest {
    private static final Instant NOW = Instant.parse("2026-12-14T15:00:00Z");
    private static final UUID DESTINATION = UUID.fromString("5b630000-0000-4000-8000-000000000001");
    private static final UUID OTHER_DESTINATION = UUID.fromString("5b630000-0000-4000-8000-000000000002");
    private static final UUID WORKSPACE = UUID.fromString("5b630000-0000-4000-8000-00000000000a");
    private static final UUID EVENT = UUID.fromString("5b630000-0000-4000-8000-00000000000b");
    private static final UUID JOB = UUID.fromString("5b630000-0000-4000-8000-00000000000c");
    private static final UUID CORRELATION = UUID.fromString("5b630000-0000-4000-8000-00000000000d");

    private final ChatWebhookDeliveryStore store = mock(ChatWebhookDeliveryStore.class);
    private final ChatWebhookDeliverySender sender = mock(ChatWebhookDeliverySender.class);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final ChatWebhookDeliveryWorker worker;

    ChatWebhookDeliveryWorkerTest() {
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:webhook-worker", "sa", "");
        worker = new ChatWebhookDeliveryWorker(store, sender, Clock.fixed(NOW, ZoneOffset.UTC),
                new ChatWebhookMetrics(metrics), new DataSourceTransactionManager(dataSource));
        when(store.finish(any(), any(), any(), any(), any(), anyBoolean())).thenReturn(true);
    }

    private Claim claim(UUID destination, int attempts) {
        return new Claim(JOB, UUID.fromString("5b630000-0000-4000-8000-0000000000aa"), destination, WORKSPACE,
                ChatWebhookPlatform.SLACK, ChatWebhookEventFamily.CI_FAILURE.wireType(), EVENT, CORRELATION, attempts,
                NOW.plusSeconds(120), "{}");
    }

    private static Result result(Kind kind) {
        return new Result(kind, null, Duration.ofMillis(1));
    }

    /** Sums every delivery counter with this outcome, whatever platform/event tags it carries. */
    private double delivered(String outcome) {
        return metrics.find(ChatWebhookMetrics.DELIVERY).tag("outcome", outcome).counters().stream()
                .mapToDouble(Counter::count).sum();
    }

    @Test
    void aTransientFailureRetriesWithBoundedJitteredBackoff() {
        Claim job = claim(DESTINATION, 2);
        when(store.claim(any(), any())).thenReturn(Optional.of(job));
        when(sender.deliver(job)).thenReturn(result(Kind.TRANSIENT));

        assertThat(worker.process()).isTrue();

        var status = ArgumentCaptor.forClass(Status.class);
        var next = ArgumentCaptor.forClass(Instant.class);
        verify(store).finish(eq(job), status.capture(), eq("retry"), next.capture(), eq(NOW), eq(false));
        assertThat(status.getValue()).isEqualTo(Status.PENDING);
        assertThat(next.getValue()).isBetween(NOW.plusSeconds(30), NOW.plusSeconds(3600));
        assertThat(delivered("retry")).isEqualTo(1.0);
    }

    @Test
    void theFifthFailureMarksTheDeliveryFailedTerminally() {
        Claim job = claim(DESTINATION, ChatWebhookDeliveryStore.MAX_ATTEMPTS);
        when(store.claim(any(), any())).thenReturn(Optional.of(job));
        when(sender.deliver(job)).thenReturn(result(Kind.TRANSIENT));

        worker.process();

        verify(store).finish(eq(job), eq(Status.FAILED), eq("failed"), eq(NOW), eq(NOW), eq(false));
        assertThat(delivered("failed")).isEqualTo(1.0);
    }

    @Test
    void aPermanentRejectionFailsWithoutSchedulingAnotherAttempt() {
        Claim job = claim(DESTINATION, 1);
        when(store.claim(any(), any())).thenReturn(Optional.of(job));
        when(sender.deliver(job)).thenReturn(result(Kind.PERMANENT));

        worker.process();

        verify(store).finish(eq(job), eq(Status.FAILED), eq("failed"), eq(NOW), eq(NOW), eq(false));
    }

    @Test
    void anOpenBreakerLeavesTheWorkQueuedAndRefundsTheAttempt() {
        Claim job = claim(DESTINATION, 3);
        when(store.claim(any(), any())).thenReturn(Optional.of(job));
        when(sender.deliver(job)).thenReturn(result(Kind.BREAKER_OPEN));

        worker.process();

        var next = ArgumentCaptor.forClass(Instant.class);
        verify(store).finish(eq(job), eq(Status.PENDING), eq("breaker_open"), next.capture(), eq(NOW), eq(true));
        assertThat(next.getValue()).isAfterOrEqualTo(NOW.plus(Duration.ofMinutes(1)));
        assertThat(delivered("breaker_open")).isEqualTo(1.0);
    }

    @Test
    void aDisabledDestinationCancelsTheClaimWithNoUpstreamCall() {
        Claim job = claim(DESTINATION, 1);
        when(store.claim(any(), any())).thenReturn(Optional.of(job));
        when(sender.deliver(job)).thenReturn(result(Kind.DESTINATION_DISABLED));

        worker.process();

        verify(store).finish(eq(job), eq(Status.CANCELLED), eq("cancelled"), eq(NOW), eq(NOW), eq(false));
        assertThat(delivered("cancelled")).isEqualTo(1.0);
    }

    @Test
    void aDeletedDestinationCancelsRatherThanFailing() {
        Claim job = claim(DESTINATION, 2);
        when(store.claim(any(), any())).thenReturn(Optional.of(job));
        when(sender.deliver(job)).thenReturn(result(Kind.DESTINATION_GONE));

        worker.process();

        verify(store).finish(eq(job), eq(Status.CANCELLED), eq("cancelled"), eq(NOW), eq(NOW), eq(false));
    }

    @Test
    void aMissingEncryptionKeyLeavesTheDeliveryPendingWithoutConsumingAnAttempt() {
        Claim job = claim(DESTINATION, 4);
        when(store.claim(any(), any())).thenReturn(Optional.of(job));
        when(sender.deliver(job)).thenReturn(result(Kind.KEY_UNAVAILABLE));

        worker.process();

        verify(store).finish(eq(job), eq(Status.PENDING), eq("retry"), any(Instant.class), eq(NOW), eq(true));
        assertThat(delivered("retry")).isEqualTo(1.0);
    }

    @Test
    void oneFailingDestinationNeverBlocksAHealthyOneForTheSameEvent() {
        Claim failing = claim(DESTINATION, 1);
        Claim healthy = claim(OTHER_DESTINATION, 1);
        var queue = new ArrayDeque<>(java.util.List.of(failing, healthy));
        when(store.claim(any(), any())).thenAnswer(invocation -> Optional.ofNullable(queue.poll()));
        when(sender.deliver(failing)).thenReturn(result(Kind.TRANSIENT));
        when(sender.deliver(healthy)).thenReturn(result(Kind.SENT));

        assertThat(worker.processBatch()).isEqualTo(2);

        verify(store).finish(eq(failing), eq(Status.PENDING), eq("retry"), any(), eq(NOW), eq(false));
        verify(store).finish(eq(healthy), eq(Status.SENT), eq("sent"), eq(NOW), eq(NOW), eq(false));
        assertThat(delivered("sent")).isEqualTo(1.0);
        assertThat(delivered("retry")).isEqualTo(1.0);
    }

    @Test
    void theOutboundAttemptRunsOutsideEveryTransaction() {
        Claim job = claim(DESTINATION, 1);
        when(store.claim(any(), any())).thenReturn(Optional.of(job));
        var callsOutsideTransaction = new AtomicBoolean(true);
        when(sender.deliver(job)).thenAnswer(invocation -> {
            callsOutsideTransaction.set(callsOutsideTransaction.get()
                    && !TransactionSynchronizationManager.isActualTransactionActive());
            return result(Kind.SENT);
        });
        when(store.finish(any(), any(), any(), any(), any(), anyBoolean())).thenAnswer(invocation -> {
            callsOutsideTransaction.set(callsOutsideTransaction.get()
                    && TransactionSynchronizationManager.isActualTransactionActive());
            return true;
        });

        worker.process();

        assertThat(callsOutsideTransaction).isTrue();
    }

    @Test
    void anEmptyQueueClaimsNothingAndStopsTheBatch() {
        when(store.claim(any(), any())).thenReturn(Optional.empty());

        assertThat(worker.process()).isFalse();
        assertThat(worker.processBatch()).isZero();
        verify(sender, never()).deliver(any());
        verify(store, never()).finish(any(), any(), any(), any(), any(), anyBoolean());
    }

    @Test
    void retryDelayGrowsExponentiallyAndNeverExceedsOneHour() {
        Duration first = ChatWebhookDeliveryWorker.retryDelay(1);
        Duration fifth = ChatWebhookDeliveryWorker.retryDelay(5);
        Duration exhausted = ChatWebhookDeliveryWorker.retryDelay(12);

        assertThat(first).isBetween(Duration.ofSeconds(30), Duration.ofSeconds(38));
        assertThat(fifth.toSeconds()).isGreaterThan(first.toSeconds());
        assertThat(exhausted).isLessThanOrEqualTo(Duration.ofHours(1));
    }

    @Test
    void aFailedFencedUpdateIsNotReportedAsDelivered() {
        Claim job = claim(DESTINATION, 1);
        when(store.claim(any(), any())).thenReturn(Optional.of(job));
        when(sender.deliver(job)).thenReturn(result(Kind.SENT));
        when(store.finish(any(), any(), any(), any(), any(), anyBoolean())).thenReturn(false);

        worker.process();

        // A stale completion (another worker owns the lease) must not increment the sent counter.
        assertThat(delivered("sent")).isZero();
    }

    @Test
    void aTransportFailureNeverBecomesAnUnhandledWorkerFailure() {
        Claim job = claim(DESTINATION, 1);
        when(store.claim(any(), any())).thenReturn(Optional.of(job));
        when(sender.deliver(job)).thenThrow(new IllegalStateException("socket"));

        worker.process();

        verify(store).finish(eq(job), eq(Status.PENDING), eq("retry"), any(), eq(NOW), eq(false));
    }

    @Test
    void structuredLogsCarryOnlyAllowListedFields() {
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(
                ChatWebhookMetrics.class);
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            Claim job = claim(DESTINATION, 1);
            when(store.claim(any(), any())).thenReturn(Optional.of(job));
            when(sender.deliver(job)).thenReturn(result(Kind.SENT));

            worker.process();

            assertThat(appender.list).anySatisfy(event -> {
                String message = event.getFormattedMessage();
                assertThat(message).contains("destinationId=" + DESTINATION)
                        .contains("workspaceId=" + WORKSPACE)
                        .contains("outcome=sent")
                        .contains("eventType=ci.task_failed")
                        .contains("attempt=1");
                assertThat(message).doesNotContain("http://").doesNotContain("https://").doesNotContain("{}");
            });
        } finally {
            logger.detachAppender(appender);
        }
    }
}
