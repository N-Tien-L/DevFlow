package io.devflow.ai.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Highest deadline-risk severity already published for a task, due date and assignee (T-037, design D4). Rows are written by
 * the conditional upsert in {@code DeadlineRiskFlagger}; this mapping exists for reads, cleanup and schema validation.
 */
@Entity
@Table(name = "ai_deadline_risk_flags")
@IdClass(DeadlineRiskFlagEntity.Key.class)
public class DeadlineRiskFlagEntity {

    @Id
    @Column(name = "task_id", nullable = false, updatable = false)
    private UUID taskId;

    @Id
    @Column(name = "due_date", nullable = false, updatable = false)
    private Instant dueDate;

    @Id
    @Column(name = "assignee_id", nullable = false, updatable = false)
    private UUID assigneeId;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(name = "severity", nullable = false, length = 10)
    private String severity;

    @Column(name = "severity_rank", nullable = false)
    private short severityRank;

    @Column(name = "flagged_at", nullable = false)
    private Instant flaggedAt;

    protected DeadlineRiskFlagEntity() {
        // Required by JPA.
    }

    public UUID getTaskId() {
        return taskId;
    }

    public Instant getDueDate() {
        return dueDate;
    }

    public UUID getAssigneeId() {
        return assigneeId;
    }

    public UUID getWorkspaceId() {
        return workspaceId;
    }

    public String getSeverity() {
        return severity;
    }

    public short getSeverityRank() {
        return severityRank;
    }

    public Instant getFlaggedAt() {
        return flaggedAt;
    }

    /** Composite primary key {@code (task_id, due_date, assignee_id)}. */
    public static class Key implements Serializable {

        private UUID taskId;
        private Instant dueDate;
        private UUID assigneeId;

        protected Key() {
            // Required by JPA.
        }

        public Key(UUID taskId, Instant dueDate, UUID assigneeId) {
            this.taskId = taskId;
            this.dueDate = dueDate;
            this.assigneeId = assigneeId;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Key key && Objects.equals(taskId, key.taskId)
                    && Objects.equals(dueDate, key.dueDate) && Objects.equals(assigneeId, key.assigneeId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(taskId, dueDate, assigneeId);
        }
    }
}
