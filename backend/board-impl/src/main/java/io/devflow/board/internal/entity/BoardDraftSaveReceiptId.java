package io.devflow.board.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

/** Composite primary key for {@link BoardDraftSaveReceiptEntity}: {@code (workspace_id, actor_id, idempotency_key)}. */
@Embeddable
public class BoardDraftSaveReceiptId implements Serializable {

    private static final long serialVersionUID = 1L;

    @Column(name = "workspace_id", nullable = false, updatable = false)
    private UUID workspaceId;

    @Column(name = "actor_id", nullable = false, updatable = false)
    private UUID actorId;

    @Column(name = "idempotency_key", nullable = false, updatable = false)
    private UUID idempotencyKey;

    protected BoardDraftSaveReceiptId() {
        // Required by JPA.
    }

    public BoardDraftSaveReceiptId(UUID workspaceId, UUID actorId, UUID idempotencyKey) {
        if (workspaceId == null || actorId == null || idempotencyKey == null) {
            throw new IllegalArgumentException("workspaceId, actorId, and idempotencyKey must not be null");
        }
        this.workspaceId = workspaceId;
        this.actorId = actorId;
        this.idempotencyKey = idempotencyKey;
    }

    public UUID getWorkspaceId() {
        return workspaceId;
    }

    public UUID getActorId() {
        return actorId;
    }

    public UUID getIdempotencyKey() {
        return idempotencyKey;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof BoardDraftSaveReceiptId that)) {
            return false;
        }
        return Objects.equals(workspaceId, that.workspaceId)
                && Objects.equals(actorId, that.actorId)
                && Objects.equals(idempotencyKey, that.idempotencyKey);
    }

    @Override
    public int hashCode() {
        return Objects.hash(workspaceId, actorId, idempotencyKey);
    }
}
