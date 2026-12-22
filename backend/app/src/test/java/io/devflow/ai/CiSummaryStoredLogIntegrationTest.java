package io.devflow.ai;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.common.event.CiFailureDetectedEvent;
import io.devflow.testsupport.SharedPostgresDatabase;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * T-031: the AI summarizer reads a stored {@code ci-log:<uuid>} log through the real Git &amp; CI
 * {@code CiFailureLogReader} on PostgreSQL 17, with the detection event as provenance, instead of
 * summarizing the reference string itself.
 */
@SpringBootTest(properties = {
        "devflow.gitci.outbox.worker-enabled=false",
        "devflow.gitci.ci.fetch-enabled=false",
        "devflow.gitci.ci.publish-enabled=false"
})
class CiSummaryStoredLogIntegrationTest extends SharedPostgresDatabase {

    static final Database DB = newPostgresDatabase();

    private static final String STORED_LOG = "Error: AssertionError - expected status 200 but got 500";

    @Autowired JdbcTemplate jdbc;
    @Autowired ApplicationEventPublisher events;
    @Autowired MeterRegistry metrics;

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", DB::getJdbcUrl);
        properties.add("spring.datasource.username", DB::getUsername);
        properties.add("spring.datasource.password", DB::getPassword);
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.flyway.enabled", () -> "true");
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM ai_ci_summaries");
        jdbc.update("DELETE FROM repositories");
    }

    @Test
    void detectedFailureIsSummarizedFromTheStoredLogReadWithItsProvenance() throws Exception {
        CiFailureDetectedEvent detected = seedReadyFailure();
        double readyBefore = logReads("READY");

        events.publishEvent(detected);

        awaitSummary(detected.pipelineId());
        assertThat(logReads("READY")).isEqualTo(readyBefore + 1);
        assertThat(summarySource(detected.pipelineId())).isEqualTo("LLM");
    }

    @Test
    void forgedDetectionIsDeniedAndNeverSeesTheStoredLog() throws Exception {
        CiFailureDetectedEvent real = seedReadyFailure();
        UUID forgedWorkspace = seedWorkspace();
        CiFailureDetectedEvent forged = new CiFailureDetectedEvent(real.pipelineId(), real.rawLogReference(),
                "forged/repo", "0".repeat(40), real.occurredAt(), UUID.randomUUID(), real.repositoryId(),
                forgedWorkspace, "forged-run", 99);
        double readyBefore = logReads("READY");
        double deniedBefore = logReads("DENIED");
        double aiCallsBefore = totalCiSummaryRequests();

        events.publishEvent(forged);

        awaitSummary(forged.pipelineId());
        assertThat(logReads("DENIED")).isEqualTo(deniedBefore + 1);
        assertThat(logReads("READY")).isEqualTo(readyBefore);
        assertThat(summarySource(forged.pipelineId())).isEqualTo("FALLBACK");
        assertThat(totalCiSummaryRequests()).isEqualTo(aiCallsBefore);

        UUID fallbackRowId = jdbc.queryForObject(
                "SELECT id FROM ai_ci_summaries WHERE pipeline_id = ?", UUID.class, forged.pipelineId());

        // Subsequent legitimate detection upgrades the persisted FALLBACK row in place to LLM and refreshes provenance
        events.publishEvent(real);
        awaitSource(real.pipelineId(), "LLM");
        assertThat(logReads("READY")).isEqualTo(readyBefore + 1);
        var upgradedRow = jdbc.queryForMap(
                "SELECT id, workspace_id, provider_run_id, run_attempt, repo, commit_sha FROM ai_ci_summaries WHERE pipeline_id = ?",
                real.pipelineId());
        assertThat(upgradedRow.get("id")).isEqualTo(fallbackRowId);
        assertThat(upgradedRow.get("workspace_id")).isEqualTo(real.workspaceId());
        assertThat(upgradedRow.get("provider_run_id")).isEqualTo(real.providerRunId());
        assertThat(upgradedRow.get("run_attempt")).isEqualTo(real.runAttempt());
        assertThat(upgradedRow.get("repo")).isEqualTo(real.repo());
        assertThat(upgradedRow.get("commit_sha")).isEqualTo(real.commitSha());
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM ai_ci_summaries WHERE pipeline_id = ?", Long.class, real.pipelineId()))
                .isEqualTo(1L);
    }

    /** Seeds the rows the CI fetch worker and outbox would have written for one failed run. */
    private CiFailureDetectedEvent seedReadyFailure() throws Exception {
        UUID workspace = seedWorkspace();
        UUID repository = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String sha = "b".repeat(40);
        String runId = "9001";
        Instant occurredAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        jdbc.update("""
                INSERT INTO repositories(id, workspace_id, provider, remote_repo_id, name, repository_url, webhook_secret_ref)
                VALUES (?, ?, 'GITHUB', '9001', 'devflow-test/ci', 'https://github.com/devflow-test/ci', 'test:ci')
                """, repository, workspace);
        UUID pipeline = jdbc.queryForObject("""
                INSERT INTO ci_pipelines(repository_id, pipeline_id, run_attempt, commit_sha, status)
                VALUES (?, ?, 1, ?, 'FAILED') RETURNING id
                """, UUID.class, repository, runId, sha);
        UUID failure = UUID.randomUUID();
        byte[] log = STORED_LOG.getBytes(StandardCharsets.UTF_8);
        jdbc.update("""
                INSERT INTO ci_failures(id, pipeline_id, failure_key, stage_name, job_name, log_status,
                    raw_log_snippet, raw_log_reference, log_bytes, log_digest, log_ready_at, log_expires_at, log_event_id)
                VALUES (?, ?, 'workflow-run', 'workflow', 'aggregate', 'READY', ?, ?, ?, ?,
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '1 day', ?)
                """, failure, pipeline, STORED_LOG, "ci-log:" + failure, log.length,
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(log)), eventId);
        jdbc.update("""
                INSERT INTO ci_failure_event_outbox(id, pipeline_id, failure_id, repository_id, workspace_id,
                    provider_run_id, run_attempt, repo, commit_sha, occurred_at, status, published_at)
                VALUES (?, ?, ?, ?, ?, ?, 1, 'devflow-test/ci', ?, ?, 'PUBLISHED', CURRENT_TIMESTAMP)
                """, eventId, pipeline, failure, repository, workspace, runId, sha,
                java.sql.Timestamp.from(occurredAt));
        return new CiFailureDetectedEvent(pipeline.toString(), "ci-log:" + failure, "devflow-test/ci", sha,
                occurredAt, eventId, repository, workspace, runId, 1);
    }

    private UUID seedWorkspace() {
        UUID workspace = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, email_verified_at)
                VALUES (?, ?, 'hash', 'CI Owner', 'ACTIVE', CURRENT_TIMESTAMP)
                """, owner, "ci-" + owner + "@devflow.test");
        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id)
                VALUES (?, 'CI Workspace', ?, ?)
                """, workspace, "ci-" + workspace, owner);
        return workspace;
    }

    private double logReads(String outcome) {
        return metrics.counter("devflow.gitci.ci.log.reads", "outcome", outcome).count();
    }

    private void awaitSummary(String pipelineId) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            Long rows = jdbc.queryForObject(
                    "SELECT count(*) FROM ai_ci_summaries WHERE pipeline_id = ?", Long.class, pipelineId);
            if (rows != null && rows == 1) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Expected the AI listener to persist a summary for pipeline " + pipelineId);
    }

    private String summarySource(String pipelineId) {
        return jdbc.queryForObject(
                "SELECT source FROM ai_ci_summaries WHERE pipeline_id = ?", String.class, pipelineId);
    }

    private void awaitSource(String pipelineId, String expectedSource) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (expectedSource.equals(summarySource(pipelineId))) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Expected summary source " + expectedSource + " for pipeline " + pipelineId);
    }

    private double totalCiSummaryRequests() {
        return metrics.find("devflow.ai.requests").tag("feature", "ci_summary").counters().stream()
                .mapToDouble(c -> c.count())
                .sum();
    }
}
