package io.devflow.split.auth;

import io.devflow.split.contract.auth.SplitJwtClaims;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Standalone SPI state for locally issued JWTs. HTTP wiring supplies JDBC-backed state. */
final class LocalSplitAuthState implements SplitAuthState {
    static final LocalSplitAuthState SHARED = new LocalSplitAuthState();

    private final Map<UUID, Integer> currentVersions = new HashMap<>();
    private final Map<UUID, Integer> revokedVersions = new HashMap<>();
    private final Map<Family, Integer> issuedFamilies = new HashMap<>();
    private final Set<Family> revokedFamilies = new HashSet<>();

    synchronized void register(SplitJwtClaims claims) {
        if (claims.sessionId() != null) {
            currentVersions.merge(claims.userId(), claims.tokenVersion(), Math::max);
            issuedFamilies.merge(new Family(claims.userId(), claims.sessionId()), claims.tokenVersion(), Math::max);
        }
    }

    @Override
    public synchronized boolean isSessionLive(SplitJwtClaims claims, Instant now) {
        UUID userId = claims.userId();
        Family family = new Family(userId, claims.sessionId());
        return currentVersions.getOrDefault(userId, -1) == claims.tokenVersion()
                && issuedFamilies.getOrDefault(family, -1) == claims.tokenVersion()
                && revokedVersions.getOrDefault(userId, -1) < claims.tokenVersion()
                && !revokedFamilies.contains(family);
    }

    @Override
    public Optional<PatOwner> verifyMcpPat(String token, Instant now) {
        return Optional.empty();
    }

    @Override
    public boolean isWorkspaceMember(UUID userId, UUID workspaceId) {
        return false;
    }

    @Override
    public boolean isPreboundGitHubId(long githubUserId) {
        return false;
    }

    @Override
    public synchronized void revokeSessionFamily(UUID userId, UUID sessionId, Instant now) {
        revokedFamilies.add(new Family(userId, sessionId));
    }

    @Override
    public synchronized void revokeAllUserSessions(UUID userId, Instant now) {
        revokedVersions.put(userId, currentVersions.getOrDefault(userId, -1));
    }

    private record Family(UUID userId, UUID sessionId) {}
}
