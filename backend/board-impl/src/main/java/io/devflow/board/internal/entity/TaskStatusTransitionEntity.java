package io.devflow.board.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;

/**
 * Append-only durable status-category transition record used by Cycle Time, Lead Time, CFD,
 * and Burndown report SQL aggregations.
 */
@Entity
@Table(name = "task_status_transitions")
public class TaskStatusTransitionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "board_id", nullable = false, updatable = false)
    private UUID boardId;

    @Column(name = "task_id", nullable = false, updatable = false)
    private UUID taskId;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_category", length = 50, updatable = false)
    private StatusCategory fromCategory;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_category", nullable = false, length = 50, updatable = false)
    private StatusCategory toCategory;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    @ColumnDefault("CURRENT_TIMESTAMP")
    private Instant occurredAt;

    protected TaskStatusTransitionEntity() {
        // Required by JPA.
    }

    public TaskStatusTransitionEntity(
            UUID boardId,
            UUID taskId,
            StatusCategory fromCategory,
            StatusCategory toCategory,
            Instant occurredAt) {
        if (boardId == null || taskId == null || toCategory == null || occurredAt == null) {
            throw new IllegalArgumentException("boardId, taskId, toCategory, and occurredAt must not be null");
        }
        this.boardId = boardId;
        this.taskId = taskId;
        this.fromCategory = fromCategory;
        this.toCategory = toCategory;
        this.occurredAt = occurredAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getBoardId() {
        return boardId;
    }

    public UUID getTaskId() {
        return taskId;
    }

    public StatusCategory getFromCategory() {
        return fromCategory;
    }

    public StatusCategory getToCategory() {
        return toCategory;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }
}
