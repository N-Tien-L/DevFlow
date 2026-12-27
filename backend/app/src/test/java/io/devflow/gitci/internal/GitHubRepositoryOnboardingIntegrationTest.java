package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.testsupport.SharedPostgresDatabase;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** PostgreSQL 17 end-to-end tests for T-058 onboarding, rotation, signed ping binding and health. */
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "devflow.gitci.outbox.worker-enabled=false",
        "devflow.gitci.ci.fetch-enabled=false",
        "devflow.gitci.ci.publish-enabled=false",
        "devflow.board.git.auto-transition-enabled=false",
        "devflow.gitci.read.rate-limit.capacity=500"
})
class GitHubRepositoryOnboardingIntegrationTest extends SharedPostgresDatabase {
    private static final String ENCRYPTION_KEY = Base64.getEncoder().encodeToString(
            "c058-test-key-0123456789abcdef01".getBytes(StandardCharsets.UTF_8));
    private static final String PUBLIC_BASE_URL = "https://devflow.example.com";
    private static final UUID LEGACY_BINDING = UUID.fromString("c0580000-0000-4000-8000-000000000099");

    static final Database DB = newPostgresDatabase();

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", DB::getJdbcUrl);
        r.add("spring.datasource.username", DB::getUsername);
        r.add("spring.datasource.password", DB::getPassword);
        r.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        r.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        r.add("spring.flyway.enabled", () -> "true");
        r.add("devflow.gitci.github-webhook.enabled", () -> "true");
        r.add("devflow.gitci.repository-secrets.key", () -> ENCRYPTION_KEY);
        r.add("devflow.gitci.repository-onboarding.public-base-url", () -> PUBLIC_BASE_URL);
        String prefix = "devflow.gitci.github-webhook.bindings[" + LEGACY_BINDING + "].";
        r.add(prefix + "reference", () -> "test:t058:legacy");
        r.add(prefix + "current", () -> "legacy-only-secret-0123456789-abcdef");
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired JwtTokenProvider tokens;
    @Autowired GitHubDeliveryAttemptCleanup cleanup;

    private UUID owner;
    private UUID admin;
    private UUID member;
    private UUID outsider;
    private UUID workspace;
    private UUID foreignWorkspace;
    private UUID board;
    private UUID foreignBoard;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM github_webhook_delivery_attempts");
        jdbc.update("DELETE FROM github_webhook_receipts");
        jdbc.update("DELETE FROM git_domain_event_outbox");
        jdbc.update("DELETE FROM repositories");
        jdbc.update("DELETE FROM boards");
        jdbc.update("DELETE FROM board_task_key_counters");
        jdbc.update("DELETE FROM workspace_members");
        jdbc.update("DELETE FROM workspaces");
        jdbc.update("DELETE FROM users");
        owner = createUser();
        admin = createUser();
        member = createUser();
        outsider = createUser();
        workspace = createWorkspace(owner);
        addMember(workspace, owner, "OWNER");
        addMember(workspace, admin, "ADMIN");
        addMember(workspace, member, "MEMBER");
        foreignWorkspace = createWorkspace(outsider);
        addMember(foreignWorkspace, outsider, "OWNER");
        board = createBoard(workspace);
        foreignBoard = createBoard(foreignWorkspace);
    }

    @Test
    void registersListsRotatesAndNeverExposesSecretsInReads() throws Exception {
        MvcResult created = mvc.perform(post("/api/v1/gitci/workspaces/{ws}/repositories", workspace)
                        .header("Authorization", bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"repository":"DevFlow/App","boardId":"%s"}
                                """.formatted(board)))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.repository.status").value("PENDING"))
                .andExpect(jsonPath("$.repository.verified").value(false))
                .andReturn();
        JsonNode body = json.readTree(created.getResponse().getContentAsString());
        String secret = body.path("webhookSecret").asText();
        String repositoryId = body.path("repository").path("id").asText();
        assertThat(body.path("repository").path("callbackUrl").asText())
                .isEqualTo(PUBLIC_BASE_URL + "/api/v1/gitci/webhook/github?repositoryId=" + repositoryId);
        assertThat(secret).matches("^[A-Za-z0-9_-]{43}$");

        MvcResult list = mvc.perform(get("/api/v1/gitci/workspaces/{ws}/repositories", workspace)
                        .header("Authorization", bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.repositories.length()").value(1))
                .andExpect(jsonPath("$.repositories[0].id").value(repositoryId))
                .andExpect(jsonPath("$.repositories[0].managedSecret").value(true))
                .andReturn();
        String listJson = list.getResponse().getContentAsString();
        assertThat(listJson).doesNotContain(secret).doesNotContain("v1:1:").doesNotContain("webhookSecret");

        // Duplicate mapping is rejected before a second secret exists.
        mvc.perform(post("/api/v1/gitci/workspaces/{ws}/repositories", workspace)
                        .header("Authorization", bearer(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"repository\":\"devflow/app\",\"boardId\":\"" + board + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REPOSITORY_ALREADY_CONNECTED"));

        mvc.perform(post("/api/v1/gitci/workspaces/{ws}/repositories", workspace)
                        .header("Authorization", bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"repository\":\"devflow/app\",\"boardId\":\"" + foreignBoard + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BOARD_NOT_IN_WORKSPACE"));

        mvc.perform(post("/api/v1/gitci/workspaces/{ws}/repositories", workspace)
                        .header("Authorization", bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"repository\":\"https://github.com/devflow/app\",\"boardId\":\"" + board + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        mvc.perform(get("/api/v1/gitci/workspaces/{ws}/repositories", workspace)
                        .header("Authorization", bearer(member)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ADMIN_REQUIRED"));
        mvc.perform(get("/api/v1/gitci/workspaces/{ws}/repositories", workspace)
                        .header("Authorization", bearer(outsider)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("WORKSPACE_NOT_FOUND"));

        // Rotation: new secret once, previous secret valid only during the overlap.
        MvcResult rotated = mvc.perform(post("/api/v1/gitci/workspaces/{ws}/repositories/{id}/rotate-secret",
                        workspace, repositoryId)
                        .header("Authorization", bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.previousSecretValidUntil").isNotEmpty())
                .andReturn();
        JsonNode rotation = json.readTree(rotated.getResponse().getContentAsString());
        String newSecret = rotation.path("webhookSecret").asText();
        assertThat(newSecret).isNotEqualTo(secret);

        String ping = pingBody("987654", "DevFlow/App");
        assertThat(sendWebhook(repositoryId, ping, sign(ping, newSecret), "rotate-new", "ping")).isEqualTo(200);
        assertThat(sendWebhook(repositoryId, ping, sign(ping, secret), "rotate-old-valid", "ping")).isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT remote_repo_id FROM repositories WHERE id = ?",
                String.class, UUID.fromString(repositoryId))).isEqualTo("987654");

        jdbc.update("UPDATE repositories SET previous_secret_valid_until = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(60)), UUID.fromString(repositoryId));
        assertThat(sendWebhook(repositoryId, ping, sign(ping, secret), "rotate-old-expired", "ping")).isEqualTo(401);

        // A verified delivery with an invalid payload is a failed attempt; a forged request is not.
        String badPush = "{\"repository\":{\"id\":987654}}";
        assertThat(sendWebhook(repositoryId, badPush, sign(badPush, newSecret), "bad-push", "push")).isEqualTo(400);
        assertThat(sendWebhook(repositoryId, ping, "sha256=" + "0".repeat(64), "forged", "ping")).isEqualTo(401);

        mvc.perform(get("/api/v1/gitci/workspaces/{ws}/repositories", workspace)
                        .header("Authorization", bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.repositories[0].status").value("DEGRADED"))
                .andExpect(jsonPath("$.repositories[0].verified").value(true))
                .andExpect(jsonPath("$.repositories[0].recentFailureCount").value(1))
                .andExpect(jsonPath("$.repositories[0].lastDeliveryAt").isNotEmpty());

        // A GitHub retry with the same delivery id does not count twice.
        assertThat(sendWebhook(repositoryId, badPush, sign(badPush, newSecret), "bad-push", "push")).isEqualTo(400);
        mvc.perform(get("/api/v1/gitci/workspaces/{ws}/repositories", workspace)
                        .header("Authorization", bearer(owner)))
                .andExpect(jsonPath("$.repositories[0].recentFailureCount").value(1));

        // Failures older than the 24-hour window drop out of the reported health count.
        jdbc.update("UPDATE github_webhook_delivery_attempts SET occurred_at = CURRENT_TIMESTAMP - INTERVAL '25 hours' "
                + "WHERE delivery_id = 'bad-push'");
        mvc.perform(get("/api/v1/gitci/workspaces/{ws}/repositories", workspace)
                        .header("Authorization", bearer(owner)))
                .andExpect(jsonPath("$.repositories[0].recentFailureCount").value(0))
                .andExpect(jsonPath("$.repositories[0].status").value("VERIFIED"));
    }

    @Test
    void signedPingWithMismatchedIdentityLeavesTheConnectionPending() throws Exception {
        String repositoryId = register("Other/Repo");
        String secret = jdbc.queryForObject("SELECT webhook_secret_ciphertext FROM repositories WHERE id = ?",
                String.class, UUID.fromString(repositoryId));
        assertThat(secret).startsWith("v1:1:");

        String wrongPing = pingBody("555555", "someone/else");
        assertThat(sendWebhook(repositoryId, wrongPing, sign(wrongPing, currentSecret(repositoryId)),
                "wrong-ping", "ping")).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT remote_repo_id FROM repositories WHERE id = ?",
                String.class, UUID.fromString(repositoryId))).isNull();
        mvc.perform(get("/api/v1/gitci/workspaces/{ws}/repositories", workspace)
                        .header("Authorization", bearer(owner)))
                .andExpect(jsonPath("$.repositories[0].status").value("PENDING"))
                .andExpect(jsonPath("$.repositories[0].verified").value(false));
    }

    @Test
    void schemaEnforcesPendingIdentitySecretSourceAndRetentionIndexes() throws Exception {
        register("Canonical/Repo");

        assertThatThrownBy(() -> jdbc.update("""
                        INSERT INTO repositories
                            (workspace_id, provider, remote_repo_id, name, repository_url,
                             webhook_secret_ref, webhook_secret_ciphertext, webhook_secret_key_version)
                        VALUES (?, 'GITHUB', NULL, 'canonical/repo', 'https://github.com/canonical/repo',
                                NULL, 'v1:1:abc', 1)
                        """, workspace))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);

        assertThatThrownBy(() -> jdbc.update("""
                        INSERT INTO repositories
                            (workspace_id, provider, remote_repo_id, name, repository_url, webhook_secret_ref)
                        VALUES (?, 'GITHUB', NULL, 'half/configured', 'https://github.com/half/configured', NULL)
                        """, workspace))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);

        assertThatThrownBy(() -> jdbc.update("""
                        INSERT INTO repositories
                            (workspace_id, provider, remote_repo_id, name, repository_url,
                             webhook_secret_ref, webhook_secret_ciphertext)
                        VALUES (?, 'GITHUB', NULL, 'missing/version', 'https://github.com/missing/version',
                                NULL, 'v1:1:abc')
                        """, workspace))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_indexes WHERE indexname IN "
                        + "('uq_repositories_pending_canonical', 'idx_github_attempt_repo_occurred', "
                        + "'idx_github_attempt_occurred')", Integer.class)).isEqualTo(3);

        // Existing legacy rows keep working and still satisfy the original invariants.
        jdbc.update("""
                INSERT INTO repositories
                    (workspace_id, provider, remote_repo_id, name, repository_url, webhook_secret_ref)
                VALUES (?, 'GITHUB', '123456', 'legacy/repo', 'https://github.com/legacy/repo', 'test:legacy')
                """, workspace);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM repositories WHERE name = 'legacy/repo'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void healthWriteFailureDoesNotAlterSuccessfulIngestion() throws Exception {
        String repositoryId = register("Health/Repo");
        String secret = currentSecret(repositoryId);
        String ping = pingBody("777777", "Health/Repo");
        jdbc.execute("ALTER TABLE github_webhook_delivery_attempts RENAME TO github_webhook_delivery_attempts_offline");
        try {
            assertThat(sendWebhook(repositoryId, ping, sign(ping, secret), "health-offline", "ping")).isEqualTo(200);
        } finally {
            jdbc.execute("ALTER TABLE github_webhook_delivery_attempts_offline RENAME TO github_webhook_delivery_attempts");
        }
        assertThat(jdbc.queryForObject("SELECT status FROM github_webhook_receipts WHERE repository_id = ? "
                + "AND delivery_id = 'health-offline'", String.class, UUID.fromString(repositoryId)))
                .isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT remote_repo_id FROM repositories WHERE id = ?",
                String.class, UUID.fromString(repositoryId))).isEqualTo("777777");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_webhook_delivery_attempts", Integer.class)).isZero();
    }

    @Test
    void onlyASignedPingCanBindAnUnboundRepository() throws Exception {
        String repositoryId = register("Bind/Only");
        String secret = currentSecret(repositoryId);
        String repository = "\"repository\":{\"id\":424242,\"full_name\":\"Bind/Only\"}";
        String push = "{\"ref\":\"refs/heads/main\",\"after\":\"" + "a".repeat(40)
                + "\",\"commits\":[]," + repository + "}";
        String pullRequest = "{\"action\":\"opened\",\"pull_request\":{}," + repository + "}";
        String workflowRun = "{\"action\":\"completed\",\"workflow_run\":{}," + repository + "}";

        assertThat(sendWebhook(repositoryId, push, sign(push, secret), "unbound-push", "push")).isEqualTo(401);
        assertThat(sendWebhook(repositoryId, pullRequest, sign(pullRequest, secret), "unbound-pr", "pull_request"))
                .isEqualTo(401);
        assertThat(sendWebhook(repositoryId, workflowRun, sign(workflowRun, secret), "unbound-run", "workflow_run"))
                .isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT remote_repo_id FROM repositories WHERE id = ?",
                String.class, UUID.fromString(repositoryId))).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_webhook_receipts WHERE repository_id = ?",
                Integer.class, UUID.fromString(repositoryId))).isZero();

        String ping = pingBody("424242", "Bind/Only");
        assertThat(sendWebhook(repositoryId, ping, sign(ping, secret), "unbound-ping", "ping")).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT remote_repo_id FROM repositories WHERE id = ?",
                String.class, UUID.fromString(repositoryId))).isEqualTo("424242");
    }

    @Test
    void tamperedStoredCiphertextFailsClosedWithoutFallingBackToProperties() throws Exception {
        String repositoryId = register("Tampered/Repo");
        String secret = currentSecret(repositoryId);
        jdbc.update("UPDATE repositories SET webhook_secret_ciphertext = ? WHERE id = ?",
                "v1:1:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
                UUID.fromString(repositoryId));

        String ping = pingBody("888888", "Tampered/Repo");
        assertThat(sendWebhook(repositoryId, ping, sign(ping, secret), "tampered", "ping")).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT remote_repo_id FROM repositories WHERE id = ?",
                String.class, UUID.fromString(repositoryId))).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_webhook_receipts WHERE repository_id = ?",
                Integer.class, UUID.fromString(repositoryId))).isZero();
    }

    @Test
    void cleanupRemovesOnlyAttemptsOlderThanRetentionInBoundedBatches() throws Exception {
        String repositoryId = register("Cleanup/Repo");
        UUID id = UUID.fromString(repositoryId);
        jdbc.update("INSERT INTO github_webhook_delivery_attempts "
                        + "(repository_id, delivery_id, event_name, outcome, occurred_at) "
                        + "VALUES (?, 'old-delivery', 'ping', 'FAILED', CURRENT_TIMESTAMP - INTERVAL '40 days'), "
                        + "(?, 'recent-delivery', 'ping', 'FAILED', CURRENT_TIMESTAMP)",
                id, id);

        cleanup.clean();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_webhook_delivery_attempts "
                + "WHERE repository_id = ? AND delivery_id = 'old-delivery'", Integer.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_webhook_delivery_attempts "
                + "WHERE repository_id = ? AND delivery_id = 'recent-delivery'", Integer.class, id)).isEqualTo(1);
    }

    @Test
    void cleanupClearsOnlyExpiredRotatedPreviousSecrets() throws Exception {
        String repositoryId = register("Rotated/Repo");
        UUID id = UUID.fromString(repositoryId);
        mvc.perform(post("/api/v1/gitci/workspaces/{ws}/repositories/{id}/rotate-secret", workspace, repositoryId)
                        .header("Authorization", bearer(owner)))
                .andExpect(status().isOk());

        cleanup.clean();
        assertThat(jdbc.queryForObject("SELECT previous_webhook_secret_ciphertext FROM repositories WHERE id = ?",
                String.class, id)).isNotNull();

        jdbc.update("UPDATE repositories SET previous_secret_valid_until = CURRENT_TIMESTAMP - INTERVAL '1 minute' "
                + "WHERE id = ?", id);
        cleanup.clean();
        assertThat(jdbc.queryForObject("SELECT previous_webhook_secret_ciphertext FROM repositories WHERE id = ?",
                String.class, id)).isNull();
        assertThat(jdbc.queryForObject("SELECT previous_secret_valid_until FROM repositories WHERE id = ?",
                Timestamp.class, id)).isNull();
        assertThat(jdbc.queryForObject("SELECT webhook_secret_ciphertext FROM repositories WHERE id = ?",
                String.class, id)).isNotNull();
    }

    @Test
    void onlyTheOwnerCanTestOrDisconnectAConnection() throws Exception {
        String repositoryId = register("Owner/Only");
        for (UUID caller : new UUID[] {admin, member}) {
            mvc.perform(post("/api/v1/gitci/workspaces/{ws}/repositories/{id}/test", workspace, repositoryId)
                            .header("Authorization", bearer(caller)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("WORKSPACE_OWNER_REQUIRED"));
            mvc.perform(delete("/api/v1/gitci/workspaces/{ws}/repositories/{id}", workspace, repositoryId)
                            .header("Authorization", bearer(caller)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("WORKSPACE_OWNER_REQUIRED"));
        }
        mvc.perform(delete("/api/v1/gitci/workspaces/{ws}/repositories/{id}", workspace, repositoryId)
                        .header("Authorization", bearer(outsider)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("WORKSPACE_NOT_FOUND"));
        // The owner of another workspace cannot reach this repository through their own workspace.
        mvc.perform(delete("/api/v1/gitci/workspaces/{ws}/repositories/{id}", foreignWorkspace, repositoryId)
                        .header("Authorization", bearer(outsider)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REPOSITORY_NOT_FOUND"));
        mvc.perform(post("/api/v1/gitci/workspaces/{ws}/repositories/{id}/test", foreignWorkspace, repositoryId)
                        .header("Authorization", bearer(outsider)))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/v1/gitci/workspaces/{ws}/repositories/{id}", workspace, repositoryId))
                .andExpect(status().isUnauthorized());
        assertThat(currentSecret(repositoryId)).isNotBlank();
    }

    @Test
    void testReportsTheFirstProblemToFix() throws Exception {
        String repositoryId = register("Check/Repo");
        String secret = currentSecret(repositoryId);
        assertCheck(repositoryId, "WAITING_FOR_PING", false);

        String ping = pingBody("31337", "Check/Repo");
        assertThat(sendWebhook(repositoryId, ping, sign(ping, secret), "check-ping", "ping")).isEqualTo(200);
        MvcResult ready = assertCheck(repositoryId, "READY", true);
        assertThat(ready.getResponse().getContentAsString()).doesNotContain(secret).doesNotContain("v1:1:");
        assertThat(json.readTree(ready.getResponse().getContentAsString()).path("lastDeliveryEvent").asText())
                .isEqualTo("ping");

        String badPush = "{\"repository\":{\"id\":31337}}";
        assertThat(sendWebhook(repositoryId, badPush, sign(badPush, secret), "check-bad", "push")).isEqualTo(400);
        assertCheck(repositoryId, "LAST_DELIVERY_FAILED", false);

        jdbc.update("UPDATE repositories SET webhook_secret_ciphertext = 'v1:1:broken' WHERE id = ?",
                UUID.fromString(repositoryId));
        assertCheck(repositoryId, "SECRET_UNREADABLE", false);
    }

    @Test
    void disconnectErasesSecretsRefusesDeliveriesAndKeepsHistoryForReconnection() throws Exception {
        String repositoryId = register("Leaving/Repo");
        UUID id = UUID.fromString(repositoryId);
        String secret = currentSecret(repositoryId);
        String ping = pingBody("606060", "Leaving/Repo");
        assertThat(sendWebhook(repositoryId, ping, sign(ping, secret), "leave-1", "ping")).isEqualTo(200);
        jdbc.update("INSERT INTO git_commits(repository_id, sha, message, committed_at) VALUES (?, ?, 'kept', now())",
                id, "a".repeat(40));

        mvc.perform(delete("/api/v1/gitci/workspaces/{ws}/repositories/{id}", workspace, repositoryId)
                        .header("Authorization", bearer(owner)))
                .andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("SELECT webhook_secret_ciphertext FROM repositories WHERE id = ?",
                String.class, id)).isNull();
        assertThat(sendWebhook(repositoryId, ping, sign(ping, secret), "leave-2", "ping")).isEqualTo(401);
        mvc.perform(get("/api/v1/gitci/workspaces/{ws}/repositories", workspace)
                        .header("Authorization", bearer(owner)))
                .andExpect(jsonPath("$.repositories.length()").value(0));
        for (var gone : new org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder[] {
                delete("/api/v1/gitci/workspaces/{ws}/repositories/{id}", workspace, repositoryId),
                post("/api/v1/gitci/workspaces/{ws}/repositories/{id}/test", workspace, repositoryId),
                post("/api/v1/gitci/workspaces/{ws}/repositories/{id}/rotate-secret", workspace, repositoryId)}) {
            mvc.perform(gone.header("Authorization", bearer(owner)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("REPOSITORY_NOT_FOUND"));
        }

        assertThat(register("leaving/repo")).as("the same workspace reuses the row").isEqualTo(repositoryId);
        String fresh = currentSecret(repositoryId);
        assertThat(fresh).isNotEqualTo(secret);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM git_commits WHERE repository_id = ?", Integer.class, id))
                .isEqualTo(1);
        assertCheck(repositoryId, "WAITING_FOR_PING", false);
        String again = pingBody("606060", "leaving/repo");
        assertThat(sendWebhook(repositoryId, again, sign(again, secret), "leave-3", "ping")).isEqualTo(401);
        assertThat(sendWebhook(repositoryId, again, sign(again, fresh), "leave-4", "ping")).isEqualTo(200);
        assertCheck(repositoryId, "READY", true);
    }

    @Test
    void aDisconnectedRepositoryCanBeConnectedByAnotherWorkspace() throws Exception {
        String repositoryId = register("Moving/Repo");
        mvc.perform(delete("/api/v1/gitci/workspaces/{ws}/repositories/{id}", workspace, repositoryId)
                        .header("Authorization", bearer(owner)))
                .andExpect(status().isNoContent());

        MvcResult moved = mvc.perform(post("/api/v1/gitci/workspaces/{ws}/repositories", foreignWorkspace)
                        .header("Authorization", bearer(outsider))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"repository\":\"Moving/Repo\",\"boardId\":\"" + foreignBoard + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        assertThat(json.readTree(moved.getResponse().getContentAsString()).path("repository").path("id").asText())
                .as("history never follows a repository into another workspace").isNotEqualTo(repositoryId);
    }

    @Test
    void repositoryDisconnectConstraintRejectsSecretsWhenDisconnectedAndMissingSecretsWhenConnected() throws Exception {
        String repositoryId = register("Constraint/Repo");
        UUID id = UUID.fromString(repositoryId);
        mvc.perform(post("/api/v1/gitci/workspaces/{ws}/repositories/{id}/rotate-secret", workspace, repositoryId)
                        .header("Authorization", bearer(owner)))
                .andExpect(status().isOk());

        assertThatThrownBy(() -> jdbc.update("UPDATE repositories SET disconnected_at = now() WHERE id = ?", id))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_repositories_secret_source");

        mvc.perform(delete("/api/v1/gitci/workspaces/{ws}/repositories/{id}", workspace, repositoryId)
                        .header("Authorization", bearer(owner)))
                .andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject(
                "SELECT webhook_secret_ciphertext IS NULL AND previous_webhook_secret_ciphertext IS NULL "
                        + "FROM repositories WHERE id = ?",
                Boolean.class, id)).isTrue();
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE repositories SET webhook_secret_ciphertext = 'v1:1:broken', webhook_secret_key_version = 1 "
                        + "WHERE id = ?",
                id))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_repositories_secret_source");
        assertThatThrownBy(() -> jdbc.update("UPDATE repositories SET disconnected_at = NULL WHERE id = ?", id))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_repositories_secret_source");
    }

    private MvcResult assertCheck(String repositoryId, String result, boolean healthy) throws Exception {
        return mvc.perform(post("/api/v1/gitci/workspaces/{ws}/repositories/{id}/test", workspace, repositoryId)
                        .header("Authorization", bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.result").value(result))
                .andExpect(jsonPath("$.healthy").value(healthy))
                .andReturn();
    }

    private String register(String repository) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/gitci/workspaces/{ws}/repositories", workspace)
                        .header("Authorization", bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"repository\":\"" + repository + "\",\"boardId\":\"" + board + "\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        return json.readTree(result.getResponse().getContentAsString()).path("repository").path("id").asText();
    }

    /** Decrypting through the API is not exposed; tests register and read the one-time secret from create. */
    private String currentSecret(String repositoryId) throws Exception {
        String raw = jdbc.queryForObject("SELECT webhook_secret_ciphertext FROM repositories WHERE id = ?",
                String.class, UUID.fromString(repositoryId));
        RepositorySecretProperties properties = new RepositorySecretProperties();
        properties.setKey(ENCRYPTION_KEY);
        return new RepositorySecretCipher(properties).decrypt(UUID.fromString(repositoryId), raw);
    }

    private int sendWebhook(String repositoryId, String body, String signature, String delivery, String event)
            throws Exception {
        return mvc.perform(post("/api/v1/gitci/webhook/github")
                        .queryParam("repositoryId", repositoryId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", signature)
                        .header("X-GitHub-Delivery", delivery)
                        .header("X-GitHub-Event", event)
                        .content(body))
                .andReturn().getResponse().getStatus();
    }

    private static String pingBody(String id, String fullName) {
        return "{\"zen\":\"Keep it simple\",\"hook_id\":42,\"repository\":{\"id\":" + id
                + ",\"full_name\":\"" + fullName + "\"}}";
    }

    private static String sign(String body, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, userId + "@devflow.test");
    }

    private UUID createUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id,email,password_hash,full_name) VALUES (?,?,'hash','User')",
                id, id + "@devflow.test");
        return id;
    }

    private UUID createWorkspace(UUID ownerId) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id,name,slug,owner_id) VALUES (?,'ws',?,?)",
                id, id.toString(), ownerId);
        return id;
    }

    private void addMember(UUID ws, UUID user, String role) {
        jdbc.update("INSERT INTO workspace_members(workspace_id,user_id,role) VALUES (?,?,?)", ws, user, role);
    }

    private UUID createBoard(UUID ws) {
        return jdbc.queryForObject("INSERT INTO boards(workspace_id,name,is_archived) VALUES (?,'Board',false) "
                + "RETURNING id", UUID.class, ws);
    }
}