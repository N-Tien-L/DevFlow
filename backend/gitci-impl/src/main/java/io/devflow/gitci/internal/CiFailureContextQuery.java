package io.devflow.gitci.internal;

import io.devflow.gitci.api.CiFailureContext;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** What GitCI knows about one failed run (D2). The caller opens the transaction. */
final class CiFailureContextQuery {
    private static final int MAX_TASKS = 100;

    private record Run(UUID failureId, UUID repositoryId, UUID groupId, boolean grouping, String excerpt) { }

    private record Fix(UUID failureId, Timestamp confirmedAt) { }

    private final JdbcTemplate jdbc;

    CiFailureContextQuery(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** @param clustering whether a worker assigns groups @param fixes whether saved fixes are turned on */
    Optional<CiFailureContext> find(UUID workspace, UUID pipeline, boolean clustering, boolean fixes) {
        var runs = jdbc.query("SELECT f.id,p.repository_id,f.cluster_id,"
                        // Grouping can follow while the job is open, or while the log that creates the job is not read.
                        + "CASE WHEN j.failure_id IS NOT NULL THEN j.status IN ('PENDING','PROCESSING')"
                        + " ELSE f.log_status IN ('PENDING','FETCHING','RETRY_WAIT') END AS grouping_open,"
                        + CiRunSql.readableExcerpt("f") + " AS excerpt"
                        + " FROM ci_pipelines p JOIN repositories r ON r.id=p.repository_id"
                        + " JOIN ci_failures f ON f.pipeline_id=p.id"
                        + " LEFT JOIN ci_failure_cluster_jobs j ON j.failure_id=f.id"
                        + " WHERE r.workspace_id=? AND p.id=?"
                        + " ORDER BY (f.cluster_id IS NULL),f.created_at,f.id LIMIT 1",
                (rs, n) -> new Run(rs.getObject("id", UUID.class), rs.getObject("repository_id", UUID.class),
                        rs.getObject("cluster_id", UUID.class), rs.getBoolean("grouping_open"),
                        rs.getString("excerpt")), workspace, pipeline);
        if (runs.isEmpty()) return Optional.empty();
        Run run = runs.getFirst();
        List<UUID> tasks = jdbc.queryForList(
                "SELECT task_id FROM ci_failed_task_links WHERE pipeline_id=? ORDER BY task_id LIMIT ?",
                UUID.class, pipeline, MAX_TASKS);
        Fix fix = fixes ? fix(run) : null;
        return Optional.of(new CiFailureContext(pipeline, run.failureId(), run.repositoryId(), run.groupId(),
                run.groupId() != null || !clustering || !run.grouping(), CiRunSql.label(run.excerpt()), tasks,
                superseded(pipeline), fix == null ? null : fix.failureId(),
                fix != null && failedSince(pipeline, run, fix), repeated(pipeline, run, tasks)));
    }

    private Fix fix(Run run) {
        if (run.groupId() == null) return null;
        var fixes = jdbc.query("""
                SELECT s.failure_id,s.confirmed_at FROM ci_failures f JOIN ci_failure_resolutions s ON s.failure_id=f.id
                JOIN ci_pipelines p ON p.id=f.pipeline_id
                WHERE f.cluster_id=? AND p.repository_id=? ORDER BY s.confirmed_at DESC,s.failure_id LIMIT 1
                """, (rs, n) -> new Fix(rs.getObject(1, UUID.class), rs.getTimestamp(2)), run.groupId(),
                run.repositoryId());
        return fixes.isEmpty() ? null : fixes.getFirst();
    }

    /** A newer run of the workflow failed for a common task, or passed on the same branch. */
    private boolean superseded(UUID pipeline) {
        return exists("SELECT 1 FROM ci_pipelines c JOIN ci_pipelines q ON q.repository_id=c.repository_id"
                + " AND q.workflow_id=c.workflow_id AND " + CiRunSql.order("q") + ">" + CiRunSql.order("c")
                + " WHERE c.id=? AND ((q.status='SUCCESS' AND q.branch=c.branch) OR (q.status='FAILED' AND EXISTS("
                + "SELECT 1 FROM ci_failed_task_links a JOIN ci_failed_task_links b ON b.task_id=a.task_id"
                + " WHERE a.pipeline_id=c.id AND b.pipeline_id=q.id)))", pipeline);
    }

    /** A linked task failed in this group in an earlier run that is newer than the fix. */
    private boolean failedSince(UUID pipeline, Run run, Fix fix) {
        return exists("SELECT 1 FROM ci_pipelines c JOIN ci_pipelines q ON q.repository_id=c.repository_id"
                + " AND " + CiRunSql.order("q") + "<" + CiRunSql.order("c")
                + " JOIN ci_failures qf ON qf.pipeline_id=q.id AND qf.cluster_id=?"
                + " JOIN ci_failed_task_links b ON b.pipeline_id=q.id"
                + " JOIN ci_failed_task_links a ON a.pipeline_id=c.id AND a.task_id=b.task_id"
                + " WHERE c.id=? AND COALESCE(q.finished_at,qf.created_at)>?",
                run.groupId(), pipeline, fix.confirmedAt());
    }

    /** For each linked task, the run of the workflow before this one failed in the same group. */
    private boolean repeated(UUID pipeline, Run run, List<UUID> tasks) {
        if (run.groupId() == null || tasks.isEmpty()) return false;
        return !exists("SELECT 1 FROM ci_failed_task_links cur JOIN ci_pipelines c ON c.id=cur.pipeline_id"
                + " WHERE c.id=? AND NOT EXISTS(SELECT 1 FROM (SELECT q.id,q.status FROM ci_pipelines q"
                + " WHERE q.repository_id=c.repository_id AND q.workflow_id=c.workflow_id AND "
                + CiRunSql.order("q") + "<" + CiRunSql.order("c")
                + " AND ((q.status='FAILED' AND EXISTS(SELECT 1 FROM ci_failed_task_links b WHERE b.pipeline_id=q.id"
                + " AND b.task_id=cur.task_id)) OR (q.status='SUCCESS' AND (q.branch=c.branch OR "
                + CiRunSql.runOfTask("q", "cur.task_id") + ")))"
                + " ORDER BY " + CiRunSql.newestFirst("q") + " LIMIT 1) before_it"
                + " WHERE before_it.status='FAILED' AND EXISTS(SELECT 1 FROM ci_failures bf"
                + " WHERE bf.pipeline_id=before_it.id AND bf.cluster_id=?))", pipeline, run.groupId());
    }

    private boolean exists(String query, Object... args) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(" + query + ")", Boolean.class, args));
    }
}
