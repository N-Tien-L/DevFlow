package io.devflow.board.api;

import java.util.List;
import java.util.UUID;

/** Ordered product backlog response for a board (active tasks with {@code sprintId == null}). */
public record BacklogResponse(
        UUID boardId,
        UUID workspaceId,
        int totalCount,
        int totalStoryPoints,
        List<BacklogTaskItem> items) {

    public BacklogResponse {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
