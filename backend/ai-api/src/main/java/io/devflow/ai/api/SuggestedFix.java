package io.devflow.ai.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A structured, reviewable AI remediation for one task's failed CI attempt (T-060 D3). It is only a proposal: the
 * AI module never applies a diff, never executes a step and never writes to the board — the user copies or edits it.
 *
 * <p>Every field is capped (D3) and an answer outside the caps is rejected rather than truncated, so a client never
 * shows a silently shortened remediation. All text is untrusted model output: render it as plain text only.
 *
 * @param workspaceId  workspace the failure was recorded for; never accepted from the client
 * @param taskId       DevFlow task the remediation is for
 * @param pipelineId   DevFlow's internal id of the summarized failed attempt (echoed from the resolver)
 * @param providerRunId the CI provider's run id, when known
 * @param runAttempt   attempt number of that run, when known
 * @param summary      short likely cause, at most {@value #MAX_SUMMARY_LENGTH} characters
 * @param steps        1-{@value #MAX_STEPS} ordered remediation steps, each at most {@value #MAX_STEP_LENGTH} characters
 * @param diff         optional unified diff, at most {@value #MAX_DIFF_LENGTH} characters; never auto-applied
 * @param confidence   display-only confidence of the suggestion
 * @param caveats      0-{@value #MAX_CAVEATS} caveats, each at most {@value #MAX_CAVEAT_LENGTH} characters
 * @param answerId     names this answer in a later report of what became of it; null when none can be made
 */
public record SuggestedFix(
        @NotNull UUID workspaceId,
        @NotNull UUID taskId,
        @NotBlank @Size(max = SuggestedFix.MAX_PIPELINE_ID_LENGTH) String pipelineId,
        String providerRunId,
        Integer runAttempt,
        @NotBlank @Size(max = SuggestedFix.MAX_SUMMARY_LENGTH) String summary,
        @NotNull @Size(min = 1, max = SuggestedFix.MAX_STEPS) List<String> steps,
        @Size(max = SuggestedFix.MAX_DIFF_LENGTH) String diff,
        @NotNull SuggestedFixConfidence confidence,
        @Size(max = SuggestedFix.MAX_CAVEATS) List<String> caveats,
        UUID answerId) {

    /** Same bound as {@code ai_ci_summaries.pipeline_id}. */
    public static final int MAX_PIPELINE_ID_LENGTH = 255;
    public static final int MAX_SUMMARY_LENGTH = 600;
    public static final int MIN_STEPS = 1;
    public static final int MAX_STEPS = 8;
    public static final int MAX_STEP_LENGTH = 300;
    public static final int MAX_DIFF_LENGTH = 20_000;
    public static final int MAX_CAVEATS = 5;
    public static final int MAX_CAVEAT_LENGTH = 200;

    /** An answer that nobody can report on. */
    public SuggestedFix(UUID workspaceId, UUID taskId, String pipelineId, String providerRunId, Integer runAttempt,
            String summary, List<String> steps, String diff, SuggestedFixConfidence confidence, List<String> caveats) {
        this(workspaceId, taskId, pipelineId, providerRunId, runAttempt, summary, steps, diff, confidence, caveats,
                null);
    }

    public SuggestedFix {
        Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        if (pipelineId == null || pipelineId.isBlank()) {
            throw new IllegalArgumentException("pipelineId is required.");
        }
        if (pipelineId.length() > MAX_PIPELINE_ID_LENGTH) {
            throw new IllegalArgumentException(
                    "pipelineId must not exceed " + MAX_PIPELINE_ID_LENGTH + " characters.");
        }
        if (summary == null || summary.isBlank()) {
            throw new IllegalArgumentException("summary is required.");
        }
        if (summary.length() > MAX_SUMMARY_LENGTH) {
            throw new IllegalArgumentException("summary must not exceed " + MAX_SUMMARY_LENGTH + " characters.");
        }
        steps = List.copyOf(requireBoundedItems("steps", steps, MIN_STEPS, MAX_STEPS, MAX_STEP_LENGTH));
        if (diff != null && diff.length() > MAX_DIFF_LENGTH) {
            throw new IllegalArgumentException("diff must not exceed " + MAX_DIFF_LENGTH + " characters.");
        }
        if (confidence == null) {
            throw new IllegalArgumentException("confidence is required.");
        }
        caveats = caveats == null
                ? List.of()
                : List.copyOf(requireBoundedItems("caveats", caveats, 0, MAX_CAVEATS, MAX_CAVEAT_LENGTH));
    }

    private static List<String> requireBoundedItems(String field, List<String> items, int min, int max, int maxLength) {
        if (items == null) {
            throw new IllegalArgumentException(field + " is required.");
        }
        if (items.size() < min || items.size() > max) {
            throw new IllegalArgumentException(field + " must contain between " + min + " and " + max + " items.");
        }
        for (String item : items) {
            if (item == null || item.isBlank()) {
                throw new IllegalArgumentException(field + " items must not be blank.");
            }
            if (item.length() > maxLength) {
                throw new IllegalArgumentException(
                        field + " items must not exceed " + maxLength + " characters.");
            }
        }
        return items;
    }
}
