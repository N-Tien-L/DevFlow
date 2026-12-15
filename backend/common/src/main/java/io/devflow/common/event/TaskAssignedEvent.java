package io.devflow.common.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Committed task.assigned signal. Carries identifiers only. */
public record TaskAssignedEvent(
        UUID eventId, UUID workspaceId, UUID boardId, UUID taskId, UUID assigneeId, UUID actorId, UUID correlationId,
        Instant occurredAt) implements DevFlowEvent {
    public TaskAssignedEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(workspaceId, "workspaceId");
        Objects.requireNonNull(boardId, "boardId");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(assigneeId, "assigneeId");
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }

    @Override
    public String eventType() {
        return EventTypes.TASK_ASSIGNED;
    }
}
