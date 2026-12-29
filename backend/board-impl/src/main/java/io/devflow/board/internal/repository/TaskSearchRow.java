package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.entity.TaskPriority;
import java.time.Instant;
import java.util.UUID;

/** Projection for workspace-wide task search; never carries description text. */
public record TaskSearchRow(
        UUID taskId,
        UUID workspaceId,
        UUID boardId,
        String boardName,
        Integer taskNumber,
        String title,
        StatusCategory statusCategory,
        TaskPriority priority,
        Instant dueDate,
        Instant updatedAt) {
}
