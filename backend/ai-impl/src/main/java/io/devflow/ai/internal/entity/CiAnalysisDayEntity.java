package io.devflow.ai.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.LocalDate;
import java.util.UUID;

/** Schema of {@code ai_ci_analysis_days}, written with SQL. */
@Entity
@Table(name = "ai_ci_analysis_days")
@IdClass(CiAnalysisDayEntity.Key.class)
public class CiAnalysisDayEntity {
    @Id
    @Column(name = "workspace_id")
    private UUID workspaceId;
    @Id
    @Column(name = "`day`")  // Quoted for H2, where the word is reserved.
    private LocalDate day;
    @Column(name = "used", nullable = false)
    private int used;

    protected CiAnalysisDayEntity() {
    }

    public record Key(UUID workspaceId, LocalDate day) implements Serializable {}
}
