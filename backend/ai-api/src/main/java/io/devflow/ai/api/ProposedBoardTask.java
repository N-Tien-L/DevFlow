package io.devflow.ai.api;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** One proposed starter task in a {@link BoardDraftProposal}, referencing its column by 0-based {@code columnIndex}. */
public record ProposedBoardTask(
        @Min(0) int columnIndex,
        @NotBlank @Size(max = ProposedBoardTask.MAX_TITLE_LENGTH) String title,
        @Size(max = ProposedBoardTask.MAX_DESCRIPTION_LENGTH) String description) {

    public static final int MAX_TITLE_LENGTH = 200;
    public static final int MAX_DESCRIPTION_LENGTH = 1000;

    public ProposedBoardTask {
        if (columnIndex < 0) {
            throw new IllegalArgumentException("columnIndex must not be negative.");
        }
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("task title is required.");
        }
        if (title.length() > MAX_TITLE_LENGTH) {
            throw new IllegalArgumentException("task title must not exceed " + MAX_TITLE_LENGTH + " characters.");
        }
        if (description != null && description.length() > MAX_DESCRIPTION_LENGTH) {
            throw new IllegalArgumentException(
                    "task description must not exceed " + MAX_DESCRIPTION_LENGTH + " characters.");
        }
    }
}
