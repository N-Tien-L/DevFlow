package io.devflow.gitci.internal;

/**
 * SQL about the order of runs and about recovery (ci-ai-flow-redesign D2, D3). Every argument is an alias or an
 * expression from the code, never input.
 */
final class CiRunSql {
    private CiRunSql() {
    }

    /**
     * Later start means a later run. Times have second precision, so a tie falls back to the numeric run ID: without
     * leading zeros, the longer ID is the larger one.
     */
    static String order(String p) {
        return "ROW(" + started(p) + ",length(" + p + ".pipeline_id)," + p + ".pipeline_id," + p + ".run_attempt)";
    }

    static String newestFirst(String p) {
        return started(p) + " DESC,length(" + p + ".pipeline_id) DESC," + p + ".pipeline_id DESC," + p
                + ".run_attempt DESC";
    }

    static String started(String p) {
        return "COALESCE(" + p + ".started_at," + p + ".finished_at," + p + ".created_at)";
    }

    /** Whether the commit or pull request head of the run belongs to the task. Passed runs have no other link. */
    static String runOfTask(String run, String task) {
        return "(EXISTS(SELECT 1 FROM git_commits gc JOIN git_commit_task_links gl ON gl.commit_id=gc.id"
                + " WHERE gc.repository_id=" + run + ".repository_id AND gc.sha=" + run + ".commit_sha AND gl.task_id="
                + task + ") OR EXISTS(SELECT 1 FROM pull_requests pr JOIN git_pull_request_task_links pl"
                + " ON pl.pull_request_id=pr.id WHERE pr.repository_id=" + run + ".repository_id AND pr.head_sha="
                + run + ".commit_sha AND pl.task_id=" + task + "))";
    }

    /**
     * The failed runs of {@code failed}, each with the first run that fixed it, or nulls. An unknown workflow matches
     * nothing, so it never proves recovery. The same branch and a common task are two lookups, so that each can use
     * its index.
     *
     * @param failed a query with the columns of {@code ci_pipelines} that recovery reads
     */
    static String withRecovery(String failed) {
        return "SELECT y.*,COALESCE(ok.finished_at,ok.started_at,ok.created_at) AS fixed_at,ok.commit_sha AS fixed_sha,"
                + "ok.pipeline_id AS fixed_run,ok.run_attempt AS fixed_attempt FROM (SELECT x.*,"
                + firstFix("x", "ok.branch=x.branch") + " AS by_branch,"
                + firstFix("x", "ok.commit_sha IN (SELECT gc.sha FROM ci_failed_task_links fl"
                        + " JOIN git_commit_task_links gl ON gl.task_id=fl.task_id JOIN git_commits gc ON gc.id=gl.commit_id"
                        + " WHERE fl.pipeline_id=x.id AND gc.repository_id=x.repository_id"
                        + " UNION SELECT pr.head_sha FROM ci_failed_task_links fl"
                        + " JOIN git_pull_request_task_links pl ON pl.task_id=fl.task_id"
                        + " JOIN pull_requests pr ON pr.id=pl.pull_request_id"
                        + " WHERE fl.pipeline_id=x.id AND pr.repository_id=x.repository_id)")
                + " AS by_task FROM (" + failed + ") x) y"
                + " LEFT JOIN ci_pipelines b ON b.id=y.by_branch LEFT JOIN ci_pipelines t ON t.id=y.by_task"
                + " LEFT JOIN ci_pipelines ok ON ok.id=CASE WHEN y.by_branch IS NULL THEN y.by_task"
                + " WHEN y.by_task IS NULL THEN y.by_branch WHEN " + order("t") + "<" + order("b")
                + " THEN y.by_task ELSE y.by_branch END";
    }

    private static String firstFix(String p, String match) {
        return "(SELECT ok.id FROM ci_pipelines ok WHERE ok.repository_id=" + p + ".repository_id AND ok.workflow_id=" + p
                + ".workflow_id AND ok.status='SUCCESS' AND " + started("ok") + ">=" + started(p) + " AND " + order("ok")
                + ">" + order(p) + " AND " + match + " ORDER BY " + started("ok")
                + ",length(ok.pipeline_id),ok.pipeline_id,ok.run_attempt LIMIT 1)";
    }

    /** The excerpt of a failure while it may still be read, for its label. */
    static String readableExcerpt(String f) {
        return "CASE WHEN " + f + ".log_status='READY' AND " + f + ".log_expires_at>clock_timestamp() THEN " + f
                + ".raw_log_snippet END";
    }

    static String label(String excerpt) {
        var signature = CiClusterSignature.extract(excerpt);
        String label = signature == null ? "" : GitHubUrlBuilder.sanitizeInlineText(signature.safeLabel(), 200);
        return label.isEmpty() ? "CI failure" : label;
    }
}
