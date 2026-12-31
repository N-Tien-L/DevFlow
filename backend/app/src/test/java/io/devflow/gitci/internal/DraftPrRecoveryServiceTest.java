package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class DraftPrRecoveryServiceTest {
    private static final String BROWSER = "b".repeat(43);
    private static final String GRANT = "g".repeat(43);
    private static final String CREDENTIAL = "synthetic-user-token";
    private static final String BASE_SHA = "a".repeat(40);
    private static final String BASE_TREE_SHA = "c".repeat(40);
    private static final String RESULT_TREE_SHA = "d".repeat(40);
    private static final String RESULT_COMMIT_SHA = "e".repeat(40);
    private static final String PULL_REQUEST_URL =
            "https://github.com/acme/repo/pull/17";
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");
    private static final Instant GRANT_EXPIRES = NOW.plusSeconds(600);
    private static final Instant PREVIEW_EXPIRES = NOW.plusSeconds(300);
    private static final String DIFF = """
            diff --git a/src/a.txt b/src/a.txt
            index 1234..5678 100644
            --- a/src/a.txt
            +++ b/src/a.txt
            @@ -1 +1 @@
            -café
            +naïve
            """;
    private static final byte[] BEFORE = "café\n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] AFTER = "naïve\n".getBytes(StandardCharsets.UTF_8);

    private final UUID actor = UUID.fromString("20000000-0000-0000-0000-000000000001");
    private final UUID workspace = UUID.fromString("20000000-0000-0000-0000-000000000002");
    private final UUID board = UUID.fromString("20000000-0000-0000-0000-000000000003");
    private final UUID task = UUID.fromString("20000000-0000-0000-0000-000000000004");
    private final UUID pipeline = UUID.fromString("20000000-0000-0000-0000-000000000005");
    private final UUID repository = UUID.fromString("20000000-0000-0000-0000-000000000006");
    private final UUID flow = UUID.fromString("20000000-0000-0000-0000-000000000007");
    private final UUID previewId = UUID.fromString("20000000-0000-0000-0000-000000000008");
    private final UUID operationId = UUID.fromString("20000000-0000-0000-0000-000000000009");

    private JdbcTemplate jdbc;
    private DraftPrAdmission admission;
    private DraftPrAdmission.Admitted admitted;
    private DraftPrAdmission.Scope scope;
    private DraftPrRecoveryClient recoveryClient;
    private GitHubAppOAuthConfig oauth;
    private DraftPrRecoveryService service;
    private String digest;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource data = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        jdbc = new JdbcTemplate(data);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(data);
        jdbc.execute("""
                CREATE TABLE github_app_flows(id UUID PRIMARY KEY, actor_id UUID NOT NULL,
                    expires_at TIMESTAMP WITH TIME ZONE NOT NULL, repository_id UUID NOT NULL,
                    task_id UUID NOT NULL)
                """);
        jdbc.execute("""
                CREATE TABLE github_draft_previews(id UUID PRIMARY KEY, flow_id UUID NOT NULL,
                    repository_id UUID NOT NULL, task_id UUID NOT NULL,
                    grant_expires_at TIMESTAMP WITH TIME ZONE NOT NULL, pipeline_id UUID NOT NULL,
                    run_attempt INTEGER NOT NULL, binding_revision BIGINT NOT NULL,
                    opt_in_revision BIGINT NOT NULL, base_ref VARCHAR(1024) NOT NULL,
                    base_sha VARCHAR(40) NOT NULL, base_tree_sha VARCHAR(40) NOT NULL,
                    digest VARCHAR(64) NOT NULL, patch_envelope BYTEA,
                    expires_at TIMESTAMP WITH TIME ZONE NOT NULL)
                """);
        jdbc.execute("""
                CREATE TABLE github_draft_operations(id UUID PRIMARY KEY, preview_id UUID NOT NULL UNIQUE,
                    workspace_id UUID NOT NULL, repository_id UUID NOT NULL, task_id UUID NOT NULL,
                    actor_id UUID NOT NULL, binding_revision BIGINT NOT NULL, base_sha VARCHAR(40) NOT NULL,
                    expected_tree_sha VARCHAR(40), expected_commit_sha VARCHAR(40), pr_number BIGINT, base_ref VARCHAR(1024), digest VARCHAR(64),
                    pr_url VARCHAR(320), reconciliation_from VARCHAR(32),
                    stage VARCHAR(32) NOT NULL, lease_epoch BIGINT NOT NULL,
                    lease_until TIMESTAMP WITH TIME ZONE, created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    resume_until TIMESTAMP WITH TIME ZONE NOT NULL, terminal_at TIMESTAMP WITH TIME ZONE)
                """);

        scope = new DraftPrAdmission.Scope(actor, workspace, board, task, pipeline, "789", 2,
                BASE_SHA, repository, 456L, 123L, "acme/repo", 1L, 1L, flow, GRANT_EXPIRES);
        admission = mock(DraftPrAdmission.class);
        admitted = mock(DraftPrAdmission.Admitted.class);
        when(admitted.scope()).thenReturn(scope);
        when(admitted.credential()).thenReturn(CREDENTIAL);
        when(admission.admit(any(DraftPrAdmission.Request.class))).thenReturn(admitted);
        recoveryClient = mock(DraftPrRecoveryClient.class);
        oauth = new GitHubAppOAuthConfig(true, "https://devflow.example.org", "devflow-test", "Iv1.test",
                "synthetic-client-secret", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        DraftPrRecoveryStore store = new DraftPrRecoveryStore(jdbc, transactions, admission, clock);
        service = new DraftPrRecoveryService(admission, recoveryClient, store, jdbc, oauth,
                clock, new SimpleMeterRegistry());
    }

    @Test
    void explicitResumeReloadsAndVerifiesReviewedBytesAfterClaimingExpiredLease() {
        DraftPrOperation.Status operation = persist(
                DraftPrOperation.Stage.TREE_READY, RESULT_TREE_SHA, null, null, true);
        when(recoveryClient.reconcile(eq(scope), eq(CREDENTIAL), any(), eq("main")))
                .thenReturn(new DraftPrReconciliation.Progress(
                        DraftPrOperation.Stage.TREE_READY, RESULT_TREE_SHA, null));

        DraftPrRecoveryService.ResumeOutcome outcome = service.resume(
                operation, digest, BROWSER, GRANT);

        assertThat(outcome).isInstanceOf(DraftPrRecoveryService.ResumeReady.class);
        DraftPrRecoveryService.ResumeReady ready =
                (DraftPrRecoveryService.ResumeReady) outcome;
        assertThat(ready.operation().stage()).isEqualTo(DraftPrOperation.Stage.TREE_READY);
        assertThat(ready.operation().leaseEpoch()).isEqualTo(2L);
        assertThat(ready.operation().expectedTreeSha()).isEqualTo(RESULT_TREE_SHA);
        assertThat(ready.base().ref()).isEqualTo("main");
        assertThat(ready.base().sha()).isEqualTo(BASE_SHA);
        assertThat(ready.base().treeSha()).isEqualTo(BASE_TREE_SHA);
        assertThat(ready.reviewed().files()).containsOnlyKeys("src/a.txt");
        assertThat(ready.reviewed().files().get("src/a.txt")).isEqualTo(AFTER);
        assertThat(jdbc.queryForObject(
                "SELECT lease_epoch FROM github_draft_operations WHERE id=?",
                Long.class, operationId)).isEqualTo(2L);
        verify(recoveryClient).reconcile(eq(scope), eq(CREDENTIAL), any(), eq("main"));
    }

    @Test
    void interruptedRefCreationResumesFromExactVerifiedRef() {
        DraftPrOperation.Status operation = persist(
                DraftPrOperation.Stage.REF_PENDING, RESULT_TREE_SHA, RESULT_COMMIT_SHA, null, true);
        when(recoveryClient.reconcile(eq(scope), eq(CREDENTIAL), any(), eq("main")))
                .thenReturn(new DraftPrReconciliation.Progress(
                        DraftPrOperation.Stage.REF_READY, RESULT_TREE_SHA, RESULT_COMMIT_SHA));

        DraftPrRecoveryService.ResumeReady ready = (DraftPrRecoveryService.ResumeReady)
                service.resume(operation, digest, BROWSER, GRANT);

        assertThat(ready.operation().stage()).isEqualTo(DraftPrOperation.Stage.REF_READY);
        assertThat(ready.operation().leaseEpoch()).isEqualTo(2L);
        assertThat(jdbc.queryForObject("SELECT stage FROM github_draft_operations WHERE id=?",
                String.class, operationId)).isEqualTo("REF_READY");
    }

    @Test
    void verifiedPullRequestAfterLostResponseCompletesWithoutClaimingLease() {
        DraftPrOperation.Status operation = persist(
                DraftPrOperation.Stage.PR_PENDING, RESULT_TREE_SHA,
                RESULT_COMMIT_SHA, null, false);
        when(recoveryClient.reconcile(eq(scope), eq(CREDENTIAL), any(), eq("main")))
                .thenReturn(new DraftPrReconciliation.VerifiedPullRequest(17L, PULL_REQUEST_URL));

        DraftPrRecoveryService.Observed observed = service.observe(
                operation, BROWSER, GRANT);

        assertThat(observed.operation().stage()).isEqualTo(DraftPrOperation.Stage.SUCCEEDED);
        assertThat(observed.operation().prNumber()).isEqualTo(17L);
        assertThat(observed.pullRequestUrl()).isEqualTo(PULL_REQUEST_URL);
        assertThat(jdbc.queryForObject(
                "SELECT stage FROM github_draft_operations WHERE id=?",
                String.class, operationId)).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject(
                "SELECT lease_epoch FROM github_draft_operations WHERE id=?",
                Long.class, operationId)).isEqualTo(1L);
    }

    @Test
    void mismatchedObservedProgressFailsClosedWithoutClaimingLease() {
        DraftPrOperation.Status operation = persist(
                DraftPrOperation.Stage.TREE_READY, RESULT_TREE_SHA, null, null, true);
        when(recoveryClient.reconcile(eq(scope), eq(CREDENTIAL), any(), eq("main")))
                .thenReturn(new DraftPrReconciliation.Progress(
                        DraftPrOperation.Stage.REF_READY, RESULT_TREE_SHA, RESULT_COMMIT_SHA));

        assertThatThrownBy(() -> service.resume(operation, digest, BROWSER, GRANT))
                .isInstanceOfSatisfying(DraftPrPreviewException.class, failure -> {
                    assertThat(failure.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(failure.code()).isEqualTo("DRAFT_PR_CONFLICT");
                });

        assertThat(jdbc.queryForObject(
                "SELECT lease_epoch FROM github_draft_operations WHERE id=?",
                Long.class, operationId)).isEqualTo(1L);
    }

    @Test
    void changedPermissionStopsBeforeAnyRemoteObservation() {
        DraftPrOperation.Status operation = persist(
                DraftPrOperation.Stage.TREE_READY, RESULT_TREE_SHA, null, null, true);
        doThrow(GitCiReadException.draftAccessDenied())
                .when(admission).admit(any(DraftPrAdmission.Request.class));

        assertThatThrownBy(() -> service.observe(operation, BROWSER, GRANT))
                .isInstanceOfSatisfying(GitCiReadException.class, failure -> {
                    assertThat(failure.status()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(failure.code()).isEqualTo("DRAFT_PR_ACCESS_DENIED");
                });

        verifyNoInteractions(recoveryClient);
    }

    @Test
    void providerRateLimitPropagatesWithoutClaimingLease() {
        DraftPrOperation.Status operation = persist(
                DraftPrOperation.Stage.TREE_READY, RESULT_TREE_SHA, null, null, true);
        when(recoveryClient.reconcile(eq(scope), eq(CREDENTIAL), any(), eq("main")))
                .thenThrow(DraftPrPreviewException.providerRateLimited(30));

        assertThatThrownBy(() -> service.resume(operation, digest, BROWSER, GRANT))
                .isInstanceOfSatisfying(DraftPrPreviewException.class, failure -> {
                    assertThat(failure.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(failure.code()).isEqualTo("GITHUB_APP_RATE_LIMITED");
                });

        assertThat(jdbc.queryForObject(
                "SELECT lease_epoch FROM github_draft_operations WHERE id=?",
                Long.class, operationId)).isEqualTo(1L);
    }

    @Test
    void changedBaseRequiresFreshPreview() {
        DraftPrOperation.Status operation = persist(
                DraftPrOperation.Stage.TREE_READY, RESULT_TREE_SHA, null, null, true);
        when(recoveryClient.reconcile(eq(scope), eq(CREDENTIAL), any(), eq("main")))
                .thenReturn(new DraftPrReconciliation.Conflict(
                        DraftPrReconciliation.Conflict.Reason.BASE_DRIFT));

        assertThatThrownBy(() -> service.observe(operation, BROWSER, GRANT))
                .isInstanceOfSatisfying(GitCiReadException.class, failure -> {
                    assertThat(failure.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(failure.code()).isEqualTo("DRAFT_PREVIEW_STALE");
                });
    }

    private DraftPrOperation.Status persist(DraftPrOperation.Stage stage, String tree,
            String commit, Long prNumber, boolean expiredLease) {
        DraftPrPatch.Result patch = DraftPrPatch.parse(DIFF).apply(
                Map.of("src/a.txt", BEFORE));
        digest = patch.digest();
        String context = DraftPrPreviewStore.context(scope, previewId, "main", BASE_SHA,
                BASE_TREE_SHA, PREVIEW_EXPIRES, digest);
        byte[] envelope = oauth.seal(context,
                DraftPrPreviewPayload.encode(patch.diff(), patch.files()));
        jdbc.update("INSERT INTO github_app_flows VALUES (?,?,?,?,?)",
                flow, actor, Timestamp.from(GRANT_EXPIRES), repository, task);
        jdbc.update("""
                INSERT INTO github_draft_previews
                    (id,flow_id,repository_id,task_id,grant_expires_at,pipeline_id,run_attempt,
                     binding_revision,opt_in_revision,base_ref,base_sha,base_tree_sha,digest,
                     patch_envelope,expires_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, previewId, flow, repository, task, Timestamp.from(GRANT_EXPIRES),
                pipeline, 2, 1L, 1L, "main", BASE_SHA, BASE_TREE_SHA, digest, envelope,
                Timestamp.from(PREVIEW_EXPIRES));
        Instant leaseUntil = expiredLease ? NOW.minusSeconds(1) : NOW.plusSeconds(30);
        jdbc.update("""
                INSERT INTO github_draft_operations
                    (id,preview_id,workspace_id,repository_id,task_id,actor_id,binding_revision,
                     base_sha,expected_tree_sha,expected_commit_sha,pr_number,stage,lease_epoch,
                     lease_until,created_at,resume_until,terminal_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, operationId, previewId, workspace, repository, task, actor, 1L,
                BASE_SHA, tree, commit, prNumber, stage.name(), 1L,
                Timestamp.from(leaseUntil), Timestamp.from(NOW),
                Timestamp.from(PREVIEW_EXPIRES), null);
        return new DraftPrOperation.Status(operationId, previewId, workspace, repository, task,
                actor, 1L, BASE_SHA, tree, commit, prNumber, stage, 1L, leaseUntil, NOW,
                PREVIEW_EXPIRES, null);
    }
}
