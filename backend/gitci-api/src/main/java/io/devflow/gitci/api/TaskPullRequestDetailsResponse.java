package io.devflow.gitci.api;

import java.util.List;
import java.util.UUID;

public record TaskPullRequestDetailsResponse(
        UUID workspaceId, UUID taskId, UUID prId, String headSha,
        Availability reviewAvailability, Availability checksAvailability,
        List<Reviewer> reviewers, List<Check> checks) {
    public TaskPullRequestDetailsResponse {
        reviewers = List.copyOf(reviewers);
        checks = List.copyOf(checks);
    }

    public enum Availability { AVAILABLE, NOT_CONFIGURED, UNAVAILABLE }
    public enum ReviewState { APPROVED, CHANGES_REQUESTED, PENDING }

    public record Reviewer(String login, ReviewState state) {}

    public record Check(String id, String name, String status, String conclusion,
                        Long durationMillis, String logUrl, String checkUrl) {}
}
