package io.devflow.board.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

/** Composite primary key of a task-to-label assignment. */
@Embeddable
public class TaskLabelMappingId implements Serializable {

    @Column(name = "task_id", nullable = false)
    private UUID taskId;

    @Column(name = "tag_id", nullable = false)
    private UUID labelId;

    protected TaskLabelMappingId() {
        // Required by JPA.
    }

    public TaskLabelMappingId(UUID taskId, UUID labelId) {
        this.taskId = taskId;
        this.labelId = labelId;
    }

    public UUID getTaskId() {
        return taskId;
    }

    public UUID getLabelId() {
        return labelId;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof TaskLabelMappingId that)) return false;
        return Objects.equals(taskId, that.taskId) && Objects.equals(labelId, that.labelId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(taskId, labelId);
    }
}