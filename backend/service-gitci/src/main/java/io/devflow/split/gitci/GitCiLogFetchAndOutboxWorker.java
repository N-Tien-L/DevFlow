package io.devflow.split.gitci;

import io.devflow.gitci.internal.CiClusterSignature;
import io.devflow.gitci.internal.CiEvidenceExtractor;
import io.devflow.gitci.internal.GitHubActionsLogs;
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
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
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
    private static final int MAX_NOT_FOUND = 3;
    private static final Duration LEASE_DURATION = Duration.ofSeconds(30);
    private static final Duration EXCERPT_TTL = Duration.ofHours(24);
    private static final Duration EVIDENCE_BUDGET = Duration.ofSeconds(1);

    private static final String REDACTED = "[REDACTED]";
    // Keep text redaction in sync with the monolith's CiLogSanitizer.
    private static final Pattern ANSI = Pattern.compile(
            "\u001b(?:\\][^\u0007\u001b]*(?:\u0007|\u001b\\\\)|\\[[0-?]*+[ -/]*+[@-~]|[@-_])");
    private static final Pattern CONTROLS = Pattern.compile("[\\p{Cc}\\p{Cf}&&[^\\n\\t]]");
    private static final Pattern AUTH_HEADER = Pattern.compile(
            "(?im)\\b(?:authorization|proxy-authorization|cookie|set-cookie)[^\\S\\n]*+:[^\\n]*+(?:\\n[ \\t]+[^\\n]*+)*");
    private static final Pattern AUTH_SCHEME = Pattern.compile("(?i)\\bbearer[^\\S\\n]++[^\\s,;'\"\\])]++"
            + "|\\bbasic +[A-Za-z0-9._~+/=-]{8,}+");
    private static final Pattern TOKEN = Pattern.compile("(?i)\\b(?:github_pat_[a-z0-9_-]++|gh[pousr]_[a-z0-9_]{8,}+"
            + "|glpat-[a-z0-9_-]{8,}+|sk[-_][a-z0-9_-]{10,}+|(?:xox[bpars]-|hf_|AKIA|ASIA)[a-z0-9_-]{12,}+)"
            + "|\\beyJ[a-z0-9_-]{8,}+\\.eyJ[a-z0-9_-]{8,}+\\.[a-z0-9_-]{8,}+");
    private static final Pattern PRIVATE_KEY = Pattern.compile(
            "(?is)-----BEGIN[ \\t]+[A-Z0-9_ -]{0,40}PRIVATE[ \\t]+KEY-----.*?"
                    + "(?:-----END[ \\t]+[A-Z0-9_ -]{0,40}PRIVATE[ \\t]+KEY-----|\\z)");
    private static final Pattern ASSIGNMENT = assignment("");
    private static final Pattern ASSIGNMENT_NOT_PLACE = assignment(CiEvidenceExtractor.NOT_A_PLACE);
    private static final Pattern URL = Pattern.compile("(?i)\\b[a-z][a-z0-9+.-]{0,15}://[^\\s<>\"']++");
    private static final Pattern EMAIL = Pattern.compile("(?i)\\b[a-z0-9._%+-]{1,64}@[a-z0-9.-]{1,253}\\.[a-z]{2,24}\\b");
    private static final Pattern LABELED_PII = Pattern.compile(
            "(?im)\\b(?:phone(?:_number)?|social[_ -]?security(?:[_ -]?number)?|ssn|home[_ -]?address)"
                    + "[\"']?[^\\S\\n]*+[:=][^\\n]*");

    @FunctionalInterface
    public interface GitCiLogFetcher {
        String fetchRawLog(
                UUID repositoryId, String remoteRepoId, String providerRunId, int runAttempt, String commitSha)
                throws Exception;

        /** {@code live} tells whether this job may still read the repository. {@code secrets} must not be returned. */
        default GitHubActionsLogs.Log fetch(GitHubActionsLogs.Run run, List<String> secrets, BooleanSupplier live)
                throws Exception {
            return new GitHubActionsLogs.Log(fetchRawLog(run.repositoryId(), run.remoteRepoId(), run.runId(), run.attempt(),
                    run.commitSha()), null);
        }
    }

    private final DataSource gitciDataSource;
    private final GitCiLogFetcher logFetcher;
    private final byte[] bindingEncryptionKey;
    private final Consumer<String> evidenceOutcomes;

    /** Compatibility for package-local fixtures. Applies pattern redaction without binding credentials. */
    GitCiLogFetchAndOutboxWorker(DataSource gitciDataSource, GitCiLogFetcher logFetcher) {
        this.gitciDataSource = gitciDataSource;
        this.logFetcher = logFetcher;
        this.bindingEncryptionKey = null;
        this.evidenceOutcomes = null;
    }

    public GitCiLogFetchAndOutboxWorker(
            DataSource gitciDataSource, GitCiLogFetcher logFetcher, byte[] bindingEncryptionKey) {
        this(gitciDataSource, logFetcher, bindingEncryptionKey, null);
    }

    /** @param evidenceOutcomes counts what became of the evidence of each log, or null to take no evidence */
    public GitCiLogFetchAndOutboxWorker(DataSource gitciDataSource, GitCiLogFetcher logFetcher,
            byte[] bindingEncryptionKey, Consumer<String> evidenceOutcomes) {
        if (bindingEncryptionKey == null || bindingEncryptionKey.length != 32) {
            throw new IllegalArgumentException("32-byte AES-256 encryption key is required");
        }
        this.gitciDataSource = gitciDataSource;
        this.logFetcher = logFetcher;
        this.bindingEncryptionKey = bindingEncryptionKey.clone();
        this.evidenceOutcomes = evidenceOutcomes;
    }

    private record ClaimedJob(
            UUID pipelineId,
            UUID failureId,
            UUID repositoryId,
            UUID workspaceId,
            String remoteRepoId,
            String repositoryUrl,
            String repoName,
            String providerRunId,
            int runAttempt,
            String commitSha,
            UUID claimToken,
            int attempts,
            String currentSecretEnvelope,
            String previousSecretEnvelope,
            int notFoundAttempts) {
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
        long started = System.nanoTime();
        ClaimedJob job = claimNextJob(now);
        if (job == null) {
            return false;
        }

        List<String> bindingSecrets;
        try {
            bindingSecrets = bindingSecrets(job);
        } catch (IllegalStateException redactionUnavailable) {
            recordJobFailure(job, now, "REDACTION_UNAVAILABLE");
            return true;
        }

        // External provider I/O strictly OUTSIDE any database transaction
        GitHubActionsLogs.Log fetched;
        try {
            fetched = logFetcher.fetch(new GitHubActionsLogs.Run(job.repositoryId(), job.remoteRepoId(),
                    job.repositoryUrl(), job.providerRunId(), job.runAttempt(), job.commitSha()), bindingSecrets,
                    () -> mayStillRead(job));
            if (fetched.text() == null || fetched.text().isBlank()) {
                throw new IllegalStateException("PROVIDER_EMPTY_LOG");
            }
        } catch (GitHubActionsLogs.Unavailable refused) {
            boolean gone = refused.notFound() && job.notFoundAttempts() + 1 >= MAX_NOT_FOUND;
            recordJobFailure(job, after(now, started), refused.code(), gone ? "UNAVAILABLE" : refused.finalStatus(),
                    refused.delaySeconds(job.attempts()), refused.notFound(), refused.asked());
            return true;
        } catch (Exception providerFailure) {
            recordJobFailure(job, after(now, started), "PROVIDER_UNAVAILABLE");
            return true;
        }

        String rawLog = fetched.text();
        List<Pattern> secrets = bindingSecrets.stream().map(GitCiLogFetchAndOutboxWorker::secretPattern).toList();
        String redacted = redact(rawLog, secrets, ASSIGNMENT);
        var evidence = evidenceOutcomes == null ? null : evidence(fetched, secrets);
        String sanitized = boundExcerpt(redacted);
        byte[] utf8 = sanitized.getBytes(StandardCharsets.UTF_8);
        String digest = sha256Hex(utf8);
        boolean truncated = sanitized.length() < redacted.length()
                || rawLog.getBytes(StandardCharsets.UTF_8).length > MAX_EXCERPT_BYTES;
        UUID eventId = UUID.randomUUID();
        UUID correlationId = UUID.randomUUID();
        Instant expiresAt = now.plus(EXCERPT_TTL);
        // Kept with the failure, because the text may be gone before the failure is grouped.
        var signature = CiClusterSignature.extract(sanitized);

        try (Connection conn = gitciDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                if (!holdsClaim(conn, job)) {
                    conn.rollback();
                    return true;
                }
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
                            evidence = ?,
                            normalized_hash = ?,
                            normalization_version = ?,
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
                    ps.setString(9, evidence == null ? null : CiEvidenceExtractor.toJson(evidence.facts()));
                    ps.setString(10, signature == null ? null : signature.hash());
                    ps.setObject(11, signature == null ? null : signature.version(), java.sql.Types.INTEGER);
                    ps.setTimestamp(12, Timestamp.from(now));
                    ps.setObject(13, job.failureId());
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
        if (evidence != null) evidenceOutcomes.accept(evidence.outcome());
        return true;
    }

    /** A log from GitHub is already cut, so its evidence comes with it. A local file is still whole. */
    private static CiEvidenceExtractor.Result evidence(GitHubActionsLogs.Log log, List<Pattern> secrets) {
        if (log.evidence() != null) {
            return new CiEvidenceExtractor.Result(CiEvidenceExtractor.clean(log.evidence().facts(),
                    text -> redact(text, secrets, ASSIGNMENT_NOT_PLACE)), log.evidence().outcome());
        }
        var extractor = new CiEvidenceExtractor(System.nanoTime() + EVIDENCE_BUDGET.toNanos());
        extractor.read(null, redact(log.text(), secrets, ASSIGNMENT_NOT_PLACE));
        return extractor.result();
    }

    private static Pattern assignment(String guard) {
        return Pattern.compile("(?i)\\b[a-z0-9_.-]{0,64}"
                + "(?:token|password|passwd|secret|api[_-]?key|credential|private[_-]?key)"
                + "[a-z0-9_.-]{0,32}[\"']?[^\\S\\n]*+" + guard + "[:=][^\\S\\n]*+"
                + "(?:\"[^\"\\n]*+\"?|'[^'\\n]*+'?|[^\\s,;]+)");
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
                               r.remote_repo_id, r.name, p.pipeline_id, p.run_attempt, p.commit_sha, j.attempts,
                               r.webhook_secret_ciphertext, r.previous_webhook_secret_ciphertext,
                               r.repository_url, j.not_found_attempts
                        FROM ci_log_fetch_jobs j
                        JOIN ci_pipelines p ON p.id = j.pipeline_id
                        JOIN repositories r ON r.id = p.repository_id
                        WHERE r.disconnected_at IS NULL
                          AND ((j.status = 'PENDING' AND j.next_attempt_at <= ?)
                           OR (j.status = 'PROCESSING' AND j.lease_until <= ?))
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
                                    rs.getString(13),
                                    rs.getString(6),
                                    rs.getString(7),
                                    rs.getInt(8),
                                    rs.getString(9),
                                    claimToken,
                                    rs.getInt(10) + 1,
                                    rs.getString(11),
                                    rs.getString(12),
                                    rs.getInt(14));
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

    /** Asked between requests to the provider, so it opens no transaction that could stay open. */
    private boolean mayStillRead(ClaimedJob job) {
        try (Connection conn = gitciDataSource.getConnection(); PreparedStatement ps = conn.prepareStatement("""
                SELECT 1 FROM ci_log_fetch_jobs j
                JOIN ci_pipelines p ON p.id = j.pipeline_id
                JOIN repositories r ON r.id = p.repository_id
                WHERE j.pipeline_id = ? AND j.claim_token = ? AND r.disconnected_at IS NULL
                  AND r.remote_repo_id = ? AND r.repository_url = ?
                """)) {
            ps.setObject(1, job.pipelineId());
            ps.setObject(2, job.claimToken());
            ps.setString(3, job.remoteRepoId());
            ps.setString(4, job.repositoryUrl());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException unknown) {
            // Stops this attempt. A "no" would end the job for good.
            throw new IllegalStateException("The claim could not be checked");
        }
    }

    /** Locks the repository before the job, like a disconnect does, and keeps both until the caller commits. */
    private static boolean holdsClaim(Connection conn, ClaimedJob job) throws SQLException {
        return locksRow(conn, "SELECT 1 FROM repositories WHERE id = ? AND disconnected_at IS NULL FOR SHARE",
                        job.repositoryId())
                && locksRow(conn, "SELECT 1 FROM ci_log_fetch_jobs WHERE pipeline_id = ? AND claim_token = ? FOR UPDATE",
                        job.pipelineId(), job.claimToken());
    }

    private static boolean locksRow(Connection conn, String query, UUID... keys) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(query)) {
            for (int i = 0; i < keys.length; i++) {
                ps.setObject(i + 1, keys[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** A wait that GitHub asks for begins with its answer, not with the run that asked. */
    private static Instant after(Instant start, long since) {
        return start.plusNanos(System.nanoTime() - since);
    }

    private void recordJobFailure(ClaimedJob job, Instant now, String errorCode) throws SQLException {
        recordJobFailure(job, now, errorCode, null, 0, false, true);
    }

    /** A {@code finalStatus} ends the job at once. An attempt that is not {@code counted} is given back. */
    private void recordJobFailure(ClaimedJob job, Instant now, String errorCode, String finalStatus, long delaySeconds,
            boolean notFound, boolean counted) throws SQLException {
        boolean exhausted = finalStatus != null || counted && job.attempts() >= MAX_ATTEMPTS;
        Instant nextAttempt = now.plusSeconds(Math.max(delaySeconds, Math.min(300, 1L << Math.min(job.attempts(), 8))));
        try (Connection conn = gitciDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                if (!holdsClaim(conn, job)) {
                    conn.rollback();
                    return;
                }
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE ci_log_fetch_jobs
                        SET status = ?, claim_token = NULL, lease_until = NULL,
                            next_attempt_at = ?, error_code = ?,
                            not_found_attempts = not_found_attempts + ?, attempts = attempts - ?
                        WHERE pipeline_id = ? AND claim_token = ?
                        """)) {
                    ps.setString(1, exhausted ? "FAILED" : "PENDING");
                    ps.setTimestamp(2, Timestamp.from(nextAttempt));
                    ps.setString(3, errorCode);
                    ps.setInt(4, notFound ? 1 : 0);
                    ps.setInt(5, counted ? 0 : 1);
                    ps.setObject(6, job.pipelineId());
                    ps.setObject(7, job.claimToken());
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE ci_failures
                        SET log_status = ?, log_error_code = ?, updated_at = ?
                        WHERE id = ?
                        """)) {
                    ps.setString(1, finalStatus != null ? finalStatus : exhausted ? "FAILED" : "RETRY_WAIT");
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

    private List<String> bindingSecrets(ClaimedJob job) {
        if (bindingEncryptionKey == null) {
            return List.of();
        }
        if (job.currentSecretEnvelope() == null) {
            throw new IllegalStateException("Managed binding secret is required for log redaction");
        }
        return Stream.of(job.currentSecretEnvelope(), job.previousSecretEnvelope())
                .filter(Objects::nonNull)
                .map(envelope -> GitCiOfflineBindingCommand.decryptCanonicalEnvelope(
                        job.repositoryId(), envelope, bindingEncryptionKey))
                .map(GitCiLogFetchAndOutboxWorker::normalizeLogText)
                .sorted(Comparator.comparingInt(String::length).reversed())
                .distinct()
                .peek(credential -> {
                    if (credential.isBlank()) {
                        throw new IllegalStateException("Binding secret is unavailable for log redaction");
                    }
                })
                .toList();
    }

    private static Pattern secretPattern(String credential) {
        return Pattern.compile(credential.codePoints().mapToObj(c -> Pattern.quote(Character.toString(c)))
                .collect(Collectors.joining("[\\n\\t]{0,2}")));
    }

    public static String sanitizeAndBound(String raw) {
        return boundExcerpt(redact(raw, List.of(), ASSIGNMENT));
    }

    private static String normalizeLogText(String raw) {
        String clean = ANSI.matcher(raw).replaceAll("");
        return CONTROLS.matcher(clean.replace("\r\n", "\n").replace('\r', '\n')).replaceAll("");
    }

    private static String redact(String raw, List<Pattern> bindingSecrets, Pattern assignment) {
        String clean = normalizeLogText(raw);
        for (Pattern credential : bindingSecrets) {
            clean = credential.matcher(clean).replaceAll(REDACTED);
        }
        clean = PRIVATE_KEY.matcher(clean).replaceAll(REDACTED);
        clean = AUTH_HEADER.matcher(clean).replaceAll(REDACTED);
        clean = AUTH_SCHEME.matcher(clean).replaceAll(REDACTED);
        clean = TOKEN.matcher(clean).replaceAll(REDACTED);
        clean = assignment.matcher(clean).replaceAll(REDACTED);
        clean = LABELED_PII.matcher(clean).replaceAll(REDACTED);
        clean = URL.matcher(clean).replaceAll(match -> {
            String url = match.group();
            return url.indexOf('@') >= 0 || url.indexOf('?') >= 0 || url.indexOf('#') >= 0
                    ? "[REDACTED URL]" : Matcher.quoteReplacement(url);
        });
        return EMAIL.matcher(clean).replaceAll(REDACTED);
    }

    private static String boundExcerpt(String redacted) {
        byte[] bytes = redacted.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= MAX_EXCERPT_BYTES) {
            return redacted;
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
