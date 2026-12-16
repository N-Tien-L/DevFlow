package io.devflow.ai.internal.summary;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

/**
 * Internal structured JSON answer requested from the LLM for card summarization (T-073 D5).
 *
 * <p>Kept strictly separate from {@link io.devflow.ai.api.TaskSummaryProposal}: server-owned metadata
 * ({@code workspaceId}, {@code taskId}, comment counts, {@code truncated}, {@code selectionStrategy},
 * {@code gitContextIncluded}, {@code gitContext}) is never accepted from model output, and any extra fields
 * emitted by the model are ignored.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
record TaskSummaryLlmDraft(
        String overview,
        List<String> decisions,
        List<String> openQuestions,
        List<String> nextActions) {
}
