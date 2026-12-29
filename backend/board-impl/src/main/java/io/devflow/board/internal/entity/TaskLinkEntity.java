package io.devflow.board.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.UUID;

/**
 * Directed same-board blocking edge ({@code blockerTaskId -> blockedTaskId}) stored in {@code task_links}.
 * {@code createdBy} is a soft reference owned by Auth.
 */
@Entity
@Table(
        name = "task_links",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_task_links_edge",
                columnNames = {"blocker_task_id", "blocked_task_id"}))
public class TaskLinkEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "board_id", nullable = false, updatable = false)
    private UUID boardId;

    @Column(name = "blocker_task_id", nullable = false, updatable = false)
    private UUID blockerTaskId;

    @Column(name = "blocked_task_id", nullable = false, updatable = false)
    private UUID blockedTaskId;

    @Column(name = "created_by")
    private UUID createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    @org.hibernate.annotations.ColumnDefault("CURRENT_TIMESTAMP")
    private Instant createdAt;

    protected TaskLinkEntity() {
        // Required by JPA.
    }

    public TaskLinkEntity(UUID boardId, UUID blockerTaskId, UUID blockedTaskId, UUID createdBy, Instant createdAt) {
        if (boardId == null || blockerTaskId == null || blockedTaskId == null || createdAt == null) {
            throw new IllegalArgumentException("boardId, blockerTaskId, blockedTaskId, and createdAt are required");
        }
        if (blockerTaskId.equals(blockedTaskId)) {
            throw new IllegalArgumentException("blockerTaskId and blockedTaskId must differ");
        }
        this.boardId = boardId;
        this.blockerTaskId = blockerTaskId;
        this.blockedTaskId = blockedTaskId;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getBoardId() {
        return boardId;
    }

    public UUID getBlockerTaskId() {
        return blockerTaskId;
    }

    public UUID getBlockedTaskId() {
        return blockedTaskId;
    }

    public UUID getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
