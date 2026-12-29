package io.devflow.split.gitci;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.gitci.internal.GitCiService;
import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.RabbitMqSplitBroker;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;

/**
 * T-085 D5 Task 7.1/7.2: Port of {@code CiWorkflowWebhookHttpIntegrationTest} to real HTTP +
 * real RabbitMQ broker + PostgreSQL 17 ({@code devflow_gitci} V52+V57+V59).
 *
 * <p>Proves:
 * 1. External provider outage/timeout NEVER blocks webhook 204 acknowledgement.
 * 2. Durable per-task {@code ci.task_failed} intents with deterministic {@code CiTaskFailedEvent.idFor}
 *    are persisted atomically for both existing links AND late task links (workflow_run before push).
 * 3. {@code ci_failure_event_outbox} relays sanitized failure detection to RabbitMQ {@code ai} queue
 *    and never persists secrets ({@code github_pat_...}, {@code Bearer ...}).
 * 4. Action validation, non-failure conclusions, stale updates, and terminal conflicts (409).
 */
class SplitCiWorkflowWebhookHttpIntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant BASE_TIME = Instant.parse("2026-12-26T11:00:00Z");
    private static final String SECRET = "whsec_ci_workflow_d5_secret_9999";
    private static final String SHA_LATE = "c".repeat(40);
    private static final String SHA_NONFAIL = "d".repeat(40);
    private static final String CANARY_TOKEN = "github_pat_canary_never_persisted_12345";

    @Test
    void workflowRunOutageDoesNotBlockAckLateLinksEmitDurableCiTaskFailedAndOutboxRelaysToRabbitMq()
            throws Exception {
        try (var pg = new PostgreSQLContainer<>("postgres:17-alpine")
                .withUsername("postgres").withDatabaseName("devflow_gitci");
             var rabbit = new RabbitMQContainer("rabbitmq:3.13-management-alpine")) {
            pg.start();
            rabbit.start();

            var ds = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
            try (Connection c = ds.getConnection(); var st = c.createStatement()) {
                st.execute("CREATE SCHEMA history");
                st.execute("CREATE EXTENSION pgcrypto");
            }
            String gitciMig = "filesystem:" + Path.of("src/main/resources/db/migration").toAbsolutePath();
            Flyway.configure().dataSource(ds).locations(gitciMig).schemas("history").defaultSchema("public").load().migrate();

            byte[] aesKey = new byte[32];
            Arrays.fill(aesKey, (byte) 9);

            UUID wsId = UUID.randomUUID();
            UUID boardId = UUID.randomUUID();
            UUID taskA1 = UUID.randomUUID();

            var bindCmd = new GitCiOfflineBindingCommand(ds);
            var fixtureReq = new FixtureRunRequest(
                    FixtureEnvironment.STAGING_ISOLATED, "staging.local", Set.of("staging.local"),
                    "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "ops-tien", null);
            UUID repoId = bindCmd.execute(
                    fixtureReq, wsId, boardId, "77001", "devflow/ci-repo", "https://github.com/devflow/ci-repo",
                    SECRET, aesKey).repositoryId();

            GitCiScopedReadGateway scopedReads = new GitCiScopedReadGateway() {
                @Override
                public Optional<UUID> findUserIdByGitHubId(long githubUserId) {
                    return Optional.empty();
                }

                @Override
                public boolean isWorkspaceMember(UUID workspaceId, UUID userId) {
                    return false;
                }

                @Override
                public boolean boardBelongsToWorkspace(UUID workspaceId, UUID bId) {
                    return wsId.equals(workspaceId) && boardId.equals(bId);
                }

                @Override
                public Map<String, ResolvedTaskRef> resolveTaskReferences(UUID workspaceId, UUID bId, List<String> taskKeys) {
                    if (wsId.equals(workspaceId) && boardId.equals(bId) && taskKeys.contains("T-001")) {
                        return Map.of("T-001", new ResolvedTaskRef(taskA1, boardId, wsId, "T-001", false));
                    }
                    return Map.of();
                }

                @Override
                public Optional<Boolean> checkTaskInWorkspace(UUID workspaceId, UUID taskId) {
                    return Optional.of(wsId.equals(workspaceId) && taskA1.equals(taskId));
                }
            };

            // Simulate external GitHub Actions log fetch outage on first attempt!
            AtomicBoolean providerOutage = new AtomicBoolean(true);
            AtomicInteger providerCalls = new AtomicInteger(0);
            var logWorker = new GitCiLogFetchAndOutboxWorker(ds, (rId, remoteId, runId, attempt, sha) -> {
                providerCalls.incrementAndGet();
                if (providerOutage.get()) {
                    throw new RuntimeException("Simulated GitHub Actions 503 outage");
                }
                return "Authorization: Bearer " + CANARY_TOKEN + "\n##[error] AssertionFailedError: expected 200 but was 500\n";
            });

            var verifier = new GitHubRawWebhookVerifier(ds, aesKey);
            var webhookService = new SplitGitHubWebhookService(ds, verifier, scopedReads);
            Clock fixedClock = Clock.fixed(BASE_TIME, ZoneOffset.UTC);
            HttpClient http = HttpClient.newHttpClient();

            try (var server = new SplitGitHubWebhookHttpServer(webhookService, fixedClock);
                 var broker = new RabbitMqSplitBroker(
                         rabbit.getHost(), rabbit.getAmqpPort(), rabbit.getAdminUsername(), rabbit.getAdminPassword(), 5000)) {

                broker.declareAndBindDestinationQueue("board");
                broker.declareAndBindDestinationQueue("notification");
                broker.declareAndBindDestinationQueue("ai");
                var relay = new GitCiOutboxRelayWorker(ds, broker);

                // 1. Non-completed action ('requested') -> 204, zero ci_pipelines
                assertEquals(204, postSigned(http, server.webhookUrl(repoId), "workflow_run",
                        workflowRunPayload(77001L, "requested", 5001L, 1, SHA_LATE, "main", "failure", BASE_TIME)).statusCode());
                assertEquals(0L, count(ds, "ci_pipelines"));

                // 2. Non-failure conclusion ('success') -> stored in ci_pipelines, zero ci_failures / jobs
                assertEquals(204, postSigned(http, server.webhookUrl(repoId), "workflow_run",
                        workflowRunPayload(77001L, "completed", 5002L, 1, SHA_NONFAIL, "main", "success", BASE_TIME)).statusCode());
                assertEquals(1L, count(ds, "ci_pipelines"));
                assertEquals(0L, count(ds, "ci_failures"));
                assertEquals(0L, count(ds, "ci_log_fetch_jobs"));

                // Remaining CI-02 outcomes keep their status without starting any failure processing.
                assertEquals(204, postSigned(http, server.webhookUrl(repoId), "workflow_run",
                        workflowRunPayload(77001L, "in_progress", 5010L, 1, SHA_NONFAIL, "main", "neutral", BASE_TIME)).statusCode());
                assertEquals(1L, count(ds, "ci_pipelines"));
                long nonFailureRunId = 5011L;
                for (String conclusion : List.of("cancelled", "skipped", "timed_out")) {
                    assertEquals(204, postSigned(http, server.webhookUrl(repoId), "workflow_run",
                            workflowRunPayload(77001L, "completed", nonFailureRunId, 1, SHA_NONFAIL, "main",
                                    conclusion, BASE_TIME)).statusCode());
                    assertEquals(conclusion.toUpperCase(Locale.ROOT), singleString(ds,
                            "SELECT status FROM ci_pipelines WHERE pipeline_id = '" + nonFailureRunId + "'"));
                    nonFailureRunId++;
                }
                for (String table : List.of("ci_failures", "ci_log_fetch_jobs", "ci_failure_event_outbox",
                        "ci_failed_task_links", "split_ci_task_failed_intents")) {
                    assertEquals(0L, count(ds, table), table);
                }
                assertEquals(0, relay.relayPending(BASE_TIME, 10));

                // 3. Failed workflow_run arrives BEFORE any commit/PR links T-001 (late-link scenario)
                //    External provider is DOWN, yet webhook MUST acknowledge 204 with ZERO provider calls!
                assertEquals(204, postSigned(http, server.webhookUrl(repoId), "workflow_run",
                        workflowRunPayload(77001L, "completed", 5003L, 1, SHA_LATE, "main", "failure", BASE_TIME)).statusCode());
                assertEquals(0, providerCalls.get(), "Webhook path must NEVER call external provider synchronously");
                assertEquals(1L, count(ds, "ci_failures"));
                assertEquals(1L, count(ds, "ci_log_fetch_jobs"));
                assertEquals(0L, count(ds, "ci_failed_task_links"), "No task linked yet");
                assertEquals(0L, count(ds, "split_ci_task_failed_intents"));

                // Stale update ignored (204); terminal conflict returns 409
                assertEquals(204, postSigned(http, server.webhookUrl(repoId), "workflow_run",
                        workflowRunPayload(77001L, "completed", 5003L, 1, SHA_LATE, "stale", "failure", BASE_TIME.minusSeconds(10))).statusCode());
                assertEquals(409, postSigned(http, server.webhookUrl(repoId), "workflow_run",
                        workflowRunPayload(77001L, "completed", 5003L, 1, SHA_LATE, "main", "success", BASE_TIME)).statusCode());

                // 4. External provider outage during background log fetch -> job backs off to PENDING/RETRY_WAIT
                assertTrue(logWorker.runOne(BASE_TIME));
                assertEquals(1, providerCalls.get());
                assertEquals("RETRY_WAIT", singleString(ds, "SELECT log_status FROM ci_failures"));
                assertEquals(0L, count(ds, "ci_failure_event_outbox"));

                // 5. Provider recovers -> log fetched, secret redacted, ci_failure_event_outbox + cluster job created!
                providerOutage.set(false);
                assertTrue(logWorker.runOne(BASE_TIME.plusSeconds(10)));
                assertEquals("READY", singleString(ds, "SELECT log_status FROM ci_failures"));
                String snippet = singleString(ds, "SELECT raw_log_snippet FROM ci_failures");
                assertTrue(snippet.contains("AssertionFailedError"));
                assertFalse(snippet.contains(CANARY_TOKEN), "Canary token must be redacted before DB storage");
                assertEquals(1L, count(ds, "ci_failure_event_outbox"));
                assertEquals(1L, count(ds, "ci_failure_cluster_jobs"));

                // Relay ci.failure_detected to RabbitMQ ai queue
                assertEquals(1, relay.relayPending(BASE_TIME.plusSeconds(11), 10));
                assertEquals("PUBLISHED", singleString(ds, "SELECT status FROM ci_failure_event_outbox"));
                List<SplitEventEnvelope> aiEnvelopes = new ArrayList<>();
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("ai", env -> {
                            aiEnvelopes.add(env);
                            return ConsumerDeliveryOutcome.COMMITTED_AND_ACKED;
                        }));
                assertEquals(1, aiEnvelopes.size());
                assertEquals("ci.failure_detected", aiEnvelopes.getFirst().eventType());
                assertFalse(aiEnvelopes.getFirst().payloadJson().contains(CANARY_TOKEN));

                // 6. LATE TASK LINK: Signed push arrives AFTER the CI failure linking T-001 to SHA_LATE!
                //    Must atomically create ci_failed_task_links + split_ci_task_failed_intents + delivery!
                UUID failedPipelineId = UUID.fromString(singleString(ds,
                        "SELECT id::text FROM ci_pipelines WHERE pipeline_id = '5003'"));
                assertEquals(204, postSigned(http, server.webhookUrl(repoId), "push", Map.of(
                        "repository", Map.of("id", 77001L),
                        "ref", "refs/heads/feature/T-001-late",
                        "after", SHA_LATE,
                        "commits", List.of(Map.of(
                                "id", SHA_LATE,
                                "message", "fix: late link for T-001",
                                "timestamp", BASE_TIME.plusSeconds(20).toString())))).statusCode());

                assertEquals(1L, count(ds, "ci_failed_task_links"));
                assertEquals(1L, count(ds, "split_ci_task_failed_intents"));
                // The task reads find the failure that the webhook stored, with the state of its log.
                assertEquals("READY", GitCiService.taskReads(ds)
                        .findLatestFailedAttemptForTask(wsId, taskA1).orElseThrow().logStatus());

                // Relay both git.commit_linked (board) and late ci.task_failed (notification)
                assertEquals(2, relay.relayPending(BASE_TIME.plusSeconds(21), 10));
                assertEquals("PUBLISHED", singleString(ds, "SELECT status FROM split_ci_task_failed_intents"));

                List<SplitEventEnvelope> notifEnvelopes = new ArrayList<>();
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("notification", env -> {
                            notifEnvelopes.add(env);
                            return ConsumerDeliveryOutcome.COMMITTED_AND_ACKED;
                        }));
                assertEquals(1, notifEnvelopes.size());
                SplitEventEnvelope ciTaskFailed = notifEnvelopes.getFirst();
                assertEquals("ci.task_failed", ciTaskFailed.eventType());
                assertEquals(CiTaskFailedEvent.idFor(failedPipelineId, taskA1), ciTaskFailed.eventId(),
                        "Must preserve deterministic CiTaskFailedEvent.idFor(pipelineId, taskId)");
                assertEquals(taskA1, ciTaskFailed.aggregateId());
                assertEquals(wsId, ciTaskFailed.workspaceId());

                // The same provider run can fail again with a different internal pipeline UUID.
                Instant rerunTime = BASE_TIME.plusSeconds(30);
                assertEquals(204, postSigned(http, server.webhookUrl(repoId), "workflow_run",
                        workflowRunPayload(77001L, "completed", 5003L, 2, SHA_LATE, "main", "failure", rerunTime))
                        .statusCode());
                assertTrue(logWorker.runOne(rerunTime));
                relay.relayPending(rerunTime.plusSeconds(1), 10);
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("ai", envelope -> {
                            aiEnvelopes.add(envelope);
                            return ConsumerDeliveryOutcome.COMMITTED_AND_ACKED;
                        }));

                var firstAttempt = aiEnvelopes.getFirst();
                var secondAttempt = aiEnvelopes.getLast();
                assertEquals(2, aiEnvelopes.size());
                assertEquals("ci.failure_detected", secondAttempt.eventType());
                assertEquals(wsId, firstAttempt.workspaceId());
                assertEquals(wsId, secondAttempt.workspaceId());
                assertEquals(failedPipelineId, firstAttempt.aggregateId());
                assertNotEquals(failedPipelineId, secondAttempt.aggregateId());
                var firstPayload = JSON.readTree(firstAttempt.payloadJson());
                var secondPayload = JSON.readTree(secondAttempt.payloadJson());
                assertEquals(firstPayload.path("providerRunId"), secondPayload.path("providerRunId"));
                assertEquals(1, firstPayload.path("runAttempt").asInt());
                assertEquals(2, secondPayload.path("runAttempt").asInt());
                assertEquals(secondAttempt.aggregateId().toString(), secondPayload.path("pipelineId").asText());
                assertNotEquals(firstPayload.path("rawLogReference"), secondPayload.path("rawLogReference"));
                assertFalse(secondAttempt.payloadJson().contains(CANARY_TOKEN));
                assertFalse(secondPayload.has("rawLogSnippet"));
                assertEquals(BASE_TIME.plusSeconds(10 + 86400), excerptExpiry(ds, firstAttempt.aggregateId()));
                assertEquals(rerunTime.plusSeconds(86400), excerptExpiry(ds, secondAttempt.aggregateId()));

                var reader = new GitCiScopedExcerptReader(ds);
                UUID secondFailureId = UUID.fromString(secondPayload.path("failureId").asText());
                Instant expires = rerunTime.plusSeconds(86400);
                assertTrue(reader.read(wsId, secondAttempt.aggregateId(), secondFailureId, expires.minusSeconds(1))
                        .orElseThrow().content().contains("AssertionFailedError"));
                assertTrue(reader.read(wsId, secondAttempt.aggregateId(), secondFailureId, expires).isEmpty());
                assertTrue(reader.read(UUID.randomUUID(), secondAttempt.aggregateId(), secondFailureId, rerunTime)
                        .isEmpty());
                assertTrue(reader.read(wsId, firstAttempt.aggregateId(), secondFailureId, rerunTime).isEmpty());

                var jdbc = new org.springframework.jdbc.core.JdbcTemplate(ds);
                jdbc.update("UPDATE repositories SET disconnected_at = now(), webhook_secret_ciphertext = NULL,"
                        + " webhook_secret_key_version = NULL, previous_webhook_secret_ciphertext = NULL,"
                        + " previous_secret_valid_until = NULL WHERE workspace_id = ?", wsId);
                assertTrue(reader.read(wsId, secondAttempt.aggregateId(), secondFailureId, rerunTime).isEmpty(),
                        "a disconnected repository releases no log");
            }
        }
    }

    private static Instant excerptExpiry(DataSource dataSource, UUID pipelineId) throws SQLException {
        try (var connection = dataSource.getConnection();
                var query = connection.prepareStatement("SELECT log_expires_at FROM ci_failures WHERE pipeline_id = ?")) {
            query.setObject(1, pipelineId);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next(), "Expected an excerpt for the internal pipeline");
                return rows.getTimestamp(1).toInstant();
            }
        }
    }

    private static HttpResponse<String> postSigned(
            HttpClient client, String url, String event, Map<String, Object> body) throws Exception {
        byte[] bytes = JSON.writeValueAsBytes(body);
        String sig = GitHubRawWebhookVerifier.signHmacSha256(bytes, SECRET);
        var req = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .header("X-GitHub-Event", event)
                .header("X-GitHub-Delivery", UUID.randomUUID().toString())
                .header("X-Hub-Signature-256", sig)
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
                .build();
        return client.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static Map<String, Object> workflowRunPayload(
            long remoteRepoId, String action, long runId, int attempt,
            String sha, String branch, String conclusion, Instant updatedAt) {
        return Map.of(
                "action", action,
                "repository", Map.of("id", remoteRepoId),
                "workflow_run", Map.of(
                        "id", runId,
                        "run_attempt", attempt,
                        "head_sha", sha,
                        "head_branch", branch,
                        "conclusion", conclusion,
                        "updated_at", updatedAt.toString()));
    }

    private static long count(DataSource ds, String table) throws Exception {
        try (Connection c = ds.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM " + table);
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static String singleString(DataSource ds, String sql) throws Exception {
        try (Connection c = ds.getConnection();
                PreparedStatement ps = c.prepareStatement(sql);
                ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next());
            return rs.getString(1);
        }
    }
}
