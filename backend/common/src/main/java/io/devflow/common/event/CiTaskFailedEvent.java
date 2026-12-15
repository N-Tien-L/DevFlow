package io.devflow.common.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Committed ci.task_failed signal. Carries identifiers only. */
public record CiTaskFailedEvent(
        UUID eventId, UUID workspaceId, UUID repositoryId, UUID pipelineId, UUID taskId, UUID correlationId,
        Instant occurredAt) implements DevFlowEvent {
    public CiTaskFailedEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(workspaceId, "workspaceId");
        Objects.requireNonNull(repositoryId, "repositoryId");
        Objects.requireNonNull(pipelineId, "pipelineId");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }

    /** Stable across webhook retries and legacy summaries for the same internal attempt. */
    public static UUID idFor(UUID pipelineId, UUID taskId) {
        Objects.requireNonNull(pipelineId, "pipelineId");
        Objects.requireNonNull(taskId, "taskId");
        return UUID.nameUUIDFromBytes(("ci.task_failed:" + pipelineId + ":" + taskId)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Override
    public String eventType() {
        return EventTypes.CI_TASK_FAILED;
    }
}
