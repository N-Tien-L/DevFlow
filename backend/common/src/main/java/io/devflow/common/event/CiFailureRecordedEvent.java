package io.devflow.common.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Committed ci.failure_recorded signal. Carries identifiers only. */
public record CiFailureRecordedEvent(
        UUID eventId, UUID workspaceId, UUID repositoryId, UUID pipelineId, UUID failureId, UUID correlationId,
        Instant occurredAt) implements DevFlowEvent {
    public CiFailureRecordedEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(workspaceId, "workspaceId");
        Objects.requireNonNull(repositoryId, "repositoryId");
        Objects.requireNonNull(pipelineId, "pipelineId");
        Objects.requireNonNull(failureId, "failureId");
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }

    @Override
    public String eventType() {
        return EventTypes.CI_FAILURE_RECORDED;
    }
}
