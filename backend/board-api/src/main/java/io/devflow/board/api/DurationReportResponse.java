package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Aggregated Cycle Time or Lead Time report response. */
public record DurationReportResponse(
        UUID boardId,
        UUID sprintId,
        Instant generatedAt,
        int windowDays,
        long completedCount,
        double averageHours,
        double medianHours,
        double p85Hours,
        List<DurationHistogramBucket> histogram) {

    public DurationReportResponse {
        histogram = histogram == null ? List.of() : List.copyOf(histogram);
    }
}
