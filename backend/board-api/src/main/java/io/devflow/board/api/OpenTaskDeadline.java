package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What a collected deadline alert needs about a task that is neither done nor archived.
 *
 * @param dueAt {@code null} without a due date
 */
public record OpenTaskDeadline(UUID taskId, UUID boardId, Instant dueAt, String taskKey, String title,
        List<UUID> assigneeIds, List<UUID> watcherIds) {

    public OpenTaskDeadline {
        assigneeIds = List.copyOf(assigneeIds);
        watcherIds = List.copyOf(watcherIds);
    }
}
