package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import io.devflow.testsupport.SharedPostgresDatabase;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "management.endpoint.health.show-details=always",
        "devflow.gitci.outbox.worker-enabled=false",
        "devflow.gitci.ci.fetch-enabled=false",
        "devflow.gitci.ci.publish-enabled=false",
        "devflow.gitci.github-app.enabled=true",
        "devflow.gitci.github-app.app-id=101",
        "devflow.gitci.github-app.webhook-secret=" + GitHubAppWebhookPostgresIntegrationTest.APP_KEY,
        "devflow.gitci.github-webhook.enabled=true",
        "devflow.gitci.github-webhook.max-body-bytes=4096",
        "devflow.gitci.repository-onboarding.public-base-url=https://devflow.example.org",
        "devflow.gitci.repository-secrets.key=YWJjZGVmMDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODk=",
        "devflow.gitci.github-app.origin=https://devflow.example.org",
        "devflow.gitci.github-app.slug=devflow-test",
        "devflow.gitci.github-app.client-id=Iv1.test",
        "devflow.gitci.github-app.client-secret=synthetic-secret-for-github-test",
        "devflow.gitci.github-app.key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY="
})
@AutoConfigureObservability(tracing = false)
class GitHubAppWebhookPostgresIntegrationTest extends SharedPostgresDatabase {
    static final String APP_KEY = "synthetic-app-webhook-credential-0123456789";
    private static final String MANUAL_KEY = "synthetic-manual-webhook-credential-0123456789";
    private static final String APP = "/api/v1/gitci/webhook/github-app";
    private static final UUID REPO = UUID.fromString("6175e157-45ad-4d1b-9100-68b143eae7fc");
    private static final String MANUAL = "/api/v1/gitci/webhook/github?repositoryId=" + REPO;
    private static final String SHA = "a".repeat(40);
    private static final String PUSH = """
            { "installation": {"id": 701}, "repository": {"id": 123}, "ref": "refs/heads/main",
              "after": "%s", "deleted": false, "commits": [
                {"id": "%s", "message": "T-001 café", "timestamp": "2025-05-15T12:00:00Z"}
              ] }
            """.formatted(SHA, SHA);
    private static final Database DB = newPostgresDatabase();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> "true");
        String prefix = "devflow.gitci.github-webhook.bindings[" + REPO + "].";
        registry.add(prefix + "reference", () -> "test:manual");
        registry.add(prefix + "current", () -> MANUAL_KEY);
    }

    @LocalServerPort int port;
    @LocalManagementPort int managementPort;
    @Autowired JdbcTemplate jdbc;
    @Autowired MeterRegistry meters;
    @Autowired RepositorySecretCipher cipher;
    @MockitoBean GitHubAppLifecycleAccess provider;
    private final HttpClient http = HttpClient.newHttpClient();
    private UUID workspace;
    private UUID otherWorkspace;
    private UUID owner;

    @BeforeEach
    void seedWorkspace() {
        owner = UUID.randomUUID();
        workspace = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id,email,password_hash,full_name,status) VALUES (?,?,'hash','Owner','ACTIVE')",
                owner, owner + "@devflow.test");
        jdbc.update("INSERT INTO workspaces(id,name,slug,owner_id) VALUES (?,'Workspace',?,?)",
                workspace, workspace.toString(), owner);
        UUID board = jdbc.queryForObject("INSERT INTO boards(workspace_id,name) VALUES (?,'Board') RETURNING id",
                UUID.class, workspace);
        UUID column = jdbc.queryForObject("""
                INSERT INTO columns(board_id,name,position,status_category) VALUES (?,'Todo',0,'TODO') RETURNING id
                """, UUID.class, board);
        jdbc.update("INSERT INTO tasks(column_id,title,position) VALUES (?,'Fix application',0)", column);
        jdbc.update("""
                INSERT INTO repositories(id,workspace_id,board_id,provider,remote_repo_id,name,repository_url,webhook_secret_ref)
                VALUES (?,?,?,'GITHUB','123','test/repo','https://github.com/test/repo','test:manual')
                """, REPO, workspace, board);
    }

    @AfterEach
    void cleanFixtures() {
        jdbc.update("DELETE FROM github_app_lifecycle_receipts");
        jdbc.update("DELETE FROM github_app_lifecycle_evidence");
        jdbc.update("DELETE FROM repositories WHERE workspace_id=?", workspace);
        jdbc.update("DELETE FROM boards WHERE workspace_id=?", workspace);
        jdbc.update("DELETE FROM board_task_key_counters WHERE workspace_id=?", workspace);
        jdbc.update("DELETE FROM workspaces WHERE id=?", workspace);
        if (otherWorkspace != null) {
            jdbc.update("DELETE FROM repositories WHERE workspace_id=?", otherWorkspace);
            jdbc.update("DELETE FROM boards WHERE workspace_id=?", otherWorkspace);
            jdbc.update("DELETE FROM workspaces WHERE id=?", otherWorkspace);
        }
        jdbc.update("DELETE FROM users WHERE id=?", owner);
    }

    @ParameterizedTest(name = "{0}")
    @CsvFileSource(resources = "/gitci/app-webhook-rejections.csv", delimiter = '|')
    void signedInvalidOrUnboundEventsHaveNoSideEffects(String delivery, String event, int status, String body)
            throws Exception {
        makeApp();
        assertThat(app(event, body, delivery)).isEqualTo(status);
        assertThat(count("github_webhook_delivery_attempts")).isZero();
        assertThat(count("github_webhook_receipts")).isZero();
        assertThat(count("git_domain_event_outbox")).isZero();
    }

    @Test
    void managementHealthReportsMissingSigningWithoutExposingConfiguration() throws Exception {
        var health = get(managementPort, "/actuator/health");
        assertThat(health.statusCode()).isEqualTo(503);
        assertThat(health.body()).contains("\"githubApp\"", "\"signing-unavailable\"")
                .doesNotContain(APP_KEY, "devflow.example.org", "Iv1.test");
        assertThat(get(port, "/actuator/health").statusCode()).isEqualTo(404);
    }

    @Test
    void signatureCounterCountsOnlyAppSignatureRejections() throws Exception {
        var counter = meters.find("devflow.gitci.app.webhook.signature.rejections").counter();
        assertThat(counter).isNotNull();
        double before = counter.count();
        assertThat(deliver(APP, "push", "invalid-signature", PUSH, MANUAL_KEY, PUSH)).isEqualTo(401);
        assertThat(deliver(MANUAL, "push", "invalid-manual-signature", PUSH, APP_KEY, PUSH)).isEqualTo(401);
        assertThat(app("installation", "{\"action\":\"deleted\",\"installation\":{\"id\":701,\"app_id\":102}}",
                "signed-different-app")).isEqualTo(401);
        assertThat(app("ping", "{\"zen\":\"hello\",\"hook_id\":1}", "signed-ping")).isEqualTo(200);
        assertThat(counter.count() - before).isEqualTo(1);
        assertThat(counter.getId().getTags()).isEmpty();
        assertThat(get(managementPort, "/actuator/prometheus").body())
                .contains("devflow_gitci_app_webhook_signature_rejections_total");
    }

    @Test
    void stalledOperationGaugeExcludesTerminalAndLiveWorkAndRunsWithPublicationOff() throws Exception {
        var age = meters.find("devflow.gitci.draft.operation.oldest.stuck.seconds").gauge();
        assertThat(age).isNotNull();
        assertThat(age.getId().getTags()).isEmpty();
        assertThat(age.value()).isZero();
        seedOperation("REF_PENDING", 240, -10, false);
        seedOperation("RECONCILIATION_REQUIRED", 120, null, false);
        seedOperation("PR_PENDING", 420, 30, false);
        seedOperation("RECONCILIATION_REQUIRED", 600, null, true);
        seedOperation("REF_READY", 480, null, false);
        assertThat(age.value()).isBetween(240.0, 250.0);
        assertThat(get(managementPort, "/actuator/prometheus").body())
                .contains("devflow_gitci_draft_operation_oldest_stuck_seconds");
        jdbc.update("DELETE FROM github_draft_operations WHERE repository_id=? AND stage='REF_PENDING'", REPO);
        assertThat(age.value()).isBetween(120.0, 130.0);
    }

    private void seedOperation(String stage, int age, Integer leaseOffset, boolean terminal) {
        jdbc.update("""
                INSERT INTO github_draft_operations
                    (preview_id,workspace_id,repository_id,task_id,actor_id,binding_revision,
                     base_sha,stage,created_at,resume_until,lease_until,terminal_at)
                VALUES (?,?,?,?,?,1,?,?,now() - (? * interval '1 second'),now() + interval '4 minutes',
                        now() + (CAST(? AS integer) * interval '1 second'),
                        CASE WHEN ? THEN now() END)
                """, UUID.randomUUID(), workspace, REPO, UUID.randomUUID(), owner, SHA, stage, age,
                leaseOffset, terminal);
    }

    private HttpResponse<String> get(int serverPort, String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + serverPort + path))
                .timeout(Duration.ofSeconds(5))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void appSignatureIsIsolatedAndRejectionLeavesRepositoryUntouched() throws Exception {
        assertThat(deliver(MANUAL, "push", "app-key", PUSH, APP_KEY, PUSH)).isEqualTo(401);
        assertThat(deliver(APP, "push", "manual-key", PUSH, MANUAL_KEY, PUSH)).isEqualTo(401);
        assertThat(deliver(APP, "push", "malformed", "{", MANUAL_KEY, "{")).isEqualTo(401);
        assertThat(app("push", "{", "signed-malformed")).isEqualTo(400);
        assertThat(app("push", PUSH + "{}", "trailing-json")).isEqualTo(400);
        assertThat(app("push", " ".repeat(4097), "too-large")).isEqualTo(413);
        assertThat(app("push", PUSH, "bad header")).isEqualTo(400);
        assertThat(app("ping", "{\"zen\":\"hello\",\"hook_id\":1}", "ping")).isEqualTo(200);
        assertThat(app("push", PUSH, "manual-only")).isEqualTo(204);

        makeApp();
        assertThat(app("push", PUSH.replace("701", "702"), "wrong-installation")).isEqualTo(204);
        assertThat(app("push", PUSH.replace("123", "124"), "wrong-repository")).isEqualTo(204);
        assertThat(deliver(APP, "push", "changed-bytes", PUSH.replace("café", "cafe"), APP_KEY, PUSH))
                .isEqualTo(401);
        assertThat(count("github_webhook_delivery_attempts")).isZero();
        assertThat(count("github_webhook_receipts")).isZero();
        assertThat(count("git_domain_event_outbox")).isZero();

        assertThat(http.send(HttpRequest.newBuilder(uri(APP)).GET().build(),
                HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
        assertThat(deliver(APP + "/extra", "push", "extra", PUSH, APP_KEY, PUSH)).isEqualTo(401);
    }

    @Test
    void cutoverReusesReceiptsAndNormalEventsShareOutboxes() throws Exception {
        assertThat(deliver(MANUAL, "push", "first", PUSH, MANUAL_KEY, PUSH)).isEqualTo(204);
        makeApp();
        assertThat(app("push", PUSH, "replay")).isEqualTo(204);
        assertThat(app("push", PUSH.replace("café", "other"), "first")).isEqualTo(409);
        assertThat(deliver(MANUAL, "push", "legacy", PUSH, MANUAL_KEY, PUSH)).isEqualTo(401);

        String pr = """
                {"installation":{"id":701},"repository":{"id":123},"action":"opened","number":1,
                 "pull_request":{"number":1,"title":"T-001 Fix","head":{"ref":"feature"},"base":{"ref":"main","repo":{"id":123}},
                  "state":"open","merged":false,"updated_at":"2025-05-15T12:01:00Z"}}
                """;
        assertThat(app("pull_request", pr, "pr")).isEqualTo(204);
        String workflow = """
                {"installation":{"id":701},"repository":{"id":123},"action":"completed",
                 "workflow_run":{"id":223,"run_attempt":1,"head_sha":"%s","head_branch":"main",
                  "status":"completed","conclusion":"failure","updated_at":"2025-05-15T12:02:00Z"}}
                """.formatted(SHA);
        assertThat(app("workflow_run", workflow, "workflow")).isEqualTo(204);
        assertThat(count("git_commits")).isOne();
        assertThat(count("pull_requests")).isOne();
        assertThat(count("ci_pipelines")).isOne();
        assertThat(count("git_domain_event_outbox")).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM ci_log_fetch_jobs j JOIN ci_pipelines p ON p.id=j.pipeline_id
                WHERE p.repository_id=? AND j.status='PENDING'
                """, Integer.class, REPO)).isOne();
        assertThat(count("github_webhook_receipts")).isEqualTo(3);
        assertThat(count("github_webhook_delivery_attempts")).isEqualTo(4);
    }

    @Test
    void concurrentDuplicateDeliveriesCommitOneReceiptAndOneOutboxRow() {
        makeApp();
        var responses = IntStream.range(0, 6).mapToObj(index -> CompletableFuture.supplyAsync(() -> {
            try {
                return app("push", PUSH, index < 3 ? "same" : "copy-" + index);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        })).toList();
        assertThat(responses.stream().map(CompletableFuture::join)).containsOnly(204);
        assertThat(count("github_webhook_receipts")).isOne();
        assertThat(count("git_commits")).isOne();
        assertThat(count("git_domain_event_outbox")).isOne();
    }

    @Test
    void lifecycleLossTurnsOffOptInAndCannotBeUndoneByUnverifiedPositiveEvent() throws Exception {
        makeApp();
        jdbc.update("UPDATE repositories SET draft_enabled=true,opt_in_revision=1 WHERE id=?", REPO);
        String suspend = """
                {"action":"suspend","installation":{"id":701,"app_id":101}}
                """;
        assertThat(app("installation", suspend, "suspend")).isEqualTo(204);
        assertThat(access()).isEqualTo("SUSPENDED");
        assertThat(jdbc.queryForObject("SELECT draft_enabled FROM repositories WHERE id=?", Boolean.class, REPO))
                .isFalse();
        assertThat(jdbc.queryForObject("SELECT binding_revision FROM repositories WHERE id=?", Long.class, REPO))
                .isEqualTo(2L);
        assertThat(app("push", PUSH, "while-suspended")).isEqualTo(204);
        assertThat(app("installation", suspend.replace("suspend", "unsuspend"), "unconfirmed")).isEqualTo(204);
        assertThat(access()).isEqualTo("SUSPENDED");
        when(provider.verifyRepository(eq(701L), eq(123L), anyLong())).thenReturn(true);
        assertThat(app("installation", suspend.replace("suspend", "unsuspend"), "unconfirmed")).isEqualTo(204);
        assertThat(access()).isEqualTo("ACTIVE");
        when(provider.verifyRepository(eq(701L), eq(123L), anyLong())).thenReturn(false);
        assertThat(app("installation_repositories", removal(701), "remove")).isEqualTo(204);
        assertThat(app("installation_repositories", removal(701), "remove-copy")).isEqualTo(204);
        assertThat(app("installation_repositories", removal(702), "remove")).isEqualTo(409);
        assertThat(access()).isEqualTo("REMOVED");
        assertThat(count("github_webhook_delivery_attempts")).isZero();
        assertThat(count("git_domain_event_outbox")).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_app_lifecycle_receipts", Integer.class))
                .isEqualTo(3);
    }

    @Test
    void freshProviderProofReactivatesTheBindingButKeepsDraftOptInOff() throws Exception {
        makeApp();
        jdbc.update("UPDATE repositories SET draft_enabled=true,opt_in_revision=1 WHERE id=?", REPO);
        assertThat(app("installation", installation("suspend"), "suspend")).isEqualTo(204);
        when(provider.verifyRepository(eq(701L), eq(123L), anyLong())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return true;
        });
        assertThat(app("installation", installation("unsuspend"), "unsuspend")).isEqualTo(204);
        assertThat(access()).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT binding_revision FROM repositories WHERE id=?", Long.class, REPO))
                .isEqualTo(3L);
        assertThat(jdbc.queryForObject("SELECT draft_enabled FROM repositories WHERE id=?", Boolean.class, REPO))
                .isFalse();
        assertThat(app("push", PUSH, "after-restore")).isEqualTo(204);
        assertThat(count("git_commits")).isOne();
    }

    @Test
    void newerVerifiedSameTargetSupersedesUnresolvedConcurrentObservation() throws Exception {
        makeApp();
        jdbc.update("UPDATE repositories SET app_access='SUSPENDED',binding_revision=2 WHERE id=?", REPO);
        CountDownLatch probing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(provider.verifyRepository(eq(701L), eq(123L), anyLong())).thenAnswer(call -> {
            probing.countDown();
            assertThat(release.await(8, TimeUnit.SECONDS)).isTrue();
            return false;
        });
        var stale = CompletableFuture.supplyAsync(() -> {
            try { return app("installation", installation("unsuspend"), "stale-unsuspend-same-target"); }
            catch (Exception ex) { throw new IllegalStateException(ex); }
        });
        try {
            assertThat(probing.await(8, TimeUnit.SECONDS)).isTrue();
            when(provider.verifyRepository(eq(701L), eq(123L), anyLong())).thenReturn(true);
            String added = """
                    {"action":"added","installation":{"id":701,"app_id":101},
                     "repositories_added":[{"id":123}],"repositories_removed":[],
                     "repository_selection":"selected"}
                    """;
            assertThat(app("installation_repositories", added, "verified-added-same-target")).isEqualTo(204);
        } finally {
            release.countDown();
        }
        assertThat(stale.get(10, TimeUnit.SECONDS)).isEqualTo(204);
        assertThat(access()).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_app_lifecycle_receipts", Integer.class))
                .isEqualTo(2);
        assertThat(app("installation", installation("unsuspend"), "stale-unsuspend-same-target")).isEqualTo(204);
        assertThat(access()).isEqualTo("ACTIVE");
    }

    @Test
    void concurrentUnresolvedSameTargetIsNotDeduplicated() throws Exception {
        makeApp();
        jdbc.update("UPDATE repositories SET app_access='SUSPENDED',binding_revision=2 WHERE id=?", REPO);
        CountDownLatch probing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(provider.verifyRepository(eq(701L), eq(123L), anyLong())).thenAnswer(call -> {
            probing.countDown();
            assertThat(release.await(8, TimeUnit.SECONDS)).isTrue();
            return false;
        });
        when(provider.verifyRepositoryAbsent(eq(701L), eq(123L), anyLong())).thenReturn(false);
        var unresolved = CompletableFuture.supplyAsync(() -> {
            try { return app("installation", installation("unsuspend"), "unresolved-unsuspend-same-target"); }
            catch (Exception ex) { throw new IllegalStateException(ex); }
        });
        try {
            assertThat(probing.await(8, TimeUnit.SECONDS)).isTrue();
            assertThat(app("installation_repositories", removal(701), "concurrent-removal-same-target"))
                    .isEqualTo(204);
        } finally {
            release.countDown();
        }
        assertThat(unresolved.get(10, TimeUnit.SECONDS)).isEqualTo(204);
        assertThat(access()).isEqualTo("REMOVED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM github_app_lifecycle_receipts
                WHERE delivery_id='unresolved-unsuspend-same-target'
                """, Integer.class)).isZero();
        when(provider.verifyRepository(eq(701L), eq(123L), anyLong())).thenReturn(true);
        assertThat(app("installation", installation("unsuspend"), "unresolved-unsuspend-same-target"))
                .isEqualTo(204);
        assertThat(access()).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM github_app_lifecycle_receipts
                WHERE delivery_id='unresolved-unsuspend-same-target'
                """, Integer.class)).isOne();
    }

    @Test
    void overlappingSuspendObservationCannotDisableAConcurrentReactivation() throws Exception {
        makeApp();
        assertThat(app("installation", installation("suspend"), "initial-suspend")).isEqualTo(204);
        CountDownLatch staleAbsenceObserved = new CountDownLatch(1);
        CountDownLatch releaseStaleSuspend = new CountDownLatch(1);
        when(provider.verifyRepositoryAbsent(eq(701L), eq(123L), anyLong())).thenAnswer(call -> {
            staleAbsenceObserved.countDown();
            assertThat(releaseStaleSuspend.await(8, TimeUnit.SECONDS)).isTrue();
            return true;
        });
        var staleSuspend = CompletableFuture.supplyAsync(() -> {
            try {
                return app("installation", installation("suspend").replaceFirst("[{]", "{\"sender\":{\"id\":42},"), "stale-suspend");
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
        when(provider.verifyRepository(eq(701L), eq(123L), anyLong())).thenReturn(true);
        try {
            assertThat(staleAbsenceObserved.await(8, TimeUnit.SECONDS)).isTrue();
            assertThat(app("installation", installation("unsuspend"), "fresh-unsuspend")).isEqualTo(204);
        } finally {
            releaseStaleSuspend.countDown();
        }
        assertThat(staleSuspend.get(10, TimeUnit.SECONDS)).isEqualTo(204);
        assertThat(access()).isEqualTo("ACTIVE");
    }

    @Test
    void lateSuspendAfterVerifiedUnsuspendKeepsCurrentProviderAccess() throws Exception {
        makeApp();
        assertThat(app("installation", installation("suspend"), "suspend-before")).isEqualTo(204);
        when(provider.verifyRepository(eq(701L), eq(123L), anyLong())).thenReturn(true);
        assertThat(app("installation", installation("unsuspend"), "unsuspend")).isEqualTo(204);
        assertThat(access()).isEqualTo("ACTIVE");
        assertThat(app("installation", installation("suspend").replaceFirst("[{]", "{\"sender\":{\"id\":42},"), "late-suspend")).isEqualTo(204);
        assertThat(access()).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT binding_revision FROM repositories WHERE id=?", Long.class, REPO))
                .isEqualTo(3L);
    }

    @Test
    void laterLossWinsOverAProviderVerificationAlreadyInFlight() throws Exception {
        makeApp();
        assertThat(app("installation", installation("suspend"), "suspend")).isEqualTo(204);
        CountDownLatch verifying = new CountDownLatch(1);
        CountDownLatch releaseProof = new CountDownLatch(1);
        when(provider.verifyRepository(eq(701L), eq(123L), anyLong())).thenAnswer(call -> {
            verifying.countDown();
            assertThat(releaseProof.await(8, TimeUnit.SECONDS)).isTrue();
            return true;
        });
        var stale = CompletableFuture.supplyAsync(() -> {
            try {
                return app("installation", installation("unsuspend"), "stale-unsuspend");
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
        try {
            assertThat(verifying.await(8, TimeUnit.SECONDS)).isTrue();
            assertThat(app("installation_repositories", removal(701), "remove-while-verifying")).isEqualTo(204);
        } finally {
            releaseProof.countDown();
        }
        assertThat(stale.get(10, TimeUnit.SECONDS)).isEqualTo(204);
        assertThat(access()).isEqualTo("REMOVED");
        assertThat(app("push", PUSH, "while-removed")).isEqualTo(204);
        assertThat(count("github_webhook_delivery_attempts")).isZero();
        assertThat(count("git_domain_event_outbox")).isZero();
    }

    @Test
    void confirmedLossWithUnrelatedDelivery() throws Exception {
        makeApp();
        jdbc.update("UPDATE repositories SET draft_enabled=true,opt_in_revision=1 WHERE id=?", REPO);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(provider.verifyRepositoryAbsent(eq(701L),eq(123L),anyLong())).thenAnswer(call -> {
            started.countDown();
            assertThat(release.await(8,TimeUnit.SECONDS)).isTrue();
            return true;
        });
        var losing = CompletableFuture.supplyAsync(() -> {
            try { return app("installation_repositories",removal(701),"loss123"); }
            catch (Exception e) { throw new IllegalStateException(e); }
        });
        try {
            assertThat(started.await(8,TimeUnit.SECONDS)).isTrue();
            assertThat(app("installation_repositories",removal(701).replace("123","124"),"loss124")).isEqualTo(204);
        } finally { release.countDown(); }
        var first = losing.get(10,TimeUnit.SECONDS);
        var retry = app("installation_repositories",removal(701),"loss123");
        assertThat(access()).isNotEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT draft_enabled FROM repositories WHERE id=?",Boolean.class,REPO)).isFalse();
    }

    @Test
    void missingRemovalListRequiresCurrentAccessForAnUnlistedActiveBinding() throws Exception {
        makeApp();
        String selection = """
                {"action":"added","installation":{"id":701,"app_id":101},
                 "repositories_added":[{"id":124}],"repositories_removed":[],"repository_selection":"selected"}
                """;
        assertThat(app("installation_repositories", selection, "selected")).isEqualTo(204);
        assertThat(access()).isEqualTo("UNAVAILABLE");
        assertThat(app("push", PUSH, "while-unavailable")).isEqualTo(204);
        assertThat(count("github_webhook_delivery_attempts")).isZero();
    }

    @Test
    void freshProviderProofCannotClaimARepositoryAlreadyActiveOnAnotherBinding() throws Exception {
        makeApp();
        assertThat(app("installation", installation("suspend"), "suspend")).isEqualTo(204);
        otherWorkspace = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id,name,slug,owner_id) VALUES (?,'Other',?,?)",
                otherWorkspace, otherWorkspace.toString(), owner);
        UUID otherBoard = jdbc.queryForObject("INSERT INTO boards(workspace_id,name) VALUES (?,'Other') RETURNING id",
                UUID.class, otherWorkspace);
        jdbc.update("""
                INSERT INTO repositories(id,workspace_id,board_id,provider,remote_repo_id,name,repository_url,
                    connection_mode,installation_id,app_access,binding_revision)
                VALUES (?,?,?,'GITHUB','123','test/repo','https://github.com/test/repo','APP',702,'ACTIVE',1)
                """, UUID.randomUUID(), otherWorkspace, otherBoard);
        when(provider.verifyRepository(eq(701L), eq(123L), anyLong())).thenReturn(true);
        assertThat(app("installation", installation("unsuspend"), "conflicting-unsuspend")).isEqualTo(204);
        assertThat(access()).isEqualTo("SUSPENDED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM repositories WHERE remote_repo_id='123' AND app_access='ACTIVE'
                """, Integer.class)).isOne();
    }

    @Test
    void verifiedAppPersistenceFailureIsRecordedAndRedeliveryRecovers() throws Exception {
        makeApp();
        jdbc.execute("""
                CREATE OR REPLACE FUNCTION test_fail_git_outbox_t070() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'test processing failure';
                END;
                $$
                """);
        jdbc.execute("""
                CREATE TRIGGER test_fail_git_outbox_t070 BEFORE INSERT ON git_domain_event_outbox
                    FOR EACH ROW EXECUTE FUNCTION test_fail_git_outbox_t070()
                """);
        try {
            assertThat(app("push", PUSH, "health-failure")).isEqualTo(503);
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS test_fail_git_outbox_t070 ON git_domain_event_outbox");
            jdbc.execute("DROP FUNCTION IF EXISTS test_fail_git_outbox_t070()");
        }
        assertThat(count("github_webhook_receipts")).isZero();
        assertThat(count("git_domain_event_outbox")).isZero();
        assertThat(failures()).isOne();
        assertThat(app("push", PUSH, "health-failure")).isEqualTo(204);
        assertThat(count("github_webhook_receipts")).isOne();
        assertThat(count("git_domain_event_outbox")).isOne();
        assertThat(failures()).isZero();
    }

    @Test
    void unverifiedAddedEventPreservesRemovalEvidenceAndUnavailableBinding() throws Exception {
        makeApp();
        jdbc.update("UPDATE repositories SET app_access='UNAVAILABLE',binding_revision=binding_revision+1 WHERE id=?", REPO);
        jdbc.update("""
                INSERT INTO github_app_lifecycle_evidence(installation_id,repository_id,removed)
                VALUES (701,123,true)
                """);
        String added = """
                {"action":"added","installation":{"id":701,"app_id":101},
                 "repositories_added":[{"id":123}],"repositories_removed":[],
                 "repository_selection":"selected"}
                """;
        assertThat(app("installation_repositories", added, "unverified-added")).isEqualTo(204);
        assertThat(access()).isEqualTo("UNAVAILABLE");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM github_app_lifecycle_evidence
                WHERE installation_id=701 AND repository_id=123 AND removed
                """, Integer.class)).isOne();
    }

    private int failures() {
        return jdbc.queryForObject("""
                SELECT count(*) FROM github_webhook_delivery_attempts
                WHERE repository_id=? AND outcome='FAILED'
                  AND occurred_at > (SELECT delivery_mode_started_at FROM repositories WHERE id=?)
                  AND occurred_at > CURRENT_TIMESTAMP - INTERVAL '24 hours'
                """, Integer.class, REPO, REPO);
    }

    private static String installation(String action) {
        return """
                {"action":"%s","installation":{"id":701,"app_id":101}}
                """.formatted(action);
    }

    @Test
    void exactRemovalConfirmsManualRollbackWithoutChangingManualDeliveryState() throws Exception {
        jdbc.update("""
                UPDATE repositories SET webhook_secret_ref=null,webhook_secret_ciphertext=?,
                    webhook_secret_key_version=?,manual_ping_required=true,removal_pending=true,
                    removal_installation_id=701,removal_repository_id=123,binding_revision=3 WHERE id=?
                """, cipher.encrypt(REPO, MANUAL_KEY), cipher.keyVersion(), REPO);
        assertThat(app("installation_repositories", removal(702), "unrelated-removal")).isEqualTo(204);
        assertThat(pending()).isTrue();
        when(provider.verifyRepositoryAbsent(eq(701L), eq(123L), anyLong())).thenReturn(true);
        assertThat(app("installation_repositories", removal(701), "exact-removal")).isEqualTo(204);
        assertThat(pending()).isFalse();
        assertThat(jdbc.queryForObject("SELECT manual_ping_required FROM repositories WHERE id=?", Boolean.class, REPO))
                .isTrue();
        assertThat(count("github_webhook_delivery_attempts")).isZero();
    }

    private static String removal(long installation) {
        return """
                {"action":"removed","installation":{"id":%d,"app_id":101},
                 "repositories_removed":[{"id":123}],"repositories_added":[],"repository_selection":"selected"}
                """.formatted(installation);
    }

    private void makeApp() {
        jdbc.update("""
                UPDATE repositories SET connection_mode='APP', installation_id=701, app_access='ACTIVE',
                    binding_revision=1, webhook_secret_ref=null WHERE id=?
                """, REPO);
    }

    private String access() {
        return jdbc.queryForObject("SELECT app_access FROM repositories WHERE id=?", String.class, REPO);
    }

    private boolean pending() {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT removal_pending FROM repositories WHERE id=?", Boolean.class, REPO));
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE repository_id=?", Integer.class, REPO);
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private int app(String event, String body, String delivery) throws Exception {
        return deliver(APP, event, delivery, body, APP_KEY, body);
    }

    private int deliver(String path, String event, String delivery, String body, String key, String signed)
            throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = HexFormat.of().formatHex(mac.doFinal(signed.getBytes(StandardCharsets.UTF_8)));
        var request = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer malformed").header("Content-Type", "application/json")
                .header("X-GitHub-Event", event).header("X-GitHub-Delivery", delivery)
                .header("X-Hub-Signature-256", "sha256=" + signature)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
