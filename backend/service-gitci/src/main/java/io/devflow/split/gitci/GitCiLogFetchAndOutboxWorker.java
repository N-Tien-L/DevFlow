package io.devflow.split.gitci;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.sql.DataSource;

/**
 * T-085 D5 Task 7.2: Asynchronous CI log fetch worker + {@code ci_failure_event_outbox} +
 * {@code ci_failure_cluster_jobs} producer.
 *
 * <p>Runs strictly outside the webhook HTTP request path: an external GitHub Actions outage or
 * timeout only backs off {@code ci_log_fetch_jobs} and NEVER blocks webhook 204 acknowledgement.
 * Never performs external network I/O inside a JDBC write transaction.
 */
public final class GitCiLogFetchAndOutboxWorker {

    public static final int MAX_EXCERPT_BYTES = 16_384;
    private static final int MAX_ATTEMPTS = 8;
    private static final Duration LEASE_DURATION = Duration.ofSeconds(30);
    private static final Duration EXCERPT_TTL = Duration.ofHours(24);

    private static final Pattern BEARER = Pattern.compile("(?i)\\bbearer[^\\S\\n]++[^\\s,;'\"\\])]++");
    private static final Pattern AUTH_HEADER = Pattern.compile("(?im)\\b(?:authorization|cookie)[^\\S\\n]*+:[^\\n]*+");
    private static final Pattern API_KEYS = Pattern.compile(
            "(?i)\\b(?:github_pat_[a-z0-9_]++|gh[pousr]_[a-z0-9_]{8,}+|glpat-[a-z0-9_-]{8,}+|sk-[a-z0-9_-]{10,}+|AKIA[0-9A-Z]{12,}+)\\b");
    private static final Pattern PRIVATE_KEY = Pattern.compile(
            "(?is)-----BEGIN[ \\t]+[A-Z0-9_-]*[ \\t]*PRIVATE[ \\t]+KEY-----.*?(?:-----END[ \\t]+[A-Z0-9_-]*[ \\t]*PRIVATE[ \\t]+KEY-----|\\z)");

    @FunctionalInterface
    public interface GitCiLogFetcher {
        String fetchRawLog(
                UUID repositoryId, String remoteRepoId, String providerRunId, int runAttempt, String commitSha)
                throws Exception;
    }

    private final DataSource gitciDataSource;
    private final GitCiLogFetcher logFetcher;

    public GitCiLogFetchAndOutboxWorker(DataSource gitciDataSource, GitCiLogFetcher logFetcher) {
        this.gitciDataSource = gitciDataSource;
        this.logFetcher = logFetcher;
    }

    private record ClaimedJob(
            UUID pipelineId,
            UUID failureId,
            UUID repositoryId,
            UUID workspaceId,
            String remoteRepoId,
            String repoName,
            String providerRunId,
            int runAttempt,
            String commitSha,
            UUID claimToken,
            int attempts) {
    }

    /**
     * Claims at most one pending {@code ci_log_fetch_jobs} row, fetches the log OUTSIDE any DB
     * transaction, sanitizes it, and atomically writes {@code ci_failures},
     * {@code ci_failure_event_outbox}, {@code split_transport_deliveries} ({@code ai}), and
     * {@code ci_failure_cluster_jobs} ({@code PENDING}).
     *
     * @return {@code true} if a job was claimed and processed (or backed off on provider error).
     */
    public boolean runOne(Instant now) throws SQLException {
        ClaimedJob job = claimNextJob(now);
        if (job == null) {
            return false;
        }

        // External provider I/O strictly OUTSIDE any database transaction
        String rawLog;
        try {
            rawLog = logFetcher.fetchRawLog(
                    job.repositoryId(), job.remoteRepoId(), job.providerRunId(), job.runAttempt(), job.commitSha());
            if (rawLog == null || rawLog.isBlank()) {
                throw new IllegalStateException("PROVIDER_EMPTY_LOG");
            }
        } catch (Exception providerFailure) {
            recordJobFailure(job, now, "PROVIDER_UNAVAILABLE");
            return true;
        }

        String sanitized = sanitizeAndBound(rawLog);
        byte[] utf8 = sanitized.getBytes(StandardCharsets.UTF_8);
        String digest = sha256Hex(utf8);
        boolean truncated = rawLog.getBytes(StandardCharsets.UTF_8).length > MAX_EXCERPT_BYTES;
        UUID eventId = UUID.randomUUID();
        UUID correlationId = UUID.randomUUID();
        Instant expiresAt = now.plus(EXCERPT_TTL);

        try (Connection conn = gitciDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE ci_failures
                        SET raw_log_snippet = ?,
                            raw_log_reference = ?,
                            log_status = 'READY',
                            log_error_code = NULL,
                            log_ready_at = ?,
                            log_expires_at = ?,
                            log_truncated = ?,
                            log_bytes = ?,
                            log_digest = ?,
                            log_event_id = ?,
                            updated_at = ?
                        WHERE id = ?
                        """)) {
                    ps.setString(1, sanitized);
                    ps.setString(2, "ci-log:" + job.failureId());
                    ps.setTimestamp(3, Timestamp.from(now));
                    ps.setTimestamp(4, Timestamp.from(expiresAt));
                    ps.setBoolean(5, truncated);
                    ps.setInt(6, utf8.length);
                    ps.setString(7, digest);
                    ps.setObject(8, eventId);
                    ps.setTimestamp(9, Timestamp.from(now));
                    ps.setObject(10, job.failureId());
                    ps.executeUpdate();
                }

                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO ci_failure_event_outbox (
                            id, pipeline_id, failure_id, repository_id, workspace_id,
                            provider_run_id, run_attempt, repo, commit_sha, occurred_at, status
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING')
                        ON CONFLICT (pipeline_id) DO NOTHING
                        """)) {
                    ps.setObject(1, eventId);
                    ps.setObject(2, job.pipelineId());
                    ps.setObject(3, job.failureId());
                    ps.setObject(4, job.repositoryId());
                    ps.setObject(5, job.workspaceId());
                    ps.setString(6, job.providerRunId());
                    ps.setInt(7, job.runAttempt());
                    ps.setString(8, job.repoName());
                    ps.setString(9, job.commitSha());
                    ps.setTimestamp(10, Timestamp.from(now));
                    if (ps.executeUpdate() > 0) {
                        long seq = SplitGitHubWebhookService.nextSequence(
                                conn, "gitci", job.workspaceId(), job.pipelineId(), "ai");
                        SplitGitHubWebhookService.insertDeliveryRow(conn, eventId, "ai", seq);
                    }
                }

                // Queue GitCI-local failure clustering job (V38/V44) — no synchronous AI call!
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO ci_failure_cluster_jobs (
                            failure_id, event_id, correlation_id, status, next_attempt_at
                        ) VALUES (?, ?, ?, 'PENDING', ?)
                        ON CONFLICT (failure_id) DO NOTHING
                        """)) {
                    ps.setObject(1, job.failureId());
                    ps.setObject(2, eventId);
                    ps.setObject(3, correlationId);
                    ps.setTimestamp(4, Timestamp.from(now));
                    ps.executeUpdate();
                }

                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE ci_log_fetch_jobs
                        SET status = 'DONE', claim_token = NULL, lease_until = NULL, error_code = NULL
                        WHERE pipeline_id = ? AND claim_token = ?
                        """)) {
                    ps.setObject(1, job.pipelineId());
                    ps.setObject(2, job.claimToken());
                    ps.executeUpdate();
                }

                conn.commit();
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        }
        return true;
    }

    private ClaimedJob claimNextJob(Instant now) throws SQLException {
        UUID claimToken = UUID.randomUUID();
        Instant leaseUntil = now.plus(LEASE_DURATION);
        try (Connection conn = gitciDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                ClaimedJob found = null;
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT j.pipeline_id, j.failure_id, p.repository_id, r.workspace_id,
                               r.remote_repo_id, r.name, p.pipeline_id, p.run_attempt, p.commit_sha, j.attempts
                        FROM ci_log_fetch_jobs j
                        JOIN ci_pipelines p ON p.id = j.pipeline_id
                        JOIN repositories r ON r.id = p.repository_id
                        WHERE (j.status = 'PENDING' AND j.next_attempt_at <= ?)
                           OR (j.status = 'PROCESSING' AND j.lease_until <= ?)
                        ORDER BY j.next_attempt_at ASC
                        FOR UPDATE OF j SKIP LOCKED
                        LIMIT 1
                        """)) {
                    ps.setTimestamp(1, Timestamp.from(now));
                    ps.setTimestamp(2, Timestamp.from(now));
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            found = new ClaimedJob(
                                    rs.getObject(1, UUID.class),
                                    rs.getObject(2, UUID.class),
                                    rs.getObject(3, UUID.class),
                                    rs.getObject(4, UUID.class),
                                    rs.getString(5),
                                    rs.getString(6),
                                    rs.getString(7),
                                    rs.getInt(8),
                                    rs.getString(9),
                                    claimToken,
                                    rs.getInt(10) + 1);
                        }
                    }
                }
                if (found == null) {
                    conn.commit();
                    return null;
                }
                try (PreparedStatement upd = conn.prepareStatement("""
                        UPDATE ci_log_fetch_jobs
                        SET status = 'PROCESSING', claim_token = ?, lease_until = ?, attempts = ?
                        WHERE pipeline_id = ?
                        """)) {
                    upd.setObject(1, claimToken);
                    upd.setTimestamp(2, Timestamp.from(leaseUntil));
                    upd.setInt(3, Math.min(found.attempts(), MAX_ATTEMPTS));
                    upd.setObject(4, found.pipelineId());
                    upd.executeUpdate();
                }
                conn.commit();
                return found;
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    private void recordJobFailure(ClaimedJob job, Instant now, String errorCode) throws SQLException {
        boolean exhausted = job.attempts() >= MAX_ATTEMPTS;
        Instant nextAttempt = now.plusSeconds(Math.min(300, 1L << Math.min(job.attempts(), 8)));
        try (Connection conn = gitciDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE ci_log_fetch_jobs
                        SET status = ?, claim_token = NULL, lease_until = NULL,
                            next_attempt_at = ?, error_code = ?
                        WHERE pipeline_id = ? AND claim_token = ?
                        """)) {
                    ps.setString(1, exhausted ? "FAILED" : "PENDING");
                    ps.setTimestamp(2, Timestamp.from(nextAttempt));
                    ps.setString(3, errorCode);
                    ps.setObject(4, job.pipelineId());
                    ps.setObject(5, job.claimToken());
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE ci_failures
                        SET log_status = ?, log_error_code = ?, updated_at = ?
                        WHERE id = ?
                        """)) {
                    ps.setString(1, exhausted ? "FAILED" : "RETRY_WAIT");
                    ps.setString(2, errorCode);
                    ps.setTimestamp(3, Timestamp.from(now));
                    ps.setObject(4, job.failureId());
                    ps.executeUpdate();
                }
                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    public static String sanitizeAndBound(String raw) {
        String s = PRIVATE_KEY.matcher(raw).replaceAll("[REDACTED]");
        s = AUTH_HEADER.matcher(s).replaceAll("[REDACTED]");
        s = BEARER.matcher(s).replaceAll("[REDACTED]");
        s = API_KEYS.matcher(s).replaceAll("[REDACTED]");
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= MAX_EXCERPT_BYTES) {
            return s;
        }
        int end = MAX_EXCERPT_BYTES;
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) {
            end--;
        }
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
