package io.devflow.split.notification;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Owner reads of a task without watchers, comments or a known GitHub actor. */
public interface AssigneeOnlyReads extends NotificationScopedReadGateway {

    boolean isWorkspaceMember(UUID workspaceId, UUID userId);

    @Override
    default NotificationScopedReadGateway within(Duration budget) {
        return this;
    }

    @Override
    default Set<UUID> currentMembers(UUID workspaceId, Collection<UUID> userIds) {
        return userIds.stream().filter(user -> isWorkspaceMember(workspaceId, user)).collect(Collectors.toSet());
    }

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
