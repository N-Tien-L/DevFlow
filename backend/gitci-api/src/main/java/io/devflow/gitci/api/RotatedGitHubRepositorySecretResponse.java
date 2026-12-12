package io.devflow.gitci.api;

import java.time.Instant;

/**
 * Successful rotation response. The previous secret keeps verifying deliveries only until
 * {@code previousSecretValidUntil}; update GitHub before that instant.
 */
public record RotatedGitHubRepositorySecretResponse(
        GitHubRepositoryConnectionResponse repository,
        String webhookSecret,
        Instant previousSecretValidUntil) {
}