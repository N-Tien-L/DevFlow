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
        boolean blocked) {

    public TaskListItem {
        labels = labels == null ? List.of() : List.copyOf(labels);
        issueType = issueType == null ? TaskIssueType.TASK : issueType;
        if (blockedByCount < 0) {
            throw new IllegalArgumentException("blockedByCount must not be negative");
        }
    }
}
