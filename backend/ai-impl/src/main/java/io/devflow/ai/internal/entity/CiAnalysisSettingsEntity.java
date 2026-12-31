package io.devflow.ai.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;

/** Schema of {@code ai_ci_analysis_settings}, written with SQL. */
@Entity
@Table(name = "ai_ci_analysis_settings")
public class CiAnalysisSettingsEntity {
    @Id
    @Column(name = "workspace_id")
    private UUID workspaceId;
    @Column(name = "enabled", nullable = false)
    private boolean enabled;
    @Column(name = "daily_limit", nullable = false)
    private int dailyLimit;
    @Column(name = "language", nullable = false, length = 2)
    private String language;
    @Column(name = "updated_at", nullable = false)
    @ColumnDefault("CURRENT_TIMESTAMP")
    private Instant updatedAt;

    protected CiAnalysisSettingsEntity() {
    }
}
