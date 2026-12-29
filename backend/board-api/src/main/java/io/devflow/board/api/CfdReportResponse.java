package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Cumulative Flow Diagram daily series response for a board. */
public record CfdReportResponse(
        UUID boardId,
        UUID sprintId,
        Instant generatedAt,
        int windowDays,
        List<CfdDayPoint> series) {

    public CfdReportResponse {
        series = series == null ? List.of() : List.copyOf(series);
    }
}
