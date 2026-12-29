package io.devflow.board.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Bounded date-window schedule snapshot for Timeline (Gantt) and Calendar views on a board. */
public record BoardScheduleResponse(
        UUID boardId,
        UUID workspaceId,
        LocalDate from,
        LocalDate to,
        Instant generatedAt,
        int unscheduledCount,
        boolean truncated,
        List<BoardScheduleColumnItem> columns,
        List<BoardScheduleTaskItem> tasks) {

    public BoardScheduleResponse {
        columns = columns == null ? List.of() : List.copyOf(columns);
        tasks = tasks == null ? List.of() : List.copyOf(tasks);
        if (unscheduledCount < 0) {
            throw new IllegalArgumentException("unscheduledCount must not be negative");
        }
    }
}
