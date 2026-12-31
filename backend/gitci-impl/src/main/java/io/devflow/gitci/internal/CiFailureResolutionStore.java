package io.devflow.gitci.internal;

import io.devflow.gitci.api.CiFailureResolution;
import io.devflow.gitci.api.CiFailureResolutionView;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiFunction;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * One current fix per CI failure group, the latest confirmed one. Group, repository, workspace and source come from
 * joins, so nothing can disagree with the failure, and each statement names the workspace. A failure without a group has
 * only its own text.
 * <p>Each write takes a new version from the default of the column, a sequence. Never count up from the stored version: a
 * text that is deleted and written again would get a number that somebody has read for the old text.
 */
@Component
class CiFailureResolutionStore {
    private static final String SCOPE = """
             FROM ci_failures f JOIN ci_pipelines p ON p.id=f.pipeline_id
             JOIN repositories r ON r.id=p.repository_id
            """;
    /**
     * The proof is the latest failure of the group that the author could have seen. A fix that was saved while that one
     * still failed is not verified by an older recovery.
     */
    private static final String VERIFIED = "s.verified_at IS NOT NULL OR EXISTS(SELECT 1 FROM ("
            + CiRunSql.withRecovery("SELECT vp.* "
            + "FROM ci_failures vf JOIN ci_pipelines vp ON vp.id=vf.pipeline_id WHERE vp.repository_id=p.repository_id"
            + " AND (vf.id=f.id OR vf.cluster_id=f.cluster_id AND COALESCE(vp.finished_at,vf.created_at)<=s.confirmed_at)"
            + " ORDER BY " + CiRunSql.newestFirst("vp") + " LIMIT 1") + ") proof WHERE proof.fixed_at IS NOT NULL)";
    private static final String TEXTS = "SELECT s.*,(" + VERIFIED + ") AS verified,r.name,r.repository_url,"
            + "p.pipeline_id AS run_id,p.run_attempt,p.commit_sha,COALESCE(p.finished_at,f.created_at) AS occurred_at,"
            + "(SELECT l.task_id FROM ci_failed_task_links l WHERE l.pipeline_id=p.id ORDER BY l.task_id LIMIT 1) AS task_id"
            + SCOPE + " JOIN ci_failure_resolutions s ON s.failure_id=f.id WHERE r.workspace_id=?";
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

    /** The cleaned texts of a request. */
    record Text(String sign, String cause, String summary, String reference) {
        boolean sameAs(CiFailureResolution fix) {
            return Objects.equals(sign, fix.sign()) && Objects.equals(cause, fix.cause())
                    && summary.equals(fix.summary()) && Objects.equals(reference, fix.reference());
        }
    }

    CiFailureResolutionView view(UUID workspace, UUID failure, Actor actor) {
        return reads.execute(status -> {
            CiLogFetchWorker.timeouts(jdbc);
            UUID cluster = cluster(workspace, failure, "");
            return new CiFailureResolutionView(true, cluster != null, current(workspace, failure, cluster, actor));
        });
    }

    CiFailureResolution confirm(UUID workspace, UUID failure, Actor actor, Text text, Integer version) {
        return write(workspace, failure, actor, (cluster, stored) -> {
            if (cluster == null) throw GitCiReadException.failureNotGrouped();
            // Saving also ends the question after recovery.
            dismiss(failure);
            if (stored == null) {
                if (version != null) throw GitCiReadException.resolutionChanged();
                jdbc.update("""
                        INSERT INTO ci_failure_resolutions(failure_id,sign,cause,summary,reference,confirmed_by,confirmed_at)
                        VALUES (?,?,?,?,?,?,CURRENT_TIMESTAMP)
                        """, failure, text.sign(), text.cause(), text.summary(), text.reference(), actor.userId());
                markVerified(failure, failure);
            } else {
                // The first request may have arrived although its answer was lost.
                if (actor.userId().equals(stored.confirmedBy()) && text.sameAs(stored)) return stored;
                requireCurrent(stored, version);
                jdbc.update("""
                        UPDATE ci_failure_resolutions SET sign=?,cause=?,summary=?,reference=?,confirmed_by=?,
                            confirmed_at=CURRENT_TIMESTAMP,verified_at=NULL,version=DEFAULT WHERE failure_id=?
                        """, text.sign(), text.cause(), text.summary(), text.reference(), actor.userId(),
                        stored.failureId());
                markVerified(stored.failureId(), failure);
            }
            return current(workspace, failure, cluster, actor);
        });
    }

    /** Stores the proof when CI has already passed for the failure that the person saved from. */
    private void markVerified(UUID fix, UUID failure) {
        jdbc.update("UPDATE ci_failure_resolutions SET verified_at=CURRENT_TIMESTAMP WHERE failure_id=? AND EXISTS("
                + "SELECT 1 FROM (" + CiRunSql.withRecovery("SELECT p.* FROM ci_failures f JOIN ci_pipelines p"
                        + " ON p.id=f.pipeline_id WHERE f.id=?") + ") proof WHERE proof.fixed_at IS NOT NULL)", fix, failure);
    }

    void dismiss(UUID workspace, UUID failure) {
        writes.executeWithoutResult(status -> {
            writeFence.require(workspace);
            CiLogFetchWorker.timeouts(jdbc);
            cluster(workspace, failure, "");
            dismiss(failure);
        });
    }

    private void dismiss(UUID failure) {
        jdbc.update("INSERT INTO ci_fix_prompt_dismissals(failure_id) VALUES (?) ON CONFLICT DO NOTHING", failure);
    }

    /** @return whether there was a fix */
    boolean withdraw(UUID workspace, UUID failure, Actor actor, Integer version) {
        return write(workspace, failure, actor, (cluster, stored) -> {
            if (stored == null) return false;
            requireCurrent(stored, version);
            if (!stored.canDelete()) throw GitCiReadException.resolutionNotYours();
            // Older texts of the group go too, or one of them would take the place of the deleted one.
            jdbc.update("""
                    DELETE FROM ci_failure_resolutions WHERE failure_id IN (
                        SELECT id FROM ci_failures WHERE id=? OR cluster_id=?)
                    """, failure, cluster);
            return true;
        });
    }

    /**
     * Locks the group, so that two first fixes of different runs cannot both be stored. The clustering worker also locks
     * a group before it writes a failure. A failure without a group is locked itself.
     */
    private <T> T write(UUID workspace, UUID failure, Actor actor, BiFunction<UUID, CiFailureResolution, T> change) {
        return writes.execute(status -> {
            writeFence.require(workspace);
            CiLogFetchWorker.timeouts(jdbc);
            UUID cluster = cluster(workspace, failure, "");
            if (cluster == null) {
                cluster = cluster(workspace, failure, " FOR UPDATE OF f");
            }
            if (cluster != null) {
                jdbc.queryForList("SELECT id FROM ci_failure_clusters WHERE id=? FOR NO KEY UPDATE", UUID.class, cluster);
            }
            return change.apply(cluster, current(workspace, failure, cluster, actor));
        });
    }

    private UUID cluster(UUID workspace, UUID failure, String lock) {
        var rows = jdbc.query("SELECT f.cluster_id" + SCOPE + " WHERE r.workspace_id=? AND f.id=?" + lock,
                (rs, n) -> new UUID[] {rs.getObject("cluster_id", UUID.class)}, workspace, failure);
        if (rows.isEmpty()) throw GitCiReadException.failureNotFound();
        return rows.getFirst()[0];
    }

    private CiFailureResolution current(UUID workspace, UUID failure, UUID cluster, Actor actor) {
        // Both sides of the OR are indexed, and a null group matches only the failure itself.
        var rows = jdbc.query(TEXTS + " AND (f.id=? OR f.cluster_id=?) ORDER BY s.confirmed_at DESC,s.failure_id LIMIT 1",
                (rs, n) -> fix(rs, actor), workspace, failure, cluster);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** Asked before the rights, so that who acts on an old view is told to load it again. */
    private static void requireCurrent(CiFailureResolution stored, Integer version) {
        if (version == null || version != stored.version()) throw GitCiReadException.resolutionChanged();
    }

    private static CiFailureResolution fix(ResultSet rs, Actor actor) throws SQLException {
        String runId = rs.getString("run_id");
        int attempt = rs.getInt("run_attempt");
        UUID author = rs.getObject("confirmed_by", UUID.class);
        return new CiFailureResolution(rs.getObject("failure_id", UUID.class), rs.getString("sign"),
                rs.getString("cause"), rs.getString("summary"), rs.getString("reference"), rs.getInt("version"),
                rs.getBoolean("verified"), author, rs.getTimestamp("confirmed_at").toInstant(),
                actor.admin() || actor.userId().equals(author),
                new CiFailureResolution.Source(GitHubUrlBuilder.sanitizeInlineText(rs.getString("name"), 255), runId,
                        attempt, rs.getString("commit_sha"),
                        GitHubUrlBuilder.ciAttemptUrl(rs.getString("repository_url"), runId, attempt),
                        rs.getTimestamp("occurred_at").toInstant(), rs.getObject("task_id", UUID.class)));
    }
}
