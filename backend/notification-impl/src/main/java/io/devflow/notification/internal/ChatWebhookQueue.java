package io.devflow.notification.internal;

import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * Queues the chat messages of one consumed event in the transaction that records its receipt. Nothing is queued
 * while the feature is unavailable. Personal settings and mutes have no say, as in {@link ChatWebhookEventListeners}.
 */
public class ChatWebhookQueue {
    private final boolean available;
    private final ChatWebhookRenderer renderer;
    private final ChatWebhookMetrics metrics;

    ChatWebhookQueue(boolean available, ChatWebhookRenderer renderer, ChatWebhookMetrics metrics) {
        this.available = available;
        this.renderer = renderer;
        this.metrics = metrics;
    }

    /** One event of the consumer. {@code reason} belongs to a deadline alert. The last four may be null. */
    public record Alert(String eventType, UUID event, UUID correlation, UUID workspace, UUID board, UUID task,
            String title, String repository, String link, String reason) {
        @Override
        public String toString() {
            return "Alert[eventType=" + eventType + ", event=" + event + "]";
        }
    }

    /** Whether any webhook wants this event, so that Board is asked for the task only then. */
    public boolean wanted(DataSource data, String eventType, UUID workspace) {
        var family = family(eventType);
        return available && family.isPresent()
                && !new ChatWebhookDeliveryStore(new JdbcTemplate(data)).targets(workspace, family.get()).isEmpty();
    }

    public void queue(Connection transaction, Alert alert, Instant now) {
        var family = family(alert.eventType());
        if (!available || family.isEmpty()) {
            return;
        }
        var store = new ChatWebhookOwnerStore(new JdbcTemplate(new SingleConnectionDataSource(transaction, true)),
                Clock.systemUTC());
        var message = new ChatWebhookMessage(family.get(), null, alert.board(), alert.task(), alert.title(),
                alert.repository(), alert.link(), summary(family.get(), alert));
        for (var target : store.targets(alert.workspace(), family.get())) {
            if (!store.enqueueWithin(target, alert.workspace(), alert.event(), alert.eventType(), alert.task(),
                    alert.correlation(), renderer.render(target.platform(), message), now)) {
                metrics.delivery(target.platform().name(), alert.eventType(), "skipped");
            }
        }
    }

    /** The same texts as in the monolith. */
    private static String summary(ChatWebhookEventFamily family, Alert alert) {
        return switch (family) {
            case PR_OPENED -> "Pull request opened";
            case PR_MERGED -> "Pull request merged";
            case DEADLINE_RISK -> alert.reason();
            default -> null;
        };
    }

    private static Optional<ChatWebhookEventFamily> family(String eventType) {
        for (var family : ChatWebhookEventFamily.values()) {
            if (family.wireType().equals(eventType)) {
                return Optional.of(family);
            }
        }
        return Optional.empty();
    }
}
