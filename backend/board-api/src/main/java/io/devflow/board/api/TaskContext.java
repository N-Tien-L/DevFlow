package io.devflow.board.api;

import java.util.List;
import java.util.UUID;

/** Minimal current scope for delivery checks. */
public record TaskContext(
        UUID workspaceId,
        UUID boardId,
        UUID assigneeId,
        boolean active,
        List<UUID> assigneeIds) {

    public TaskContext(UUID workspaceId, UUID boardId, UUID assigneeId, boolean active) {
        this(workspaceId, boardId, assigneeId, active, null);
    }

    public TaskContext {
        assigneeIds = assigneeIds == null
                ? (assigneeId == null ? List.of() : List.of(assigneeId))
                : List.copyOf(assigneeIds);
        assigneeId = assigneeIds.isEmpty() ? null : assigneeIds.get(0);
    }
}
