package io.devflow.gitci.internal;

import io.devflow.common.event.WorkspaceMembershipCheckRequestedEvent;
import io.devflow.common.event.TaskWorkspaceCheckRequestedEvent;
import io.devflow.common.security.AuthenticatedActor;
import io.devflow.gitci.api.TaskGitActivityResponse;
import io.devflow.gitci.api.TaskGitCiRunItem;
import io.devflow.gitci.api.TaskGitCiSummary;
import io.devflow.gitci.api.TaskGitCommitSummary;
import io.devflow.gitci.api.TaskGitPrSummary;
import io.devflow.gitci.api.TaskGitSummary;
import io.devflow.gitci.api.TaskGitSummaryBatchResponse;
import io.devflow.gitci.internal.GitCiSummaryAggregator.CiCandidateRow;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Authenticated, workspace-scoped read service serving Git &amp; CI summaries and activity
 * strictly from GitCI-owned tables. Never queries Board/Auth/AI tables directly.
 */
@Service
class GitCiReadService {

    private static final Logger log = LoggerFactory.getLogger(GitCiReadService.class);

    private final NamedParameterJdbcTemplate namedJdbc;
    private final ApplicationEventPublisher events;
    private final GitCiReadRateLimiter rateLimiter;
    private final MeterRegistry metrics;
    private final TransactionTemplate readTx;
    private final GitCiTaskSummaryQuery taskSummaryQuery;

    GitCiReadService(
            JdbcTemplate jdbc,
            ApplicationEventPublisher events,
            GitCiReadRateLimiter rateLimiter,
            MeterRegistry metrics) {
        this(jdbc, events, rateLimiter, metrics, null, new GitCiTaskSummaryQuery(jdbc));
    }

    GitCiReadService(
            JdbcTemplate jdbc,
            ApplicationEventPublisher events,
            GitCiReadRateLimiter rateLimiter,
            MeterRegistry metrics,
            PlatformTransactionManager txManager) {
        this(jdbc, events, rateLimiter, metrics, txManager, new GitCiTaskSummaryQuery(jdbc));
    }

    @Autowired
    GitCiReadService(
            JdbcTemplate jdbc,
            ApplicationEventPublisher events,
            GitCiReadRateLimiter rateLimiter,
            MeterRegistry metrics,
            PlatformTransactionManager txManager,
            GitCiTaskSummaryQuery taskSummaryQuery) {
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbc);
        this.events = events;
        this.rateLimiter = rateLimiter;
        this.metrics = metrics;
        this.taskSummaryQuery = taskSummaryQuery;
        if (txManager != null) {
            TransactionTemplate template = new TransactionTemplate(txManager);
            template.setReadOnly(true);
            this.readTx = template;
        } else {
            this.readTx = null;
        }
    }

    <T> T inReadOnlyTx(Supplier<T> work) {
        if (readTx == null) {
            return work.get();
        }
        return readTx.execute(status -> work.get());
    }

    <T> T readForTask(String endpoint, UUID workspaceId, UUID taskId, Supplier<T> work) {
        long start = System.nanoTime();
        String previousMdcUser = MDC.get("userId");
        String outcome = "error";
        int status = 500;
        try {
            requireAuthorizedMember(workspaceId);
            requireTaskInWorkspace(workspaceId, taskId);
            T result = work.get();
            outcome = "success";
            status = 200;
            return result;
        } catch (GitCiReadException ex) {
            outcome = outcomeFor(ex);
            status = ex.status().value();
            throw ex;
        } catch (DataAccessException | TransactionException ex) {
            status = 503;
            log.warn("GitCI scoped read persistence failure; correlationId={} exceptionType={}",
                    correlationId(), ex.getClass().getSimpleName());
            throw GitCiReadException.unavailable();
        } finally {
            restoreMdcUser(previousMdcUser);
            recordMetrics(endpoint, outcome, status, start);
        }
    }

    private void requireTaskInWorkspace(UUID workspaceId, UUID taskId) {
        var request = new TaskWorkspaceCheckRequestedEvent(correlationId(), workspaceId, taskId);
        try {
            events.publishEvent(request);
        } catch (RuntimeException ex) {
            log.warn("Board task/workspace check failed; correlationId={}", request.correlationId());
            throw GitCiReadException.unavailable();
        }
        if (request.responseCount() != 1 || request.decision() == TaskWorkspaceCheckRequestedEvent.Decision.AMBIGUOUS
                || request.decision() == TaskWorkspaceCheckRequestedEvent.Decision.PENDING) {
            log.warn("Board task/workspace check returned an invalid decision; correlationId={}", request.correlationId());
            throw GitCiReadException.unavailable();
        }
        if (request.decision() != TaskWorkspaceCheckRequestedEvent.Decision.MATCH) {
            throw GitCiReadException.taskNotFound();
        }
    }

    TaskGitSummaryBatchResponse getTaskSummaries(UUID workspaceId, List<UUID> taskIds) {
        long start = System.nanoTime();
        String outcome = "error";
        int status = 500;
        String previousMdcUser = MDC.get("userId");
        try {
            // Authenticate, rate-limit, and verify membership BEFORE opening a read-only DB transaction.
            UUID actorId = requireAuthorizedMember(workspaceId);
            metrics.summary("devflow.gitci.read.batch.size").record(taskIds.size());

            TaskGitSummaryBatchResponse response = taskSummaryQuery.queryTaskSummaries(workspaceId, taskIds);

            outcome = "success";
            status = 200;
            log.debug("GitCI batch read actor={} batchSize={} matched={} durationMs={}",
                    actorId, taskIds.size(), response.items().size(),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            return response;
        } catch (GitCiReadException ex) {
            outcome = outcomeFor(ex);
            status = ex.status().value();
            throw ex;
        } catch (DataAccessException | TransactionException ex) {
            outcome = "error";
            status = 503;
            log.warn("GitCI batch read database error exceptionType={}", ex.getClass().getSimpleName());
            throw GitCiReadException.unavailable();
        } finally {
            restoreMdcUser(previousMdcUser);
            recordMetrics("task_summaries", outcome, status, start);
        }
    }

    TaskGitActivityResponse getTaskActivity(
            UUID workspaceId, UUID taskId, int commitsLimit, int prsLimit, int ciRunsLimit) {
        long start = System.nanoTime();
        String outcome = "error";
        int status = 500;
        String previousMdcUser = MDC.get("userId");
        try {
            // Authenticate, rate-limit, and verify membership BEFORE opening a read-only DB transaction.
            requireAuthorizedMember(workspaceId);

            TaskGitActivityResponse response = inReadOnlyTx(() -> {
                taskSummaryQuery.applyStatementTimeoutIfPostgres();

                MapSqlParameterSource baseParams = new MapSqlParameterSource()
                        .addValue("workspaceId", workspaceId)
                        .addValue("taskId", taskId);

                Integer totalCommitsObj = namedJdbc.queryForObject("""
                        SELECT COUNT(*)
                        FROM git_commit_task_links l
                        JOIN git_commits c ON c.id = l.commit_id
                        JOIN repositories r ON r.id = c.repository_id
                        WHERE r.workspace_id = :workspaceId AND l.task_id = :taskId
                        """, baseParams, Integer.class);
                int totalCommits = totalCommitsObj != null ? totalCommitsObj : 0;

                List<TaskGitCommitSummary> commits = totalCommits == 0 ? List.of() : namedJdbc.query("""
                        SELECT c.sha, c.message, c.committed_at, r.name AS repo_name, r.repository_url
                        FROM git_commit_task_links l
                        JOIN git_commits c ON c.id = l.commit_id
                        JOIN repositories r ON r.id = c.repository_id
                        WHERE r.workspace_id = :workspaceId AND l.task_id = :taskId
                        ORDER BY c.committed_at DESC, c.created_at DESC, c.id DESC
                        LIMIT :limit
                        """, new MapSqlParameterSource(baseParams.getValues()).addValue("limit", commitsLimit), (rs, n) -> {
                    String sha = rs.getString("sha");
                    return new TaskGitCommitSummary(
                            sha,
                            GitHubUrlBuilder.shortSha(sha),
                            GitHubUrlBuilder.messagePreview(rs.getString("message")),
                            GitHubUrlBuilder.commitUrl(rs.getString("repository_url"), sha),
                            instant(rs.getTimestamp("committed_at")),
                            GitHubUrlBuilder.sanitizeInlineText(rs.getString("repo_name"), 255));
                });

                int[] prTotals = namedJdbc.query("""
                        SELECT COUNT(*) AS total_prs,
                               COUNT(*) FILTER (WHERE pr.status = 'OPEN') AS open_prs
                        FROM git_pull_request_task_links pl
                        JOIN pull_requests pr ON pr.id = pl.pull_request_id
                        JOIN repositories r ON r.id = pr.repository_id
                        WHERE r.workspace_id = :workspaceId AND pl.task_id = :taskId
                        """, baseParams, rs -> rs.next()
                        ? new int[] {rs.getInt("total_prs"), rs.getInt("open_prs")}
                        : new int[] {0, 0});
                int totalPrs = prTotals != null ? prTotals[0] : 0;
                int openPrs = prTotals != null ? prTotals[1] : 0;

                List<TaskGitPrSummary> pullRequests = totalPrs == 0 ? List.of() : namedJdbc.query("""
                        SELECT pr.pr_number, pr.title, pr.status, pr.source_branch,
                               COALESCE(pr.provider_updated_at, pr.updated_at) AS effective_updated_at,
                               r.name AS repo_name, r.repository_url
                        FROM git_pull_request_task_links pl
                        JOIN pull_requests pr ON pr.id = pl.pull_request_id
                        JOIN repositories r ON r.id = pr.repository_id
                        WHERE r.workspace_id = :workspaceId AND pl.task_id = :taskId
                        ORDER BY CASE pr.status
                                     WHEN 'OPEN' THEN 1
                                     WHEN 'MERGED' THEN 2
                                     WHEN 'CLOSED' THEN 3
                                     ELSE 4
                                 END ASC,
                                 COALESCE(pr.provider_updated_at, pr.updated_at) DESC,
                                 pr.pr_number DESC,
                                 pr.id DESC
                        LIMIT :limit
                        """, new MapSqlParameterSource(baseParams.getValues()).addValue("limit", prsLimit), (rs, n) -> {
                    int prNumber = rs.getInt("pr_number");
                    return new TaskGitPrSummary(
                            prNumber,
                            GitHubUrlBuilder.sanitizeInlineText(rs.getString("title"), 255),
                            rs.getString("status"),
                            GitHubUrlBuilder.pullRequestUrl(rs.getString("repository_url"), prNumber),
                            GitHubUrlBuilder.sanitizeInlineText(rs.getString("source_branch"), 255),
                            instant(rs.getTimestamp("effective_updated_at")),
                            GitHubUrlBuilder.sanitizeInlineText(rs.getString("repo_name"), 255));
                });

                List<CiCandidateRow> ciCandidates =
                        taskSummaryQuery.queryCiCandidates(workspaceId, List.of(taskId)).getOrDefault(taskId, List.of());
                TaskGitCiSummary ciSummary = GitCiSummaryAggregator.aggregateCi(ciCandidates);
                int totalCiRuns = GitCiSummaryAggregator.countDistinctRuns(ciCandidates);
                List<TaskGitCiRunItem> ciRuns = GitCiSummaryAggregator.toActivityCiRuns(ciCandidates, ciRunsLimit);

                TaskGitSummary summary = GitCiSummaryAggregator.combine(
                        taskId,
                        totalCommits,
                        commits.isEmpty() ? null : commits.get(0),
                        totalPrs,
                        openPrs,
                        pullRequests.isEmpty() ? null : pullRequests.get(0),
                        ciSummary);

                return new TaskGitActivityResponse(
                        workspaceId, taskId, summary, totalCommits, commits, totalPrs, pullRequests, totalCiRuns, ciRuns);
            });

            outcome = "success";
            status = 200;
            return response;
        } catch (GitCiReadException ex) {
            outcome = outcomeFor(ex);
            status = ex.status().value();
            throw ex;
        } catch (DataAccessException ex) {
            outcome = "error";
            status = 503;
            log.warn("GitCI task activity read database error exceptionType={}", ex.getClass().getSimpleName());
            throw GitCiReadException.unavailable();
        } finally {
            restoreMdcUser(previousMdcUser);
            recordMetrics("task_activity", outcome, status, start);
        }
    }

    private UUID requireAuthorizedMember(UUID workspaceId) {
        UUID userId = requireUserId();
        rateLimiter.check(userId);
        UUID correlationId = correlationId();
        WorkspaceMembershipCheckRequestedEvent event =
                new WorkspaceMembershipCheckRequestedEvent(correlationId, userId, workspaceId);
        try {
            events.publishEvent(event);
        } catch (GitCiReadException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.error("Workspace membership check failed in GitCI read; correlationId={}", correlationId);
            throw GitCiReadException.unavailable();
        }
        if (event.responseCount() != 1) {
            log.error("Workspace membership check returned {} decisions in GitCI read; correlationId={}",
                    event.responseCount(), correlationId);
            throw GitCiReadException.unavailable();
        }
        return switch (event.decision()) {
            case MEMBER -> userId;
            case NOT_MEMBER -> throw GitCiReadException.workspaceNotFound();
            case PENDING, AMBIGUOUS -> {
                log.error("Workspace membership check returned invalid decision in GitCI read; correlationId={}",
                        correlationId);
                throw GitCiReadException.unavailable();
            }
        };
    }

    static UUID requireUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof AuthenticatedActor actor)
                || actor.userId() == null) {
            throw GitCiReadException.authenticationRequired();
        }
        UUID userId = actor.userId();
        MDC.put("userId", userId.toString());
        return userId;
    }

    static UUID correlationId() {
        String raw = MDC.get("correlationId");
        if (raw != null && !raw.isBlank()) {
            try {
                return UUID.fromString(raw);
            } catch (IllegalArgumentException ignored) {
                // Fall through to fresh UUID
            }
        }
        return UUID.randomUUID();
    }

    static void restoreMdcUser(String previousMdcUser) {
        if (previousMdcUser == null) {
            MDC.remove("userId");
        } else {
            MDC.put("userId", previousMdcUser);
        }
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    private static String outcomeFor(GitCiReadException ex) {
        return switch (ex.code()) {
            case "AUTHENTICATION_REQUIRED", "WORKSPACE_NOT_FOUND", "TASK_NOT_FOUND", "PULL_REQUEST_NOT_FOUND" -> "denied";
            case "VALIDATION_FAILED" -> "invalid";
            case "RATE_LIMIT_EXCEEDED" -> "rate_limited";
            default -> "error";
        };
    }

    private void recordMetrics(String endpoint, String outcome, int status, long startNanos) {
        try {
            metrics.counter("devflow.gitci.read.requests",
                    "endpoint", endpoint,
                    "outcome", outcome,
                    "status", Integer.toString(status)).increment();
            metrics.timer("devflow.gitci.read.duration", "endpoint", endpoint)
                    .record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
        } catch (RuntimeException ignored) {
            // Observability failure must never break read responses.
        }
    }
}
