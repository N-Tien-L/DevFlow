package io.devflow.board.api;

import java.time.Instant;
import java.util.UUID;

/** Stable REST representation of one ordered task checklist item (T-065). */
public record TaskChecklistItemResponse(
        UUID id,
        UUID taskId,
        String title,
        boolean completed,
        int position,
        UUID createdBy,
        Instant createdAt,
        Instant updatedAt) {
}
