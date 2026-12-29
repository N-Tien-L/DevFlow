package io.devflow.board.api;

import jakarta.validation.constraints.NotBlank;

/**
 * Request body to append one ordered checklist item to a task (T-065).
 *
 * <p>Maximum length is enforced after HTML sanitization and trimming in {@code TaskChecklistService},
 * matching {@link CreateTaskRequest} and {@code PATCH} checklist item updates.
 */
public record CreateChecklistItemRequest(
        @NotBlank(message = "title is required.")
        String title) {
}
