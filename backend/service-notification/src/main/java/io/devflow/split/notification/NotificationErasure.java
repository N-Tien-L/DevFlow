package io.devflow.split.notification;

import io.devflow.common.event.DeletedUser;
import io.devflow.notification.internal.DeadlineDigestStore;
import io.devflow.split.transport.ErasedWorkspaces;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * Deletes everything Notification holds of a deleted workspace or account. It uses the tables and not the cleanups of
 * the monolith, because those for chat exist only where a webhook key is set, and the rows can be older than that.
 */
public final class NotificationErasure {
    /**
     * Senders lock their queue row before anything else, so the queues come first. A sweep takes its held alert before
     * it writes anything, so those come before all.
     */
    private static final List<String> OF_WORKSPACE = List.of("ci_held_alerts", "ci_analysis_results",
            "deadline_risk_pending", "notification_email_outbox", "chat_webhook_deliveries",
            "chat_webhook_destinations", "notifications", "notification_mutes", "split_ci_summary_projection");
    /** The emails before the digest run they belong to. The channels go with the preferences. */
    private static final List<String> OF_USER = List.of("notification_email_outbox WHERE recipient_id",
            "notification_digest_runs WHERE recipient_id", "deadline_risk_pending WHERE recipient_id",
            "notifications WHERE recipient_id",
            "notification_receipts WHERE recipient_id", "notification_mutes WHERE user_id",
            "notification_device_tokens WHERE user_id", "notification_preferences WHERE user_id");

    private NotificationErasure() {
    }

    public static void eraseWorkspace(DataSource data, UUID workspace) throws SQLException {
        ErasedWorkspaces.inTransaction(data, conn -> ErasedWorkspaces.remember(conn, workspace));
        ErasedWorkspaces.inTransaction(data, conn -> {
            for (String table : OF_WORKSPACE) {
                ErasedWorkspaces.execute(conn, "DELETE FROM " + table + " WHERE workspace_id = ?", workspace);
            }
            // A collected deadline alert about several workspaces belongs to none of them.
            ErasedWorkspaces.execute(conn, "DELETE FROM notifications WHERE workspace_id IS NULL AND "
                    + DeadlineDigestStore.NAMES_WORKSPACE, workspace);
        });
        ErasedWorkspaces.forgetEvents(data, workspace, ErasedWorkspaces.CONSUMED);
    }

    /** A chat destination belongs to the workspace and stays, without the name of who added it. */
    public static void eraseUser(DataSource data, UUID user) throws SQLException {
        ErasedWorkspaces.inTransaction(data, conn -> {
            for (String rows : OF_USER) ErasedWorkspaces.execute(conn, "DELETE FROM " + rows + " = ?", user);
            ErasedWorkspaces.execute(conn, "UPDATE chat_webhook_destinations SET created_by = '" + DeletedUser.ID
                    + "' WHERE created_by = ?", user);
        });
    }
}
