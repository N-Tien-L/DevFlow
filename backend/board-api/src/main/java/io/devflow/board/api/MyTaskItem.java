package io.devflow.board.api;

import java.time.Instant;
import java.util.UUID;

/** One of the caller's active assignments, with the board and workspace needed to open it. */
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
        Instant dueDate) {
}
