package io.devflow.ai.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;

/**
 * Schema of {@code ai_ci_analyses}. The rows are read and written with SQL by {@code CiAnalysisStore}, which both
 * runners use; this class lets Hibernate check the schema and build it where Flyway is off.
 */
@Entity
@Table(name = "ai_ci_analyses")
public class CiAnalysisEntity {
    @Id
    @Column(name = "pipeline_id")
    private UUID pipelineId;
    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;
    @Column(name = "failure_id")
    private UUID failureId;
    @Column(name = "group_id")
    private UUID groupId;
    @Column(name = "state", nullable = false, length = 16)
    private String state;
    @Column(name = "reason", length = 32)
    private String reason;
    @Column(name = "source_pipeline_id")
    private UUID sourcePipelineId;
    @Column(name = "content", columnDefinition = "text")
    private String content;
    @Column(name = "model")
    private String model;
    @Column(name = "last_attempt_failed", nullable = false)
    @ColumnDefault("FALSE")
    private boolean lastAttemptFailed;
    @Column(name = "attempts", nullable = false)
    @ColumnDefault("0")
    private int attempts;
    @Column(name = "due_at")
    private Instant dueAt;
    @Column(name = "lease_until")
    private Instant leaseUntil;
    @Column(name = "created_at", nullable = false)
    @ColumnDefault("CURRENT_TIMESTAMP")
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    @ColumnDefault("CURRENT_TIMESTAMP")
    private Instant updatedAt;

    protected CiAnalysisEntity() {
    }
}
