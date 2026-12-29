package io.devflow.board.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Stable REST representation of a board sprint with its active tasks and point summaries. */
public record SprintResponse(
        UUID id,
        UUID boardId,
        String name,
        String goal,
        SprintStatus status,
        LocalDate startDate,
        LocalDate endDate,
        Instant startedAt,
        Instant completedAt,
        UUID createdBy,
        Instant createdAt,
        Instant updatedAt,
        int totalTaskCount,
        int doneTaskCount,
        int totalStoryPoints,
        int doneStoryPoints,
        List<BacklogTaskItem> tasks) {

    public SprintResponse {
        tasks = tasks == null ? List.of() : List.copyOf(tasks);
    }
}
