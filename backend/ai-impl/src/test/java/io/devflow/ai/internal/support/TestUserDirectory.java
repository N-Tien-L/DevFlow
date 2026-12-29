package io.devflow.ai.internal.support;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.auth.api.WorkspaceSummary;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.stereotype.Component;

/**
 * Stands in for the Auth module's {@link AuthApi} user lookup in ai-impl slice tests. Membership is not
 * answered here: the AI module checks it through {@link TestMembershipDirectory}'s event contract.
 */
@Component
public class TestUserDirectory implements AuthApi {

    private final Map<UUID, UserSummary> users = new ConcurrentHashMap<>();
    private final Map<UUID, List<WorkspaceSummary>> workspaces = new ConcurrentHashMap<>();
    private volatile RuntimeException workspaceFailure;

    public UUID addUser(String fullName) {
        UUID id = UUID.randomUUID();
        users.put(id, new UserSummary(id, id + "@devflow.test", fullName));
        return id;
    }

    @Override
    public Optional<UserSummary> findUser(UUID userId) {
        return Optional.ofNullable(users.get(userId));
    }

    /** Records a workspace in the user's workspace list (membership itself is answered by the event contract). */
    public void addWorkspace(UUID userId, UUID workspaceId, String name) {
        workspaces.computeIfAbsent(userId, ignored -> new CopyOnWriteArrayList<>())
                .add(new WorkspaceSummary(workspaceId, name, "ws-" + workspaceId, "MEMBER", Instant.now()));
    }

    public void failWorkspaceReads(RuntimeException failure) {
        workspaceFailure = failure;
    }

    @Override
    public List<WorkspaceSummary> findWorkspacesForUser(UUID userId) {
        if (workspaceFailure != null) {
            throw workspaceFailure;
        }
        return List.copyOf(workspaces.getOrDefault(userId, List.of()));
    }

    @Override
    public Optional<UUID> findUserIdByGitHubId(long githubUserId) {
        return Optional.empty();
    }

    @Override
    public boolean isWorkspaceMember(UUID userId, UUID workspaceId) {
        throw new UnsupportedOperationException("The AI module checks membership through the event contract");
    }
}
