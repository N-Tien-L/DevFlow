package io.devflow.board.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;

/** Append-only execution log entry for board automation rule evaluations (T-075). */
@Entity
@Table(name = "board_automation_executions")
public class BoardAutomationExecutionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "board_id", nullable = false, updatable = false)
    private UUID boardId;

    @Column(name = "rule_id")
    private UUID ruleId;

    @Column(name = "trigger_task_id")
    private UUID triggerTaskId;

    @Column(name = "depth", nullable = false)
    @ColumnDefault("0")
    private int depth = 0;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private AutomationExecutionStatus status;

    @Column(name = "reason", length = 255)
    private String reason;

    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "executed_at", nullable = false, updatable = false)
    private Instant executedAt;

    protected BoardAutomationExecutionEntity() {
        // Required by JPA.
    }

    public BoardAutomationExecutionEntity(
            UUID boardId,
            UUID ruleId,
            UUID triggerTaskId,
            int depth,
            AutomationExecutionStatus status,
            String reason,
            Instant executedAt) {
        this.boardId = Objects.requireNonNull(boardId, "boardId must not be null");
        this.ruleId = ruleId;
        this.triggerTaskId = triggerTaskId;
        this.depth = Math.max(0, depth);
        this.status = Objects.requireNonNull(status, "status must not be null");
        this.reason = reason;
        this.executedAt = executedAt == null ? Instant.now() : executedAt;
    }

    @PrePersist
    void ensureTimestamp() {
        if (executedAt == null) {
            executedAt = Instant.now();
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getBoardId() {
        return boardId;
    }

    public UUID getRuleId() {
        return ruleId;
    }

    public UUID getTriggerTaskId() {
        return triggerTaskId;
    }

    public int getDepth() {
        return depth;
    }

    public AutomationExecutionStatus getStatus() {
        return status;
    }

    public String getReason() {
        return reason;
    }

    public Instant getExecutedAt() {
        return executedAt;
    }
}
