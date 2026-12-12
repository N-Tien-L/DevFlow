package io.devflow.board.internal.entity;

import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Assignment of one board label to one task; the composite key keeps it idempotent. */
@Entity
@Table(name = "task_tag_mappings")
public class TaskLabelMappingEntity {

    @EmbeddedId
    private TaskLabelMappingId id;

    protected TaskLabelMappingEntity() {
        // Required by JPA.
    }

    public TaskLabelMappingEntity(TaskLabelMappingId id) {
        this.id = id;
    }

    public TaskLabelMappingId getId() {
        return id;
    }
}