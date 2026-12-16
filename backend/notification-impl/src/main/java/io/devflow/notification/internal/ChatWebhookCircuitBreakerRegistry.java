package io.devflow.notification.internal;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Per-destination circuit breakers for workspace chat webhooks (T-063 Task 4.3, design D8).
 *
 * <p>Tuning is copied from {@code NotificationEmailSender.java:83-92}. A delivery attempt runs
 * <strong>outside</strong> every lock (T-050): the map only holds breaker instances, and a missing
 * instance is created by a plain {@link ConcurrentHashMap#putIfAbsent} that performs no I/O. LRU
 * eviction is applied by {@link #evict} on delete/disable and by a bounded insert path when the
 * registry exceeds {@code maxEntries}, so a workspace cannot grow it without limit.
 *
 * <p>Outcome classification lives here rather than in the transport so the "permanent rejection is
 * not a provider failure" rule cannot drift between the Test button and the worker: only timeouts,
 * network/DNS errors, 408, 429 and 5xx count as breaker failures.
 */
class ChatWebhookCircuitBreakerRegistry implements ChatWebhookBreakerStateReader {
    static final int SLIDING_WINDOW_SIZE = 10;
    static final int MINIMUM_NUMBER_OF_CALLS = 3;
    static final float FAILURE_RATE_THRESHOLD = 50f;
    static final Duration WAIT_DURATION_IN_OPEN_STATE = Duration.ofMinutes(1);
    static final int PERMITTED_CALLS_IN_HALF_OPEN_STATE = 1;
    static final int MAX_ENTRIES = 1_000;

    /** One attempt result: {@code permitted} false means the breaker refused the call. */
    record Attempt(boolean permitted, ChatWebhookHttpClient.Outcome outcome) {
        static Attempt refused() {
            return new Attempt(false, null);
        }
    }

    private final MeterRegistry metrics;
    private final int maxEntries;
    private final Map<UUID, CircuitBreaker> breakers = new ConcurrentHashMap<>();
    /** Insertion order of destination ids; guarded by its own monitor for O(1) LRU bookkeeping only. */
    private final Map<UUID, Boolean> order = new LinkedHashMap<>(16, 0.75f, true);

    ChatWebhookCircuitBreakerRegistry(MeterRegistry metrics) {
        this(metrics, MAX_ENTRIES);
    }

    ChatWebhookCircuitBreakerRegistry(MeterRegistry metrics, int maxEntries) {
        this.metrics = metrics;
        this.maxEntries = Math.max(1, maxEntries);
        if (metrics != null) {
            metrics.gauge(BREAKER_OPEN_GAUGE, this, ChatWebhookCircuitBreakerRegistry::openCount);
        }
    }

    /** The gauge name is duplicated here to keep the metrics class free of a circular reference. */
    static final String BREAKER_OPEN_GAUGE = ChatWebhookMetrics.BREAKER_OPEN;

    @Override
    public String state(UUID destinationId) {
        if (destinationId == null) {
            return CLOSED;
        }
        CircuitBreaker breaker = breakers.get(destinationId);
        return breaker == null ? CLOSED : breaker.getState().name();
    }

    /**
     * Runs {@code call} inside the destination's breaker. {@code permitted} is false when the breaker
     * is open, and the caller leaves the work queued (and refunds the attempt) instead of sending.
     */
    Attempt execute(UUID destinationId, Supplier<ChatWebhookHttpClient.Outcome> call) {
        CircuitBreaker breaker = breaker(destinationId);
        if (!breaker.tryAcquirePermission()) {
            return Attempt.refused();
        }
        ChatWebhookHttpClient.Outcome outcome;
        try {
            outcome = call.get();
        } catch (RuntimeException exception) {
            breaker.onError(0, java.util.concurrent.TimeUnit.NANOSECONDS,
                    new IllegalStateException(exception.getClass().getSimpleName()));
            throw exception;
        }
        record(breaker, outcome);
        return new Attempt(true, outcome);
    }

    /** Records the outcome of an attempt that ran outside {@link #execute} (e.g. a fenced retry). */
    void record(UUID destinationId, ChatWebhookHttpClient.Outcome outcome) {
        record(breaker(destinationId), outcome);
    }

    private static void record(CircuitBreaker breaker, ChatWebhookHttpClient.Outcome outcome) {
        if (countsAsFailure(outcome)) {
            breaker.onError(0, java.util.concurrent.TimeUnit.NANOSECONDS, new ProviderFailure());
        } else {
            breaker.onSuccess(0, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }

    /**
     * Only a provider-side failure opens the breaker: a network/DNS/timeout error, 408, 429 or 5xx.
     * Permanent 4xx rejections, 3xx redirects and blocked targets are our own terminal decisions.
     */
    static boolean countsAsFailure(ChatWebhookHttpClient.Outcome outcome) {
        if (outcome == null) {
            return true;
        }
        if (outcome.failure() != null) {
            return true;
        }
        if (outcome.permanent()) {
            return false;
        }
        int status = outcome.status();
        return status == 408 || status == 429 || status >= 500;
    }

    /** Drops the destination's breaker (delete/disable) so a re-enabled destination starts CLOSED. */
    void evict(UUID destinationId) {
        if (destinationId == null) {
            return;
        }
        breakers.remove(destinationId);
        synchronized (order) {
            order.remove(destinationId);
        }
    }

    /** Evicts every destination of one workspace without touching other workspaces. */
    void evictAll(java.util.Collection<UUID> destinationIds) {
        if (destinationIds == null) {
            return;
        }
        destinationIds.forEach(this::evict);
    }

    int size() {
        return breakers.size();
    }

    private CircuitBreaker breaker(UUID destinationId) {
        UUID key = destinationId == null ? new UUID(0, 0) : destinationId;
        CircuitBreaker existing = breakers.get(key);
        if (existing != null) {
            touch(key);
            return existing;
        }
        CircuitBreaker created = CircuitBreaker.of(key.toString(), CircuitBreakerConfig.custom()
                .slidingWindowSize(SLIDING_WINDOW_SIZE)
                .minimumNumberOfCalls(MINIMUM_NUMBER_OF_CALLS)
                .failureRateThreshold(FAILURE_RATE_THRESHOLD)
                .waitDurationInOpenState(WAIT_DURATION_IN_OPEN_STATE)
                .permittedNumberOfCallsInHalfOpenState(PERMITTED_CALLS_IN_HALF_OPEN_STATE)
                .build());
        CircuitBreaker raced = breakers.putIfAbsent(key, created);
        if (raced != null) {
            return raced;
        }
        trim(key);
        return created;
    }

    /** LRU eviction by insertion/access order; only map operations run under the monitor. */
    private void trim(UUID inserted) {
        while (true) {
            UUID oldest = null;
            synchronized (order) {
                order.putIfAbsent(inserted, Boolean.TRUE);
                if (order.size() <= maxEntries) {
                    return;
                }
                oldest = order.keySet().iterator().next();
                order.remove(oldest);
            }
            if (oldest != null) {
                breakers.remove(oldest);
            }
        }
    }

    private void touch(UUID destinationId) {
        synchronized (order) {
            order.putIfAbsent(destinationId, Boolean.TRUE);
        }
    }

    private double openCount() {
        long open = breakers.values().stream()
                .filter(breaker -> breaker.getState() != CircuitBreaker.State.CLOSED)
                .count();
        return open;
    }

    /** Marker that names only the failure kind, never a URL, host or upstream body. */
    static final class ProviderFailure extends RuntimeException {
        ProviderFailure() {
            super("Chat webhook provider unavailable", null, false, false);
        }
    }
}
