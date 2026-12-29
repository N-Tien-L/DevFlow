package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Server-verified snapshot of workspace members currently subscribed to a board's presence topic. */
public record BoardPresenceResponse(
        UUID boardId,
        List<UUID> activeUserIds,
        int memberCount,
        Instant updatedAt) {

    public BoardPresenceResponse {
        activeUserIds = activeUserIds == null ? List.of() : List.copyOf(activeUserIds);
    }
}
