package io.devflow.board.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

/** Request payload to create a recurring task schedule on a board (T-075). */
public record CreateRecurringTaskRequest(
        @NotNull UUID columnId,
        UUID templateId,
        @NotBlank @Size(max = 255) String title,
        String description,
        TaskPriority priority,
        TaskIssueType issueType,
        Integer storyPoints,
        UUID assigneeId,
        @NotNull RecurringCadence cadence,
        Integer intervalValue,
        Integer dayOfWeek,
        Integer dayOfMonth,
        Instant nextRunAt,
        Boolean enabled) {
}
