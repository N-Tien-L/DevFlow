package io.devflow.split;

import io.devflow.gitci.api.CiFailureContext;
import io.devflow.gitci.api.CiFailureEvidence;
import io.devflow.gitci.api.CiFailureInfo;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.ProjectGitFacts;
import io.devflow.gitci.api.TaskFailedCiAttempt;
import io.devflow.gitci.api.TaskGitSummaryBatchResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The GitCI facts of one task, for the workspace just authorized. A failed read throws: a task summary then goes
 * without Git facts and the other two features answer 503, as in the monolith.
 */
final class AiOwnerGitReads implements GitCiApi {
    private final WorkspaceReads reads;

    AiOwnerGitReads(WorkspaceReads reads) {
        this.reads = reads;
    }

    @Override
    public TaskGitSummaryBatchResponse findTaskGitSummaries(UUID workspaceId, List<UUID> taskIds) {
        if (taskIds.size() != 1) throw new UnsupportedOperationException("One task at a time");
        return reads.read("gitci", "task-git", workspaceId, taskIds.getFirst().toString(),
                TaskGitSummaryBatchResponse.class);
    }

    @Override
    public ProjectGitFacts findProjectGitFacts(UUID workspaceId) {
        return reads.read("gitci", "project-git", workspaceId, "", ProjectGitFacts.class);
    }

    @Override
    public Optional<TaskFailedCiAttempt> findLatestFailedAttemptForTask(UUID workspaceId, UUID taskId) {
        return Optional.ofNullable(reads.read("gitci", "task-attempt", workspaceId, taskId.toString(),
                TaskFailedCiAttempt.class));
    }

    @Override
    public Optional<TaskFailedCiAttempt> findLinkedFailedAttemptForTask(UUID workspaceId, UUID taskId,
            String pipelineId) {
        String encoded = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(pipelineId.getBytes(StandardCharsets.UTF_8));
        return Optional.ofNullable(reads.read("gitci", "linked-attempt", workspaceId, taskId + "/" + encoded,
                TaskFailedCiAttempt.class));
    }

    @Override
    public Optional<CiFailureContext> findFailureContext(UUID workspaceId, UUID pipelineId) {
        return Optional.ofNullable(reads.read("gitci", "failure-context", workspaceId, pipelineId.toString(),
                CiFailureContext.class));
    }

    @Override
    public Optional<CiFailureEvidence> findFailureEvidence(UUID workspaceId, UUID pipelineId) {
        return Optional.ofNullable(reads.read("gitci", "failure-evidence", workspaceId, pipelineId.toString(),
                CiFailureEvidence.class));
    }

    @Override
    @Deprecated
    public Optional<CiFailureInfo> findFailure(String pipelineId) {
        throw new UnsupportedOperationException();
    }
}
