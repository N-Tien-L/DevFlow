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
        List<TaskLabelResponse> labels) {

    public TaskListItem {
        labels = labels == null ? List.of() : List.copyOf(labels);
    }
}
