package io.devflow.split;

import io.devflow.ai.internal.analysis.CiAnalysisSources;
import io.devflow.gitci.api.CiFailureContext;
import io.devflow.gitci.api.CiFailureEvidence;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;

/** The private reads of the analysis poller, which has no request and no user. */
final class AiAnalysisSources implements CiAnalysisSources {
    private final ScopedReads reads;
    private final BiConsumer<UUID, UUID> summaries;

    AiAnalysisSources(ScopedReads reads, BiConsumer<UUID, UUID> summaries) {
        this.reads = reads;
        this.summaries = summaries;
    }

    @Override
    public Optional<CiFailureContext> context(UUID workspaceId, UUID pipelineId) {
        return Optional.ofNullable(AiOwnerReads.parse(
                reads.get("gitci", "failure-context/" + workspaceId + "/" + pipelineId), CiFailureContext.class));
    }

    @Override
    public Optional<CiFailureEvidence> evidence(UUID workspaceId, UUID pipelineId) {
        return Optional.ofNullable(AiOwnerReads.parse(
                reads.get("gitci", "failure-evidence/" + workspaceId + "/" + pipelineId), CiFailureEvidence.class));
    }

    @Override
    public void summarizeAgain(UUID workspaceId, UUID pipelineId) {
        summaries.accept(workspaceId, pipelineId);
    }

    @Override
    public Optional<TaskText> task(UUID workspaceId, UUID taskId) {
        var task = AiOwnerReads.parse(reads.get("board", "ai-task/" + workspaceId + "/" + taskId),
                AiOwnerReads.BoardTask.class);
        return Optional.ofNullable(task).map(found -> new TaskText(found.title(), found.status()));
    }
}
