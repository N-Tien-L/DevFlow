package io.devflow.gitci.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Secret-free view of a GitHub repository connection. {@code callbackUrl} is null when the
 * deployment has no valid public base URL, so the UI can explain why setup is unavailable.
 */
public record GitHubRepositoryConnectionResponse(
        UUID id,
        UUID workspaceId,
        UUID boardId,
        String repository,
        String repositoryUrl,
        String callbackUrl,
        String status,
        boolean verified,
        boolean managedSecret,
        Instant lastDeliveryAt,
        long recentFailureCount,
        Instant previousSecretValidUntil,
        String connectionMode,
        String appAccess,
        boolean removalPending,
        boolean draftEnabled) {
}