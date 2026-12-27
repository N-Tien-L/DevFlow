package io.devflow.split.notification;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Scoped cross-service read adapter for Notification (design.md Appendix A & §4.6).
 *
 * <p>Rechecks workspace membership via Auth and current ordered task assignees, watchers and
 * comment text via Board before creating any inbox notification. A read that fails must throw, never answer empty.
 */
public interface NotificationScopedReadGateway {

    boolean isWorkspaceMember(UUID workspaceId, UUID userId);

    List<UUID> currentOrderedAssigneeIds(UUID workspaceId, UUID taskId);

    /** Empty when the task or its board is no longer active in this workspace. */
    Optional<UUID> activeBoardId(UUID workspaceId, UUID taskId);

    /** Everyone who watches an active task. The caller must still check each membership. */
    List<UUID> watcherIds(UUID workspaceId, UUID taskId);

    /** Plain text of at most 160 characters. Empty when the comment or its task is gone. */
    Optional<String> commentExcerpt(UUID workspaceId, UUID taskId, UUID commentId);

    /** The user who linked this GitHub account, so that nobody is alerted about their own pull request. */
    Optional<UUID> userIdByGitHubId(long githubUserId);
}
