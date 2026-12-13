package io.devflow.board.internal.repository;

import java.util.UUID;

/** Aggregated checklist completion progress for one task, fetched in batch for card lists. */
public record TaskChecklistProgressRow(
        UUID taskId,
        Long completedCount,
        Long totalCount) {

    public int completed() {
        return completedCount == null ? 0 : Math.toIntExact(completedCount);
    }

    public int total() {
        return totalCount == null ? 0 : Math.toIntExact(totalCount);
    }
}
