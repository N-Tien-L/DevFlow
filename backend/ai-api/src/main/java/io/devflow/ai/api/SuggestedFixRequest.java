package io.devflow.ai.api;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request body of {@code POST /api/v1/ai/tasks/{taskId}/suggested-fix} (T-060 D3/O5). The workspace is never taken
 * from the body: the server resolves it from {@code taskId}. When {@code pipelineId} is absent or blank the task's
 * newest linked failed CI attempt is used; when it is present it must be linked to that task in that workspace.
 *
 * @param pipelineId optional internal attempt UUID or CI provider run id of the failed run, at most
 *                   {@value #MAX_PIPELINE_ID_LENGTH} characters; null and blank mean "the newest linked failure"
 * @param language   optional language of the answer, {@code en} or {@code vi}; null means English
 */
public record SuggestedFixRequest(
        @Size(max = SuggestedFixRequest.MAX_PIPELINE_ID_LENGTH,
                message = "pipelineId must not exceed " + SuggestedFixRequest.MAX_PIPELINE_ID_LENGTH + " characters")
        String pipelineId,

        @Pattern(regexp = "en|vi", message = "language must be en or vi")
        String language) {

    /** Same bound as {@code ai_ci_summaries.pipeline_id}. */
    public static final int MAX_PIPELINE_ID_LENGTH = 255;

    /**
     * A blank id is treated as absent so a client can send {@code {"pipelineId": ""}} instead of omitting the field.
     * An over-cap id is rejected, never truncated: the request must not silently address another attempt.
     */
    public SuggestedFixRequest {
        if (pipelineId != null) {
            String trimmed = pipelineId.strip();
            if (trimmed.isEmpty()) {
                pipelineId = null;
            } else {
                requirePipelineIdLength(trimmed);
                pipelineId = trimmed;
            }
        }
    }

    public SuggestedFixRequest(String pipelineId) {
        this(pipelineId, null);
    }

    private static void requirePipelineIdLength(String pipelineId) {
        if (pipelineId.length() > MAX_PIPELINE_ID_LENGTH) {
            throw new IllegalArgumentException(
                    "pipelineId must not exceed " + MAX_PIPELINE_ID_LENGTH + " characters.");
        }
    }
}
