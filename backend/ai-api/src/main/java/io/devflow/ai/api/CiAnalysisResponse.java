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

    /**
     * Model output, so it is untrusted and only ever shown as plain text. The parts after {@code caveats} are null in an
     * analysis without a level.
     *
     * @param level       set by code, or null when the levels were off
     * @param levelReason why the level is lower than the AI asked for, or null
     * @param places      where to look, taken from the evidence of the log
     * @param command     command from the log that repairs the run; never run by DevFlow
     * @param missing     what would help to go on: FULL_LOG, TEST_SOURCE, SOURCE_CODE, PR_DIFF, CONFIG or ENVIRONMENT
     */
    public record Analysis(String summary, List<String> steps, String diff, SuggestedFixConfidence confidence,
            List<String> caveats, CiAnalysisLevel level, String levelReason, List<Place> places,
            List<Hypothesis> hypotheses, String command, String verify, List<String> missing) {

        public Analysis(String summary, List<String> steps, String diff, SuggestedFixConfidence confidence,
                List<String> caveats) {
            this(summary, steps, diff, confidence, caveats, null, null, null, null, null, null, null);
        }
    }

    /** @param evidence ID of the fact in the evidence of the run @param line null when the log names none */
    public record Place(String path, Integer line, String evidence) {}

    /** @param check what to do to find out whether it is true */
    public record Hypothesis(String text, List<String> evidence, String check) {}
}
