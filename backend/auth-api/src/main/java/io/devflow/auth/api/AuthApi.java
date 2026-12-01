package io.devflow.auth.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Public interface of the Auth module (ARCHITECTURE.md Section 3: Auth owns accounts,
 * workspaces, membership, permissions). This is the ONLY way other modules may query
 * Auth state synchronously — everything else goes through the event bus (Section 4).
 *
 * <p>Implementations live in {@code auth-impl} and are never imported directly.
 */
public interface AuthApi {

    /** Looks up a user by id. Used by other modules to resolve assignees/authors. */
    Optional<UserSummary> findUser(UUID userId);

    /** Checks workspace membership — the building block of permission checks. */
    boolean isWorkspaceMember(UUID userId, UUID workspaceId);

    /**
     * Lists the workspaces the user is a member of (read-only, bounded by the user's membership count). Deleted
     * workspaces are not included. Used by the AI module to scope "my tasks" to the caller's own workspaces.
     */
    List<WorkspaceSummary> findWorkspacesForUser(UUID userId);

    /**
     * Resolves a numeric GitHub user id to the DevFlow user who linked and verified that GitHub account (T-049).
     * Empty when no user has linked it. Read-only; used by Git &amp; CI to attribute PR events.
     */
    Optional<UUID> findUserIdByGitHubId(long githubUserId);
}
