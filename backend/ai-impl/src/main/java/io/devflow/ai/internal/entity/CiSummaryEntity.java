package io.devflow.ai.internal.entity;

import io.devflow.common.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;

/**
 * Persisted summary of a CI pipeline failure (T-031). Ensures idempotency so the same pipeline
 * run is never summarized more than once, and provides instant lookup for Board and MCP queries.
 */
@Entity
@Table(name = "ai_ci_summaries")
public class CiSummaryEntity extends BaseEntity {

    @Column(name = "pipeline_id", nullable = false, unique = true)
    private String pipelineId;

    @Column(name = "repo")
    private String repo;

    @Column(name = "commit_sha", length = 64)
    private String commitSha;

    @Column(name = "summary_markdown", nullable = false, columnDefinition = "TEXT")
    private String summaryMarkdown;

    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, length = 20)
    private CiSummarySource source;

    /** Workspace the failure was detected in (T-035); {@code null} for summaries recorded before it. */
    @Column(name = "workspace_id")
    private UUID workspaceId;

    /** The CI provider's run id (e.g. GitHub Actions run id), which agents know; {@code null} for legacy rows. */
    @Column(name = "provider_run_id")
    private String providerRunId;

    /** Attempt number of that run; {@code null} when unknown. */
    @Column(name = "run_attempt")
    private Integer runAttempt;

    protected CiSummaryEntity() {
        // Required by JPA
    }

    public CiSummaryEntity(String pipelineId, String repo, String commitSha, String summaryMarkdown,
            CiSummarySource source) {
        this(pipelineId, null, repo, commitSha, summaryMarkdown, source);
    }

    public CiSummaryEntity(String pipelineId, UUID workspaceId, String repo, String commitSha,
            String summaryMarkdown, CiSummarySource source) {
        this(pipelineId, workspaceId, null, null, repo, commitSha, summaryMarkdown, source);
    }

    public CiSummaryEntity(String pipelineId, UUID workspaceId, String providerRunId, Integer runAttempt,
            String repo, String commitSha, String summaryMarkdown, CiSummarySource source) {
        this.workspaceId = workspaceId;
        this.providerRunId = providerRunId;
        this.runAttempt = runAttempt;
        this.pipelineId = Objects.requireNonNull(pipelineId, "pipelineId");
        this.repo = repo;
        this.commitSha = commitSha;
        this.summaryMarkdown = Objects.requireNonNull(summaryMarkdown, "summaryMarkdown");
        this.source = Objects.requireNonNull(source, "source");
    }

    public String getPipelineId() {
        return pipelineId;
    }

    public String getRepo() {
        return repo;
    }

    public String getCommitSha() {
        return commitSha;
    }

    public String getSummaryMarkdown() {
        return summaryMarkdown;
    }

    public CiSummarySource getSource() {
        return source;
    }

    public UUID getWorkspaceId() {
        return workspaceId;
    }

    public String getProviderRunId() {
        return providerRunId;
    }

    public Integer getRunAttempt() {
        return runAttempt;
    }

    /**
     * Upgrades a persisted {@link CiSummarySource#FALLBACK} summary in place to {@link CiSummarySource#LLM}
     * when a subsequent retry succeeds (T-080), refreshing provenance metadata so a stale or mismatched
     * fallback row cannot mis-scope lookups. Existing {@code LLM} summaries are immutable.
     */
    public void upgradeToLlm(
            UUID workspaceId,
            String providerRunId,
            Integer runAttempt,
            String repo,
            String commitSha,
            String newSummaryMarkdown) {
        if (this.source == CiSummarySource.LLM) {
            throw new IllegalStateException("Cannot overwrite an existing LLM CI summary");
        }
        Objects.requireNonNull(newSummaryMarkdown, "newSummaryMarkdown");
        if (newSummaryMarkdown.isBlank()) {
            throw new IllegalArgumentException("newSummaryMarkdown must not be blank");
        }
        this.workspaceId = workspaceId;
        this.providerRunId = providerRunId;
        this.runAttempt = runAttempt;
        this.repo = repo;
        this.commitSha = commitSha;
        this.summaryMarkdown = newSummaryMarkdown;
        this.source = CiSummarySource.LLM;
    }
}
