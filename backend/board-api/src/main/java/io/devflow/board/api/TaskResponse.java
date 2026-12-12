package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Stable REST representation of one task without its comments or tag graph. */
public record TaskResponse(
        UUID id,
        String taskKey,
        UUID columnId,
        UUID boardId,
        UUID workspaceId,
        String title,
        String description,
        TaskPriority priority,
        UUID assigneeId,
        Instant dueDate,
        int position,
        ColumnStatusCategory statusCategory,
        Instant createdAt,
        Instant updatedAt,
        long version,
        boolean archived,
        Instant archivedAt,
        UUID archivedBy,
        List<TaskLabelResponse> labels) {

    public TaskResponse {
        labels = labels == null ? List.of() : List.copyOf(labels);
    }
}
