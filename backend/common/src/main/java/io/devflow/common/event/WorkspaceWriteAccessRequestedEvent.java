package io.devflow.common.event;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Synchronous Pattern C request/decision contract fencing workspace-scoped writes against concurrent workspace
 * erasure (T-064).
 *
 * <p>The publisher and the Auth listener run synchronously on the same transaction thread. Auth acquires a shared
 * {@code WorkspaceLifecycleLock (0x7064)} transaction advisory lock (Level 2 in the global lock order), checks
 * workspace existence without locking the {@code workspaces} row, and records exactly one {@link Decision}.
 * An unresolved ({@link Decision#PENDING}) or multiply resolved ({@link Decision#AMBIGUOUS}) event MUST fail closed.
 */
public final class WorkspaceWriteAccessRequestedEvent implements DevFlowEvent {

    public enum Decision {
        PENDING,
        GRANTED,
        DENIED,
        AMBIGUOUS
    }

    private final UUID workspaceId;
    private final Instant occurredAt;
    private Decision decision = Decision.PENDING;
    private int responseCount;

    public WorkspaceWriteAccessRequestedEvent(UUID workspaceId) {
        this(workspaceId, Instant.now());
    }

    public WorkspaceWriteAccessRequestedEvent(UUID workspaceId, Instant occurredAt) {
        this.workspaceId = Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        this.occurredAt = Objects.requireNonNull(occurredAt, "occurredAt must not be null");
    }

    public UUID workspaceId() {
        return workspaceId;
    }

    public synchronized Decision decision() {
        return decision;
    }

    public synchronized int responseCount() {
        return responseCount;
    }

    /** True only when Auth recorded a single unambiguous {@link Decision#GRANTED} response. */
    public synchronized boolean isGranted() {
        return responseCount == 1 && decision == Decision.GRANTED;
    }

    /** Called by Auth's synchronous listener after taking shared {@code 0x7064} and verifying existence. */
    public synchronized void recordDecision(boolean allowed) {
        responseCount++;
        if (responseCount == 1) {
            decision = allowed ? Decision.GRANTED : Decision.DENIED;
        } else {
            decision = Decision.AMBIGUOUS;
        }
    }

    @Override
    public String eventType() {
        return EventTypes.WORKSPACE_WRITE_ACCESS_REQUESTED;
    }

    @Override
    public Instant occurredAt() {
        return occurredAt;
    }
}
