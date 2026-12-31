package io.devflow.gitci.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Single latest-attempt CI pipeline run associated with task activity.
 * {@code pipelineId} identifies an exact failed attempt linked to this task, when present.
 * {@code runId} is the provider's run ID. {@code failureId} is the cluster lookup ID.
 */
public record TaskGitCiRunItem(
        String status,
        String providerConclusion,
        String runId,
        int runAttempt,
        String commitSha,
        String repositoryName,
        String url,
        Instant startedAt,
        Instant finishedAt,
        UUID repositoryId,
        UUID failureId,
        UUID pipelineId) {

    public TaskGitCiRunItem(String status, String providerConclusion, String runId, int runAttempt,
            String commitSha, String repositoryName, String url, Instant startedAt, Instant finishedAt,
            UUID repositoryId, UUID failureId) {
        this(status, providerConclusion, runId, runAttempt, commitSha, repositoryName, url,
                startedAt, finishedAt, repositoryId, failureId, null);
    }
}
