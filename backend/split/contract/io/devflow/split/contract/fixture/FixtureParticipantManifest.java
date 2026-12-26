package io.devflow.split.contract.fixture;

import java.util.Map;
import java.util.UUID;

/**
 * ID-only protected manifest produced by the offline Auth bootstrap (design.md §6).
 *
 * <p>Never contains passwords, tokens, MFA secrets, refresh tokens, or session credentials.
 */
public record FixtureParticipantManifest(
        UUID workspaceAId,
        UUID workspaceBId,
        UUID ownerUserId,
        UUID memberUserId,
        UUID outsiderUserId,
        Map<UUID, Long> preboundGitHubIds,
        Map<FixtureKey, UUID> idempotencyKeys,
        boolean signupClosed,
        int seededMfaFactorCount,
        int seededRefreshTokenCount,
        int seededSessionFamilyCount
) {
    public FixtureParticipantManifest {
        preboundGitHubIds = preboundGitHubIds == null ? Map.of() : Map.copyOf(preboundGitHubIds);
        idempotencyKeys = idempotencyKeys == null ? Map.of() : Map.copyOf(idempotencyKeys);
    }
}
