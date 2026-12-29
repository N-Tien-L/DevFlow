package io.devflow.gitci.api;

import java.util.List;

/** Workspace-scoped repository connections without secrets or ciphertext. */
public record GitHubRepositoryConnectionListResponse(List<GitHubRepositoryConnectionResponse> repositories) {
}