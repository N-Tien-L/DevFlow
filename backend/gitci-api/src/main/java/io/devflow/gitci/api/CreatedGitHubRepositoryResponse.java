package io.devflow.gitci.api;

/**
 * Successful registration response. The raw secret is returned exactly once and must be
 * copied into GitHub immediately; later reads never include it.
 */
public record CreatedGitHubRepositoryResponse(
        GitHubRepositoryConnectionResponse repository,
        String webhookSecret) {
}