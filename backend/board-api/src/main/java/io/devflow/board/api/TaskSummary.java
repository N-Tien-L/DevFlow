package io.devflow.board.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Read-only view of a task/card exposed to other modules. Internal Board entities
 * (comments, activity history, list ordering, ...) never leave the module
 * (ARCHITECTURE.md Section 10).
 *
 * @param planning key, points, exact due time, completion time and sprint, or {@code null} when the source of this
 *                 summary does not carry them
 */
public record TaskSummary(
        UUID taskId,
        UUID projectId,
        String title,
        String status,
        UUID assigneeId,
        LocalDate dueDate,
        List<UUID> assigneeIds,
        TaskPriority priority,
        boolean blocked,
        TaskPlanning planning) {

    public TaskSummary(UUID taskId, UUID projectId, String title, String status, UUID assigneeId, LocalDate dueDate) {
        this(taskId, projectId, title, status, assigneeId, dueDate, null);
    }

    public TaskSummary(UUID taskId, UUID projectId, String title, String status, UUID assigneeId, LocalDate dueDate,
            List<UUID> assigneeIds) {
        this(taskId, projectId, title, status, assigneeId, dueDate, assigneeIds, null, false);
    }

    public TaskSummary(UUID taskId, UUID projectId, String title, String status, UUID assigneeId, LocalDate dueDate,
            List<UUID> assigneeIds, TaskPriority priority, boolean blocked) {
        this(taskId, projectId, title, status, assigneeId, dueDate, assigneeIds, priority, blocked, null);
    }

    public TaskSummary {
        assigneeIds = assigneeIds == null
                ? (assigneeId == null ? List.of() : List.of(assigneeId))
                : List.copyOf(assigneeIds);
        assigneeId = assigneeIds.isEmpty() ? null : assigneeIds.get(0);
    }
}
