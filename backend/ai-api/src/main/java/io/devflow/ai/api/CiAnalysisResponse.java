package io.devflow.ai.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The stored analysis of the newest failed run of a task, the same for every member who may see the task.
 *
 * @param state             NONE, WAITING, RUNNING, READY, TEAM_FIX, SKIPPED or FAILED
 * @param reason            why a run was skipped, or null
 * @param shared            the text is that of another run of the same failure group
 * @param lastAttemptFailed the last requested analysis could not be made, so the previous state stayed
 */
public record CiAnalysisResponse(
        String state, String reason, UUID pipelineId, UUID failureId, String summaryMarkdown, boolean shared,
        Instant updatedAt, boolean lastAttemptFailed, Analysis analysis) {

    /** Model output, so it is untrusted and only ever shown as plain text. */
    public record Analysis(String summary, List<String> steps, String diff, SuggestedFixConfidence confidence,
            List<String> caveats) {}
}
