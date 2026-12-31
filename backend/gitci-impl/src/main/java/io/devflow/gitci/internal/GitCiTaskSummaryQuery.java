package io.devflow.gitci.internal;

import io.devflow.gitci.api.TaskGitCiSummary;
import io.devflow.gitci.api.TaskGitCommitSummary;
import io.devflow.gitci.api.TaskGitPrSummary;
import io.devflow.gitci.api.TaskGitSummary;
import io.devflow.gitci.api.TaskGitSummaryBatchResponse;
import io.devflow.gitci.internal.GitCiSummaryAggregator.CiCandidateRow;
import java.sql.DatabaseMetaData;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Pure, workspace-and-task-scoped read-only query helper for Git &amp; CI task summaries.
 *
 * <p>Decoupled from HTTP request state: never reads {@code SecurityContextHolder}, never checks
 * HTTP auth or workspace membership events, and never consumes {@link GitCiReadRateLimiter}.
 * Shared by both {@link GitCiReadService#getTaskSummaries(UUID, List)} and
 * {@link GitCiService#findTaskGitSummaries(UUID, List)}.
 */
@Component
class GitCiTaskSummaryQuery {

    static final int MAX_BATCH_TASK_IDS = 50;
    static final String POSTGRES_STATEMENT_TIMEOUT_SQL = "SET LOCAL statement_timeout = '3s'";

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;
    private volatile Boolean postgres;

    GitCiTaskSummaryQuery(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbc);
    }

    @Transactional(readOnly = true, timeout = 3)
    public TaskGitSummaryBatchResponse queryTaskSummaries(UUID workspaceId, List<UUID> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return new TaskGitSummaryBatchResponse(workspaceId, List.of());
        }
        if (taskIds.size() > MAX_BATCH_TASK_IDS) {
            throw new IllegalArgumentException(
                    "At most " + MAX_BATCH_TASK_IDS + " taskIds are allowed per batch.");
        }
        if (workspaceId == null) {
            return new TaskGitSummaryBatchResponse(null, List.of());
        }

        LinkedHashSet<UUID> uniqueTaskIds = new LinkedHashSet<>(taskIds.size());
        for (UUID taskId : taskIds) {
            if (taskId != null) {
                uniqueTaskIds.add(taskId);
            }
        }
        if (uniqueTaskIds.isEmpty()) {
            return new TaskGitSummaryBatchResponse(workspaceId, List.of());
        }
        List<UUID> normalizedTaskIds = List.copyOf(uniqueTaskIds);

        applyStatementTimeoutIfPostgres();

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("workspaceId", workspaceId)
                .addValue("taskIds", normalizedTaskIds);

        // Query 1: commit counts and latest commit per task (authoritative V16 links)
        Map<UUID, CommitAggregate> commitsByTask = new HashMap<>();
        namedJdbc.query("""
                WITH ranked AS (
                    SELECT l.task_id, c.sha, c.message, c.committed_at, r.name AS repo_name, r.repository_url,
                           COUNT(*) OVER (PARTITION BY l.task_id) AS commit_count,
                           ROW_NUMBER() OVER (
                               PARTITION BY l.task_id
                               ORDER BY c.committed_at DESC, c.created_at DESC, c.id DESC
                           ) AS rn
                    FROM git_commit_task_links l
                    JOIN git_commits c ON c.id = l.commit_id
                    JOIN repositories r ON r.id = c.repository_id
                    WHERE r.workspace_id = :workspaceId AND l.task_id IN (:taskIds)
                )
                SELECT task_id, commit_count, sha, message, committed_at, repo_name, repository_url
                FROM ranked
                WHERE rn = 1
                """, params, rs -> {
            UUID taskId = rs.getObject("task_id", UUID.class);
            String sha = rs.getString("sha");
            String repoUrl = rs.getString("repository_url");
            TaskGitCommitSummary latest = new TaskGitCommitSummary(
                    sha,
                    GitHubUrlBuilder.shortSha(sha),
                    GitHubUrlBuilder.messagePreview(rs.getString("message")),
                    GitHubUrlBuilder.commitUrl(repoUrl, sha),
                    instant(rs.getTimestamp("committed_at")),
                    GitHubUrlBuilder.sanitizeInlineText(rs.getString("repo_name"), 255));
            commitsByTask.put(taskId, new CommitAggregate(rs.getInt("commit_count"), latest));
        });

        // Query 2: PR counts and deterministic primary PR (OPEN > MERGED > CLOSED)
        Map<UUID, PrAggregate> prsByTask = new HashMap<>();
        namedJdbc.query("""
                WITH ranked AS (
                    SELECT pl.task_id, pr.pr_number, pr.title, pr.status, pr.source_branch,
                           COALESCE(pr.provider_updated_at, pr.updated_at) AS effective_updated_at,
                           r.name AS repo_name, r.repository_url,
                           COUNT(*) OVER (PARTITION BY pl.task_id) AS pr_count,
                           COUNT(*) FILTER (WHERE pr.status = 'OPEN') OVER (PARTITION BY pl.task_id) AS open_pr_count,
                           ROW_NUMBER() OVER (
                               PARTITION BY pl.task_id
                               ORDER BY CASE pr.status
                                            WHEN 'OPEN' THEN 1
                                            WHEN 'MERGED' THEN 2
                                            WHEN 'CLOSED' THEN 3
                                            ELSE 4
                                        END ASC,
                                        COALESCE(pr.provider_updated_at, pr.updated_at) DESC,
                                        pr.pr_number DESC,
                                        pr.id DESC
                           ) AS rn
                    FROM git_pull_request_task_links pl
                    JOIN pull_requests pr ON pr.id = pl.pull_request_id
                    JOIN repositories r ON r.id = pr.repository_id
                    WHERE r.workspace_id = :workspaceId AND pl.task_id IN (:taskIds)
                )
                SELECT task_id, pr_count, open_pr_count, pr_number, title, status,
                       source_branch, effective_updated_at, repo_name, repository_url
                FROM ranked
                WHERE rn = 1
                """, params, rs -> {
            UUID taskId = rs.getObject("task_id", UUID.class);
            int prNumber = rs.getInt("pr_number");
            TaskGitPrSummary primary = new TaskGitPrSummary(
                    prNumber,
                    GitHubUrlBuilder.sanitizeInlineText(rs.getString("title"), 255),
                    rs.getString("status"),
                    GitHubUrlBuilder.pullRequestUrl(rs.getString("repository_url"), prNumber),
                    GitHubUrlBuilder.sanitizeInlineText(rs.getString("source_branch"), 255),
                    instant(rs.getTimestamp("effective_updated_at")),
                    GitHubUrlBuilder.sanitizeInlineText(rs.getString("repo_name"), 255));
            prsByTask.put(taskId, new PrAggregate(rs.getInt("pr_count"), rs.getInt("open_pr_count"), primary));
        });

        // Query 3: latest-attempt CI runs joined strictly by (repository_id, commit_sha)
        Map<UUID, List<CiCandidateRow>> ciByTask = queryCiCandidates(workspaceId, normalizedTaskIds);

        List<TaskGitSummary> assembled = new ArrayList<>();
        for (UUID taskId : normalizedTaskIds) {
            CommitAggregate commitAgg = commitsByTask.get(taskId);
            PrAggregate prAgg = prsByTask.get(taskId);
            TaskGitCiSummary ci = GitCiSummaryAggregator.aggregateCi(ciByTask.get(taskId));
            TaskGitSummary summary = GitCiSummaryAggregator.combine(
                    taskId,
                    commitAgg != null ? commitAgg.count() : 0,
                    commitAgg != null ? commitAgg.latest() : null,
                    prAgg != null ? prAgg.count() : 0,
                    prAgg != null ? prAgg.openCount() : 0,
                    prAgg != null ? prAgg.primary() : null,
                    ci);
            if (summary != null) {
                assembled.add(summary);
            }
        }
        return new TaskGitSummaryBatchResponse(workspaceId, assembled);
    }

    Map<UUID, List<CiCandidateRow>> queryCiCandidates(UUID workspaceId, List<UUID> taskIds) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("workspaceId", workspaceId)
                .addValue("taskIds", taskIds);

        Map<UUID, List<CiCandidateRow>> result = new HashMap<>();
        namedJdbc.query("""
                WITH linked_shas AS (
                    SELECT task_id, repository_id, sha,
                           MAX(sha_time) AS sha_time,
                           MAX(sha_created_at) AS sha_created_at,
                           MAX(repo_name) AS repo_name,
                           MAX(repository_url) AS repository_url
                    FROM (
                        SELECT l.task_id, c.repository_id, c.sha,
                               c.committed_at AS sha_time, c.created_at AS sha_created_at,
                               r.name AS repo_name, r.repository_url
                        FROM git_commit_task_links l
                        JOIN git_commits c ON c.id = l.commit_id
                        JOIN repositories r ON r.id = c.repository_id
                        WHERE r.workspace_id = :workspaceId AND l.task_id IN (:taskIds)
                        UNION ALL
                        SELECT pl.task_id, pr.repository_id, pr.head_sha AS sha,
                               COALESCE(pc.committed_at, pr.head_sha_updated_at, pr.created_at) AS sha_time,
                               COALESCE(pc.created_at, pr.created_at) AS sha_created_at,
                               r.name AS repo_name, r.repository_url
                        FROM git_pull_request_task_links pl
                        JOIN pull_requests pr ON pr.id = pl.pull_request_id
                        JOIN repositories r ON r.id = pr.repository_id
                        LEFT JOIN git_commits pc
                          ON pc.repository_id = pr.repository_id AND pc.sha = pr.head_sha
                        WHERE r.workspace_id = :workspaceId AND pl.task_id IN (:taskIds)
                          AND pr.head_sha IS NOT NULL
                    ) raw_shas
                    GROUP BY task_id, repository_id, sha
                ),
                ranked_shas AS (
                    SELECT task_id, repository_id, sha, sha_time, sha_created_at, repo_name, repository_url,
                           (ROW_NUMBER() OVER (
                               PARTITION BY task_id, repository_id
                               ORDER BY sha_time DESC, sha_created_at DESC, sha DESC
                           ) > 1) AS stale_for_latest_commit
                    FROM linked_shas
                ),
                matched_pipelines AS (
                    SELECT rs.task_id, rs.repository_id, rs.sha, rs.sha_time, rs.sha_created_at,
                           rs.stale_for_latest_commit, rs.repo_name, rs.repository_url,
                           p.pipeline_id, p.run_attempt, p.status, p.provider_conclusion,
                           CASE WHEN p.status = 'FAILED' AND p.provider_status = 'completed'
                                AND p.provider_conclusion = 'failure'
                                AND EXISTS (SELECT 1 FROM ci_failed_task_links l
                                            WHERE l.pipeline_id = p.id AND l.task_id = rs.task_id)
                                THEN p.id END AS linked_failed_pipeline_id,
                           CASE WHEN f.cluster_id IS NOT NULL OR j.status IN ('PENDING', 'PROCESSING')
                                OR (j.status IS NULL AND (f.normalized_hash IS NOT NULL
                                    OR (f.log_status = 'READY' AND f.log_expires_at > CURRENT_TIMESTAMP
                                        AND f.raw_log_snippet IS NOT NULL)))
                                THEN f.id END AS failure_id,
                           p.started_at, p.finished_at, p.provider_updated_at, p.created_at AS pipeline_created_at,
                           ROW_NUMBER() OVER (
                               PARTITION BY rs.task_id, p.repository_id, p.pipeline_id
                               ORDER BY p.run_attempt DESC
                           ) AS attempt_rn
                    FROM ranked_shas rs
                    JOIN ci_pipelines p
                      ON p.repository_id = rs.repository_id AND p.commit_sha = rs.sha
                    LEFT JOIN ci_failures f ON f.pipeline_id = p.id AND f.failure_key = 'workflow-run'
                    LEFT JOIN ci_failure_cluster_jobs j ON j.failure_id = f.id
                )
                SELECT task_id, repository_id, sha, sha_time, sha_created_at,
                       stale_for_latest_commit, repo_name, repository_url,
                       pipeline_id, run_attempt, status, provider_conclusion,
                       started_at, finished_at, provider_updated_at, pipeline_created_at, failure_id,
                       linked_failed_pipeline_id
                FROM matched_pipelines
                WHERE attempt_rn = 1
                """, params, rs -> {
            UUID taskId = rs.getObject("task_id", UUID.class);
            CiCandidateRow row = new CiCandidateRow(
                    taskId,
                    rs.getObject("repository_id", UUID.class),
                    rs.getString("sha"),
                    instant(rs.getTimestamp("sha_time")),
                    instant(rs.getTimestamp("sha_created_at")),
                    rs.getBoolean("stale_for_latest_commit"),
                    rs.getString("repo_name"),
                    rs.getString("repository_url"),
                    rs.getString("pipeline_id"),
                    rs.getInt("run_attempt"),
                    rs.getString("status"),
                    rs.getString("provider_conclusion"),
                    instant(rs.getTimestamp("started_at")),
                    instant(rs.getTimestamp("finished_at")),
                    instant(rs.getTimestamp("provider_updated_at")),
                    instant(rs.getTimestamp("pipeline_created_at")),
                    rs.getObject("failure_id", UUID.class),
                    rs.getObject("linked_failed_pipeline_id", UUID.class));
            result.computeIfAbsent(taskId, ignored -> new ArrayList<>()).add(row);
        });
        return result;
    }

    void applyStatementTimeoutIfPostgres() {
        if (isPostgreSql()) {
            jdbc.execute(POSTGRES_STATEMENT_TIMEOUT_SQL);
        }
    }

    private boolean isPostgreSql() {
        Boolean cached = postgres;
        if (cached != null) {
            return cached;
        }
        String productName = jdbc.execute((ConnectionCallback<String>) connection -> {
            DatabaseMetaData metaData = connection.getMetaData();
            return metaData == null ? null : metaData.getDatabaseProductName();
        });
        boolean detected = productName != null
                && productName.toLowerCase(Locale.ROOT).contains("postgresql");
        postgres = detected;
        return detected;
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    private record CommitAggregate(int count, TaskGitCommitSummary latest) {
    }

    private record PrAggregate(int count, int openCount, TaskGitPrSummary primary) {
    }
}
