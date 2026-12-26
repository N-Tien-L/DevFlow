package io.devflow.split.gitci;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;

/**
 * T-085 D5 Task 7.1/7.2: Port of {@code GitBoardNotificationFlowIntegrationTest} to real HTTP +
 * real RabbitMQ broker + PostgreSQL 17 ({@code devflow_gitci} V52+V57+V59).
 *
 * <p>Covers: raw bytes HMAC verification (canonical {@code RepositorySecretCipher} format + key rotation),
 * wrong repo, payload tampering, malformed payloads, duplicate delivery ID, stale PR (ignore open after
 * merge), per-destination broker durability, and cross-workspace isolation.
 */
class SplitGitBoardNotificationFlowIntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant BASE_TIME = Instant.parse("2026-12-26T10:00:00Z");
    private static final String SECRET_CURRENT = "whsec_d5_current_secret_value_0001";
    private static final String SECRET_PREV_VALID = "whsec_d5_prev_valid_secret_0002";
    private static final String SECRET_PREV_EXPIRED = "whsec_d5_prev_expired_secret_0003";

    @Test
    void signedHttpWebhookFlowThroughRealRabbitMqCoversSecurityIdempotencyStalePrAndPerDestinationDurability()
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
            Arrays.fill(aesKey, (byte) 42);

            UUID wsA = UUID.randomUUID();
            UUID wsB = UUID.randomUUID();
            UUID boardA = UUID.randomUUID();
            UUID taskA1 = UUID.randomUUID();
            UUID taskArchived = UUID.randomUUID();
            UUID taskB6 = UUID.randomUUID();

            // Bind repo via canonical RepositorySecretCipher envelope
            var bindCmd = new GitCiOfflineBindingCommand(ds);
            var fixtureReq = new FixtureRunRequest(
                    FixtureEnvironment.STAGING_ISOLATED, "staging.local", Set.of("staging.local"),
                    "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "ops-tien", null);
            var binding = bindCmd.execute(
                    fixtureReq, wsA, boardA, "41001", "devflow/app-a", "https://github.com/devflow/app-a",
                    SECRET_CURRENT, aesKey);
            UUID repoId = binding.repositoryId();

            // Configure valid previous secret on repoId
            String prevValidCipher = GitCiOfflineBindingCommand.encryptCanonicalEnvelope(repoId, SECRET_PREV_VALID, aesKey);
            try (Connection c = ds.getConnection();
                    PreparedStatement ps = c.prepareStatement("""
                            UPDATE repositories
                            SET previous_webhook_secret_ciphertext = ?, previous_secret_valid_until = ?
                            WHERE id = ?
                            """)) {
                ps.setString(1, prevValidCipher);
                ps.setTimestamp(2, Timestamp.from(BASE_TIME.plusSeconds(3600)));
                ps.setObject(3, repoId);
                ps.executeUpdate();
            }

            // Scoped Board/Auth gateway: only T-001 is active in (wsA, boardA); T-005 is archived; T-006 is in wsB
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
                public boolean boardBelongsToWorkspace(UUID workspaceId, UUID boardId) {
                    return wsA.equals(workspaceId) && boardA.equals(boardId);
                }

                @Override
                public Map<String, ResolvedTaskRef> resolveTaskReferences(UUID workspaceId, UUID boardId, List<String> taskKeys) {
                    var out = new java.util.LinkedHashMap<String, ResolvedTaskRef>();
                    if (wsA.equals(workspaceId) && boardA.equals(boardId)) {
                        if (taskKeys.contains("T-001")) {
                            out.put("T-001", new ResolvedTaskRef(taskA1, boardA, wsA, "T-001", false));
                        }
                        if (taskKeys.contains("T-005")) {
                            out.put("T-005", new ResolvedTaskRef(taskArchived, boardA, wsA, "T-005", true));
                        }
                    }
                    // Simulate a buggy foreign lookup attempting to leak wsB task: GitCI MUST still reject it!
                    if (taskKeys.contains("T-006")) {
                        out.put("T-006", new ResolvedTaskRef(taskB6, UUID.randomUUID(), wsB, "T-006", false));
                    }
                    return out;
                }

                @Override
                public Optional<Boolean> checkTaskInWorkspace(UUID workspaceId, UUID taskId) {
                    return Optional.of(wsA.equals(workspaceId) && taskA1.equals(taskId));
                }
            };

            var verifier = new GitHubRawWebhookVerifier(ds, aesKey, 4096);
            var webhookService = new SplitGitHubWebhookService(ds, verifier, scopedReads);
            Clock fixedClock = Clock.fixed(BASE_TIME, ZoneOffset.UTC);
            HttpClient http = HttpClient.newHttpClient();

            try (var server = new SplitGitHubWebhookHttpServer(webhookService, fixedClock);
                 var broker = new RabbitMqSplitBroker(
                         rabbit.getHost(), rabbit.getAmqpPort(), rabbit.getAdminUsername(), rabbit.getAdminPassword(), 5000)) {

                broker.declareAndBindDestinationQueue("board");
                broker.declareAndBindDestinationQueue("notification");
                var relay = new GitCiOutboxRelayWorker(ds, broker);

                // --- 1. Negative security checks: zero side effects ---
                byte[] validPushBytes = JSON.writeValueAsBytes(pushPayload(41001L, "feature/T-001", hexSha('a', 1),
                        "feat: implement T-001", BASE_TIME));
                String validSig = GitHubRawWebhookVerifier.signHmacSha256(validPushBytes, SECRET_CURRENT);

                // Missing signature -> 401
                assertEquals(401, postRaw(http, server.webhookUrl(repoId), "push", UUID.randomUUID().toString(),
                        null, "application/json", validPushBytes).statusCode());

                // Payload tampering (1 trailing space after signing) -> 401
                byte[] tampered = (new String(validPushBytes, StandardCharsets.UTF_8) + " ").getBytes(StandardCharsets.UTF_8);
                assertEquals(401, postRaw(http, server.webhookUrl(repoId), "push", UUID.randomUUID().toString(),
                        validSig, "application/json", tampered).statusCode());

                // Unknown repositoryId -> 401
                assertEquals(401, postRaw(http, server.webhookUrl(UUID.randomUUID()), "push", UUID.randomUUID().toString(),
                        validSig, "application/json", validPushBytes).statusCode());

                // Wrong repo (valid HMAC for repoId, but JSON repository.id belongs to another repo 99999) -> 401
                byte[] wrongRepoBytes = JSON.writeValueAsBytes(pushPayload(99999L, "feature/T-001", hexSha('a', 2),
                        "feat: spoofed repo T-001", BASE_TIME));
                assertEquals(401, postRaw(http, server.webhookUrl(repoId), "push", UUID.randomUUID().toString(),
                        GitHubRawWebhookVerifier.signHmacSha256(wrongRepoBytes, SECRET_CURRENT),
                        "application/json", wrongRepoBytes).statusCode());

                // Malformed JSON trailing token -> 400
                byte[] trailingJson = "{\"repository\":{\"id\":41001}} trailing".getBytes(StandardCharsets.UTF_8);
                assertEquals(400, postRaw(http, server.webhookUrl(repoId), "push", UUID.randomUUID().toString(),
                        GitHubRawWebhookVerifier.signHmacSha256(trailingJson, SECRET_CURRENT),
                        "application/json", trailingJson).statusCode());

                // Missing delivery header -> 400; Unsupported media -> 415; Oversized -> 413
                assertEquals(400, postRaw(http, server.webhookUrl(repoId), "push", null,
                        validSig, "application/json", validPushBytes).statusCode());
                assertEquals(415, postRaw(http, server.webhookUrl(repoId), "push", UUID.randomUUID().toString(),
                        validSig, "text/plain", validPushBytes).statusCode());
                byte[] oversized = new byte[5000];
                assertEquals(413, postRaw(http, server.webhookUrl(repoId), "push", UUID.randomUUID().toString(),
                        GitHubRawWebhookVerifier.signHmacSha256(oversized, SECRET_CURRENT),
                        "application/json", oversized).statusCode());

                // All-zero SHA -> 400; Incomplete push -> 422
                byte[] zeroSha = JSON.writeValueAsBytes(pushPayload(41001L, "feature/T-001", "0".repeat(40),
                        "feat: T-001", BASE_TIME));
                assertEquals(400, postRaw(http, server.webhookUrl(repoId), "push", UUID.randomUUID().toString(),
                        GitHubRawWebhookVerifier.signHmacSha256(zeroSha, SECRET_CURRENT),
                        "application/json", zeroSha).statusCode());

                byte[] incomplete = JSON.writeValueAsBytes(Map.of(
                        "repository", Map.of("id", 41001L),
                        "ref", "refs/heads/main",
                        "size", 5,
                        "commits", List.of(Map.of("id", hexSha('a', 3), "message", "T-001", "timestamp", BASE_TIME.toString()))));
                assertEquals(422, postRaw(http, server.webhookUrl(repoId), "push", UUID.randomUUID().toString(),
                        GitHubRawWebhookVerifier.signHmacSha256(incomplete, SECRET_CURRENT),
                        "application/json", incomplete).statusCode());

                assertEquals(0L, count(ds, "github_webhook_receipts"));
                assertEquals(0L, count(ds, "git_commits"));
                assertEquals(0L, count(ds, "git_domain_event_outbox"));

                // --- 2. Signed push with valid previous secret + duplicate delivery ID ---
                String pushDeliveryId = UUID.randomUUID().toString();
                String prevSig = GitHubRawWebhookVerifier.signHmacSha256(validPushBytes, SECRET_PREV_VALID);
                assertEquals(204, postRaw(http, server.webhookUrl(repoId), "push", pushDeliveryId,
                        prevSig, "application/json", validPushBytes).statusCode());
                // Duplicate delivery ID -> 204 idempotent, zero duplicate commits or outbox rows!
                assertEquals(204, postRaw(http, server.webhookUrl(repoId), "push", pushDeliveryId,
                        prevSig, "application/json", validPushBytes).statusCode());

                assertEquals(1L, count(ds, "github_webhook_receipts"));
                assertEquals(1L, count(ds, "git_commits"));
                assertEquals(1L, count(ds, "git_commit_task_links"));
                assertEquals(1L, count(ds, "git_domain_event_outbox"));

                // Relay git.commit_linked via real RabbitMQ -> board queue
                assertEquals(1, relay.relayPending(BASE_TIME, 10));
                assertEquals("PUBLISHED", singleString(ds, "SELECT status FROM git_domain_event_outbox"));

                List<SplitEventEnvelope> boardEnvelopes = new ArrayList<>();
                assertEquals(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED,
                        broker.consumeOne("board", env -> {
                            boardEnvelopes.add(env);
                            return ConsumerDeliveryOutcome.COMMITTED_AND_ACKED;
                        }));
                assertEquals(1, boardEnvelopes.size());
                assertEquals("git.commit_linked", boardEnvelopes.getFirst().eventType());
                assertEquals(taskA1, boardEnvelopes.getFirst().aggregateId());
                assertEquals(wsA, boardEnvelopes.getFirst().workspaceId());
                assertNull(broker.consumeOne("board", env -> ConsumerDeliveryOutcome.COMMITTED_AND_ACKED));

                // --- 3. Cross-workspace (T-006) & archived (T-005) produce ZERO links and ZERO outbox rows ---
                byte[] crossTenantPush = JSON.writeValueAsBytes(pushPayload(41001L, "feature/cross", hexSha('b', 1),
                        "chore: T-005 archived and T-006 foreign workspace", BASE_TIME));
                assertEquals(204, postRaw(http, server.webhookUrl(repoId), "push", UUID.randomUUID().toString(),
                        GitHubRawWebhookVerifier.signHmacSha256(crossTenantPush, SECRET_CURRENT),
                        "application/json", crossTenantPush).statusCode());
                assertEquals(1L, count(ds, "git_commit_task_links"), "No link for archived or cross-workspace task");
                assertEquals(1L, count(ds, "git_domain_event_outbox"));

                // --- 4. Per-destination durability on git.pr_opened (board + notification) + stale PR after merge ---
                // Unbind notification queue to prove git_domain_event_outbox stays PENDING when 1 destination is unroutable
                broker.unbindDestinationQueue("notification");

                byte[] prOpenBytes = JSON.writeValueAsBytes(prPayload(41001L, "opened", 42, "T-001: Open PR",
                        "feature/T-001", "develop", "open", false, hexSha('a', 1), BASE_TIME.plusSeconds(10)));
                assertEquals(204, postRaw(http, server.webhookUrl(repoId), "pull_request", UUID.randomUUID().toString(),
                        GitHubRawWebhookVerifier.signHmacSha256(prOpenBytes, SECRET_CURRENT),
                        "application/json", prOpenBytes).statusCode());

                assertEquals(2, relay.relayPending(BASE_TIME.plusSeconds(11), 10));
                // board confirmed, notification unroutable -> parent MUST remain PENDING!
                assertEquals("PENDING", singleString(ds,
                        "SELECT status FROM git_domain_event_outbox WHERE event_type = 'git.pr_opened'"));

                // Rebind notification and retry after backoff -> now parent transitions to PUBLISHED!
                broker.declareAndBindDestinationQueue("notification");
                assertEquals(1, relay.relayPending(BASE_TIME.plusSeconds(20), 10));
                assertEquals("PUBLISHED", singleString(ds,
                        "SELECT status FROM git_domain_event_outbox WHERE event_type = 'git.pr_opened'"));

                // Drain board + notification queues for git.pr_opened
                List<SplitEventEnvelope> prBoard = new ArrayList<>();
                List<SplitEventEnvelope> prNotif = new ArrayList<>();
                broker.consumeOne("board", env -> {
                    prBoard.add(env);
                    return ConsumerDeliveryOutcome.COMMITTED_AND_ACKED;
                });
                broker.consumeOne("notification", env -> {
                    prNotif.add(env);
                    return ConsumerDeliveryOutcome.COMMITTED_AND_ACKED;
                });
                assertEquals(1, prBoard.size());
                assertEquals(1, prNotif.size());
                assertEquals("git.pr_opened", prBoard.getFirst().eventType());
                assertEquals("git.pr_opened", prNotif.getFirst().eventType());
                assertEquals(prBoard.getFirst().eventId(), prNotif.getFirst().eventId());

                // Merge PR #42
                byte[] prMergeBytes = JSON.writeValueAsBytes(prPayload(41001L, "closed", 42, "T-001: Open PR",
                        "feature/T-001", "develop", "closed", true, hexSha('a', 1), BASE_TIME.plusSeconds(30)));
                assertEquals(204, postRaw(http, server.webhookUrl(repoId), "pull_request", UUID.randomUUID().toString(),
                        GitHubRawWebhookVerifier.signHmacSha256(prMergeBytes, SECRET_CURRENT),
                        "application/json", prMergeBytes).statusCode());
                assertEquals("MERGED", singleString(ds, "SELECT status FROM pull_requests WHERE pr_number = 42"));
                long outboxCountAfterMerge = count(ds, "git_domain_event_outbox");

                // Stale PR: late 'opened' webhook after MERGED -> MUST NOT revert status to OPEN or emit git.pr_opened!
                byte[] stalePrOpen = JSON.writeValueAsBytes(prPayload(41001L, "opened", 42, "T-001: Stale Open PR",
                        "feature/T-001", "develop", "open", false, hexSha('a', 1), BASE_TIME.plusSeconds(15)));
                assertEquals(204, postRaw(http, server.webhookUrl(repoId), "pull_request", UUID.randomUUID().toString(),
                        GitHubRawWebhookVerifier.signHmacSha256(stalePrOpen, SECRET_CURRENT),
                        "application/json", stalePrOpen).statusCode());

                assertEquals("MERGED", singleString(ds, "SELECT status FROM pull_requests WHERE pr_number = 42"));
                assertEquals(outboxCountAfterMerge, count(ds, "git_domain_event_outbox"),
                        "Stale PR open after merge must not enqueue git.pr_opened");

                // Expired previous secret must be rejected (401)
                String expiredCipher = GitCiOfflineBindingCommand.encryptCanonicalEnvelope(repoId, SECRET_PREV_EXPIRED, aesKey);
                try (Connection c = ds.getConnection();
                        PreparedStatement ps = c.prepareStatement("""
                                UPDATE repositories
                                SET previous_webhook_secret_ciphertext = ?, previous_secret_valid_until = ?
                                WHERE id = ?
                                """)) {
                    ps.setString(1, expiredCipher);
                    ps.setTimestamp(2, Timestamp.from(BASE_TIME.minusSeconds(60)));
                    ps.setObject(3, repoId);
                    ps.executeUpdate();
                }
                assertEquals(401, postRaw(http, server.webhookUrl(repoId), "push", UUID.randomUUID().toString(),
                        GitHubRawWebhookVerifier.signHmacSha256(validPushBytes, SECRET_PREV_EXPIRED),
                        "application/json", validPushBytes).statusCode());
            }
        }
    }

    private static HttpResponse<String> postRaw(
            HttpClient client, String url, String event, String deliveryId,
            String signature, String contentType, byte[] body) throws Exception {
        var req = HttpRequest.newBuilder(URI.create(url))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (contentType != null) {
            req.header("Content-Type", contentType);
        }
        if (event != null) {
            req.header("X-GitHub-Event", event);
        }
        if (deliveryId != null) {
            req.header("X-GitHub-Delivery", deliveryId);
        }
        if (signature != null) {
            req.header("X-Hub-Signature-256", signature);
        }
        return client.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static Map<String, Object> pushPayload(long remoteRepoId, String branch, String sha, String message, Instant ts) {
        return Map.of(
                "repository", Map.of("id", remoteRepoId),
                "ref", "refs/heads/" + branch,
                "after", sha,
                "deleted", false,
                "commits", List.of(Map.of(
                        "id", sha,
                        "message", message,
                        "timestamp", ts.toString(),
                        "author", Map.of("name", "DevFlow Dev", "username", "dev-tien"))));
    }

    private static Map<String, Object> prPayload(
            long remoteRepoId, String action, int number, String title,
            String headRef, String baseRef, String state, boolean merged, String headSha, Instant updatedAt) {
        return Map.of(
                "action", action,
                "repository", Map.of("id", remoteRepoId),
                "pull_request", Map.of(
                        "number", number,
                        "title", title,
                        "state", state,
                        "merged", merged,
                        "html_url", "https://github.com/devflow/app-a/pull/" + number,
                        "updated_at", updatedAt.toString(),
                        "head", Map.of("ref", headRef, "sha", headSha),
                        "base", Map.of("ref", baseRef)));
    }

    private static String hexSha(char prefix, int n) {
        String s = String.valueOf(prefix).repeat(36) + String.format("%04x", n);
        assertNotNull(s);
        return s;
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
