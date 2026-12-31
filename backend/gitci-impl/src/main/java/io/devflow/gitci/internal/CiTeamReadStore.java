package io.devflow.gitci.internal;

import io.devflow.gitci.api.CiBoardFailureGroups;
import io.devflow.gitci.api.CiTaskStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The CI state of a task and the failures of a board. Both compute recovery on read. */
@Component
class CiTeamReadStore {
    private static final int MAX_TASKS_PER_ROW = 50;
    /**
     * One row per group of the repositories of the board; a failure without a group is its own row. The state of a
     * group is that of the latest failure of each workflow and branch. A run without a workflow does not count when a
     * newer run of the group has one. Recovery is looked up only for the runs that decide.
     */
    private static final String GROUPS = "WITH runs AS (SELECT f.id AS failure_id,f.cluster_id,"
            + "COALESCE(f.cluster_id,f.id) AS row_key,p.id,p.repository_id,p.workflow_id,p.branch,p.pipeline_id,"
            + "p.run_attempt,p.started_at,p.finished_at,p.created_at,r.name,r.repository_url,"
            + "COALESCE(p.finished_at,f.created_at) AS occurred_at FROM repositories r"
            + " JOIN ci_pipelines p ON p.repository_id=r.id JOIN ci_failures f ON f.pipeline_id=p.id"
            + " WHERE r.workspace_id=? AND r.board_id=? AND r.disconnected_at IS NULL), ranked AS ("
            + "SELECT q.*,ROW_NUMBER() OVER (PARTITION BY q.row_key ORDER BY " + CiRunSql.newestFirst("q")
            + ",q.failure_id) AS recency,COUNT(q.workflow_id) OVER (PARTITION BY q.row_key ORDER BY "
            + CiRunSql.newestFirst("q") + ",q.failure_id ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING)"
            + " AS known_newer,ROW_NUMBER() OVER (PARTITION BY q.row_key,q.repository_id,q.workflow_id,q.branch,"
            + "CASE WHEN q.branch IS NULL THEN q.failure_id END ORDER BY " + CiRunSql.newestFirst("q")
            + ",q.failure_id) AS slot FROM runs q), recovered AS (" + CiRunSql.withRecovery(
                    "SELECT * FROM ranked WHERE slot=1 AND (workflow_id IS NOT NULL OR known_newer=0)")
            + "), state AS (SELECT row_key,bool_and(fixed_at IS NOT NULL) AS all_fixed,MAX(fixed_at) AS last_fixed_at"
            + " FROM recovered GROUP BY row_key), totals AS (SELECT row_key,COUNT(*) AS occurrences,"
            + "MAX(occurred_at) AS latest_at FROM runs GROUP BY row_key)"
            // The excerpt and the fix are read for the rows of the page only.
            + " SELECT page.*," + CiRunSql.readableExcerpt("f") + " AS excerpt,(EXISTS(SELECT 1"
            + " FROM ci_failure_resolutions cr WHERE cr.failure_id=page.failure_id) OR EXISTS(SELECT 1"
            + " FROM ci_failures sf JOIN ci_failure_resolutions cr ON cr.failure_id=sf.id"
            + " WHERE sf.cluster_id=page.cluster_id)) AS has_fix FROM ("
            + "SELECT x.failure_id,x.cluster_id,x.row_key,x.id AS attempt_id,x.pipeline_id AS run_id,x.run_attempt,"
            + "x.branch,x.name,x.repository_url,t.occurrences,t.latest_at,s.all_fixed,s.last_fixed_at"
            + " FROM state s JOIN totals t ON t.row_key=s.row_key"
            + " JOIN ranked x ON x.row_key=s.row_key AND x.recency=1 WHERE s.all_fixed=?"
            + " ORDER BY t.latest_at DESC,s.row_key LIMIT ? OFFSET ?) page"
            + " JOIN ci_failures f ON f.id=page.failure_id ORDER BY page.latest_at DESC,page.row_key";

    private record Row(UUID key, CiBoardFailureGroups.Item item) { }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate reads;

    CiTeamReadStore(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        reads = CiLogFetchWorker.ciTransactions(manager);
        reads.setReadOnly(true);
    }

    CiTaskStatus status(UUID workspace, UUID task, boolean fixes) {
        return reads.execute(transaction -> {
            CiLogFetchWorker.timeouts(jdbc);
            var current = CiTaskRuns.current(jdbc, workspace, task);
            if (current.isEmpty()) return CiTaskStatus.none();
            CiTaskRuns.Failed shown = current.get();
            boolean failing = shown.fixedAt() == null;
            boolean ask = !failing && fixes && shown.cluster() != null && !asked(shown);
            return new CiTaskStatus(failing ? CiTaskStatus.State.FAILING : CiTaskStatus.State.FIXED,
                    shown.failureId(), shown.pipelineId(), CiRunSql.label(excerpt(shown.failureId())),
                    GitHubUrlBuilder.sanitizeInlineText(shown.repository(), 255),
                    shown.branch() == null ? null : GitHubUrlBuilder.sanitizeInlineText(shown.branch(), 255),
                    shown.sha(), shown.runId(), shown.attempt(),
                    GitHubUrlBuilder.ciAttemptUrl(shown.repositoryUrl(), shown.runId(), shown.attempt()),
                    shown.failedAt(), failing ? null : shown.fixedAt(), failing ? null : shown.fixedSha(),
                    failing ? null : GitHubUrlBuilder.ciAttemptUrl(shown.repositoryUrl(), shown.fixedRun(),
                            shown.fixedAttempt()),
                    ask);
        });
    }

    private String excerpt(UUID failure) {
        return jdbc.queryForObject("SELECT " + CiRunSql.readableExcerpt("f") + " FROM ci_failures f WHERE f.id=?",
                String.class, failure);
    }

    /** The group has a fix, or somebody has answered the question for this failure. */
    private boolean asked(CiTaskRuns.Failed failure) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM ci_fix_prompt_dismissals WHERE failure_id=?)
                    OR EXISTS(SELECT 1 FROM ci_failures f JOIN ci_failure_resolutions s ON s.failure_id=f.id
                              WHERE f.cluster_id=?)
                """, Boolean.class, failure.failureId(), failure.cluster()));
    }

    CiBoardFailureGroups groups(UUID workspace, UUID board, boolean fixed, int page, int size, boolean fixes) {
        return reads.execute(transaction -> {
            CiLogFetchWorker.timeouts(jdbc);
            int repositories = jdbc.queryForObject("""
                    SELECT count(*) FROM repositories WHERE workspace_id=? AND board_id=? AND disconnected_at IS NULL
                    """, Integer.class, workspace, board);
            if (repositories == 0) return new CiBoardFailureGroups(List.of(), false, 0);
            List<Row> rows = jdbc.query(GROUPS, (rs, n) -> row(rs, fixes), workspace, board, fixed, size + 1,
                    page * size);
            boolean more = rows.size() > size;
            if (more) rows = rows.subList(0, size);
            Map<UUID, List<UUID>> tasks = tasks(rows.stream().map(Row::key).toList());
            return new CiBoardFailureGroups(rows.stream().map(row -> {
                var item = row.item();
                return new CiBoardFailureGroups.Item(item.groupId(), item.failureId(), item.pipelineId(), item.label(),
                        item.repositoryName(), item.count(), item.latestAt(), item.runUrl(), item.branch(),
                        tasks.getOrDefault(row.key(), List.of()), item.hasTeamFix(), item.fixedAt());
            }).toList(), more, repositories);
        });
    }

    /** The tasks of all runs of the rows of one page, in one query. The task that failed last comes first. */
    private Map<UUID, List<UUID>> tasks(List<UUID> keys) {
        var result = new HashMap<UUID, List<UUID>>();
        if (keys.isEmpty()) return result;
        String marks = String.join(",", Collections.nCopies(keys.size(), "?"));
        var args = new ArrayList<Object>(keys);
        args.addAll(keys);
        args.add(MAX_TASKS_PER_ROW);
        jdbc.query("SELECT row_key,task_id FROM (SELECT row_key,task_id,ROW_NUMBER() OVER (PARTITION BY row_key"
                        + " ORDER BY latest DESC,task_id) AS position FROM (SELECT COALESCE(f.cluster_id,f.id) AS row_key,"
                        + "l.task_id,MAX(f.created_at) AS latest FROM ci_failures f"
                        + " JOIN ci_failed_task_links l ON l.pipeline_id=f.pipeline_id"
                        + " WHERE f.cluster_id IN (" + marks + ") OR f.cluster_id IS NULL AND f.id IN (" + marks
                        + ") GROUP BY COALESCE(f.cluster_id,f.id),l.task_id) linked) numbered"
                        + " WHERE position<=? ORDER BY row_key,position",
                rs -> {
                    result.computeIfAbsent(rs.getObject("row_key", UUID.class), key -> new ArrayList<>())
                            .add(rs.getObject("task_id", UUID.class));
                }, args.toArray());
        return result;
    }

    private static Row row(ResultSet rs, boolean fixes) throws SQLException {
        String runId = rs.getString("run_id");
        String branch = rs.getString("branch");
        return new Row(rs.getObject("row_key", UUID.class), new CiBoardFailureGroups.Item(
                rs.getObject("cluster_id", UUID.class), rs.getObject("failure_id", UUID.class),
                rs.getObject("attempt_id", UUID.class), CiRunSql.label(rs.getString("excerpt")),
                GitHubUrlBuilder.sanitizeInlineText(rs.getString("name"), 255), rs.getLong("occurrences"),
                instant(rs.getTimestamp("latest_at")),
                GitHubUrlBuilder.ciAttemptUrl(rs.getString("repository_url"), runId, rs.getInt("run_attempt")),
                branch == null ? null : GitHubUrlBuilder.sanitizeInlineText(branch, 255), List.of(),
                fixes && rs.getBoolean("has_fix"),
                rs.getBoolean("all_fixed") ? instant(rs.getTimestamp("last_fixed_at")) : null));
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }
}
