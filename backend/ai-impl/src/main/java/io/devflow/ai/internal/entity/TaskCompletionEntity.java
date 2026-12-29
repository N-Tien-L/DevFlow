package io.devflow.ai.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A task currently in a DONE column, as observed from {@code task.status_changed} (T-037, design D3). The AI module
 * counts these rows per workspace to estimate its recent completion pace. Ids are raw Board/Auth ids, never foreign
 * keys.
 */
@Entity
@Table(name = "ai_task_completions")
public class TaskCompletionEntity {

    @Id
    @Column(name = "task_id", nullable = false, updatable = false)
    private UUID taskId;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(name = "completed_at", nullable = false)
    private Instant completedAt;

    protected TaskCompletionEntity() {
        // Required by JPA.
    }

    public TaskCompletionEntity(UUID taskId, UUID workspaceId, Instant completedAt) {
        this.taskId = Objects.requireNonNull(taskId, "taskId");
        this.workspaceId = Objects.requireNonNull(workspaceId, "workspaceId");
        this.completedAt = Objects.requireNonNull(completedAt, "completedAt");
    }

    public UUID getTaskId() {
        return taskId;
    }

    public UUID getWorkspaceId() {
        return workspaceId;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }
}
