package io.devflow.board.api;

import java.util.List;
import java.util.UUID;

/** Aggregate and per-task result summary for a bounded board bulk action. */
public record BoardBulkActionResponse(
        UUID boardId,
        BoardBulkActionType action,
        int totalCount,
        int succeededCount,
        int failedCount,
        List<BulkTaskItemResult> results) {

    public BoardBulkActionResponse {
        results = results == null ? List.of() : List.copyOf(results);
    }
}
