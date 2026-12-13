package io.devflow.board.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Sprint Burndown report response tracking remaining story points and tasks versus ideal burn. */
public record BurndownReportResponse(
        UUID boardId,
        UUID sprintId,
        String sprintName,
        SprintStatus sprintStatus,
        LocalDate startDate,
        LocalDate endDate,
        Instant generatedAt,
        int totalTasks,
        int completedTasks,
        int totalStoryPoints,
        int completedStoryPoints,
        List<BurndownDayPoint> series) {

    public BurndownReportResponse {
        series = series == null ? List.of() : List.copyOf(series);
    }
}
