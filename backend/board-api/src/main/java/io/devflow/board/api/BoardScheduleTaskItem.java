package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Scheduled active task projection rendered by Timeline (Gantt) and Calendar board views. */
public record BoardScheduleTaskItem(
        UUID id,
        String taskKey,
        UUID columnId,
        String columnName,
        ColumnStatusCategory statusCategory,
        String title,
        TaskPriority priority,
        TaskIssueType issueType,
        Integer storyPoints,
        UUID assigneeId,
        Instant startDate,
        Instant dueDate,
        int position,
        long version,
        Instant updatedAt,
        List<TaskLabelResponse> labels,
        int blockedByCount,
        boolean blocked,
        List<UUID> blockedByTaskIds,
        List<UUID> assigneeIds) {

    public BoardScheduleTaskItem(
            UUID id,
            String taskKey,
            UUID columnId,
            String columnName,
            ColumnStatusCategory statusCategory,
            String title,
            TaskPriority priority,
            TaskIssueType issueType,
            Integer storyPoints,
            UUID assigneeId,
            Instant startDate,
            Instant dueDate,
            int position,
            long version,
            Instant updatedAt,
            List<TaskLabelResponse> labels,
            int blockedByCount,
            boolean blocked,
            List<UUID> blockedByTaskIds) {
        this(id, taskKey, columnId, columnName, statusCategory, title, priority, issueType, storyPoints,
                assigneeId, startDate, dueDate, position, version, updatedAt, labels, blockedByCount,
                blocked, blockedByTaskIds, null);
    }

    public BoardScheduleTaskItem {
        labels = labels == null ? List.of() : List.copyOf(labels);
        blockedByTaskIds = blockedByTaskIds == null ? List.of() : List.copyOf(blockedByTaskIds);
        assigneeIds = assigneeIds == null
                ? (assigneeId == null ? List.of() : List.of(assigneeId))
                : List.copyOf(assigneeIds);
        assigneeId = assigneeIds.isEmpty() ? null : assigneeIds.get(0);
        issueType = issueType == null ? TaskIssueType.TASK : issueType;
        if (blockedByCount < 0) {
            throw new IllegalArgumentException("blockedByCount must not be negative");
        }
    }
}
