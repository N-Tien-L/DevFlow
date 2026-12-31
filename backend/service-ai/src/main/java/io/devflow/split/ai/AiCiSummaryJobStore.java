package io.devflow.split.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.analysis.CiAnalysisStore;
import io.devflow.ai.internal.ci.CiFailureSummarizerService;
import io.devflow.split.contract.transport.ReplayAuthorization;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

final class AiCiSummaryJobStore {
    private static final int READ_LIMIT = 5;
    private static final int RECONCILIATION_DELAY_SECONDS = 60;
    private final DataSource data;
    private final JdbcTemplate jdbc;
    private final JdbcSplitTransportStore transport;
    private final ObjectMapper json;

    record Job(AiCiSummaryJobs.Signal signal, UUID attemptKey, UUID claimToken, int readAttempts) {}

    AiCiSummaryJobStore(DataSource data, JdbcSplitTransportStore transport, ObjectMapper json) {
        this.data = data;
        this.jdbc = new JdbcTemplate(data);
        jdbc.setQueryTimeout(4);
        this.transport = transport;
        this.json = json;
    }

    void enqueue(Connection conn, AiCiSummaryJobs.Signal signal, Instant now) throws SQLException {
        try (var statement = conn.prepareStatement("""
                INSERT INTO split_ai_ci_summary_jobs (
                    workspace_id, pipeline_id, failure_id, provider_run_id, run_attempt, repo, commit_sha,
                    correlation_id, cause_id, state, next_attempt_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?)
                ON CONFLICT (workspace_id, pipeline_id) DO NOTHING
                """)) {
            statement.setObject(1, signal.workspaceId());
            statement.setObject(2, signal.pipelineId());
            statement.setObject(3, signal.failureId());
            statement.setString(4, signal.providerRunId());
            statement.setInt(5, signal.runAttempt());
            statement.setString(6, signal.repo());
            statement.setString(7, signal.commitSha());
            statement.setObject(8, signal.correlationId());
            statement.setObject(9, signal.causeId());
            statement.setTimestamp(10, Timestamp.from(now));
            statement.executeUpdate();
        }
    }

    Job claimPending(Instant now) {
        return jdbc.query("""
                WITH due AS (
                    SELECT workspace_id, pipeline_id FROM split_ai_ci_summary_jobs
                    WHERE state = 'PENDING' AND next_attempt_at <= ?
                    ORDER BY next_attempt_at, workspace_id, pipeline_id LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE split_ai_ci_summary_jobs job
                SET state = 'READING', read_attempts = job.read_attempts + 1, claim_token = ?,
                    lease_until = ?
                FROM due WHERE (job.workspace_id, job.pipeline_id) = (due.workspace_id, due.pipeline_id)
                RETURNING job.*
                """, rows -> rows.next() ? job(rows) : null,
                Timestamp.from(now), UUID.randomUUID(), Timestamp.from(now.plusSeconds(30)));
    }

    void recoverExpired(Instant now) {
        jdbc.update("""
                UPDATE split_ai_ci_summary_jobs
                SET state = CASE WHEN state = 'IN_FLIGHT' THEN 'UNCERTAIN'
                                 WHEN read_attempts >= ? THEN 'EXCERPT_UNAVAILABLE'
                                 ELSE 'PENDING' END,
                    claim_token = NULL, lease_until = NULL, next_attempt_at = ?
                WHERE state IN ('READING', 'IN_FLIGHT') AND lease_until <= ?
                """, READ_LIMIT, Timestamp.from(now), Timestamp.from(now));
    }

    Job claimReconciliation(String provider, Instant now) {
        return jdbc.query("""
                WITH due AS (
                    SELECT workspace_id, pipeline_id FROM split_ai_ci_summary_jobs
                    WHERE state = 'UNCERTAIN' AND provider_id = ? AND next_attempt_at <= ?
                    ORDER BY next_attempt_at, workspace_id, pipeline_id LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE split_ai_ci_summary_jobs job SET next_attempt_at = ?
                FROM due WHERE (job.workspace_id, job.pipeline_id) = (due.workspace_id, due.pipeline_id)
                RETURNING job.*
                """, rows -> rows.next() ? job(rows) : null, provider, Timestamp.from(now),
                Timestamp.from(now.plusSeconds(RECONCILIATION_DELAY_SECONDS)));
    }

    void retryRead(Job job, Instant now) {
        String state = job.readAttempts() >= READ_LIMIT ? "EXCERPT_UNAVAILABLE" : "PENDING";
        jdbc.update("""
                UPDATE split_ai_ci_summary_jobs
                SET state = ?, claim_token = NULL, lease_until = NULL, next_attempt_at = ?
                WHERE attempt_key = ? AND claim_token = ? AND state = 'READING'
                """, state, Timestamp.from(now.plusSeconds(1L << job.readAttempts())), job.attemptKey(), job.claimToken());
    }

    void rejectExcerpt(Job job) {
        jdbc.update("""
                UPDATE split_ai_ci_summary_jobs SET state = 'EXCERPT_UNAVAILABLE', claim_token = NULL, lease_until = NULL
                WHERE attempt_key = ? AND claim_token = ? AND state = 'READING'
                """, job.attemptKey(), job.claimToken());
    }

    /** The owner no longer releases the excerpt, so the answer is dropped. */
    void withdraw(Job job, boolean reconciled) {
        jdbc.update("""
                UPDATE split_ai_ci_summary_jobs SET state = 'EXCERPT_UNAVAILABLE', claim_token = NULL, lease_until = NULL
                WHERE attempt_key = ? AND ((? AND state = 'UNCERTAIN') OR (state = 'IN_FLIGHT' AND claim_token = ?))
                """, job.attemptKey(), reconciled, job.claimToken());
    }

    /** The finished job of a run whose summary is still the fallback text, or null. */
    AiCiSummaryJobs.Signal withFallback(UUID workspace, UUID pipeline) {
        return jdbc.query("""
                SELECT job.* FROM split_ai_ci_summary_jobs job JOIN ai_ci_summaries summary
                  ON summary.workspace_id = job.workspace_id AND summary.pipeline_id = job.pipeline_id::text
                WHERE job.workspace_id = ? AND job.pipeline_id = ? AND job.state = 'COMPLETE'
                  AND summary.source = 'FALLBACK' AND summary.summary_markdown = ?
                """, rows -> rows.next() ? job(rows).signal() : null, workspace, pipeline,
                CiFailureSummarizerService.FALLBACK_SUMMARY);
    }

    /** Only the text changes: the event of the first summary was already sent. */
    void replaceFallback(AiCiSummaryJobs.Signal signal, String summary, Instant now) {
        jdbc.update("""
                UPDATE ai_ci_summaries SET summary_markdown = ?, source = 'LLM', updated_at = ?
                WHERE workspace_id = ? AND pipeline_id = ? AND source = 'FALLBACK' AND summary_markdown = ?
                """, summary, Timestamp.from(now), signal.workspaceId(), signal.pipelineId().toString(),
                CiFailureSummarizerService.FALLBACK_SUMMARY);
    }

    /** For the gauge, which asks every few seconds and needs no job. */
    int countUncertain() {
        return jdbc.queryForObject("SELECT count(*) FROM split_ai_ci_summary_jobs WHERE state = 'UNCERTAIN'",
                Integer.class);
    }

    List<Job> uncertainJobs() {
        return jdbc.query("SELECT * FROM split_ai_ci_summary_jobs WHERE state = 'UNCERTAIN' ORDER BY next_attempt_at",
                (row, number) -> job(row));
    }

    /**
     * Applies and audits an operator's decision about one uncertain job. A new attempt gets a new key, so a decision
     * cannot be used twice. A refusal is audited also when there is no such job. Returns false when an allowed decision
     * finds no uncertain job.
     */
    boolean resolve(UUID attempt, String outcome, ReplayAuthorization auth) throws SQLException {
        Instant now = auth.requestedAt();
        try (var conn = data.getConnection()) {
            conn.setAutoCommit(false);
            try {
                Job job = null;
                try (var find = conn.prepareStatement("""
                        SELECT * FROM split_ai_ci_summary_jobs WHERE attempt_key = ? AND state = 'UNCERTAIN' FOR UPDATE
                        """)) {
                    find.setObject(1, attempt);
                    try (var rows = find.executeQuery()) {
                        if (rows.next()) job = job(rows);
                    }
                }
                if (job == null && !outcome.endsWith("DENIED_403")) {
                    conn.rollback();
                    return false;
                }
                if (outcome.endsWith("PAY_AGAIN")) {
                    execute(conn, """
                            UPDATE split_ai_ci_summary_jobs SET state = 'PENDING', provider_id = NULL, read_attempts = 0,
                                attempt_key = gen_random_uuid(), next_attempt_at = ? WHERE attempt_key = ?
                            """, Timestamp.from(now), attempt);
                } else if (outcome.endsWith("GAVE_UP")) {
                    execute(conn, "UPDATE split_ai_ci_summary_jobs SET state = 'COMPLETE' WHERE attempt_key = ?", attempt);
                    storeSummary(conn, job.signal(), "FALLBACK", CiFailureSummarizerService.FALLBACK_SUMMARY, now);
                }
                execute(conn, """
                        INSERT INTO split_transport_replay_audit
                            (consumer, event_id, operator_id, reason, correlation_id, outcome, requested_at)
                        VALUES ('ai', ?, ?, ?, ?, ?, ?)
                        """, job == null ? attempt : job.signal().causeId(), auth.operatorId(), auth.reason(), auth.correlationId(), outcome,
                        Timestamp.from(now));
                conn.commit();
                return true;
            } catch (SQLException | RuntimeException failure) {
                conn.rollback();
                throw failure;
            }
        }
    }

    private static void execute(Connection conn, String sql, Object... values) throws SQLException {
        try (var statement = conn.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
            statement.executeUpdate();
        }
    }

    boolean startProvider(Job job, String provider, Instant now, Duration lease) {
        return jdbc.update("""
                UPDATE split_ai_ci_summary_jobs SET state = 'IN_FLIGHT', provider_id = ?, lease_until = ?
                WHERE attempt_key = ? AND claim_token = ? AND state = 'READING' AND lease_until > ?
                """, provider, Timestamp.from(now.plus(lease)), job.attemptKey(), job.claimToken(),
                Timestamp.from(now)) == 1;
    }

    void markUncertain(Job job, Instant now) {
        jdbc.update("""
                UPDATE split_ai_ci_summary_jobs
                SET state = 'UNCERTAIN', claim_token = NULL, lease_until = NULL, next_attempt_at = ?
                WHERE attempt_key = ? AND claim_token = ? AND state = 'IN_FLIGHT'
                """, Timestamp.from(now.plusSeconds(RECONCILIATION_DELAY_SECONDS)), job.attemptKey(), job.claimToken());
    }

    void complete(Job job, String provider, boolean billable, boolean reconciled, String summary, Instant now)
            throws SQLException {
        try (var conn = data.getConnection()) {
            conn.setAutoCommit(false);
            try (var finish = conn.prepareStatement("""
                    UPDATE split_ai_ci_summary_jobs SET state = ?, claim_token = NULL, lease_until = NULL
                    WHERE attempt_key = ? AND provider_id = ?
                      AND ((? AND state = 'UNCERTAIN')
                        OR (NOT ? AND state = 'IN_FLIGHT' AND claim_token = ? AND lease_until > ?))
                    """)) {
                finish.setString(1, summary == null ? "OUTPUT_REJECTED" : "COMPLETE");
                finish.setObject(2, job.attemptKey());
                finish.setString(3, provider);
                finish.setBoolean(4, reconciled);
                finish.setBoolean(5, reconciled);
                finish.setObject(6, job.claimToken());
                finish.setTimestamp(7, Timestamp.from(now));
                if (finish.executeUpdate() == 1 && summary != null) {
                    storeSummary(conn, job.signal(), billable ? "LLM" : "FALLBACK", summary, now);
                }
                conn.commit();
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    private record SummaryPayload(UUID pipelineId, String summary, UUID relatedTaskId, String providerRunId,
                                  int runAttempt) {}

    private void storeSummary(Connection conn, AiCiSummaryJobs.Signal signal, String source, String summary,
                              Instant now) throws SQLException {
        try (var insert = conn.prepareStatement("""
                INSERT INTO ai_ci_summaries (
                    pipeline_id, workspace_id, provider_run_id, run_attempt, repo, commit_sha, summary_markdown, source,
                    created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (pipeline_id) DO NOTHING
                """)) {
            insert.setString(1, signal.pipelineId().toString());
            insert.setObject(2, signal.workspaceId());
            insert.setString(3, signal.providerRunId());
            insert.setInt(4, signal.runAttempt());
            insert.setString(5, signal.repo());
            insert.setString(6, signal.commitSha());
            insert.setString(7, summary);
            insert.setString(8, source);
            insert.setTimestamp(9, Timestamp.from(now));
            insert.setTimestamp(10, Timestamp.from(now));
            if (insert.executeUpdate() == 0) return;
        }
        CiAnalysisStore.insertWaiting(conn, signal.workspaceId(), signal.pipelineId(), signal.failureId(), now);
        try {
            String payload = json.writeValueAsString(new SummaryPayload(
                    signal.pipelineId(), summary, null, signal.providerRunId(), signal.runAttempt()));
            transport.enqueueInTransaction(conn, "ai", AiCiSummaryJobs.SUMMARIZED, signal.workspaceId(),
                    signal.pipelineId(), signal.correlationId(), signal.causeId(), payload, now);
        } catch (JsonProcessingException invalid) {
            throw new SQLException("Could not encode the summary event", invalid);
        }
    }

    private static Job job(ResultSet rows) throws SQLException {
        var signal = new AiCiSummaryJobs.Signal(rows.getObject("workspace_id", UUID.class),
                rows.getObject("pipeline_id", UUID.class), rows.getObject("failure_id", UUID.class),
                rows.getString("provider_run_id"), rows.getInt("run_attempt"), rows.getString("repo"),
                rows.getString("commit_sha"), rows.getObject("correlation_id", UUID.class),
                rows.getObject("cause_id", UUID.class));
        return new Job(signal, rows.getObject("attempt_key", UUID.class), rows.getObject("claim_token", UUID.class),
                rows.getInt("read_attempts"));
    }
}
