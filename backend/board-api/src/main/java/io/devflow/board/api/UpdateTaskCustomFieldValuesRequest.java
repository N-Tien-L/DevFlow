package io.devflow.board.api;

import jakarta.validation.constraints.NotNull;
import java.util.List;

/** Batch update payload for task custom field values (T-076). */
public record UpdateTaskCustomFieldValuesRequest(
        @NotNull(message = "values is required")
        List<TaskCustomFieldValueInput> values) {
}
