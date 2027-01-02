package io.devflow.notification.api;

import io.devflow.common.event.RiskDeadlineFlaggedEvent.Reason;
import java.util.List;
import java.util.UUID;

/**
 * The facts of a deadline alert. An alert about one task has {@code reasons}. A collected alert has {@code tasks}, at
 * most {@link #MAX_TASKS}, and the {@code total} that they come from.
 */
public record NotificationDetails(List<Reason> reasons, List<Task> tasks, Integer total) {

    public static final int MAX_TASKS = 10;

    public NotificationDetails {
        reasons = reasons == null ? List.of() : List.copyOf(reasons);
        tasks = tasks == null ? List.of() : List.copyOf(tasks);
    }

    /** Null without reasons: the client then shows the general sentence. */
    public static NotificationDetails of(List<Reason> reasons) {
        return reasons == null || reasons.isEmpty() ? null : new NotificationDetails(reasons, null, null);
    }

    public static NotificationDetails of(List<Task> tasks, int total) {
        return new NotificationDetails(null, tasks, total);
    }

    /** One task of a collected alert, as it was when the alert was sent. */
    public record Task(UUID id, UUID workspaceId, String key, String title, List<Reason> reasons) {
        public Task {
            reasons = reasons == null ? List.of() : List.copyOf(reasons);
        }
    }
}
