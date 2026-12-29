package io.devflow.board.api;

import java.time.LocalDate;

/** Single UTC calendar day point in a board's progress time series. */
public record BoardProgressDayPoint(
        LocalDate date,
        long createdCount,
        long completedCount,
        long gitAutoMovesCount) {
}
