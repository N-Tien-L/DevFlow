package io.devflow.board.api;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/**
 * Reorders one backlog task relative to adjacent neighbors so the resulting backlog order is
 * {@code previousTaskId -> taskId -> nextTaskId}.
 */
public record ReorderBacklogTaskRequest(
        @NotNull(message = "taskId is required") UUID taskId,
        UUID previousTaskId,
        UUID nextTaskId) {
}
