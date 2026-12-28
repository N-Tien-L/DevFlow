package io.devflow.board.api;

import java.time.Instant;
import java.util.UUID;

/**
 * One of the caller's active assignments, with the board and workspace needed to open it.
 *
 * @param blocked true while at least one unarchived, not DONE task blocks this one
 */
public record MyTaskItem(
        UUID taskId,
        String taskKey,
        String title,
        UUID columnId,
        UUID boardId,
        String boardName,
        UUID workspaceId,
        String workspaceName,
        ColumnStatusCategory status,
        TaskPriority priority,
        Instant dueDate,
        boolean blocked) {
}
