package io.devflow.split.notification;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Owner reads of a task without watchers, comments or a known GitHub actor. */
public interface AssigneeOnlyReads extends NotificationScopedReadGateway {

    @Override
    default List<UUID> watcherIds(UUID workspaceId, UUID taskId) {
        return List.of();
    }

    @Override
    default Optional<String> commentExcerpt(UUID workspaceId, UUID taskId, UUID commentId) {
        return Optional.empty();
    }

    @Override
    default Optional<UUID> userIdByGitHubId(long githubUserId) {
        return Optional.empty();
    }
}
