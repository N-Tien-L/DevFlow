package io.devflow.board.api;

/** Done vs pending breakdown for a single task priority level on a board. */
public record BoardProgressPriorityMetric(
        TaskPriority priority,
        long totalCount,
        long doneCount,
        long pendingCount) {
}
