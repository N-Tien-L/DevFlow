package io.devflow.ai.api;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request body of {@code POST /api/v1/ai/tasks/{taskId}/checklist} (T-060 D2/D3). The workspace is never taken from
 * the body: the server resolves it from {@code taskId}. The optional {@code pipelineId} grounds the proposal on one
 * linked failed CI attempt; without it the task's newest stored summary is used when one exists.
 *
 * @param pipelineId optional internal attempt UUID or CI provider run id, at most
 *                   {@value #MAX_PIPELINE_ID_LENGTH} characters; null and blank mean "no explicit attempt"
 * @param language   optional language of the answer, {@code en} or {@code vi}; null lets the model choose
 */
public record AiChecklistRequest(
        @Size(max = AiChecklistRequest.MAX_PIPELINE_ID_LENGTH,
                message = "pipelineId must not exceed " + AiChecklistRequest.MAX_PIPELINE_ID_LENGTH + " characters")
        String pipelineId,

        @Pattern(regexp = "en|vi", message = "language must be en or vi")
        String language) {

    /** Same bound as {@code ai_ci_summaries.pipeline_id}. */
    public static final int MAX_PIPELINE_ID_LENGTH = 255;

    public AiChecklistRequest(String pipelineId) {
        this(pipelineId, null);
    }

    /** A blank id is treated as absent; an over-cap id is rejected, never truncated. */
    public AiChecklistRequest {
        if (pipelineId != null) {
            String trimmed = pipelineId.strip();
            if (trimmed.isEmpty()) {
                pipelineId = null;
            } else {
                if (trimmed.length() > MAX_PIPELINE_ID_LENGTH) {
                    throw new IllegalArgumentException(
                            "pipelineId must not exceed " + MAX_PIPELINE_ID_LENGTH + " characters.");
                }
                pipelineId = trimmed;
            }
        }
    }
}
