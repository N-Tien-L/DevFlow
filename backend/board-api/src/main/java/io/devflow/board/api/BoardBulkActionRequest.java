package io.devflow.board.api;

import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** Bounded request payload for executing a bulk mutation across 1..50 board tasks. */
public record BoardBulkActionRequest(
        @NotNull(message = "Bulk action type is required.") BoardBulkActionType action,
        @NotNull(message = "taskIds is required.") List<UUID> taskIds,
        UUID destinationColumnId,
        UUID assigneeId,
        TaskPriority priority,
        Boolean archived,
        List<UUID> assigneeIds) {

    public BoardBulkActionRequest(
            BoardBulkActionType action,
            List<UUID> taskIds,
            UUID destinationColumnId,
            UUID assigneeId,
            TaskPriority priority,
            Boolean archived) {
        this(action, taskIds, destinationColumnId, assigneeId, priority, archived, null);
    }

    public BoardBulkActionRequest {
        taskIds = taskIds == null ? null : Collections.unmodifiableList(new ArrayList<>(taskIds));
        assigneeIds = assigneeIds == null ? null : Collections.unmodifiableList(new ArrayList<>(assigneeIds));
    }
}
