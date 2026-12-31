package io.devflow.gitci.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The one choice of "the current failure of a task", for the CI tab and for everything that analyses it: the latest
 * failure of each workflow, and of those one that still fails before one that has passed. It runs on PostgreSQL and H2.
 */
final class CiTaskRuns {
    private static final int MAX_WORKFLOWS = 50;
    private static final String LATEST = "SELECT z.* FROM (" + CiRunSql.withRecovery(
            "SELECT * FROM (SELECT p.*,r.name,r.repository_url,f.id AS failure_id,f.cluster_id,"
            + "COALESCE(p.finished_at,f.created_at) AS failed_at,ROW_NUMBER() OVER (PARTITION BY p.repository_id,"
            + "p.workflow_id ORDER BY " + CiRunSql.newestFirst("p") + ",f.id) AS recency"
            + " FROM ci_failed_task_links l JOIN ci_pipelines p ON p.id=l.pipeline_id"
            + " JOIN repositories r ON r.id=p.repository_id JOIN ci_failures f ON f.pipeline_id=p.id"
            + " WHERE r.workspace_id=? AND l.task_id=?) ranked WHERE recency=1")
            + ") z ORDER BY " + CiRunSql.newestFirst("z") + " LIMIT ?";

    record Failed(UUID failureId, UUID pipelineId, UUID cluster, boolean knownWorkflow, String repository,
                  String repositoryUrl, String branch, String sha, String runId, int attempt, Instant failedAt,
                  Instant fixedAt, String fixedSha, String fixedRun, int fixedAttempt) { }

    private CiTaskRuns() {
    }

    static Optional<Failed> current(JdbcTemplate jdbc, UUID workspace, UUID task) {
        List<Failed> latest = jdbc.query(LATEST, CiTaskRuns::failed, workspace, task, MAX_WORKFLOWS);
        if (latest.isEmpty()) return Optional.empty();
        Failed newest = latest.getFirst();
        if (newest.fixedAt() == null) return Optional.of(newest);
        // An old run without a workflow can never be proven fixed, so only the newest run may be one.
        return Optional.of(latest.stream().filter(run -> run.knownWorkflow() && run.fixedAt() == null)
                .findFirst().orElse(newest));
    }

    private static Failed failed(ResultSet rs, int n) throws SQLException {
        return new Failed(rs.getObject("failure_id", UUID.class), rs.getObject("id", UUID.class),
                rs.getObject("cluster_id", UUID.class), rs.getObject("workflow_id") != null,
                rs.getString("name"), rs.getString("repository_url"), rs.getString("branch"),
                rs.getString("commit_sha"), rs.getString("pipeline_id"), rs.getInt("run_attempt"),
                instant(rs.getTimestamp("failed_at")), instant(rs.getTimestamp("fixed_at")),
                rs.getString("fixed_sha"), rs.getString("fixed_run"), rs.getInt("fixed_attempt"));
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }
}
