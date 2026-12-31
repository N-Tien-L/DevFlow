package io.devflow.ai.api;

import java.util.UUID;

/**
 * An AI patch candidate for a linked CI attempt. The patch is untrusted and must be applied to the exact Git base
 * and reviewed before publication. A null diff means generation did not produce a patch within the output bounds.
 */
public record DraftPrSuggestion(UUID workspaceId, UUID taskId, String pipelineId, String providerRunId,
        Integer runAttempt, String diff) {
    public static final int MAX_DIFF_BYTES = 100_000;
    public static final int MAX_FILES = 10;

    @Override
    public String toString() {
        return "Draft PR suggestion";
    }
}
