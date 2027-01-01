package io.devflow.notification.internal;

import io.devflow.common.event.EventTypes;
import io.devflow.common.event.RiskDeadlineFlaggedEvent;
import io.devflow.notification.api.NotificationPreferences.Category;
import io.devflow.notification.api.NotificationPreferences.EmailMode;
import io.devflow.notification.api.NotificationResponse;
import java.sql.Connection;
import java.time.Instant;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** Channel, mute and push rules for the split consumer, which owns its JDBC transaction. */
public final class NotificationDelivery {
    public enum Decision { WITHHOLD, INBOX_ONLY, INBOX_AND_PUSH }

    private final ExpoPushDispatcher dispatcher;

    NotificationDelivery(ExpoPushDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    /**
     * Reads the recipient's settings inside the caller's transaction. Status and pull request updates have no
     * channel setting, so a mute stops their push and keeps the inbox item, as in the monolith.
     */
    public static Decision decide(Connection transaction, String eventType, UUID recipient, UUID workspace,
            UUID board, UUID task) {
        var preferences = new NotificationPreferenceStore(
                new JdbcTemplate(new SingleConnectionDataSource(transaction, true)));
        Category category = category(eventType);
        boolean muted = preferences.muted(recipient, workspace, board, task);
        if (category == null) {
            return muted ? Decision.INBOX_ONLY : Decision.INBOX_AND_PUSH;
        }
        return muted || !preferences.channel(recipient, category).inApp()
                ? Decision.WITHHOLD : Decision.INBOX_AND_PUSH;
    }

    /**
     * Queues the email of an alert inside the caller's transaction, as the monolith does: it follows its own setting,
     * so it is also sent when the alert is off in the app. Call it once for each stored receipt.
     */
    public static void queueEmail(Connection transaction, String eventType, UUID recipient, UUID workspace,
            UUID board, UUID task, UUID event, UUID correlation, Instant occurredAt, Instant receivedAt) {
        Category category = category(eventType);
        if (category == null) {
            return;
        }
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(transaction, true));
        var preferences = new NotificationPreferenceStore(jdbc);
        if (preferences.channel(recipient, category).email() == EmailMode.OFF) {
            return;
        }
        // The lock orders this email with a change of the settings and with the claim of a digest.
        var schedule = preferences.lock(recipient);
        var mode = preferences.channel(recipient, category).email();
        if (mode == EmailMode.OFF || preferences.muted(recipient, workspace, board, task)) {
            return;
        }
        // An alert that waited while its digest was claimed belongs to the next one. It would miss both otherwise.
        Instant received = schedule.cutoff() != null && receivedAt.isBefore(schedule.cutoff())
                ? schedule.cutoff() : receivedAt;
        new NotificationEmailStore(jdbc).enqueue(event, new NotificationEmailStore.Intent(UUID.randomUUID(), recipient,
                workspace, board, task, category, mode, occurredAt, received, correlation));
    }

    /** Best effort. Call only after the inbox item has committed. */
    public void push(String eventType, UUID recipient, UUID board, NotificationResponse notification) {
        push(eventType, recipient, board, notification, null, () -> true);
    }

    /**
     * Asks {@code mayReceive} again when the push leaves the queue, because the recipient may have lost the
     * workspace while it waited. A failed answer drops the push. {@code severity} belongs to a deadline alert and is
     * null for every other one.
     */
    public void push(String eventType, UUID recipient, UUID board, NotificationResponse notification,
            RiskDeadlineFlaggedEvent.Severity severity, BooleanSupplier mayReceive) {
        dispatcher.dispatch(new ExpoPushDispatcher.PushRequest(
                recipient, notification, board, category(eventType), severity, mayReceive));
    }

    private static Category category(String eventType) {
        return switch (eventType) {
            case EventTypes.TASK_ASSIGNED -> Category.ASSIGNMENT;
            case EventTypes.CI_TASK_FAILED -> Category.CI_FAILURE;
            case EventTypes.TASK_COMMENTED -> Category.COMMENT;
            case "task.comment_mentioned" -> Category.MENTION;
            case EventTypes.RISK_DEADLINE_FLAGGED, DeadlineDigest.TYPE -> Category.DEADLINE_RISK;
            default -> null;
        };
    }
}
