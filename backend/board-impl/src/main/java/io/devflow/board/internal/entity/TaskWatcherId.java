package io.devflow.board.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

/** Composite primary key of a task watcher subscription. */
@Embeddable
public class TaskWatcherId implements Serializable {

    @Column(name = "task_id", nullable = false)
    private UUID taskId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    protected TaskWatcherId() {
        // Required by JPA.
    }

    public TaskWatcherId(UUID taskId, UUID userId) {
        if (taskId == null || userId == null) {
            throw new IllegalArgumentException("taskId and userId must not be null");
        }
        this.taskId = taskId;
        this.userId = userId;
    }

    public UUID getTaskId() {
        return taskId;
    }

    public UUID getUserId() {
        return userId;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof TaskWatcherId that)) {
            return false;
        }
        return Objects.equals(taskId, that.taskId) && Objects.equals(userId, that.userId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(taskId, userId);
    }
}
