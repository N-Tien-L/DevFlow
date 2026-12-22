package io.devflow.board.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.ColumnDefault;

/** Ordered assignment of a workspace member to a task; composite PK prevents duplicates. */
@Entity
@Table(name = "task_assignees")
public class TaskAssigneeEntity {

    @EmbeddedId
    private TaskAssigneeId id;

    @Column(name = "position", nullable = false)
    @ColumnDefault("0")
    private int position;

    @Column(name = "assigned_at", nullable = false, updatable = false)
    @ColumnDefault("CURRENT_TIMESTAMP")
    private Instant assignedAt;

    protected TaskAssigneeEntity() {
        // Required by JPA.
    }

    public TaskAssigneeEntity(TaskAssigneeId id, int position, Instant assignedAt) {
        if (id == null) {
            throw new IllegalArgumentException("id must not be null");
        }
        this.id = id;
        this.position = position;
        this.assignedAt = assignedAt == null ? Instant.now() : assignedAt;
    }

    @PrePersist
    void ensureAssignedAt() {
        if (assignedAt == null) {
            assignedAt = Instant.now();
        }
    }

    public TaskAssigneeId getId() {
        return id;
    }

    public int getPosition() {
        return position;
    }

    public void setPosition(int position) {
        this.position = position;
    }

    public Instant getAssignedAt() {
        return assignedAt;
    }
}
