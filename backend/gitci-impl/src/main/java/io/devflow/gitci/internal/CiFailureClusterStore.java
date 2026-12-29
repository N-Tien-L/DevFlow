package io.devflow.gitci.internal;

import io.devflow.common.event.CiFailureRecordedEvent;
import io.devflow.gitci.api.CiFailureClusterRequest;
import io.devflow.gitci.api.CiFailureClusterSubmission;
import io.devflow.gitci.api.CiFailureMatchMethod;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
final class CiFailureClusterStore {
    private static final int MAX_CLAIMS = 5;
    private static final String SCOPE = """
             FROM ci_failures f JOIN ci_pipelines p ON p.id=f.pipeline_id
             JOIN repositories r ON r.id=p.repository_id
            """;
    private static final String OWNED = """
             JOIN ci_failure_cluster_jobs j ON j.failure_id=f.id
             WHERE r.workspace_id=? AND r.id=? AND p.id=? AND f.id=?
             AND j.status='PROCESSING' AND j.claim_token=? AND j.lease_until>clock_timestamp()
            """;
    private static final String READABLE = "f.log_status='READY' AND f.log_expires_at>clock_timestamp()";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CiClusterDatabase database;
    private final double threshold;
    private final WorkspaceWriteFence writeFence;

    CiFailureClusterStore(JdbcTemplate jdbc, PlatformTransactionManager manager, CiClusterDatabase database,
                          @Value("${devflow.gitci.clustering.threshold:0.85}") double threshold) {
        this(jdbc, manager, database, threshold, WorkspaceWriteFence.legacyBackwardCompatible());
    }

    @Autowired
    CiFailureClusterStore(JdbcTemplate jdbc, PlatformTransactionManager manager, CiClusterDatabase database,
                          @Value("${devflow.gitci.clustering.threshold:0.85}") double threshold,
                          WorkspaceWriteFence writeFence) {
        if (!Double.isFinite(threshold) || threshold < -1 || threshold > 1) {
            throw new IllegalArgumentException("CI clustering threshold must be between -1 and 1");
        }
        this.jdbc = jdbc;
        this.transactions = CiLogFetchWorker.ciTransactions(manager);
        this.database = database;
        this.threshold = threshold;
        this.writeFence = writeFence;
    }

    record Claim(UUID workspaceId, UUID repositoryId, UUID pipelineId, UUID failureId, UUID token,
                 UUID correlationId, int attempts, Instant queuedAt) {
        Object[] scope() {
            return new Object[] {workspaceId, repositoryId, pipelineId, failureId, token};
        }
    }

    record Evidence(String hash, Integer version, boolean readable, String excerpt) {
        @Override public String toString() { return "Evidence[readable=" + readable + "]"; }
    }

    record Vector(String modelKey, int dimensions, double[] unitValues, String value) {
        Vector {
            unitValues = unitValues == null ? new double[0] : unitValues.clone();
        }
        @Override public double[] unitValues() { return unitValues.clone(); }
        @Override public String toString() { return "Vector[redacted]"; }
    }

    record Assignment(boolean created, CiFailureMatchMethod method) { }

    private record Match(UUID clusterId, Double similarity) { }

    private record CentroidState(Integer dimensions, String modelKey, String sumLiteral) { }

    private record SubmissionState(UUID clusterId, CiFailureMatchMethod method, Double similarity,
                                   String jobStatus, Evidence evidence) { }

    static final class VectorUnavailable extends RuntimeException {
        VectorUnavailable() { super(null, null, false, false); }
    }

    private static final class LostClaim extends RuntimeException {
        private LostClaim() { super(null, null, false, false); }
    }

    // Joined to the READY transaction. The caller publishes the event only after that commit.
    void recorded(CiFailureRecordedEvent event, CiClusterSignature signature) {
        writeFence.require(event.workspaceId());
        if (signature != null) persistSignature(event.failureId(), signature);
        enqueue(event.failureId(), event.eventId(), event.correlationId());
    }

    CiFailureClusterSubmission submit(CiFailureClusterRequest request, UUID correlationId, boolean enabled) {
        return transactions.execute(status -> {
            writeFence.require(request.workspaceId());
            CiLogFetchWorker.timeouts(jdbc);
            lockRepository(request.workspaceId(), request.repositoryId());
            var rows = jdbc.query("""
                    SELECT f.cluster_id, f.match_method, f.similarity, j.status AS job_status,
                           f.normalized_hash,f.normalization_version,
                    """ + READABLE + " AS readable, CASE WHEN " + READABLE + " THEN f.raw_log_snippet END AS excerpt"
                    + SCOPE + """
                    LEFT JOIN ci_failure_cluster_jobs j ON j.failure_id=f.id
                    WHERE r.workspace_id=? AND r.id=? AND f.id=?
                    FOR UPDATE OF f
                    """, (rs, n) -> new SubmissionState(rs.getObject("cluster_id", UUID.class), method(rs), score(rs),
                            rs.getString("job_status"), evidence(rs)),
                    request.workspaceId(), request.repositoryId(), request.failureId());
            if (rows.isEmpty()) throw GitCiReadException.failureNotFound();
            var row = rows.getFirst();
            UUID failureId = request.failureId();
            if (row.clusterId() != null) {
                return new CiFailureClusterSubmission(failureId, CiFailureClusterSubmission.Status.ASSIGNED,
                        row.clusterId(), row.method(), row.similarity());
            }
            if (!enabled) throw GitCiReadException.clusterUnavailable();
            switch (Objects.toString(row.jobStatus(), "")) {
                case "PENDING", "PROCESSING" -> { }
                case "SKIPPED", "ASSIGNED", "FAILED" -> throw GitCiReadException.failureIneligible();
                default -> {
                    if (row.evidence().hash() == null) {
                        var signature = CiClusterSignature.extract(row.evidence().excerpt());
                        if (signature == null) throw GitCiReadException.failureIneligible();
                        persistSignature(failureId, signature);
                    }
                    enqueue(failureId, UUID.randomUUID(), correlationId);
                }
            }
            return new CiFailureClusterSubmission(failureId, CiFailureClusterSubmission.Status.PENDING,
                    null, null, null);
        });
    }

    private void persistSignature(UUID failure, CiClusterSignature signature) {
        jdbc.update("""
                UPDATE ci_failures SET normalized_hash=?,normalization_version=?
                WHERE id=? AND normalized_hash IS NULL
                """, signature.hash(), signature.version(), failure);
    }

    private void enqueue(UUID failure, UUID event, UUID correlation) {
        jdbc.update("""
                INSERT INTO ci_failure_cluster_jobs(failure_id,event_id,correlation_id)
                VALUES (?,?,?) ON CONFLICT (failure_id) DO NOTHING
                """, failure, event, correlation);
    }

    int exhaustExpiredClaims() {
        Integer count = transactions.execute(status -> {
            var workspaces = jdbc.queryForList("""
                    SELECT DISTINCT r.workspace_id FROM ci_failure_cluster_jobs j
                    JOIN ci_failures f ON f.id=j.failure_id
                    JOIN ci_pipelines p ON p.id=f.pipeline_id
                    JOIN repositories r ON r.id=p.repository_id
                    WHERE j.attempts>=? AND j.status='PROCESSING' AND j.lease_until<=CURRENT_TIMESTAMP
                    ORDER BY r.workspace_id
                    """, UUID.class, MAX_CLAIMS);
            if (workspaces.isEmpty()) return 0;
            writeFence.requireAll(workspaces);
            CiLogFetchWorker.timeouts(jdbc);
            return jdbc.update("""
                    UPDATE ci_failure_cluster_jobs SET status='FAILED',claim_token=NULL,lease_until=NULL
                    WHERE failure_id IN (
                        SELECT failure_id FROM ci_failure_cluster_jobs
                        WHERE attempts>=? AND status='PROCESSING' AND lease_until<=CURRENT_TIMESTAMP
                        ORDER BY lease_until,failure_id LIMIT 16 FOR UPDATE SKIP LOCKED
                    )
                    """, MAX_CLAIMS);
        });
        return Objects.requireNonNull(count);
    }

    Claim claim() {
        return transactions.execute(status -> {
            var workspaces = jdbc.queryForList("""
                    SELECT DISTINCT r.workspace_id FROM ci_failure_cluster_jobs j
                    JOIN ci_failures f ON f.id=j.failure_id
                    JOIN ci_pipelines p ON p.id=f.pipeline_id
                    JOIN repositories r ON r.id=p.repository_id
                    WHERE j.attempts<? AND ((j.status='PENDING' AND j.next_attempt_at<=CURRENT_TIMESTAMP)
                        OR (j.status='PROCESSING' AND j.lease_until<=CURRENT_TIMESTAMP))
                    ORDER BY r.workspace_id
                    """, UUID.class, MAX_CLAIMS);
            if (workspaces.isEmpty()) return null;
            writeFence.requireAll(workspaces);
            CiLogFetchWorker.timeouts(jdbc);
            var rows = jdbc.query("""
                    WITH owned AS (
                        UPDATE ci_failure_cluster_jobs SET status='PROCESSING',attempts=attempts+1,claim_token=?,
                            lease_until=clock_timestamp()+interval '45 seconds'
                        WHERE failure_id=(
                            SELECT failure_id FROM ci_failure_cluster_jobs
                            WHERE attempts<? AND ((status='PENDING' AND next_attempt_at<=CURRENT_TIMESTAMP)
                                OR (status='PROCESSING' AND lease_until<=CURRENT_TIMESTAMP))
                            ORDER BY next_attempt_at,failure_id LIMIT 1 FOR UPDATE SKIP LOCKED
                        ) RETURNING *
                    )
                    SELECT r.workspace_id,r.id AS repository_id,p.id AS pipeline_id,o.failure_id,o.claim_token,
                           o.correlation_id,o.attempts,COALESCE(f.log_ready_at,f.created_at) AS queued_at
                    """ + SCOPE + " JOIN owned o ON o.failure_id=f.id", (rs, n) -> new Claim(
                    rs.getObject("workspace_id", UUID.class), rs.getObject("repository_id", UUID.class),
                    rs.getObject("pipeline_id", UUID.class), rs.getObject("failure_id", UUID.class),
                    rs.getObject("claim_token", UUID.class), rs.getObject("correlation_id", UUID.class),
                    rs.getInt("attempts"), rs.getTimestamp("queued_at").toInstant()), UUID.randomUUID(), MAX_CLAIMS);
            return rows.isEmpty() ? null : rows.getFirst();
        });
    }

    Evidence evidence(Claim claim) {
        return transactions.execute(status -> {
            CiLogFetchWorker.timeouts(jdbc);
            var rows = jdbc.query("""
                    SELECT f.normalized_hash,f.normalization_version,
                    """ + READABLE + " AS readable, CASE WHEN " + READABLE + " THEN f.raw_log_snippet END AS excerpt"
                    + SCOPE + OWNED, (rs, n) -> evidence(rs), claim.scope());
            return rows.isEmpty() ? null : rows.getFirst();
        });
    }

    private static Evidence evidence(ResultSet rs) throws SQLException {
        return new Evidence(rs.getString("normalized_hash"), rs.getObject("normalization_version", Integer.class),
                rs.getBoolean("readable"), rs.getString("excerpt"));
    }

    Assignment assign(Claim claim, Vector vector) {
        try {
            return transactions.execute(status -> assignInTransaction(claim, vector));
        } catch (LostClaim ignored) {
            return null;
        }
    }

    private Assignment assignInTransaction(Claim claim, Vector vector) {
        writeFence.require(claim.workspaceId());
        CiLogFetchWorker.timeouts(jdbc);
        // The namespace differs from the ingestion advisory lock. Hash collisions only serialize work.
        jdbc.query("SELECT pg_advisory_xact_lock(13724376,hashtext(CAST(? AS text)))", (rs, n) -> 1, claim.repositoryId());
        if (!lockRepository(claim.workspaceId(), claim.repositoryId())) return null;
        var rows = jdbc.query("""
                SELECT f.normalized_hash,f.normalization_version,f.cluster_id,
                """ + READABLE + " AS readable, NULL AS excerpt" + SCOPE + OWNED + " FOR UPDATE OF f, j",
                (rs, n) -> new LockedFailure(rs.getObject("cluster_id", UUID.class), evidence(rs)), claim.scope());
        if (rows.isEmpty()) return null;
        var failure = rows.getFirst();
        Evidence evidence = failure.evidence();
        if (failure.clusterId() != null || evidence.hash() == null || evidence.version() == null) {
            finishOwned(claim, failure.clusterId() == null ? "SKIPPED" : "ASSIGNED", 0);
            return new Assignment(false, null);
        }

        UUID exact = hashMatch(claim, evidence);
        if (vector != null && !evidence.readable()) throw new VectorUnavailable();
        Match match = vector == null ? null : vectorMatch(claim, vector, exact);
        UUID group = match != null ? match.clusterId() : exact;
        boolean created = group == null;
        if (created) {
            group = createCluster(claim.repositoryId(), vector);
        } else {
            updateClusterOnJoin(group, claim.repositoryId(), vector);
        }
        var method = created ? CiFailureMatchMethod.SEED
                : match == null ? CiFailureMatchMethod.STACK_HASH : CiFailureMatchMethod.VECTOR;
        writeAssignment(claim, group, method, match == null ? null : match.similarity(), vector);
        finishOwned(claim, "ASSIGNED", 0);
        return new Assignment(created, method);
    }

    private record LockedFailure(UUID clusterId, Evidence evidence) { }

    private UUID hashMatch(Claim claim, Evidence evidence) {
        var ids = jdbc.queryForList("""
                SELECT f.cluster_id
                """ + SCOPE + """
                JOIN ci_failure_clusters c ON c.id=f.cluster_id AND c.repository_id=r.id
                WHERE r.workspace_id=? AND r.id=? AND f.normalization_version=? AND f.normalized_hash=?
                ORDER BY f.assigned_at,f.id LIMIT 1
                """, UUID.class, claim.workspaceId(), claim.repositoryId(), evidence.version(), evidence.hash());
        return ids.isEmpty() ? null : ids.getFirst();
    }

    private Match vectorMatch(Claim claim, Vector vector, UUID exact) {
        String restrict = exact == null ? "" : " AND c.id = ?\n";
        var args = new ArrayList<Object>(exact == null ? 5 : 6);
        args.add(vector.value());
        args.add(claim.repositoryId());
        args.add(vector.modelKey());
        args.add(vector.dimensions());
        if (exact != null) args.add(exact);
        args.add(vector.value());
        try {
            var candidates = jdbc.query("""
                    SELECT c.id, 1.0 - (c.centroid <=> CAST(? AS vector)) AS similarity
                      FROM ci_failure_clusters c
                     WHERE c.repository_id = ?
                       AND c.centroid IS NOT NULL
                       AND c.centroid_model_key = ?
                       AND c.centroid_dimensions = ?
                    """ + restrict + """
                     ORDER BY c.centroid <=> CAST(? AS vector) ASC, c.id ASC
                     LIMIT 50
                    """, (rs, n) -> new Match(rs.getObject("id", UUID.class), score(rs)), args.toArray());
            Match best = null;
            for (Match candidate : candidates) {
                if (candidate.similarity() == null || !Double.isFinite(candidate.similarity())) continue;
                double sim = Math.max(-1.0, Math.min(1.0, candidate.similarity()));
                if (sim < threshold) continue;
                if (best == null || sim > best.similarity()
                        || (sim == best.similarity() && compareUuidUnsigned(candidate.clusterId(), best.clusterId()) < 0)) {
                    best = new Match(candidate.clusterId(), sim);
                }
            }
            return best;
        } catch (DataAccessException ignored) {
            // PostgreSQL aborts the transaction on an operator or timeout error.
            throw new VectorUnavailable();
        }
    }

    private UUID createCluster(UUID repositoryId, Vector vector) {
        if (vector == null || !database.vector()) {
            return jdbc.queryForObject("""
                    INSERT INTO ci_failure_clusters(repository_id, member_count, updated_at)
                    VALUES (?, 1, clock_timestamp()) RETURNING id
                    """, UUID.class, repositoryId);
        }
        try {
            return jdbc.queryForObject("""
                    INSERT INTO ci_failure_clusters(
                        repository_id, member_count, centroid_dimensions, centroid_model_key,
                        centroid, centroid_sum, updated_at
                    ) VALUES (?, 1, ?, ?, CAST(? AS vector), CAST(? AS vector), clock_timestamp())
                    RETURNING id
                    """, UUID.class, repositoryId, vector.dimensions(), vector.modelKey(), vector.value(), vector.value());
        } catch (DataAccessException ignored) {
            throw new VectorUnavailable();
        }
    }

    private void updateClusterOnJoin(UUID clusterId, UUID repositoryId, Vector vector) {
        if (vector == null || !database.vector()) {
            incrementMemberCountOnly(clusterId, repositoryId);
            return;
        }
        try {
            var stateRows = jdbc.query("""
                    SELECT centroid_dimensions, centroid_model_key, CAST(centroid_sum AS text) AS centroid_sum
                      FROM ci_failure_clusters
                     WHERE id = ? AND repository_id = ?
                     FOR UPDATE
                    """, (rs, n) -> new CentroidState(
                    rs.getObject("centroid_dimensions", Integer.class),
                    rs.getString("centroid_model_key"),
                    rs.getString("centroid_sum")), clusterId, repositoryId);
            if (stateRows.isEmpty()) throw new LostClaim();
            var state = stateRows.getFirst();
            if (state.sumLiteral() == null) {
                int updated = jdbc.update("""
                        UPDATE ci_failure_clusters
                           SET member_count = member_count + 1,
                               centroid_dimensions = ?,
                               centroid_model_key = ?,
                               centroid = CAST(? AS vector),
                               centroid_sum = CAST(? AS vector),
                               updated_at = clock_timestamp()
                         WHERE id = ? AND repository_id = ?
                        """, vector.dimensions(), vector.modelKey(), vector.value(), vector.value(),
                        clusterId, repositoryId);
                if (updated != 1) throw new LostClaim();
                return;
            }
            if (Integer.valueOf(vector.dimensions()).equals(state.dimensions())
                    && vector.modelKey().equals(state.modelKey())) {
                double[] existingSum = CiFailureClusterWorker.parseVectorPrefix(state.sumLiteral(), vector.dimensions());
                if (existingSum != null) {
                    double[] unit = vector.unitValues();
                    double[] newSum = new double[vector.dimensions()];
                    boolean finite = true;
                    for (int i = 0; i < newSum.length; i++) {
                        double component = existingSum[i] + unit[i];
                        if (!Double.isFinite(component) || !Float.isFinite((float) component)) {
                            finite = false;
                            break;
                        }
                        newSum[i] = component;
                    }
                    double[] newCentroid = finite ? CiFailureClusterWorker.l2Normalize(newSum) : null;
                    if (newCentroid != null) {
                        int updated = jdbc.update("""
                                UPDATE ci_failure_clusters
                                   SET member_count = member_count + 1,
                                       centroid = CAST(? AS vector),
                                       centroid_sum = CAST(? AS vector),
                                       updated_at = clock_timestamp()
                                 WHERE id = ? AND repository_id = ?
                                """, CiFailureClusterWorker.formatPaddedVector(newCentroid),
                                CiFailureClusterWorker.formatPaddedVector(newSum), clusterId, repositoryId);
                        if (updated != 1) throw new LostClaim();
                        return;
                    }
                }
            }
            // Incompatible model/dimension or degenerate zero-norm sum: keep existing centroid unchanged.
            incrementMemberCountOnly(clusterId, repositoryId);
        } catch (DataAccessException ignored) {
            throw new VectorUnavailable();
        }
    }

    private void incrementMemberCountOnly(UUID clusterId, UUID repositoryId) {
        int updated = jdbc.update("""
                UPDATE ci_failure_clusters
                   SET member_count = member_count + 1, updated_at = clock_timestamp()
                 WHERE id = ? AND repository_id = ?
                """, clusterId, repositoryId);
        if (updated != 1) throw new LostClaim();
    }

    private static int compareUuidUnsigned(UUID left, UUID right) {
        int msb = Long.compareUnsigned(left.getMostSignificantBits(), right.getMostSignificantBits());
        return msb != 0 ? msb : Long.compareUnsigned(left.getLeastSignificantBits(), right.getLeastSignificantBits());
    }

    private void writeAssignment(Claim claim, UUID group, CiFailureMatchMethod method, Double score, Vector vector) {
        if (vector == null) {
            jdbc.update("""
                    UPDATE ci_failures SET cluster_id=?,match_method=?,similarity=?,assigned_at=clock_timestamp()
                    WHERE id=?
                    """, group, method.name(), score, claim.failureId());
            return;
        }
        try {
            int updated = jdbc.update("""
                    UPDATE ci_failures f SET cluster_id=?,match_method=?,similarity=?,assigned_at=clock_timestamp(),
                        model_key=?,embedding=CAST(? AS vector)
                    WHERE id=? AND
                    """ + READABLE, group, method.name(), score, vector.modelKey(), vector.value(), claim.failureId());
            if (updated != 1) throw new VectorUnavailable();
        } catch (DataAccessException ignored) {
            throw new VectorUnavailable();
        }
    }

    boolean retry(Claim claim) {
        String state = claim.attempts() >= MAX_CLAIMS ? "FAILED" : "PENDING";
        Integer changed = transactions.execute(status -> {
            writeFence.require(claim.workspaceId());
            CiLogFetchWorker.timeouts(jdbc);
            return finish(claim, state, CiLogFetchWorker.backoff(claim.attempts()));
        });
        return changed != null && changed == 1 && state.equals("FAILED");
    }

    private void finishOwned(Claim claim, String state, long delay) {
        if (finish(claim, state, delay) != 1) throw new LostClaim();
    }

    private int finish(Claim claim, String state, long delay) {
        return jdbc.update("""
                UPDATE ci_failure_cluster_jobs SET status=?,claim_token=NULL,lease_until=NULL,
                    next_attempt_at=clock_timestamp()+(? * interval '1 second')
                WHERE failure_id=? AND status='PROCESSING' AND claim_token=? AND lease_until>clock_timestamp()
                """, state, delay, claim.failureId(), claim.token());
    }

    private boolean lockRepository(UUID workspace, UUID repository) {
        return !jdbc.queryForList("SELECT id FROM repositories WHERE workspace_id=? AND id=? FOR SHARE",
                UUID.class, workspace, repository).isEmpty();
    }

    void purge() {
        transactions.executeWithoutResult(status -> {
            String workspaceQuery = database.vector()
                    ? """
                            SELECT DISTINCT r.workspace_id FROM ci_failures f
                            JOIN ci_pipelines p ON p.id=f.pipeline_id
                            JOIN repositories r ON r.id=p.repository_id
                            WHERE f.embedding IS NOT NULL
                              AND (f.log_status<>'READY' OR f.log_expires_at<=CURRENT_TIMESTAMP)
                            UNION
                            SELECT DISTINCT r.workspace_id FROM ci_failure_clusters c
                            JOIN repositories r ON r.id=c.repository_id
                            WHERE NOT EXISTS (SELECT 1 FROM ci_failures f WHERE f.cluster_id=c.id)
                            ORDER BY workspace_id
                            """
                    : """
                            SELECT DISTINCT r.workspace_id FROM ci_failure_clusters c
                            JOIN repositories r ON r.id=c.repository_id
                            WHERE NOT EXISTS (SELECT 1 FROM ci_failures f WHERE f.cluster_id=c.id)
                            ORDER BY workspace_id
                            """;
            var workspaces = jdbc.queryForList(workspaceQuery, UUID.class);
            if (workspaces.isEmpty()) return;
            writeFence.requireAll(workspaces);
            CiLogFetchWorker.timeouts(jdbc);
            if (database.vector()) {
                jdbc.update("""
                        UPDATE ci_failures SET embedding=NULL,model_key=NULL
                        WHERE id IN (
                            SELECT id FROM ci_failures
                            WHERE embedding IS NOT NULL AND (log_status<>'READY' OR log_expires_at<=CURRENT_TIMESTAMP)
                            ORDER BY log_expires_at,id LIMIT 100 FOR UPDATE SKIP LOCKED
                        )
                        """);
            }
            jdbc.update("""
                    DELETE FROM ci_failure_clusters c WHERE c.id IN (
                        SELECT empty.id FROM ci_failure_clusters empty
                        WHERE NOT EXISTS (SELECT 1 FROM ci_failures f WHERE f.cluster_id=empty.id)
                        ORDER BY empty.id LIMIT 100 FOR UPDATE OF empty SKIP LOCKED
                    )
                    """);
        });
    }

    static CiFailureMatchMethod method(ResultSet rs) throws SQLException {
        String method = rs.getString("match_method");
        return method == null ? null : CiFailureMatchMethod.valueOf(method);
    }

    static Double score(ResultSet rs) throws SQLException {
        return rs.getObject("similarity", Double.class);
    }
}
