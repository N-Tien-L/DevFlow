package io.devflow.split.auth;

import io.devflow.split.contract.auth.SplitJwtClaims;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Auth-owned state consulted on every protected request. */
interface SplitAuthState {
    boolean isSessionLive(SplitJwtClaims claims, Instant now);

    Optional<PatOwner> verifyMcpPat(String token, Instant now);

    boolean isWorkspaceMember(UUID userId, UUID workspaceId);

    boolean isPreboundGitHubId(long githubUserId);

    void revokeSessionFamily(UUID userId, UUID sessionId, Instant now);

    void revokeAllUserSessions(UUID userId, Instant now);

    record PatOwner(UUID userId, int tokenVersion, Instant expiresAt) {}
}
