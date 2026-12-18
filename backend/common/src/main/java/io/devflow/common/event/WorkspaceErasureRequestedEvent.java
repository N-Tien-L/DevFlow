package io.devflow.common.event;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Synchronous transactional erasure request published by Auth during {@code DELETE /api/v1/workspaces/{id}} (T-064).
 *
 * <p>Each required participant ({@link Participant#BOARD}, {@link Participant#GITCI}, {@link Participant#AI},
 * {@link Participant#NOTIFICATION}) runs synchronously on the deleting transaction thread
 * ({@code @EventListener @Transactional(propagation = Propagation.MANDATORY)}) and calls
 * {@link #acknowledge(Participant)} exactly once after deleting its workspace-scoped rows and enqueuing any durable
 * outbox work. Missing or duplicate acknowledgements fail closed and roll back the entire deletion.
 */
public final class WorkspaceErasureRequestedEvent implements DevFlowEvent {

    public enum Participant {
        BOARD,
        GITCI,
        AI,
        NOTIFICATION
    }

    private final UUID workspaceId;
    private final Instant occurredAt;
    private final EnumSet<Participant> acknowledged = EnumSet.noneOf(Participant.class);
    private final EnumSet<Participant> duplicated = EnumSet.noneOf(Participant.class);

    public WorkspaceErasureRequestedEvent(UUID workspaceId, Instant occurredAt) {
        this.workspaceId = Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        this.occurredAt = Objects.requireNonNull(occurredAt, "occurredAt must not be null");
    }

    public UUID workspaceId() {
        return workspaceId;
    }

    /** Called by each required module's synchronous listener after completing its transactional cleanup. */
    public synchronized void acknowledge(Participant participant) {
        Objects.requireNonNull(participant, "participant must not be null");
        if (!acknowledged.add(participant)) {
            duplicated.add(participant);
        }
    }

    public synchronized Set<Participant> acknowledgedParticipants() {
        return Set.copyOf(acknowledged);
    }

    public synchronized Set<Participant> missingParticipants() {
        EnumSet<Participant> missing = EnumSet.allOf(Participant.class);
        missing.removeAll(acknowledged);
        return Set.copyOf(missing);
    }

    public synchronized Set<Participant> duplicatedParticipants() {
        return Set.copyOf(duplicated);
    }

    public synchronized boolean isComplete() {
        return duplicated.isEmpty() && acknowledged.size() == Participant.values().length;
    }

    @Override
    public String eventType() {
        return EventTypes.WORKSPACE_ERASURE_REQUESTED;
    }

    @Override
    public Instant occurredAt() {
        return occurredAt;
    }
}
