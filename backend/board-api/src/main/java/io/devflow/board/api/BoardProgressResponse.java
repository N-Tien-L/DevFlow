package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Board-wide progress dashboard metrics and daily time series (PRODUCT_SPEC §5.1). */
public record BoardProgressResponse(
        UUID boardId,
        UUID workspaceId,
        Instant generatedAt,
        int windowDays,
        long totalTasks,
        long doneTasks,
        long pendingTasks,
        long todoTasks,
        long inProgressTasks,
        long inReviewTasks,
        long overdueTasks,
        long unassignedTasks,
        int completionRatePercent,
        List<BoardProgressColumnMetric> columns,
        List<BoardProgressPriorityMetric> priorities,
        List<BoardProgressDayPoint> dailySeries) {
}
