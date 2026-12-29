package io.devflow.notification.internal;

import io.devflow.common.event.RiskDeadlineFlaggedEvent;
import io.devflow.notification.api.NotificationPreferences.Category;
import io.devflow.notification.api.NotificationResponse;
import io.devflow.notification.internal.ExpoPushClient.PushResult;
import io.devflow.notification.internal.ExpoPushClient.TicketResult;
import io.devflow.notification.internal.NotificationPreferenceStore.PushSettings;
import io.devflow.notification.internal.QuietHoursEvaluator.Decision;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Best-effort, post-commit Expo Push dispatcher running on a bounded platform-thread executor.
 *
 * <p>Never executes outbound HTTP inside a database transaction or while holding a monitor. Uses
 * bounded exponential retries and a programmatic Resilience4j {@link CircuitBreaker} matching
 * {@link ChatWebhookCircuitBreakerRegistry}. Auto-revokes tokens returning {@code DeviceNotRegistered}
 * in a separate short transaction. Never logs raw push tokens, recipient emails, or notification content.
 */
@Component
class ExpoPushDispatcher {
    private static final Logger log = LoggerFactory.getLogger(ExpoPushDispatcher.class);
    static final String METRIC_NAME = "devflow.notification.push";
    static final int SLIDING_WINDOW_SIZE = 10;
    static final int MINIMUM_NUMBER_OF_CALLS = 3;
    static final float FAILURE_RATE_THRESHOLD = 50f;
    static final Duration WAIT_DURATION_IN_OPEN_STATE = Duration.ofMinutes(1);
    static final int PERMITTED_CALLS_IN_HALF_OPEN_STATE = 1;

    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    record PushRequest(java.util.UUID recipientId, NotificationResponse notification, java.util.UUID boardId,
            Category category, RiskDeadlineFlaggedEvent.Severity severity,
            java.util.function.BooleanSupplier mayReceive) {
        PushRequest(java.util.UUID recipientId, NotificationResponse notification, java.util.UUID boardId,
                Category category, RiskDeadlineFlaggedEvent.Severity severity) {
            this(recipientId, notification, boardId, category, severity, () -> true);
        }

        PushRequest(java.util.UUID recipientId, NotificationResponse notification,
                Category category, RiskDeadlineFlaggedEvent.Severity severity) {
            this(recipientId, notification, null, category, severity);
        }
    }

    private final boolean noop;
    private final NotificationPushProperties properties;
    private final NotificationPreferenceStore preferences;
    private final NotificationDeviceService devices;
    private final ExpoPushClient client;
    private final Executor executor;
    private final MeterRegistry metrics;
    private final Clock clock;
    private final Sleeper sleeper;
    private final CircuitBreaker breaker;

    @Autowired
    ExpoPushDispatcher(NotificationPushProperties properties, NotificationPreferenceStore preferences,
            NotificationDeviceService devices, ExpoPushClient client,
            @Qualifier("notificationPushExecutor") Executor executor,
            MeterRegistry metrics, Clock clock) {
        this(false, properties, preferences, devices, client, executor, metrics, clock,
                duration -> Thread.sleep(Math.max(0L, duration.toMillis())),
                defaultCircuitBreaker());
    }

    ExpoPushDispatcher(NotificationPushProperties properties, NotificationPreferenceStore preferences,
            NotificationDeviceService devices, ExpoPushClient client, Executor executor,
            MeterRegistry metrics, Clock clock, Sleeper sleeper, CircuitBreaker breaker) {
        this(false, properties, preferences, devices, client, executor, metrics, clock, sleeper, breaker);
    }

    private ExpoPushDispatcher(boolean noop, NotificationPushProperties properties,
            NotificationPreferenceStore preferences, NotificationDeviceService devices, ExpoPushClient client,
            Executor executor, MeterRegistry metrics, Clock clock, Sleeper sleeper, CircuitBreaker breaker) {
        this.noop = noop;
        this.properties = properties;
        this.preferences = preferences;
        this.devices = devices;
        this.client = client;
        this.executor = executor;
        this.metrics = metrics;
        this.clock = clock;
        this.sleeper = sleeper;
        this.breaker = breaker;
    }

    static ExpoPushDispatcher noop() {
        return new ExpoPushDispatcher(true, null, null, null, null, null, null, null, null, null);
    }

    static CircuitBreaker defaultCircuitBreaker() {
        return CircuitBreaker.of("expo-push", CircuitBreakerConfig.custom()
                .slidingWindowSize(SLIDING_WINDOW_SIZE)
                .minimumNumberOfCalls(MINIMUM_NUMBER_OF_CALLS)
                .failureRateThreshold(FAILURE_RATE_THRESHOLD)
                .waitDurationInOpenState(WAIT_DURATION_IN_OPEN_STATE)
                .permittedNumberOfCallsInHalfOpenState(PERMITTED_CALLS_IN_HALF_OPEN_STATE)
                .build());
    }

    /** Schedules push dispatch strictly after any active transaction commits. */
    void dispatch(PushRequest request) {
        if (noop || !properties.isEnabled()) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    submit(request);
                }
            });
            return;
        }
        submit(request);
    }

    private void submit(PushRequest request) {
        try {
            executor.execute(() -> dispatchSafely(request));
        } catch (RejectedExecutionException exception) {
            recordMetric("dropped");
            log.warn("Expo push task dropped because executor queue is full");
        }
    }

    private void dispatchSafely(PushRequest request) {
        try {
            dispatchNow(request);
        } catch (RuntimeException exception) {
            recordMetric("failed");
            log.warn("Expo push dispatch failed exceptionType={}", exception.getClass().getSimpleName());
        }
    }

    /** Executes one push dispatch cycle synchronously. Caller must not hold an active DB transaction. */
    void dispatchNow(PushRequest request) {
        if (noop || !properties.isEnabled()) {
            return;
        }
        NotificationResponse notification = request.notification();
        java.util.UUID recipientId = request.recipientId();

        // The recipient may have muted the task, board or workspace while this push waited in the queue.
        if (notification.workspaceId() != null && preferences.muted(
                recipientId, notification.workspaceId(), request.boardId(), notification.referenceId())) {
            recordMetric("suppressed_muted");
            return;
        }

        Instant now = clock.instant();
        PushSettings settings = preferences.findPushSettings(recipientId);
        Decision decision = QuietHoursEvaluator.evaluate(
                settings, now, request.category(), notification.type(), request.severity());
        switch (decision) {
            case SUPPRESS_DISABLED -> {
                recordMetric("suppressed_disabled");
                return;
            }
            case SUPPRESS_QUIET_HOURS -> {
                recordMetric("suppressed_quiet_hours");
                return;
            }
            case SUPPRESS_SNOOZED -> {
                recordMetric("suppressed_snoozed");
                return;
            }
            case DELIVER, DELIVER_CRITICAL_BYPASS -> {
                // Proceed to active device lookup and outbound send.
            }
        }

        List<String> tokens = devices.findActiveTokens(recipientId);
        if (tokens.isEmpty()) {
            return;
        }
        if (!request.mayReceive().getAsBoolean()) {
            recordMetric("suppressed_access");
            return;
        }
        if (decision == Decision.DELIVER_CRITICAL_BYPASS) {
            recordMetric("critical_bypass");
        }

        if (!breaker.tryAcquirePermission()) {
            recordMetric("circuit_open");
            log.warn("Expo push skipped because circuit breaker is open");
            return;
        }

        PushResult result;
        try {
            result = sendWithRetry(tokens, notification);
        } catch (RuntimeException exception) {
            breaker.onError(0, TimeUnit.NANOSECONDS, new ProviderFailure());
            recordMetric("failed");
            log.warn("Expo push failed exceptionType={}", exception.getClass().getSimpleName());
            return;
        }

        if (result == null || result.transientFailure()) {
            breaker.onError(0, TimeUnit.NANOSECONDS, new ProviderFailure());
            recordMetric("failed");
            log.warn("Expo push failed status={} errorKind={}",
                    result == null ? 0 : result.statusCode(),
                    result == null ? "null_result" : result.errorKind());
            return;
        }

        breaker.onSuccess(0, TimeUnit.NANOSECONDS);
        if (result.errorKind() != null) {
            recordMetric("failed");
            log.warn("Expo push rejected status={} errorKind={}", result.statusCode(), result.errorKind());
            return;
        }
        processTickets(tokens, result.tickets());
    }

    private PushResult sendWithRetry(List<String> tokens, NotificationResponse notification) {
        int maxAttempts = Math.max(1, properties.getMaxAttempts());
        long backoffMillis = Math.max(0L, properties.getInitialBackoff().toMillis());
        PushResult last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            last = client.sendBatch(tokens, notification);
            if (!last.transientFailure() || attempt == maxAttempts) {
                return last;
            }
            if (backoffMillis > 0) {
                try {
                    sleeper.sleep(Duration.ofMillis(backoffMillis));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return PushResult.transientError(last.statusCode(), "interrupted");
                }
                backoffMillis = Math.min(backoffMillis * 2, 10_000L);
            }
        }
        return last;
    }

    private void processTickets(List<String> tokens, List<TicketResult> tickets) {
        int count = Math.min(tokens.size(), tickets.size());
        for (int i = 0; i < count; i++) {
            TicketResult ticket = tickets.get(i);
            if (ticket.ok()) {
                recordMetric("sent");
            } else if (ticket.deviceNotRegistered()) {
                revokeQuietly(tokens.get(i));
                recordMetric("token_revoked");
            } else {
                recordMetric("failed");
                log.warn("Expo push ticket rejected errorKind={}", ticket.errorKind());
            }
        }
        if (tickets.size() < tokens.size()) {
            for (int i = tickets.size(); i < tokens.size(); i++) {
                recordMetric("failed");
            }
            log.warn("Expo push ticket count mismatch expected={} actual={}", tokens.size(), tickets.size());
        }
    }

    private void revokeQuietly(String token) {
        try {
            devices.revokeByToken(token);
        } catch (RuntimeException exception) {
            log.warn("Failed to revoke unregistered Expo push token exceptionType={}",
                    exception.getClass().getSimpleName());
        }
    }

    private void recordMetric(String outcome) {
        try {
            metrics.counter(METRIC_NAME, "outcome", outcome).increment();
        } catch (RuntimeException exception) {
            log.warn("Expo push metric unavailable outcome={}", outcome);
        }
    }

    CircuitBreaker.State circuitBreakerState() {
        return breaker == null ? CircuitBreaker.State.CLOSED : breaker.getState();
    }

    /** Marker exception that never carries a push token, URL, or notification content. */
    private static final class ProviderFailure extends RuntimeException {
        ProviderFailure() {
            super("Expo push API unavailable", null, false, false);
        }
    }
}
