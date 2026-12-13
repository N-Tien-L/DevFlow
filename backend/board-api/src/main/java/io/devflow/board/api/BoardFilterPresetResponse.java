package io.devflow.board.api;

import java.time.Instant;
import java.util.UUID;

/** Persisted board filter preset returned to authorized workspace members. */
public record BoardFilterPresetResponse(
        UUID id,
        UUID boardId,
        UUID ownerUserId,
        FilterPresetScope scope,
        String name,
        BoardFilterCriteria criteria,
        Instant createdAt,
        Instant updatedAt) {}
