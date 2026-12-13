package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Task-scoped custom field entry combining the board definition with its stored typed value (T-076). */
public record TaskCustomFieldValueResponse(
        UUID fieldId,
        String name,
        CustomFieldType fieldType,
        List<String> options,
        boolean required,
        int position,
        Object value,
        Instant updatedAt) {
}
