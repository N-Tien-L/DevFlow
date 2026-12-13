package io.devflow.board.api;

import java.time.Instant;
import java.util.UUID;

/** Recurring task schedule representation returned by the Board REST API (T-075). */
public record RecurringTaskResponse(
        UUID id,
        UUID boardId,
        UUID columnId,
        UUID templateId,
        String title,
        String description,
        TaskPriority priority,
        TaskIssueType issueType,
        Integer storyPoints,
        UUID assigneeId,
        RecurringCadence cadence,
        int intervalValue,
        Integer dayOfWeek,
        Integer dayOfMonth,
        Instant nextRunAt,
        Instant lastRunAt,
        boolean enabled,
        UUID createdBy,
        Instant createdAt,
        Instant updatedAt) {
}
