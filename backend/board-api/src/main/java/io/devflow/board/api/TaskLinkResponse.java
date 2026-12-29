package io.devflow.board.api;

import java.time.Instant;
import java.util.UUID;

/** Created directed blocking link returned by POST /api/v1/tasks/{taskId}/links. */
public record TaskLinkResponse(
        UUID id,
        UUID boardId,
        UUID blockerTaskId,
        UUID blockedTaskId,
        TaskLinkDirection direction,
        TaskLinkItemResponse target,
        Instant createdAt) {
}
