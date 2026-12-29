package io.devflow.split.gitci;

import io.devflow.gitci.internal.CiClusterSignature;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * T-085 D5 Task 7.3: GitCI-local CI failure clustering recovery worker (V38/V44) that operates
 * purely inside {@code service-gitci} without {@code pgvector} or synchronous AI embeddings.
 *
 * <p>Uses deterministic normalized stack-hash fallback ({@code SEED} / {@code STACK_HASH}),
 * strictly scoped per {@code repository_id} (zero cross-workspace links), recovers expired
 * {@code ci_failure_cluster_jobs} leases, and never introduces a GitCI &lt;-&gt; AI dependency cycle.
 */
public final class SplitCiFailureClusterRecoveryService {

    private static final int MAX_ATTEMPTS = 5;
    private static final Duration LEASE_DURATION = Duration.ofSeconds(30);

    private final DataSource gitciDataSource;

    public record ClusterAssignment(
            UUID failureId,
            UUID repositoryId,
            UUID clusterId,
            String matchMethod,
            String normalizedHash,
            boolean createdNewCluster) {
    }

    public SplitCiFailureClusterRecoveryService(DataSource gitciDataSource) {
        this.gitciDataSource = gitciDataSource;
    }

    /**
     * Checks whether {@code pgvector} extension is installed in {@code devflow_gitci}.
     */
    public boolean isVectorExtensionInstalled() throws SQLException {
        try (Connection conn = gitciDataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement("SELECT count(*) FROM pg_extension WHERE extname = 'vector'");
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1) > 0;
        }
    }

    /**
     * Claims and processes one pending or expired-lease {@code ci_failure_cluster_jobs} record
     * using deterministic normalized stack-hash clustering (zero AI / zero vector dependency).
     *
     * @return the resulting {@link ClusterAssignment}, or {@code null} if no job was available.
     */
    public ClusterAssignment recoverOne(Instant now) throws SQLException {
        UUID claimToken = UUID.randomUUID();
        Instant leaseUntil = now.plus(LEASE_DURATION);

        try (Connection conn = gitciDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                // First exhaust expired leases that exceeded MAX_ATTEMPTS
                try (PreparedStatement exhaust = conn.prepareStatement("""
                        UPDATE ci_failure_cluster_jobs
                        SET status = 'FAILED', claim_token = NULL, lease_until = NULL
                        WHERE status = 'PROCESSING' AND lease_until <= ? AND attempts >= ?
                        """)) {
                    exhaust.setTimestamp(1, Timestamp.from(now));
                    exhaust.setInt(2, MAX_ATTEMPTS);
                    exhaust.executeUpdate();
                }

                UUID failureId = null;
                UUID repositoryId = null;
                String snippet = null;
                String normalizedHash = null;
                int version = 0;

                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT j.failure_id, p.repository_id, f.raw_log_snippet, f.normalized_hash, f.normalization_version
                        FROM ci_failure_cluster_jobs j
                        JOIN ci_failures f ON f.id = j.failure_id
                        JOIN ci_pipelines p ON p.id = f.pipeline_id
                        WHERE (j.status = 'PENDING' AND j.next_attempt_at <= ?)
                           OR (j.status = 'PROCESSING' AND j.lease_until <= ? AND j.attempts < ?)
                        ORDER BY j.next_attempt_at ASC
                        FOR UPDATE OF j SKIP LOCKED
                        LIMIT 1
                        """)) {
                    ps.setTimestamp(1, Timestamp.from(now));
                    ps.setTimestamp(2, Timestamp.from(now));
                    ps.setInt(3, MAX_ATTEMPTS);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            failureId = rs.getObject(1, UUID.class);
                            repositoryId = rs.getObject(2, UUID.class);
                            snippet = rs.getString(3);
                            normalizedHash = rs.getString(4);
                            version = rs.getInt(5);
                        }
                    }
                }

                if (failureId == null) {
                    conn.commit();
                    return null;
                }

                // Acquire lease on job
                try (PreparedStatement lease = conn.prepareStatement("""
                        UPDATE ci_failure_cluster_jobs
                        SET status = 'PROCESSING', claim_token = ?, lease_until = ?, attempts = attempts + 1
                        WHERE failure_id = ?
                        """)) {
                    lease.setObject(1, claimToken);
                    lease.setTimestamp(2, Timestamp.from(leaseUntil));
                    lease.setObject(3, failureId);
                    lease.executeUpdate();
                }

                if (normalizedHash == null) {
                    var signature = CiClusterSignature.extract(snippet);
                    if (signature != null) {
                        normalizedHash = signature.hash();
                        version = signature.version();
                    }
                }
                if (normalizedHash == null) {
                    try (PreparedStatement skip = conn.prepareStatement("""
                            UPDATE ci_failure_cluster_jobs
                            SET status = 'SKIPPED', claim_token = NULL, lease_until = NULL
                            WHERE failure_id = ? AND claim_token = ?
                            """)) {
                        skip.setObject(1, failureId);
                        skip.setObject(2, claimToken);
                        skip.executeUpdate();
                    }
                    conn.commit();
                    return null;
                }

                // Strictly repository-scoped lookup (never cross-repository or cross-workspace!)
                UUID existingClusterId = null;
                try (PreparedStatement find = conn.prepareStatement("""
                        SELECT c.id
                        FROM ci_failure_clusters c
                        JOIN ci_failures f ON f.cluster_id = c.id
                        WHERE c.repository_id = ? AND f.normalized_hash = ? AND f.normalization_version = ?
                        ORDER BY c.created_at ASC
                        LIMIT 1
                        FOR UPDATE OF c
                        """)) {
                    find.setObject(1, repositoryId);
                    find.setString(2, normalizedHash);
                    find.setInt(3, version);
                    try (ResultSet rs = find.executeQuery()) {
                        if (rs.next()) {
                            existingClusterId = rs.getObject(1, UUID.class);
                        }
                    }
                }

                UUID clusterId;
                String matchMethod;
                boolean createdNew;
                if (existingClusterId != null) {
                    clusterId = existingClusterId;
                    matchMethod = "STACK_HASH";
                    createdNew = false;
                    try (PreparedStatement updCluster = conn.prepareStatement("""
                            UPDATE ci_failure_clusters
                            SET member_count = member_count + 1, updated_at = ?
                            WHERE id = ?
                            """)) {
                        updCluster.setTimestamp(1, Timestamp.from(now));
                        updCluster.setObject(2, clusterId);
                        updCluster.executeUpdate();
                    }
                } else {
                    matchMethod = "SEED";
                    createdNew = true;
                    try (PreparedStatement insCluster = conn.prepareStatement("""
                            INSERT INTO ci_failure_clusters (
                                repository_id, member_count, centroid_dimensions, centroid_model_key, created_at, updated_at
                            ) VALUES (?, 1, NULL, NULL, ?, ?)
                            RETURNING id
                            """)) {
                        insCluster.setObject(1, repositoryId);
                        insCluster.setTimestamp(2, Timestamp.from(now));
                        insCluster.setTimestamp(3, Timestamp.from(now));
                        try (ResultSet rs = insCluster.executeQuery()) {
                            rs.next();
                            clusterId = rs.getObject(1, UUID.class);
                        }
                    }
                }

                try (PreparedStatement updFailure = conn.prepareStatement("""
                        UPDATE ci_failures
                        SET cluster_id = ?,
                            normalized_hash = ?,
                            normalization_version = ?,
                            match_method = ?,
                            similarity = NULL,
                            assigned_at = ?,
                            updated_at = ?
                        WHERE id = ?
                        """)) {
                    updFailure.setObject(1, clusterId);
                    updFailure.setString(2, normalizedHash);
                    updFailure.setInt(3, version);
                    updFailure.setString(4, matchMethod);
                    updFailure.setTimestamp(5, Timestamp.from(now));
                    updFailure.setTimestamp(6, Timestamp.from(now));
                    updFailure.setObject(7, failureId);
                    updFailure.executeUpdate();
                }

                try (PreparedStatement done = conn.prepareStatement("""
                        UPDATE ci_failure_cluster_jobs
                        SET status = 'ASSIGNED', claim_token = NULL, lease_until = NULL
                        WHERE failure_id = ? AND claim_token = ?
                        """)) {
                    done.setObject(1, failureId);
                    done.setObject(2, claimToken);
                    done.executeUpdate();
                }

                conn.commit();
                return new ClusterAssignment(failureId, repositoryId, clusterId, matchMethod, normalizedHash, createdNew);
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }
}
