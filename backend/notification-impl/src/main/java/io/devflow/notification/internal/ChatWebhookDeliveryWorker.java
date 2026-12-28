package io.devflow.notification.internal;

import io.devflow.notification.internal.ChatWebhookDeliverySender.Kind;
import io.devflow.notification.internal.ChatWebhookDeliveryStore.Claim;
import io.devflow.notification.internal.ChatWebhookDeliveryStore.Status;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Durable delivery worker for workspace chat webhooks (T-063 Tasks 4.1/4.2, design D8).
 *
 * <p>Built by {@link ChatWebhookServiceConfiguration} rather than component scanning: it needs the fixed
 * clock and the single transaction manager the application configures.
 *
 * <p>Copies the proven mechanics of {@code NotificationEmailWorker}: a two-minute lease, a fenced
 * completion, five attempts with jittered exponential backoff capped at one hour, and a breaker-open
 * outcome that leaves the row {@code PENDING} while refunding the attempt. Two differences matter:
 * the outbound call runs outside <em>every</em> transaction (the claim and the completion are separate
 * short transactions), and the transport is injected through {@link ChatWebhookDeliverySender} so a
 * test can stub it without opening a socket.
 */
class ChatWebhookDeliveryWorker {
    private static final Logger log = LoggerFactory.getLogger(ChatWebhookDeliveryWorker.class);
    static final Duration LEASE = Duration.ofMinutes(2);
    static final Duration BREAKER_OPEN_DELAY = Duration.ofMinutes(1);
    /** One scheduled poll drains at most this many rows so the poller stays short. */
    static final int BATCH = 20;

    /** The worker's own outcome: a decision plus the stored outcome label. */
    record Outcome(Kind kind, ChatWebhookHttpClient.Outcome transport) {
    }

    private final ChatWebhookDeliveryStore store;
    private final ChatWebhookDeliverySender sender;
    private final Clock clock;
    private final ChatWebhookMetrics metrics;
    private final TransactionTemplate transaction;

    ChatWebhookDeliveryWorker(ChatWebhookDeliveryStore store, ChatWebhookDeliverySender sender, Clock clock,
            ChatWebhookMetrics metrics, PlatformTransactionManager manager) {
        this.store = store;
        this.sender = sender;
        this.clock = clock;
        this.metrics = metrics;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setTimeout(10);
    }

    /** Claims and dispatches one row; false when nothing was due. */
    boolean process() {
        Instant now = clock.instant();
        var claim = transaction.execute(status -> store.claim(now, now.plus(LEASE)));
        if (claim == null || claim.isEmpty()) {
            return false;
        }
        dispatch(claim.get());
        return true;
    }

    /** Drains at most {@link #BATCH} rows so one scheduled poll cannot starve the scheduler. */
    int processBatch() {
        int processed = 0;
        while (processed < BATCH && process()) {
            processed++;
        }
        return processed;
    }

    private void dispatch(Claim job) {
        long started = System.nanoTime();
        var previous = MDC.getCopyOfContextMap();
        MDC.clear();
        MDC.put("correlationId", String.valueOf(job.correlationId()));
        try {
            ChatWebhookDeliverySender.Result result;
            try {
                result = sender.deliver(job);
            } catch (RuntimeException exception) {
                // Never surface a transport or decryption message: it may carry the target.
                result = new ChatWebhookDeliverySender.Result(Kind.TRANSIENT, null, Duration.ZERO);
            }
            complete(job, result, started);
        } finally {
            MDC.clear();
            if (previous != null) {
                MDC.setContextMap(previous);
            }
        }
    }

    private void complete(Claim job, ChatWebhookDeliverySender.Result result, long started) {
        Kind kind = result == null || result.kind() == null ? Kind.TRANSIENT : result.kind();
        Instant now = clock.instant();
        boolean breakerOpen = kind == Kind.BREAKER_OPEN;
        boolean exhausted = job.attempts() >= ChatWebhookDeliveryStore.MAX_ATTEMPTS;
        Status status;
        boolean refund = false;
        Duration delay = Duration.ZERO;
        switch (kind) {
            case SENT -> status = Status.SENT;
            case PERMANENT -> status = Status.FAILED;
            case DESTINATION_DISABLED, DESTINATION_GONE -> status = Status.CANCELLED;
            case BREAKER_OPEN -> {
                status = Status.PENDING;
                delay = BREAKER_OPEN_DELAY;
                refund = true;
            }
            case KEY_UNAVAILABLE, OWNER_UNAVAILABLE -> {
                status = Status.PENDING;
                delay = BREAKER_OPEN_DELAY;
                refund = true;
            }
            default -> {
                status = exhausted ? Status.FAILED : Status.PENDING;
                delay = exhausted ? Duration.ZERO : retryDelay(job.attempts());
            }
        }
        Instant nextAttempt = status == Status.PENDING ? now.plus(delay) : now;
        // A transient failure that exhausts the budget is reported as a terminal failure, not a retry.
        String outcome = kind == Kind.TRANSIENT && status == Status.FAILED ? "failed"
                : ChatWebhookDeliverySender.outcome(kind);
        Status finalStatus = status;
        boolean refundAttempt = refund;
        boolean updated = Boolean.TRUE.equals(transaction.execute(
                ignored -> store.finish(job, finalStatus, outcome, nextAttempt, now, refundAttempt)));
        if (!updated) {
            // Another worker owns the lease: do not report an outcome that was never recorded.
            return;
        }
        recordMetric(job, outcome, result, started);
        metrics.delivered(job.destinationId(), job.workspaceId(), outcome, job.attempts(), job.eventType(),
                job.correlationId());
        if (status == Status.FAILED) {
            log.warn("Chat webhook delivery failed destinationId={} attempt={} eventType={}",
                    job.destinationId(), job.attempts(), job.eventType());
        }
    }

    private void recordMetric(Claim job, String outcome, ChatWebhookDeliverySender.Result result, long started) {
        String platform = job.platform() == null ? ChatWebhookMetrics.NO_PLATFORM : job.platform().name();
        metrics.delivery(platform, job.eventType(), outcome);
        long elapsed = result != null && result.elapsed() != null ? result.elapsed().toNanos()
                : System.nanoTime() - started;
        metrics.latency(platform, outcome, elapsed);
    }

    /** Jittered exponential backoff: 30 s doubling up to a one-hour cap, matching the email worker. */
    static Duration retryDelay(int attempts) {
        long base = Math.min(3600, 30L << Math.min(7, Math.max(0, attempts - 1)));
        long jitter = ThreadLocalRandom.current().nextLong(base / 4 + 1);
        return Duration.ofSeconds(Math.min(3600, base + jitter));
    }
}
