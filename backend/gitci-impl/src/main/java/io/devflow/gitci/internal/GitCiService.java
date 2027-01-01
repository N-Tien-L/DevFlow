package io.devflow.gitci.internal;

import io.devflow.gitci.api.CiFailureContext;
import io.devflow.gitci.api.CiFailureEvidence;
import io.devflow.gitci.api.CiFailureInfo;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskFailedCiAttempt;
import io.devflow.gitci.api.ProjectGitFacts;
import io.devflow.gitci.api.TaskGitSummary;
import io.devflow.gitci.api.TaskGitSummaryBatchResponse;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Retains the legacy interface while CI excerpts are served by CiFailureLogReader.
 *
 * <p>{@link #findLatestFailedAttemptForTask} and {@link #findLinkedFailedAttemptForTask} are
 * metadata-only reads over GitCI-owned tables (ARCHITECTURE.md Section 10). Raw CI log text stays
 * strictly on the {@code CiFailureLogReadRequestedEvent} contract.
 *
 * <p>Two rules from the T-060 design are load-bearing here:
 * <ul>
 *   <li><b>B4:</b> {@code ci_failed_task_links} (V39) is the only authoritative task link.
 *       {@code ci_failures.related_task_id} is NULL in webhook ingestion and is never joined or
 *       filtered on.</li>
 *   <li><b>B5/O2:</b> the winning attempt is selected by
 *       {@code COALESCE(finished_at, started_at, created_at) DESC, run_attempt DESC, id DESC}
 *       first; {@code log_status} is only read off that row afterwards. It is never a filter, so a
 *       newer in-flight or terminally failed attempt always wins over an older {@code READY} one.</li>
 * </ul>
 */
@Service
public class GitCiService implements GitCiApi {

    /**
     * Selects exactly one linked failed attempt. The {@code pipelineId} predicate is appended only
     * for {@link #findLinkedFailedAttemptForTask} and is always a bound parameter, never
     * interpolated.
     */
    private static final String ATTEMPT_SELECT = """
            SELECT p.id            AS pipeline_id,
                   p.pipeline_id   AS provider_run_id,
                   p.run_attempt   AS run_attempt,
                   f.id            AS failure_id,
                   f.log_status    AS log_status,
                   f.log_error_code AS log_error_code,
                   p.commit_sha    AS commit_sha,
                   r.name          AS repo_name,
                   COALESCE(p.finished_at, p.started_at, p.created_at) AS occurred_at
            FROM ci_failed_task_links l
            JOIN ci_pipelines p ON p.id = l.pipeline_id
            JOIN repositories r ON r.id = p.repository_id
            LEFT JOIN ci_failures f ON f.pipeline_id = p.id AND f.failure_key = 'workflow-run'
            WHERE r.workspace_id = :workspaceId
              AND l.task_id = :taskId
            """;

    /** O5: a provider run id addresses every attempt of that run; chronology still picks the newest. */
    private static final String PIPELINE_PREDICATE =
            "  AND (CAST(p.id AS text) = :pipelineId OR p.pipeline_id = :pipelineId)\n";

    private static final String ORDER_AND_LIMIT = """
            ORDER BY COALESCE(p.finished_at, p.started_at, p.created_at) DESC,
                     p.run_attempt DESC,
                     p.id DESC
            LIMIT 1
            """;

    private final NamedParameterJdbcTemplate namedJdbc;
    private final TransactionTemplate readTx;
    private final TransactionTemplate projectTx;
    private final CiFailureContextQuery contexts;
    private final GitCiTaskSummaryQuery taskSummaryQuery;

    /** The workspace-scoped task reads alone, for a process that serves them outside the module's own context. */
    public static GitCiApi taskReads(DataSource data) {
        return taskReads(data, false, false);
    }

    /**
     * @param fixes    whether saved fixes are turned on, for the failure context
     * @param evidence whether evidence is turned on
     */
    public static GitCiApi taskReads(DataSource data, boolean fixes, boolean evidence) {
        var jdbc = new JdbcTemplate(data);
        jdbc.setQueryTimeout(2);
        // Without Spring's proxy the query has no transaction of its own, so its counts could disagree and its
        // statement timeout would not last.
        var transactions = new DataSourceTransactionManager(data);
        var snapshot = new TransactionTemplate(transactions);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionTemplate.ISOLATION_REPEATABLE_READ);
        snapshot.setTimeout(2);
        var reads = new GitCiService(jdbc, transactions) {
            @Override
            public TaskGitSummaryBatchResponse findTaskGitSummaries(UUID workspaceId, List<UUID> taskIds) {
                return snapshot.execute(status -> super.findTaskGitSummaries(workspaceId, taskIds));
            }
        };
        ((GitCiService) reads).fixesEnabled = fixes;
        ((GitCiService) reads).evidenceEnabled = evidence;
        return reads;
    }

    @Value("${devflow.gitci.clustering.enabled:true}")
    private boolean clustering = true;

    @Value("${devflow.gitci.resolutions.enabled:false}")
    private boolean fixesEnabled;

    @Value("${devflow.gitci.ci.evidence-enabled:false}")
    private boolean evidenceEnabled;

    GitCiService(JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this(jdbc, txManager, new GitCiTaskSummaryQuery(jdbc));
    }

    @Autowired
    GitCiService(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            GitCiTaskSummaryQuery taskSummaryQuery) {
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbc);
        this.contexts = new CiFailureContextQuery(jdbc);
        TransactionTemplate template = new TransactionTemplate(txManager);
        template.setReadOnly(true);
        this.readTx = template;
        this.projectTx = new TransactionTemplate(txManager);
        projectTx.setReadOnly(true);
        projectTx.setIsolationLevel(TransactionTemplate.ISOLATION_REPEATABLE_READ);
        projectTx.setTimeout(2);
        this.taskSummaryQuery = taskSummaryQuery;
    }

    @Override
    @Deprecated
    public Optional<CiFailureInfo> findFailure(String pipelineId) {
        throw new UnsupportedOperationException("CI log reads require the typed, workspace-scoped event");
    }

    @Override
    public Optional<TaskFailedCiAttempt> findLatestFailedAttemptForTask(UUID workspaceId, UUID taskId) {
        if (workspaceId == null || taskId == null) {
            return Optional.empty();
        }
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("workspaceId", workspaceId)
                .addValue("taskId", taskId);
        // The same choice as the CI tab makes. A run without a failure record is not on the tab; it keeps the order
        // by time.
        return readTx.execute(status -> {
            var current = CiTaskRuns.current(namedJdbc.getJdbcTemplate(), workspaceId, taskId);
            if (current.isEmpty()) {
                return readAttempt(ATTEMPT_SELECT + ORDER_AND_LIMIT, params);
            }
            params.addValue("attempt", current.get().pipelineId());
            return readAttempt(ATTEMPT_SELECT + "  AND p.id = :attempt\n" + ORDER_AND_LIMIT, params);
        });
    }

    @Override
    public Optional<TaskFailedCiAttempt> findLinkedFailedAttemptForTask(
            UUID workspaceId, UUID taskId, String pipelineId) {
        if (workspaceId == null || taskId == null || pipelineId == null || pipelineId.isBlank()) {
            return Optional.empty();
        }
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("workspaceId", workspaceId)
                .addValue("taskId", taskId)
                .addValue("pipelineId", pipelineId);
        return readAttempt(ATTEMPT_SELECT + PIPELINE_PREDICATE + ORDER_AND_LIMIT, params);
    }

    @Override
    public Optional<CiFailureEvidence> findFailureEvidence(UUID workspaceId, UUID pipelineId) {
        if (!evidenceEnabled || workspaceId == null || pipelineId == null) return Optional.empty();
        return readTx.execute(status -> namedJdbc.getJdbcTemplate().queryForList("""
                SELECT f.evidence FROM ci_failures f JOIN ci_pipelines p ON p.id=f.pipeline_id
                JOIN repositories r ON r.id=p.repository_id
                WHERE r.workspace_id=? AND p.id=? AND r.disconnected_at IS NULL AND f.failure_key='workflow-run'
                    AND f.log_status='READY' AND f.log_expires_at>clock_timestamp() AND f.evidence IS NOT NULL
                """, String.class, workspaceId, pipelineId)).stream()
                .map(CiEvidenceExtractor::fromJson).filter(Objects::nonNull).findFirst();
    }

    @Override
    public Optional<CiFailureContext> findFailureContext(UUID workspaceId, UUID pipelineId) {
        if (workspaceId == null || pipelineId == null) return Optional.empty();
        return readTx.execute(status -> contexts.find(workspaceId, pipelineId, clustering, fixesEnabled));
    }

    @Override
    public TaskGitSummaryBatchResponse findTaskGitSummaries(UUID workspaceId, List<UUID> taskIds) {
        return taskSummaryQuery.queryTaskSummaries(workspaceId, taskIds);
    }

    /** As many as Board sends of one workspace. */
    static final int MAX_PROJECT_TASKS = 2_000;

    @Override
    public ProjectGitFacts findProjectGitFacts(UUID workspaceId) {
        // One transaction, so its time limit covers all the queries.
        return projectTx.execute(status -> projectGitFacts(workspaceId));
    }

    private ProjectGitFacts projectGitFacts(UUID workspaceId) {
        List<UUID> linked = namedJdbc.queryForList("""
                SELECT task_id FROM (
                    SELECT l.task_id, max(l.created_at) AS linked_at
                    FROM git_pull_request_task_links l JOIN pull_requests p ON p.id = l.pull_request_id
                    JOIN repositories r ON r.id = p.repository_id WHERE r.workspace_id = :workspaceId GROUP BY l.task_id
                    UNION ALL
                    SELECT l.task_id, max(l.created_at)
                    FROM git_commit_task_links l JOIN git_commits c ON c.id = l.commit_id
                    JOIN repositories r ON r.id = c.repository_id WHERE r.workspace_id = :workspaceId GROUP BY l.task_id
                ) links GROUP BY task_id ORDER BY max(linked_at) DESC, task_id LIMIT :limit
                """, new MapSqlParameterSource("workspaceId", workspaceId).addValue("limit", MAX_PROJECT_TASKS + 1),
                UUID.class);
        boolean complete = linked.size() <= MAX_PROJECT_TASKS;
        List<UUID> tasks = complete ? linked : linked.subList(0, MAX_PROJECT_TASKS);
        return new ProjectGitFacts(complete,
                taskSummaryQuery.queryTaskSummaries(workspaceId, tasks, MAX_PROJECT_TASKS).items());
    }

    private Optional<TaskFailedCiAttempt> readAttempt(String sql, MapSqlParameterSource params) {
        return readTx.execute(status -> namedJdbc.query(sql, params, rs -> {
            if (!rs.next()) {
                return Optional.<TaskFailedCiAttempt>empty();
            }
            return Optional.of(toAttempt(rs));
        }));
    }

    private static TaskFailedCiAttempt toAttempt(ResultSet rs) throws SQLException {
        UUID failureId = rs.getObject("failure_id", UUID.class);
        java.sql.Timestamp occurredAt = rs.getTimestamp("occurred_at");
        return new TaskFailedCiAttempt(
                rs.getObject("pipeline_id", UUID.class),
                rs.getString("provider_run_id"),
                rs.getInt("run_attempt"),
                failureId,
                rs.getString("log_status"),
                rs.getString("log_error_code"),
                rs.getString("commit_sha"),
                rs.getString("repo_name"),
                occurredAt == null ? null : occurredAt.toInstant());
    }
}