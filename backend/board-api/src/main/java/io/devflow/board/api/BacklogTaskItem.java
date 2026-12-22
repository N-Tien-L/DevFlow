package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Active task representation used inside backlog and sprint planning views. */
public record BacklogTaskItem(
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
        Instant dueDate,
        UUID sprintId,
        String backlogRank,
        List<TaskLabelResponse> labels,
        int blockedByCount,
        boolean blocked,
        int checklistCompleted,
        int checklistTotal,
        int attachmentCount,
        Instant createdAt,
        Instant updatedAt,
        List<UUID> assigneeIds) {

    public BacklogTaskItem(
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
            Instant dueDate,
            UUID sprintId,
            String backlogRank,
            List<TaskLabelResponse> labels,
            int blockedByCount,
            boolean blocked,
            int checklistCompleted,
            int checklistTotal,
            int attachmentCount,
            Instant createdAt,
            Instant updatedAt) {
        this(id, taskKey, columnId, columnName, statusCategory, title, priority, issueType, storyPoints,
                assigneeId, dueDate, sprintId, backlogRank, labels, blockedByCount, blocked,
                checklistCompleted, checklistTotal, attachmentCount, createdAt, updatedAt, null);
    }

    public BacklogTaskItem {
        labels = labels == null ? List.of() : List.copyOf(labels);
        assigneeIds = assigneeIds == null
                ? (assigneeId == null ? List.of() : List.of(assigneeId))
                : List.copyOf(assigneeIds);
        assigneeId = assigneeIds.isEmpty() ? null : assigneeIds.get(0);
        issueType = issueType == null ? TaskIssueType.TASK : issueType;
        if (blockedByCount < 0) {
            blockedByCount = 0;
        }
        if (checklistCompleted < 0 || checklistTotal < 0 || checklistCompleted > checklistTotal) {
            throw new IllegalArgumentException("Checklist counts must be non-negative and completed <= total");
        }
        if (attachmentCount < 0) {
            attachmentCount = 0;
        }
    }
}
