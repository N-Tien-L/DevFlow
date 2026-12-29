package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.entity.TaskPriority;
import java.time.Instant;
import java.util.UUID;

/** Projection for the caller's assignments across authorized workspaces. */
public record MyTaskRow(
        UUID taskId,
        Integer taskNumber,
        String title,
        UUID columnId,
        UUID boardId,
        String boardName,
        UUID workspaceId,
        StatusCategory statusCategory,
        TaskPriority priority,
        Instant dueDate) {
}
