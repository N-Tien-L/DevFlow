package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Public representation of a board-scoped custom field definition (T-076). */
public record BoardCustomFieldResponse(
        UUID id,
        UUID boardId,
        String name,
        CustomFieldType fieldType,
        List<String> options,
        boolean required,
        int position,
        UUID createdBy,
        Instant createdAt,
        Instant updatedAt) {
}
