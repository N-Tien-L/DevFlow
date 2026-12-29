package io.devflow.board.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** Request payload to define a new board-scoped custom field (T-076). */
public record CreateBoardCustomFieldRequest(
        @NotBlank(message = "name is required")
        @Size(max = 256, message = "name exceeds maximum length")
        String name,
        @NotNull(message = "fieldType is required")
        CustomFieldType fieldType,
        List<String> options,
        Boolean required) {
}
