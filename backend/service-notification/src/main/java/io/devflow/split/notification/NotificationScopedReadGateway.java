package io.devflow.split.notification;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Scoped cross-service read adapter for Notification (design.md Appendix A & §4.6).
 *
 * <p>Rechecks workspace membership via Auth and current ordered task assignees via Board
 * before creating any inbox notification.
 */
public interface NotificationScopedReadGateway {

    boolean isWorkspaceMember(UUID workspaceId, UUID userId);

    List<UUID> currentOrderedAssigneeIds(UUID workspaceId, UUID taskId);

    /** Empty when the task or its board is no longer active in this workspace. */
    Optional<UUID> activeBoardId(UUID workspaceId, UUID taskId);
}
