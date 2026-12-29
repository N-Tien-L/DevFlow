package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/**
 * T-063 Task 4.5: bounded-cardinality metrics and disclosure-free structured logs.
 *
 * <p>No meter — name, tag key or tag value — may carry a destination UUID, a URL, a host or a path, and
 * no captured application log line may carry a URL, host, path, payload or task title. A raw tag value
 * is only allowed to be a member of one of the closed sets in {@link ChatWebhookMetrics}.
 */
class ChatWebhookMetricsTest {
    private static final UUID DESTINATION = UUID.fromString("9f630000-0000-4000-8000-000000000001");
    private static final UUID WORKSPACE = UUID.fromString("9f630000-0000-4000-8000-000000000002");
    private static final UUID CORRELATION = UUID.fromString("9f630000-0000-4000-8000-000000000003");

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ChatWebhookMetrics metrics = new ChatWebhookMetrics(registry);
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void attach() {
        appender = new ListAppender<>();
        appender.start();
        ((Logger) LoggerFactory.getLogger(ChatWebhookMetrics.class)).addAppender(appender);
    }

    @AfterEach
    void detach() {
        ((Logger) LoggerFactory.getLogger(ChatWebhookMetrics.class)).detachAppender(appender);
        appender.stop();
    }

    @Test
    void everyDeliveryOutcomeHasABoundedCounterAndTimerShape() {
        for (String outcome : ChatWebhookMetrics.OUTCOMES) {
            metrics.delivery("SLACK", ChatWebhookEventFamily.CI_FAILURE.wireType(), outcome);
            metrics.latency("SLACK", outcome, 1_000_000L);
        }

        assertThat(registry.find(ChatWebhookMetrics.DELIVERY).counters()).hasSize(ChatWebhookMetrics.OUTCOMES.size());
        assertThat(registry.find(ChatWebhookMetrics.LATENCY).timers()).hasSize(ChatWebhookMetrics.OUTCOMES.size());
        assertThat(registry.find(ChatWebhookMetrics.DELIVERY).tagKeys("platform", "eventType", "outcome").counters())
                .hasSize(ChatWebhookMetrics.OUTCOMES.size());
    }

    @Test
    void anUnknownPlatformEventOrOutcomeFallsBackToABoundedValue() {
        metrics.delivery("https://hooks.slack.com/services/secret", "task.title.with.spaces", "not-an-outcome");
        metrics.delivery(null, null, null);

        var meters = registry.find(ChatWebhookMetrics.DELIVERY).counters();
        assertThat(meters).allSatisfy(meter -> {
            assertThat(meter.getId().getTag("platform")).isIn("none");
            assertThat(meter.getId().getTag("eventType")).isIn("unknown");
            assertThat(meter.getId().getTag("outcome")).isIn("failed");
        });
    }

    @Test
    void noMeterCarriesADestinationUuidUrlHostOrPath() {
        metrics.delivery("SLACK", "ci.task_failed", "sent");
        metrics.delivery("SLACK", "ci.task_failed", "retry");
        metrics.latency("DISCORD", "failed", 5L);
        metrics.admissionRejected("target_blocked");
        metrics.delivered(DESTINATION, WORKSPACE, "sent", 1, "ci.task_failed", CORRELATION);

        for (Meter meter : registry.getMeters()) {
            assertThat(meter.getId().getName()).doesNotContain(DESTINATION.toString());
            for (var tag : meter.getId().getTags()) {
                assertThat(tag.getKey()).isNotIn("destinationId", "destination", "workspaceId", "webhookId");
                assertThat(tag.getValue())
                        .doesNotContain(DESTINATION.toString())
                        .doesNotContain(WORKSPACE.toString())
                        .doesNotContain("hooks.")
                        .doesNotContain("https://")
                        .doesNotContain("/services/");
            }
        }
    }

    @Test
    void theBreakerGaugeCarriesNoTags() {
        var breakers = new ChatWebhookCircuitBreakerRegistry(registry);
        breakers.execute(DESTINATION, () -> new ChatWebhookHttpClient.Outcome(200,
                ChatWebhookHttpClient.SENT, false, null));

        var gauge = registry.get(ChatWebhookMetrics.BREAKER_OPEN).gauge();
        assertThat(gauge.getId().getTags()).isEmpty();
        assertThat(registry.find(ChatWebhookMetrics.BREAKER_OPEN).gauges()).hasSize(1);
    }

    @Test
    void theAdmissionCounterTagsOnlyABoundedReason() {
        metrics.admissionRejected("target_blocked");
        metrics.admissionRejected("secret_unavailable");
        metrics.admissionRejected("invalid_request");
        metrics.admissionRejected("https://hooks.slack.com/services/workspace-fixture");

        var counters = registry.find(ChatWebhookMetrics.ADMISSION_REJECTED).counters();
        assertThat(counters).isNotEmpty();
        assertThat(counters).allSatisfy(counter ->
                assertThat(counter.getId().getTag("reason")).isIn(ChatWebhookMetrics.ADMISSION_REASONS));
        assertThat(registry.counter(ChatWebhookMetrics.ADMISSION_REJECTED, "reason", "invalid_request").count())
                .isEqualTo(2.0);
    }

    @Test
    void structuredDeliveryLogsCarryOnlyAllowListedFields() {
        metrics.delivered(DESTINATION, WORKSPACE, "sent", 2, "ci.task_failed", CORRELATION);

        assertThat(appender.list).hasSize(1);
        String message = appender.list.getFirst().getFormattedMessage();
        assertThat(message)
                .contains("destinationId=" + DESTINATION)
                .contains("workspaceId=" + WORKSPACE)
                .contains("outcome=sent")
                .contains("attempt=2")
                .contains("eventType=ci.task_failed")
                .contains("correlationId=" + CORRELATION);
        assertThat(message).doesNotContain("https://").doesNotContain("hooks.").doesNotContain("/services/");
    }

    @Test
    void anOutcomeOrEventOutsideTheClosedSetsIsCoercedBeforeLogging() {
        metrics.delivered(DESTINATION, WORKSPACE, "https://hooks.slack.com/secret", 1,
                "task.title.private", CORRELATION);

        String message = appender.list.getFirst().getFormattedMessage();
        assertThat(message).contains("outcome=failed").contains("eventType=unknown");
        assertThat(message).doesNotContain("hooks.slack.com").doesNotContain("task.title.private");
    }

    @Test
    void theNoopInstanceIsSafeWhenNoRegistryIsConfigured() {
        var noop = ChatWebhookMetrics.noop();

        noop.delivery("SLACK", "ci.task_failed", "sent");
        noop.latency("SLACK", "sent", 1L);
        noop.admissionRejected("target_blocked");
        noop.delivered(DESTINATION, WORKSPACE, "sent", 1, "ci.task_failed", CORRELATION);

        assertThat(appender.list).hasSize(1);
        assertThat(appender.list.getFirst().getFormattedMessage()).doesNotContain("hooks.");
    }

    @Test
    void everyOutcomeAndReasonSetIsClosed() {
        assertThat(ChatWebhookMetrics.OUTCOMES).containsExactlyInAnyOrder(
                "sent", "retry", "failed", "breaker_open", "cancelled", "skipped");
        assertThat(ChatWebhookMetrics.ADMISSION_REASONS).containsExactlyInAnyOrder(
                "target_blocked", "secret_unavailable", "invalid_request");
        assertThat(List.of(ChatWebhookMetrics.OUTCOMES).size()).isPositive();
    }
}
