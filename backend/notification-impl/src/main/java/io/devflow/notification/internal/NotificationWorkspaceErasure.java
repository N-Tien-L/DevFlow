package io.devflow.notification.internal;

import io.devflow.common.event.WorkspaceErasureRequestedEvent;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Unified synchronous Notification participant for explicit workspace erasure (T-064).
 *
 * <p>Joins Auth's deleting transaction ({@code Propagation.MANDATORY}) and deletes the full Notification
 * workspace inventory: inbox notifications, workspace mutes, email outbox rows, and chat webhook
 * destinations/events/deliveries (cascading destination events), while eagerly evicting cached webhook
 * circuit breakers. Global user preferences and other workspaces are untouched. The {@code NOTIFICATION}
 * acknowledgement is recorded exactly once only after every delete succeeds; any failure propagates and
 * rolls back the whole erasure.
 */
@Component
class NotificationWorkspaceErasure {

    private final NotificationRepository notifications;
    private final NotificationEmailCleanup emailCleanup;
    private final ChatWebhookCleanup webhookCleanup;

    NotificationWorkspaceErasure(NotificationRepository notifications, NotificationEmailCleanup emailCleanup,
            ChatWebhookCleanup webhookCleanup) {
        this.notifications = notifications;
        this.emailCleanup = emailCleanup;
        this.webhookCleanup = webhookCleanup;
    }

    // GitCI reads Board first. Delete Notification rows before Board because account erasure
    // deletes them through user FK cascades before it locks Board audit rows.
    @EventListener
    @Order(Ordered.HIGHEST_PRECEDENCE + 1)
    @Transactional(propagation = Propagation.MANDATORY)
    public void eraseWorkspace(WorkspaceErasureRequestedEvent event) {
        UUID workspaceId = event.workspaceId();
        notifications.deleteByWorkspaceId(workspaceId);
        emailCleanup.removeWorkspaceRows(workspaceId);
        webhookCleanup.removeWorkspaceRows(workspaceId);
        event.acknowledge(WorkspaceErasureRequestedEvent.Participant.NOTIFICATION);
    }
}
