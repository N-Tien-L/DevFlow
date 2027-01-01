package io.devflow.ai.internal.draft;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

/**
 * Internal structured JSON answer requested from the LLM for board draft generation (T-073 D5).
 *
 * <p>Kept strictly separate from {@link io.devflow.ai.api.BoardDraftProposal}: {@code workspaceId} is always
 * populated by backend code, raw column/task fields are validated and normalized by {@link BoardDraftValidator},
 * and {@code plannable == false} maps directly to {@code 400 AI_DESCRIPTION_UNPLANNABLE} without retrying.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
record BoardDraftLlmOutput(
        Boolean plannable,
        String unplannableReason,
        String sourceDescriptionSummary,
        String boardName,
        List<RawColumn> columns,
        List<RawTask> tasks) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    record RawColumn(String name, String statusCategory) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record RawTask(Integer columnIndex, String title, String description, String priority,
            List<String> checklist) {

        RawTask(Integer columnIndex, String title, String description) {
            this(columnIndex, title, description, null, null);
        }
    }
}
