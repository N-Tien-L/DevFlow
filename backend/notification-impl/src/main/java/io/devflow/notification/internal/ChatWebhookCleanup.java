package io.devflow.notification.internal;

import io.devflow.common.event.WorkspaceDeletedEvent;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Workspace-deletion cleanup and bounded retention for chat webhook rows (T-063 Task 4.4).
 *
 * <p>{@link #removeWorkspace} joins the Auth deletion transaction
 * ({@code Propagation.MANDATORY}, mirroring {@code NotificationEmailCleanup.java:43-49}) so the
 * destinations and their queued/historical work go or stay with the deletion. Delivery rows are removed
 * first, then destinations (their {@code chat_webhook_destination_events} cascade), and the cached
 * breakers are evicted after commit.
 *
 * <p>{@link #retain} purges terminal rows in bounded batches using
 * {@code COALESCE(finished_at, next_attempt_at) < cutoff}; {@code PENDING} and {@code PROCESSING} rows are
 * never selected, so work still awaiting an attempt survives any retention run.
 */
@Component
class ChatWebhookCleanup {
    private static final Logger log = LoggerFactory.getLogger(ChatWebhookCleanup.class);
    static final int BATCH_SIZE = 500;
    static final int MAX_BATCHES = 20;

    private final ChatWebhookDeliveryStore deliveries;
    private final ChatWebhookCircuitBreakerRegistry breakers;
    private final NotificationWebhookProperties properties;
    private final Clock clock;

    ChatWebhookCleanup(ChatWebhookDeliveryStore deliveries, ChatWebhookCircuitBreakerRegistry breakers,
            NotificationWebhookProperties properties, Clock clock) {
        this.deliveries = deliveries;
        this.breakers = breakers;
        this.properties = properties;
        this.clock = clock;
    }

    /** Runs inside the deleting transaction: rows go with the workspace or not at all. */
    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void removeWorkspace(WorkspaceDeletedEvent event) {
        removeWorkspaceRows(event.workspaceId());
    }

    void removeWorkspaceRows(UUID workspaceId) {
        List<UUID> destinations = deliveries.destinationIds(workspaceId);
        deliveries.removeWorkspace(workspaceId);
        // Eviction is in-memory only and safe inside the transaction: a rolled-back deletion re-creates
        // the breaker as CLOSED on the next attempt rather than inheriting a stale open state.
        breakers.evictAll(destinations);
    }

    @Scheduled(cron = "${devflow.notification.webhooks.retention-cron:0 45 3 * * *}", zone = "UTC")
    public void retain() {
        try {
            Instant cutoff = clock.instant().minus(Duration.ofDays(Math.max(1, properties.getRetentionDays())));
            for (int batch = 0; batch < MAX_BATCHES; batch++) {
                if (deliveries.purgeTerminal(cutoff, BATCH_SIZE) < BATCH_SIZE) {
                    return;
                }
            }
        } catch (RuntimeException exception) {
            // The sweep runs again tomorrow; never log a row payload or a workspace id list.
            log.warn("Chat webhook retention sweep failed exceptionType={}", exception.getClass().getSimpleName());
        }
    }
}
