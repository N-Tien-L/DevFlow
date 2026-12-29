package io.devflow.board.api;

import java.time.Instant;
import java.util.UUID;

/**
 * One active card matched by a workspace-wide search. Description text is intentionally absent so search
 * responses never return more content than the caller can already see on the board.
 */
public record WorkspaceTaskSearchItem(
        UUID taskId,
        UUID workspaceId,
        UUID boardId,
        String boardName,
        String taskKey,
        String title,
        ColumnStatusCategory status,
        TaskPriority priority,
        Instant dueDate) {
}
