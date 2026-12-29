package io.devflow.board.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;

/**
 * Idempotency receipt row for recurring task slots (T-075). The database unique constraint
 * {@code uq_recurring_task_run (recurring_task_id, scheduled_for)} guarantees retries or concurrent
 * scheduler passes never instantiate duplicate tasks for the same scheduled slot.
 */
@Entity
@Table(
        name = "board_recurring_task_runs",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_recurring_task_run",
                columnNames = {"recurring_task_id", "scheduled_for"}
        )
)
public class BoardRecurringTaskRunEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "recurring_task_id", nullable = false, updatable = false)
    private UUID recurringTaskId;

    @Column(name = "scheduled_for", nullable = false, updatable = false)
    private Instant scheduledFor;

    @Column(name = "task_id")
    private UUID taskId;

    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected BoardRecurringTaskRunEntity() {
        // Required by JPA.
    }

    public BoardRecurringTaskRunEntity(UUID recurringTaskId, Instant scheduledFor) {
        this.recurringTaskId = Objects.requireNonNull(recurringTaskId, "recurringTaskId must not be null");
        this.scheduledFor = Objects.requireNonNull(scheduledFor, "scheduledFor must not be null");
        this.createdAt = Instant.now();
    }

    @PrePersist
    void ensureTimestamp() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getRecurringTaskId() {
        return recurringTaskId;
    }

    public Instant getScheduledFor() {
        return scheduledFor;
    }

    public UUID getTaskId() {
        return taskId;
    }

    public void setTaskId(UUID taskId) {
        this.taskId = taskId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
