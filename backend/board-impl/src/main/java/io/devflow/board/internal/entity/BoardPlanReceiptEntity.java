package io.devflow.board.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Remembers the tasks of one reviewed plan, so that sending it again creates nothing twice. */
@Entity
@Table(name = "board_plan_receipts")
public class BoardPlanReceiptEntity {

    @Embeddable
    public record Id(
            @Column(name = "board_id", nullable = false) UUID boardId,
            @Column(name = "actor_id", nullable = false) UUID actorId,
            @Column(name = "plan_id", nullable = false) UUID planId) implements Serializable {
    }

    @EmbeddedId
    private Id id;

    @Column(name = "fingerprint", nullable = false, length = 64)
    private String fingerprint;

    @Column(name = "task_ids", nullable = false)
    private UUID[] taskIds;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected BoardPlanReceiptEntity() {
        // Required by JPA.
    }

    public BoardPlanReceiptEntity(Id id, String fingerprint, List<UUID> taskIds, Instant createdAt) {
        this.id = id;
        this.fingerprint = fingerprint;
        this.taskIds = taskIds.toArray(UUID[]::new);
        this.createdAt = createdAt;
    }

    public String getFingerprint() {
        return fingerprint;
    }

    /** In the order of the plan. */
    public List<UUID> getTaskIds() {
        return List.of(taskIds);
    }
}
