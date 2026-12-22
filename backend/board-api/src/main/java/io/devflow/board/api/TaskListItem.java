package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Compact Kanban card representation for paged task lists. */
public record TaskListItem(
        UUID id,
        String taskKey,
        UUID columnId,
        String title,
        TaskPriority priority,
        UUID assigneeId,
        Instant dueDate,
        int position,
        ColumnStatusCategory statusCategory,
        Instant updatedAt,
        List<TaskLabelResponse> labels,
        TaskIssueType issueType,
        Integer storyPoints,
        int blockedByCount,
        boolean blocked,
        int checklistCompleted,
        int checklistTotal,
        int attachmentCount,
        UUID sprintId,
        String backlogRank,
        Instant startDate,
        List<UUID> assigneeIds) {

    public TaskListItem(
            UUID id,
            String taskKey,
            UUID columnId,
            String title,
            TaskPriority priority,
            UUID assigneeId,
            Instant dueDate,
            int position,
            ColumnStatusCategory statusCategory,
            Instant updatedAt,
            List<TaskLabelResponse> labels) {
        this(id, taskKey, columnId, title, priority, assigneeId, dueDate, position, statusCategory,
                updatedAt, labels, TaskIssueType.TASK, null, 0, false, 0, 0, 0, null, null, null, null);
    }

    public TaskListItem(
            UUID id,
            String taskKey,
            UUID columnId,
            String title,
            TaskPriority priority,
            UUID assigneeId,
            Instant dueDate,
            int position,
            ColumnStatusCategory statusCategory,
            Instant updatedAt,
            List<TaskLabelResponse> labels,
            TaskIssueType issueType,
            Integer storyPoints,
            int blockedByCount,
            boolean blocked,
            int checklistCompleted,
            int checklistTotal) {
        this(id, taskKey, columnId, title, priority, assigneeId, dueDate, position, statusCategory,
                updatedAt, labels, issueType, storyPoints, blockedByCount, blocked,
                checklistCompleted, checklistTotal, 0, null, null, null, null);
    }

    public TaskListItem(
            UUID id,
            String taskKey,
            UUID columnId,
            String title,
            TaskPriority priority,
            UUID assigneeId,
            Instant dueDate,
            int position,
            ColumnStatusCategory statusCategory,
            Instant updatedAt,
            List<TaskLabelResponse> labels,
            TaskIssueType issueType,
            Integer storyPoints,
            int blockedByCount,
            boolean blocked,
            int checklistCompleted,
            int checklistTotal,
            int attachmentCount) {
        this(id, taskKey, columnId, title, priority, assigneeId, dueDate, position, statusCategory,
                updatedAt, labels, issueType, storyPoints, blockedByCount, blocked,
                checklistCompleted, checklistTotal, attachmentCount, null, null, null, null);
    }

    public TaskListItem(
            UUID id,
            String taskKey,
            UUID columnId,
            String title,
            TaskPriority priority,
            UUID assigneeId,
            Instant dueDate,
            int position,
            ColumnStatusCategory statusCategory,
            Instant updatedAt,
            List<TaskLabelResponse> labels,
            TaskIssueType issueType,
            Integer storyPoints,
            int blockedByCount,
            boolean blocked,
            int checklistCompleted,
            int checklistTotal,
            int attachmentCount,
            UUID sprintId,
            String backlogRank) {
        this(id, taskKey, columnId, title, priority, assigneeId, dueDate, position, statusCategory,
                updatedAt, labels, issueType, storyPoints, blockedByCount, blocked,
                checklistCompleted, checklistTotal, attachmentCount, sprintId, backlogRank, null, null);
    }

    public TaskListItem(
            UUID id,
            String taskKey,
            UUID columnId,
            String title,
            TaskPriority priority,
            UUID assigneeId,
            Instant dueDate,
            int position,
            ColumnStatusCategory statusCategory,
            Instant updatedAt,
            List<TaskLabelResponse> labels,
            TaskIssueType issueType,
            Integer storyPoints,
            int blockedByCount,
            boolean blocked,
            int checklistCompleted,
            int checklistTotal,
            int attachmentCount,
            UUID sprintId,
            String backlogRank,
            Instant startDate) {
        this(id, taskKey, columnId, title, priority, assigneeId, dueDate, position, statusCategory,
                updatedAt, labels, issueType, storyPoints, blockedByCount, blocked,
                checklistCompleted, checklistTotal, attachmentCount, sprintId, backlogRank, startDate, null);
    }

    public TaskListItem {
        labels = labels == null ? List.of() : List.copyOf(labels);
        assigneeIds = assigneeIds == null
                ? (assigneeId == null ? List.of() : List.of(assigneeId))
                : List.copyOf(assigneeIds);
        assigneeId = assigneeIds.isEmpty() ? null : assigneeIds.get(0);
        issueType = issueType == null ? TaskIssueType.TASK : issueType;
        if (blockedByCount < 0) {
            throw new IllegalArgumentException("blockedByCount must not be negative");
        }
        if (checklistCompleted < 0 || checklistTotal < 0 || checklistCompleted > checklistTotal) {
            throw new IllegalArgumentException("Checklist progress counts must be non-negative and completed <= total");
        }
        if (attachmentCount < 0) {
            attachmentCount = 0;
        }
    }
}
