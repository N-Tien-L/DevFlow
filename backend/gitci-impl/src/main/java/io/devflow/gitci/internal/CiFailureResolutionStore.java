package io.devflow.gitci.internal;

import io.devflow.gitci.api.CiFailureResolution;
import io.devflow.gitci.api.CiFailureResolution.Status;
import io.devflow.gitci.api.CiFailureResolutionPage;
import io.devflow.gitci.api.CiFailureResolutionView;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * One text per CI failure. Group, repository, workspace and source come from joins, so nothing can disagree with the
 * failure, and each statement names the workspace.
 * <p>Each write takes a new version from the default of the column, a sequence. Never count up from the stored version: a
 * text that is deleted and written again would get a number that somebody has read for the old text.
 */
@Component
class CiFailureResolutionStore {
    static final int MAX_SIMILAR = 3;
    static final int MAX_WAITING = 50;
    private static final String SCOPE = """
             FROM ci_failures f JOIN ci_pipelines p ON p.id=f.pipeline_id
             JOIN repositories r ON r.id=p.repository_id
            """;
    private static final String TEXTS = """
            SELECT s.*,r.name,r.repository_url,p.pipeline_id AS run_id,p.run_attempt,p.commit_sha,
                COALESCE(p.finished_at,f.created_at) AS occurred_at,
                (SELECT l.task_id FROM ci_failed_task_links l WHERE l.pipeline_id=p.id ORDER BY l.task_id LIMIT 1) AS task_id
            """ + SCOPE + """
             JOIN ci_failure_resolutions s ON s.failure_id=f.id
             WHERE r.workspace_id=?
            """;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate reads;
    private final TransactionTemplate writes;
    private final WorkspaceWriteFence writeFence;

    CiFailureResolutionStore(JdbcTemplate jdbc, PlatformTransactionManager manager, WorkspaceWriteFence writeFence) {
        this.jdbc = jdbc;
        this.writeFence = writeFence;
        writes = CiLogFetchWorker.ciTransactions(manager);
        reads = CiLogFetchWorker.ciTransactions(manager);
        reads.setReadOnly(true);
    }

    /** @param admin whether the person is an owner or admin of the workspace */
    record Actor(UUID userId, boolean admin) { }

    private record Failure(UUID clusterId) { }

    CiFailureResolutionView view(UUID workspace, UUID failure, boolean canApprove) {
        return reads.execute(status -> {
            CiLogFetchWorker.timeouts(jdbc);
            UUID cluster = failure(workspace, failure, "").clusterId();
            List<CiFailureResolution> similar = cluster == null ? List.of() : jdbc.query(TEXTS + """
                     AND f.cluster_id=? AND f.id<>? AND s.status='APPROVED'
                     ORDER BY s.approved_at DESC,s.failure_id LIMIT ?
                    """, CiFailureResolutionStore::text, workspace, cluster, failure, MAX_SIMILAR);
            return new CiFailureResolutionView(true, cluster != null, canApprove, text(workspace, failure), similar);
        });
    }

    CiFailureResolutionPage waiting(UUID workspace) {
        return reads.execute(status -> {
            CiLogFetchWorker.timeouts(jdbc);
            var rows = jdbc.query(TEXTS + " AND s.status='PENDING' ORDER BY s.confirmed_at,s.failure_id LIMIT ?",
                    CiFailureResolutionStore::text, workspace, MAX_WAITING + 1);
            return new CiFailureResolutionPage(true, rows.stream().limit(MAX_WAITING).toList(), rows.size() > MAX_WAITING);
        });
    }

    CiFailureResolution confirm(UUID workspace, UUID failure, Actor actor, String summary, Integer version) {
        return write(workspace, failure, (locked, stored) -> {
            if (locked.clusterId() == null) throw GitCiReadException.failureNotGrouped();
            if (stored == null) {
                if (version != null) throw GitCiReadException.resolutionChanged();
                jdbc.update("""
                        INSERT INTO ci_failure_resolutions(failure_id,summary,confirmed_by,confirmed_at)
                        VALUES (?,?,?,CURRENT_TIMESTAMP)
                        """, failure, summary, actor.userId());
                return text(workspace, failure);
            }
            if (stored.status() == Status.APPROVED) throw GitCiReadException.resolutionApproved();
            boolean author = actor.userId().equals(stored.confirmedBy());
            // The first request may have arrived although its answer was lost.
            if (author && summary.equals(stored.summary())) return stored;
            requireCurrent(stored, version);
            if (!author && !actor.admin()) throw GitCiReadException.resolutionNotYours();
            jdbc.update("""
                    UPDATE ci_failure_resolutions
                    SET summary=?,confirmed_by=?,confirmed_at=CURRENT_TIMESTAMP,version=DEFAULT WHERE failure_id=?
                    """, summary, actor.userId(), failure);
            return text(workspace, failure);
        });
    }

    CiFailureResolution approve(UUID workspace, UUID failure, UUID approver, int version) {
        return write(workspace, failure, (locked, stored) -> {
            if (stored == null) throw GitCiReadException.failureNotFound();
            requireCurrent(stored, version);
            if (stored.status() == Status.APPROVED) return stored;
            jdbc.update("""
                    UPDATE ci_failure_resolutions
                    SET status='APPROVED',approved_by=?,approved_at=CURRENT_TIMESTAMP,version=DEFAULT WHERE failure_id=?
                    """, approver, failure);
            return text(workspace, failure);
        });
    }

    /** @return whether there was a text */
    boolean withdraw(UUID workspace, UUID failure, Actor actor, Integer version) {
        return write(workspace, failure, (locked, stored) -> {
            if (stored == null) return false;
            requireCurrent(stored, version);
            if (!actor.admin() && !actor.userId().equals(stored.confirmedBy())) {
                throw GitCiReadException.resolutionNotYours();
            }
            if (stored.status() == Status.APPROVED && !actor.admin()) throw GitCiReadException.workspaceAdminRequired();
            jdbc.update("DELETE FROM ci_failure_resolutions WHERE failure_id=?", failure);
            return true;
        });
    }

    @FunctionalInterface
    private interface Change<T> {
        T apply(Failure locked, CiFailureResolution stored);
    }

    /** The lock on the failure also orders two first texts, when there is no row to lock yet. */
    private <T> T write(UUID workspace, UUID failure, Change<T> change) {
        return writes.execute(status -> {
            writeFence.require(workspace);
            CiLogFetchWorker.timeouts(jdbc);
            Failure locked = failure(workspace, failure, " FOR UPDATE OF f");
            return change.apply(locked, text(workspace, failure));
        });
    }

    private Failure failure(UUID workspace, UUID failure, String lock) {
        var rows = jdbc.query("SELECT f.cluster_id" + SCOPE + " WHERE r.workspace_id=? AND f.id=?" + lock,
                (rs, n) -> new Failure(rs.getObject("cluster_id", UUID.class)), workspace, failure);
        if (rows.isEmpty()) throw GitCiReadException.failureNotFound();
        return rows.getFirst();
    }

    private CiFailureResolution text(UUID workspace, UUID failure) {
        var rows = jdbc.query(TEXTS + " AND f.id=?", CiFailureResolutionStore::text, workspace, failure);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** Asked before the rights, so that who acts on an old view is told to load it again. */
    private static void requireCurrent(CiFailureResolution stored, Integer version) {
        if (version == null || version != stored.version()) throw GitCiReadException.resolutionChanged();
    }

    private static CiFailureResolution text(ResultSet rs, int row) throws SQLException {
        String runId = rs.getString("run_id");
        int attempt = rs.getInt("run_attempt");
        Timestamp approved = rs.getTimestamp("approved_at");
        return new CiFailureResolution(rs.getObject("failure_id", UUID.class), rs.getString("summary"),
                Status.valueOf(rs.getString("status")), rs.getInt("version"),
                rs.getObject("confirmed_by", UUID.class), rs.getTimestamp("confirmed_at").toInstant(),
                rs.getObject("approved_by", UUID.class), approved == null ? null : approved.toInstant(),
                new CiFailureResolution.Source(GitHubUrlBuilder.sanitizeInlineText(rs.getString("name"), 255), runId,
                        attempt, rs.getString("commit_sha"),
                        GitHubUrlBuilder.ciAttemptUrl(rs.getString("repository_url"), runId, attempt),
                        rs.getTimestamp("occurred_at").toInstant(), rs.getObject("task_id", UUID.class)));
    }
}
