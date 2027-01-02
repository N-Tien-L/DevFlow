package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.entity.TaskPriority;
import java.time.Instant;
import java.util.UUID;

/** Scalar projection for the deadline-risk candidate query (T-037); loads no title or description. */
public record TaskDeadlineRow(
        UUID taskId, UUID workspaceId, UUID assigneeId, Instant dueDate, StatusCategory statusCategory,
        TaskPriority priority, Integer storyPoints, boolean blocked) {
}
