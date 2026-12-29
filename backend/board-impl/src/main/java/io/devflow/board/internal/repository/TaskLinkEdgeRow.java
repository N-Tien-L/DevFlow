package io.devflow.board.internal.repository;

import java.util.UUID;

/** Lightweight directed dependency edge projection used for board-scoped DFS cycle detection. */
public record TaskLinkEdgeRow(UUID blockerTaskId, UUID blockedTaskId) {
}
