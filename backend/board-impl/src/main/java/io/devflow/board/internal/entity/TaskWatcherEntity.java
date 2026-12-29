package io.devflow.board.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.ColumnDefault;

/** Board-owned task watcher subscription; composite key keeps subscriptions idempotent per (task, user). */
@Entity
@Table(name = "task_watchers")
public class TaskWatcherEntity {

    @EmbeddedId
    private TaskWatcherId id;

    @Column(name = "created_at", nullable = false, updatable = false)
    @ColumnDefault("CURRENT_TIMESTAMP")
    private Instant createdAt;

    protected TaskWatcherEntity() {
        // Required by JPA.
    }

    public TaskWatcherEntity(TaskWatcherId id, Instant createdAt) {
        if (id == null) {
            throw new IllegalArgumentException("id must not be null");
        }
        this.id = id;
        this.createdAt = createdAt == null ? Instant.now() : createdAt;
    }

    @PrePersist
    void ensureCreatedAt() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public TaskWatcherId getId() {
        return id;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
