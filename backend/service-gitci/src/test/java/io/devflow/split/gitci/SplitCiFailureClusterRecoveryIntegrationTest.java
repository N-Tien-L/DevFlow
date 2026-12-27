package io.devflow.split.gitci;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.TransportBrokerAcl;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * T-085 D5 Task 7.3: Verifies GitCI-local failure cluster recovery (V38/V44) WITHOUT AI embeddings
 * or {@code pgvector} extension, plus consumer ACL permissions, strict workspace/repository isolation
 * (no cross-workspace links), and zero synchronous GitCI &lt;-&gt; AI dependency cycle.
 */
class SplitCiFailureClusterRecoveryIntegrationTest {

    private static final Instant BASE = Instant.parse("2026-12-26T13:00:00Z");

    @Test
    void localClusterRecoveryWorksWithoutVectorOrAiRecoversExpiredLeasesAndEnforcesWorkspaceIsolation(@TempDir Path tempDir)
            throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:17-alpine")
                .withUsername("postgres").withDatabaseName("devflow_gitci")) {
            pg.start();

            var ds = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            try (Connection c = ds.getConnection(); var st = c.createStatement()) {
                st.execute("CREATE SCHEMA history");
                st.execute("CREATE EXTENSION pgcrypto");
            }
            String gitciMig = "filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath();
            Flyway.configure().dataSource(ds).locations(gitciMig).schemas("history").defaultSchema("public").load().migrate();

            var recovery = new SplitCiFailureClusterRecoveryService(ds);
            // Explicitly prove plain PostgreSQL 17 has NO pgvector extension installed
            assertFalse(recovery.isVectorExtensionInstalled(), "Must run deterministic fallback without pgvector");

            byte[] aesKey = new byte[32];
            Arrays.fill(aesKey, (byte) 11);
            var bindCmd = new GitCiOfflineBindingCommand(ds);
            var req = new FixtureRunRequest(
                    FixtureEnvironment.STAGING_ISOLATED, "staging.local", Set.of("staging.local"),
                    "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "ops-tien", null);

            UUID wsA = UUID.randomUUID();
            UUID wsB = UUID.randomUUID();
            UUID repoA = bindCmd.execute(
                    req, wsA, UUID.randomUUID(), "81001", "ws-a/service", "https://github.com/ws-a/service",
                    "whsec_ws_a", aesKey).repositoryId();
            UUID repoB = bindCmd.execute(
                    req, wsB, UUID.randomUUID(), "82002", "ws-b/service", "https://github.com/ws-b/service",
                    "whsec_ws_b", aesKey).repositoryId();

            // Seed two failures in Repo A (different timestamps/UUIDs/IPs/secrets, same normalized stack)
            // and one identical failure in Repo B (Workspace B)
            UUID failureA1 = seedReadyFailureAndClusterJob(ds, repoA, "9001", "a".repeat(40),
                    "2026-12-26T13:00:01Z Bearer github_pat_secret_1 java.lang.NullPointerException at io.devflow.BoardService.move(BoardService.java:42) req=" + UUID.randomUUID() + " 10.0.0.1:8080",
                    false, BASE.minusSeconds(120));
            UUID failureA2 = seedReadyFailureAndClusterJob(ds, repoA, "9002", "b".repeat(40),
                    "2026-12-26T13:05:19Z Bearer github_pat_secret_2 java.lang.NullPointerException at io.devflow.BoardService.move(BoardService.java:99) req=" + UUID.randomUUID() + " 10.0.0.2:8080",
                    true, BASE.minusSeconds(90)); // Simulate crashed worker with EXPIRED lease!
            UUID failureB1 = seedReadyFailureAndClusterJob(ds, repoB, "9003", "c".repeat(40),
                    "2026-12-26T13:06:00Z Bearer github_pat_secret_3 java.lang.NullPointerException at io.devflow.BoardService.move(BoardService.java:42) req=" + UUID.randomUUID() + " 10.0.0.3:8080",
                    false, BASE.minusSeconds(10));

            // Observe synchronous I/O during recovery only. AI is absent and only JDBC should write.
            Path dump = tempDir.resolve("recovery.jfr");
            try (var recording = new Recording()) {
                recording.enable("jdk.SocketWrite").withoutThreshold();
                recording.start();
                // 1. Recover first failure in Repo A -> creates SEED cluster
                var assignA1 = recovery.recoverOne(BASE);
                assertNotNull(assignA1);
                assertEquals(failureA1, assignA1.failureId());
                assertEquals("SEED", assignA1.matchMethod());
                assertTrue(assignA1.createdNewCluster());

                // 2. Recover second failure in Repo A (expired PROCESSING lease!) -> joins SAME cluster via STACK_HASH!
                var assignA2 = recovery.recoverOne(BASE.plusSeconds(1));
                assertNotNull(assignA2);
                assertEquals(failureA2, assignA2.failureId());
                assertEquals("STACK_HASH", assignA2.matchMethod());
                assertFalse(assignA2.createdNewCluster());
                assertEquals(assignA1.clusterId(), assignA2.clusterId(),
                        "Deterministic stack-hash fallback must group matching failures in same repo");
                assertEquals(assignA1.normalizedHash(), assignA2.normalizedHash());

                // 3. Recover identical failure in Repo B (Workspace B) -> MUST create separate cluster (NO cross-workspace link!)
                var assignB1 = recovery.recoverOne(BASE.plusSeconds(2));
                assertNotNull(assignB1);
                assertEquals(failureB1, assignB1.failureId());
                assertEquals("SEED", assignB1.matchMethod());
                assertTrue(assignB1.createdNewCluster());
                assertNotEquals(assignA1.clusterId(), assignB1.clusterId(),
                        "Identical stack trace in Workspace B must NEVER link to Workspace A cluster");

                // No more pending jobs
                assertNull(recovery.recoverOne(BASE.plusSeconds(3)));

                recording.stop();
                // Verify member counts and ASSIGNED job statuses
                assertEquals(2, memberCount(ds, assignA1.clusterId()));
                assertEquals(1, memberCount(ds, assignB1.clusterId()));
                assertEquals(3L, countAssignedJobs(ds));

                recording.dump(dump);
            }
            long caller = Thread.currentThread().threadId();
            var ports = RecordingFile.readAllEvents(dump).stream()
                    .filter(e -> e.getEventType().getName().equals("jdk.SocketWrite"))
                    .filter(e -> e.getThread().getJavaThreadId() == caller)
                    .map(e -> e.getInt("port"))
                    .collect(java.util.stream.Collectors.toSet());
            assertEquals(Set.of(pg.getFirstMappedPort()), ports,
                    "Expected JDBC writes and no other synchronous socket writes during local recovery");
        }
    }

    @Test
    void consumerPermissionsAndZeroSyncGitCiAiDependencyCycleAreEnforced() throws Exception {
        UUID wsId = UUID.randomUUID();
        UUID aggId = UUID.randomUUID();

        // 1. Consumer ACL permissions: gitci cannot consume distributed broker queues
        SplitEventEnvelope taskCreated = new SplitEventEnvelope(
                UUID.randomUUID(), "task.created", 1, BASE, UUID.randomUUID(), UUID.randomUUID(),
                wsId, aggId, "board", "gitci", 1L, "{}");
        assertFalse(TransportBrokerAcl.isConsumeAuthorized("gitci", taskCreated));

        SplitEventEnvelope summaryToGitci = new SplitEventEnvelope(
                UUID.randomUUID(), "ci.failure_summarized", 1, BASE, UUID.randomUUID(), UUID.randomUUID(),
                wsId, aggId, "ai", "gitci", 1L, "{}");
        assertFalse(TransportBrokerAcl.isConsumeAuthorized("gitci", summaryToGitci));

        // 2. Local hint ci.failure_recorded cannot be published to RabbitMQ broker
        assertThrows(IllegalStateException.class,
                () -> TransportBrokerAcl.requirePublishAuthorized("gitci", "ci.failure_recorded"));

        // 3. Deferred lifecycle events cannot be published
        assertThrows(IllegalStateException.class,
                () -> TransportBrokerAcl.requirePublishAuthorized("board", "task.references_removed"));

        // 4. Unauthorized producers rejected
        assertThrows(IllegalStateException.class,
                () -> TransportBrokerAcl.requirePublishAuthorized("board", "git.commit_linked"));
        assertThrows(IllegalStateException.class,
                () -> TransportBrokerAcl.requirePublishAuthorized("ai", "ci.task_failed"));
        assertThrows(IllegalStateException.class,
                () -> TransportBrokerAcl.requirePublishAuthorized("notification", "ci.failure_detected"));

        // 5. Check direct AI dependency declarations and imports in GitCI, including nested packages
        String buildFile = Files.readString(Path.of("build.gradle.kts"));
        assertFalse(buildFile.contains("ai-api"), "service-gitci must not declare direct dependency on :ai-api");
        assertFalse(buildFile.contains("service-ai"), "service-gitci must not depend on :service-ai");

        Path splitGitciDir = Path.of("src/main/java/io/devflow/split/gitci");
        try (var stream = Files.walk(splitGitciDir)) {
            for (Path javaFile : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(javaFile);
                assertFalse(source.contains("io.devflow.ai.") || source.contains("io.devflow.split.ai."),
                        "Split GitCI source " + javaFile.getFileName() + " must not import AI APIs synchronously");
            }
        }
    }

    private static UUID seedReadyFailureAndClusterJob(
            DataSource ds, UUID repoId, String providerRunId, String sha, String rawLog,
            boolean expiredLease, Instant nextAttemptAt)
            throws Exception {
        String sanitized = GitCiLogFetchAndOutboxWorker.sanitizeAndBound(rawLog);
        byte[] bytes = sanitized.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String digest = GitHubRawWebhookVerifier.sha256Hex(bytes);
        UUID eventId = UUID.randomUUID();
        UUID corrId = UUID.randomUUID();

        try (Connection conn = ds.getConnection()) {
            conn.setAutoCommit(false);
            UUID pipelineId;
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO ci_pipelines (repository_id, pipeline_id, run_attempt, commit_sha, status)
                    VALUES (?, ?, 1, ?, 'FAILED') RETURNING id
                    """)) {
                ps.setObject(1, repoId);
                ps.setString(2, providerRunId);
                ps.setString(3, sha);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    pipelineId = rs.getObject(1, UUID.class);
                }
            }
            UUID failureId = UUID.randomUUID();
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO ci_failures (
                        id, pipeline_id, failure_key, stage_name, job_name,
                        raw_log_snippet, raw_log_reference, log_status,
                        log_ready_at, log_expires_at, log_truncated, log_bytes, log_digest, log_event_id
                    ) VALUES (?, ?, ?, 'test', 'unit', ?, ?, 'READY', ?, ?, false, ?, ?, ?)
                    """)) {
                ps.setObject(1, failureId);
                ps.setObject(2, pipelineId);
                ps.setString(3, "fail:" + providerRunId);
                ps.setString(4, sanitized);
                ps.setString(5, "ci-log:" + failureId);
                ps.setTimestamp(6, Timestamp.from(BASE.minusSeconds(120)));
                ps.setTimestamp(7, Timestamp.from(BASE.plusSeconds(3600)));
                ps.setInt(8, bytes.length);
                ps.setString(9, digest);
                ps.setObject(10, eventId);
                ps.executeUpdate();
            }
            if (expiredLease) {
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO ci_failure_cluster_jobs (
                            failure_id, event_id, correlation_id, status, attempts, next_attempt_at, claim_token, lease_until
                        ) VALUES (?, ?, ?, 'PROCESSING', 1, ?, ?, ?)
                        """)) {
                    ps.setObject(1, failureId);
                    ps.setObject(2, eventId);
                    ps.setObject(3, corrId);
                    ps.setTimestamp(4, Timestamp.from(nextAttemptAt));
                    ps.setObject(5, UUID.randomUUID());
                    ps.setTimestamp(6, Timestamp.from(BASE.minusSeconds(60)));
                    ps.executeUpdate();
                }
            } else {
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO ci_failure_cluster_jobs (
                            failure_id, event_id, correlation_id, status, next_attempt_at
                        ) VALUES (?, ?, ?, 'PENDING', ?)
                        """)) {
                    ps.setObject(1, failureId);
                    ps.setObject(2, eventId);
                    ps.setObject(3, corrId);
                    ps.setTimestamp(4, Timestamp.from(nextAttemptAt));
                    ps.executeUpdate();
                }
            }
            conn.commit();
            return failureId;
        }
    }

    private static int memberCount(DataSource ds, UUID clusterId) throws Exception {
        try (Connection c = ds.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT member_count FROM ci_failure_clusters WHERE id = ?")) {
            ps.setObject(1, clusterId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getInt(1);
            }
        }
    }

    private static long countAssignedJobs(DataSource ds) throws Exception {
        try (Connection c = ds.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM ci_failure_cluster_jobs WHERE status = 'ASSIGNED'");
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
