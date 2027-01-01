package io.devflow.ai.internal.analysis;

import io.devflow.gitci.api.CiFailureContext;
import io.devflow.gitci.api.CiFailureEvidence;
import java.util.Optional;
import java.util.UUID;

/** What the poller reads of other modules, without a caller. A failed read throws. */
public interface CiAnalysisSources {
    Optional<CiFailureContext> context(UUID workspaceId, UUID pipelineId);

    /** Empty when nothing is stored for the run, or nothing any more. */
    default Optional<CiFailureEvidence> evidence(UUID workspaceId, UUID pipelineId) {
        return Optional.empty();
    }

    /** Empty when the task is gone. */
    Optional<TaskText> task(UUID workspaceId, UUID taskId);

    /**
     * Reads the log once more for a run whose stored summary is only the fallback text, and replaces that text when
     * the provider answers now. The monolith cannot: a stored log is released for its detection event only.
     */
    default void summarizeAgain(UUID workspaceId, UUID pipelineId) {
    }

    record TaskText(String title, String status) {}
}
