package io.devflow.common.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Board resolves the task's workspace synchronously before GitCI reads an association. */
public final class TaskWorkspaceCheckRequestedEvent implements DevFlowEvent {

    public enum Decision { PENDING, MATCH, NOT_FOUND, AMBIGUOUS }

    private final UUID correlationId;
    private final UUID workspaceId;
    private final UUID taskId;
    private final Instant occurredAt = Instant.now();
    private int responseCount;
    private Decision decision = Decision.PENDING;

    public TaskWorkspaceCheckRequestedEvent(UUID correlationId, UUID workspaceId, UUID taskId) {
        this.correlationId = Objects.requireNonNull(correlationId);
        this.workspaceId = Objects.requireNonNull(workspaceId);
        this.taskId = Objects.requireNonNull(taskId);
    }

    public UUID correlationId() { return correlationId; }
    public UUID workspaceId() { return workspaceId; }
    public UUID taskId() { return taskId; }
    public synchronized int responseCount() { return responseCount; }
    public synchronized Decision decision() { return decision; }

    public synchronized void recordDecision(boolean matches) {
        responseCount++;
        decision = responseCount == 1
                ? (matches ? Decision.MATCH : Decision.NOT_FOUND)
                : Decision.AMBIGUOUS;
    }

    @Override
    public String eventType() { return EventTypes.TASK_WORKSPACE_CHECK_REQUESTED; }

    @Override
    public Instant occurredAt() { return occurredAt; }
}
