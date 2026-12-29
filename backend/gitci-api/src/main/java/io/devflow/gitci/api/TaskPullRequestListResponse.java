package io.devflow.gitci.api;

import java.util.List;
import java.util.UUID;

public record TaskPullRequestListResponse(
        UUID workspaceId, UUID taskId, int page, boolean hasMore, List<PullRequest> pullRequests) {
    public TaskPullRequestListResponse {
        pullRequests = List.copyOf(pullRequests);
    }

    public record PullRequest(UUID id, int prNumber, String title, String status, String repositoryName, String url) {}
}
