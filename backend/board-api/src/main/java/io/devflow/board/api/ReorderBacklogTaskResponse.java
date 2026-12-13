package io.devflow.board.api;

import java.util.UUID;

/** Result of persisting a fractional LexoRank update for a backlog task. */
public record ReorderBacklogTaskResponse(
        UUID taskId,
        UUID boardId,
        String backlogRank,
        boolean rebalanced) {
}
