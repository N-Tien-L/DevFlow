package io.devflow.split.gitci;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * T-085 D5 Task 7.2: Scoped cross-service reference reads for {@code service-gitci}
 * per design.md §2 and Appendix A.
 *
 * <p>Only approved Auth and Board reads are exposed here. Never invoked inside a local
 * JDBC write transaction, and never creates a synchronous dependency on {@code service-ai}.
 */
public interface GitCiScopedReadGateway {

    int MAX_BATCH_SIZE = 100;

    record ResolvedTaskRef(
            UUID taskId,
            UUID boardId,
            UUID workspaceId,
            String taskKey,
            boolean archived) {
    }

    /** Caller: gitci -> Owner: auth (bound actor lookup). */
    Optional<UUID> findUserIdByGitHubId(long githubUserId);

    /** Caller: gitci -> Owner: auth (actor membership). */
    boolean isWorkspaceMember(UUID workspaceId, UUID userId);

    /** Caller: gitci -> Owner: board (validate board binding). */
    boolean boardBelongsToWorkspace(UUID workspaceId, UUID boardId);

    /**
     * Caller: gitci -> Owner: board ({@code task.references_resolve_requested}).
     * Resolves {@code T-\d{3,4}} keys strictly within {@code (workspaceId, boardId)},
     * rejecting cross-workspace and archived tasks. Batch size is capped at {@value #MAX_BATCH_SIZE}.
     */
    Map<String, ResolvedTaskRef> resolveTaskReferences(UUID workspaceId, UUID boardId, List<String> taskKeys);

    /** Caller: gitci -> Owner: board ({@code task.workspace_check_requested}). */
    Optional<Boolean> checkTaskInWorkspace(UUID workspaceId, UUID taskId);
}
