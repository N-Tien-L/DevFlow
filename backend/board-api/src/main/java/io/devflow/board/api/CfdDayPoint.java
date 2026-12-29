package io.devflow.board.api;

import java.time.LocalDate;

/** One daily status-category snapshot point in a Cumulative Flow Diagram (CFD) report. */
public record CfdDayPoint(
        LocalDate date,
        long todoCount,
        long inProgressCount,
        long inReviewCount,
        long doneCount) {
}
