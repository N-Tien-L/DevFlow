package io.devflow.board.internal.entity;

import io.devflow.common.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;

/** Board-owned ordered checklist item belonging to a task; {@code createdBy} is a soft reference to Auth. */
@Entity
@Table(name = "task_checklist_items")
public class TaskChecklistItemEntity extends BaseEntity {

    @Column(name = "task_id", nullable = false, updatable = false)
    private UUID taskId;

    @Column(name = "title", nullable = false, length = 255)
    private String title;

    @Column(name = "is_completed", nullable = false)
    @ColumnDefault("false")
    private boolean completed;

    @Column(name = "position", nullable = false)
    private int position;

    @Column(name = "created_by")
    private UUID createdBy;

    protected TaskChecklistItemEntity() {
        // Required by JPA.
    }

    public TaskChecklistItemEntity(UUID taskId, String title, int position, UUID createdBy) {
        if (taskId == null) {
            throw new IllegalArgumentException("taskId must not be null");
        }
        this.taskId = taskId;
        this.title = title;
        this.position = position;
        this.createdBy = createdBy;
        this.completed = false;
    }

    public UUID getTaskId() {
        return taskId;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public boolean isCompleted() {
        return completed;
    }

    public void setCompleted(boolean completed) {
        this.completed = completed;
    }

    public int getPosition() {
        return position;
    }

    public void setPosition(int position) {
        this.position = position;
    }

    public UUID getCreatedBy() {
        return createdBy;
    }

    public void setCreatedBy(UUID createdBy) {
        this.createdBy = createdBy;
    }
}
