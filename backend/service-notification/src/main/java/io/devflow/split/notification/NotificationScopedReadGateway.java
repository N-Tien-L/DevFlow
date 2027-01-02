package io.devflow.split.notification;

import io.devflow.board.api.OpenTaskDeadline;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Scoped cross-service read adapter for Notification (design.md Appendix A & §4.6).
 *
 * <p>Rechecks workspace membership via Auth and current ordered task assignees, watchers and
 * comment text via Board before creating any inbox notification. A read that fails must throw, never answer empty.
 */
public interface NotificationScopedReadGateway {

    /** The same reads, which together may take at most {@code budget}. A read after that throws. */
    NotificationScopedReadGateway within(Duration budget);

    /** Those of {@code userIds} who are active members now. Throws unless Auth answered for every one of them. */
    Set<UUID> currentMembers(UUID workspaceId, Collection<UUID> userIds);

    List<UUID> currentOrderedAssigneeIds(UUID workspaceId, UUID taskId);

    /** Empty when the task or its board is no longer active in this workspace. */
    Optional<UUID> activeBoardId(UUID workspaceId, UUID taskId);

    /** Everyone who watches an active task. The caller must still check each membership. */
    List<UUID> watcherIds(UUID workspaceId, UUID taskId);

    /** Plain text of at most 160 characters. Empty when the comment or its task is gone. */
    Optional<String> commentExcerpt(UUID workspaceId, UUID taskId, UUID commentId);

    /** The current title of an active task, for a chat message. Empty when the task is gone. */
    default Optional<String> taskTitle(UUID workspaceId, UUID taskId) {
        return Optional.empty();
    }

    /** Who owes a task and when. Empty once it is finished, archived, unassigned or without a date. */
    default Optional<TaskDeadline> taskDeadline(UUID workspaceId, UUID taskId) {
        return Optional.empty();
    }

    /** Those of at most 100 tasks that are open in the workspace now, for the digest of deadline alerts. */
    default List<OpenTaskDeadline> openTaskDeadlines(UUID workspaceId, Collection<UUID> taskIds) {
        throw new UnsupportedOperationException("openTaskDeadlines is not implemented");
    }

    record TaskDeadline(UUID assignee, Instant dueDate) {
    }

    /** The user who linked this GitHub account, so that nobody is alerted about their own pull request. */
    Optional<UUID> userIdByGitHubId(long githubUserId);
}
