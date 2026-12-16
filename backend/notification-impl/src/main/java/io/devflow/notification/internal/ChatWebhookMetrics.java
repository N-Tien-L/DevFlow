package io.devflow.notification.internal;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bounded-cardinality observability for workspace chat webhooks (T-063 Task 4.5, design D8).
 *
 * <p>Every tag value comes from a closed set: the provider enum, the four event wire names plus
 * {@code test}, the six delivery outcomes and a small admission-reason list. A destination id, a URL,
 * a host and a path are <strong>never</strong> used as a tag value or logged (traps C8/C9): the
 * structured line carries only {@code destinationId}, {@code workspaceId}, {@code outcome},
 * {@code attempt}, {@code eventType} and {@code correlationId}.
 */
class ChatWebhookMetrics {
    static final String DELIVERY = "devflow.notification.webhook.delivery";
    static final String LATENCY = "devflow.notification.webhook.latency";
    static final String BREAKER_OPEN = "devflow.notification.webhook.breaker.open";
    static final String ADMISSION_REJECTED = "devflow.notification.webhook.admission.rejected";

    /** Delivery outcomes; the {@code skipped} value is an enqueue decision, not a provider failure. */
    static final Set<String> OUTCOMES = Set.of("sent", "retry", "failed", "breaker_open", "cancelled", "skipped");
    /** Admission rejection reasons; every value is a fixed, bounded string. */
    static final Set<String> ADMISSION_REASONS = Set.of("target_blocked", "secret_unavailable", "invalid_request");
    /** Tag value used when an enqueue decision has no destination platform yet. */
    static final String NO_PLATFORM = "none";

    private static final Logger log = LoggerFactory.getLogger(ChatWebhookMetrics.class);

    private final MeterRegistry metrics;

    ChatWebhookMetrics(MeterRegistry metrics) {
        this.metrics = metrics;
    }

    /** A metrics-free instance for unit wiring and tests that do not assert meters. */
    static ChatWebhookMetrics noop() {
        return new ChatWebhookMetrics(null);
    }

    void delivery(String platform, String eventType, String outcome) {
        if (metrics == null) {
            return;
        }
        try {
            metrics.counter(DELIVERY, "platform", platform(platform), "eventType", event(eventType),
                    "outcome", outcome(outcome)).increment();
        } catch (RuntimeException exception) {
            log.warn("Chat webhook metrics unavailable outcome={}", outcome(outcome));
        }
    }

    void latency(String platform, String outcome, long nanos) {
        if (metrics == null) {
            return;
        }
        try {
            Timer timer = metrics.timer(LATENCY, "platform", platform(platform), "outcome", outcome(outcome));
            timer.record(nanos, java.util.concurrent.TimeUnit.NANOSECONDS);
        } catch (RuntimeException exception) {
            log.warn("Chat webhook metrics unavailable outcome={}", outcome(outcome));
        }
    }

    void admissionRejected(String reason) {
        if (metrics == null) {
            return;
        }
        try {
            metrics.counter(ADMISSION_REJECTED, "reason",
                    ADMISSION_REASONS.contains(reason) ? reason : "invalid_request").increment();
        } catch (RuntimeException exception) {
            log.warn("Chat webhook admission metrics unavailable");
        }
    }

    /**
     * One structured delivery line. Never pass the URL, host, path, ciphertext, payload or task title:
     * only the six allow-listed fields below are accepted.
     */
    void delivered(UUID destinationId, UUID workspaceId, String outcome, int attempt, String eventType,
            UUID correlationId) {
        log.info("Chat webhook delivery destinationId={} workspaceId={} outcome={} attempt={} eventType={} "
                        + "correlationId={}", destinationId, workspaceId, outcome(outcome), attempt,
                event(eventType), correlationId);
    }

    private static String platform(String platform) {
        return switch (platform == null ? "" : platform) {
            case "SLACK", "DISCORD", "TEAMS" -> platform;
            default -> NO_PLATFORM;
        };
    }

    private static String event(String eventType) {
        if (eventType == null) {
            return "unknown";
        }
        if (eventType.equals("test")) {
            return eventType;
        }
        for (ChatWebhookEventFamily family : ChatWebhookEventFamily.values()) {
            if (family.wireType().equals(eventType)) {
                return eventType;
            }
        }
        return "unknown";
    }

    private static String outcome(String outcome) {
        return outcome != null && OUTCOMES.contains(outcome) ? outcome : "failed";
    }

    /** Delivery latency as the caller measures it; kept here so both paths use one timer name. */
    void latency(String platform, String outcome, Duration elapsed) {
        latency(platform, outcome, elapsed.toNanos());
    }
}
