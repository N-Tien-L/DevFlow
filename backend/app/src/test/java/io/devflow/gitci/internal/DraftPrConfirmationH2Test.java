package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class DraftPrConfirmationH2Test {
    private static final String BROWSER = "b".repeat(43);
    private static final String GRANT = "g".repeat(43);
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");
    private static final String BASE_SHA = "a".repeat(40);
    private static final String TREE_SHA = "c".repeat(40);
    private static final String DIFF = """
            diff --git a/src/a.txt b/src/a.txt
            index 1234..5678 100644
            --- a/src/a.txt
            +++ b/src/a.txt
            @@ -1 +1 @@
            -café
            +naïve
            """;

    private final UUID actor = UUID.randomUUID();
    private final UUID workspace = UUID.randomUUID();
    private final UUID board = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private final UUID pipeline = UUID.randomUUID();
    private final UUID repository = UUID.randomUUID();
    private final UUID flow = UUID.randomUUID();

    private JdbcTemplate jdbc;
    private DataSourceTransactionManager transactions;
    private GitHubAppOAuthConfig oauth;
    private DraftPrAdmission admission;
    private DraftPrAdmission.Admitted admitted;
    private DraftPrAdmission.Scope scope;
    private DraftPrAdmission.Request request;
    private DraftPrPreviewStore previewStore;
    private DraftPrOperationStore operationStore;
    private DraftPrConfirmationService service;
    private Clock clock;
    private String digest;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource data = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        jdbc = new JdbcTemplate(data);
        transactions = new DataSourceTransactionManager(data);
        jdbc.execute("""
                CREATE TABLE github_app_flows(id UUID PRIMARY KEY, actor_id UUID NOT NULL,
                    expires_at TIMESTAMP WITH TIME ZONE NOT NULL, repository_id UUID NOT NULL, task_id UUID NOT NULL,
                    UNIQUE(id,expires_at,repository_id,task_id))
                """);
        jdbc.execute("""
                CREATE TABLE github_draft_previews(id UUID PRIMARY KEY, flow_id UUID NOT NULL,
                    repository_id UUID NOT NULL, task_id UUID NOT NULL,
                    grant_expires_at TIMESTAMP WITH TIME ZONE NOT NULL, pipeline_id UUID NOT NULL,
                    run_attempt INTEGER NOT NULL, binding_revision BIGINT NOT NULL,
                    opt_in_revision BIGINT NOT NULL, base_ref VARCHAR(1024) NOT NULL,
                    base_sha VARCHAR(40) NOT NULL, base_tree_sha VARCHAR(40) NOT NULL,
                    digest VARCHAR(64) NOT NULL, file_count SMALLINT NOT NULL,
                    diff_bytes INTEGER NOT NULL, patch_envelope BYTEA,
                    created_at TIMESTAMP WITH TIME ZONE NOT NULL, expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    FOREIGN KEY(flow_id,grant_expires_at,repository_id,task_id)
                        REFERENCES github_app_flows(id,expires_at,repository_id,task_id))
                """);
        jdbc.execute("""
                CREATE TABLE github_draft_operations(id UUID PRIMARY KEY, preview_id UUID NOT NULL UNIQUE,
                    workspace_id UUID NOT NULL, repository_id UUID NOT NULL, task_id UUID NOT NULL,
                    actor_id UUID NOT NULL, binding_revision BIGINT NOT NULL, base_sha VARCHAR(40) NOT NULL,
                    expected_tree_sha VARCHAR(40), expected_commit_sha VARCHAR(40), pr_number BIGINT, base_ref VARCHAR(1024), digest VARCHAR(64),
                    pr_url VARCHAR(320), reconciliation_from VARCHAR(32),
                    stage VARCHAR(32) NOT NULL, lease_epoch BIGINT NOT NULL DEFAULT 0,
                    lease_until TIMESTAMP WITH TIME ZONE, created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    resume_until TIMESTAMP WITH TIME ZONE NOT NULL, terminal_at TIMESTAMP WITH TIME ZONE)
                """);

        clock = Clock.fixed(NOW, ZoneOffset.UTC);
        Instant grantExpires = NOW.plusSeconds(600);
        scope = new DraftPrAdmission.Scope(actor, workspace, board, task, pipeline, "789", 2,
                "f".repeat(40), repository, 456L, 123L, "org/repo", 1L, 1L, flow, grantExpires);
        request = new DraftPrAdmission.Request(actor, task, pipeline, BROWSER, GRANT);
        jdbc.update("INSERT INTO github_app_flows VALUES (?,?,?,?,?)",
                flow, actor, Timestamp.from(grantExpires), repository, task);

        oauth = new GitHubAppOAuthConfig(true, "https://devflow.example.org", "devflow-test", "Iv1.test",
                "synthetic-client-secret", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
        admission = mock(DraftPrAdmission.class);
        admitted = mock(DraftPrAdmission.Admitted.class);
        when(admitted.scope()).thenReturn(scope);
        when(admitted.credential()).thenReturn("scoped-provider-token");
        when(admission.admit(any(DraftPrAdmission.Request.class))).thenReturn(admitted);
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            return null;
        }).when(admission).requireCurrent(any(DraftPrAdmission.Request.class), eq(admitted));

        previewStore = new DraftPrPreviewStore(jdbc, transactions, admission, oauth, clock);
        operationStore = new DraftPrOperationStore(jdbc, transactions, admission, clock);
        service = new DraftPrConfirmationService(jdbc, transactions, admission, operationStore, oauth, clock);
    }

    @Test
    void confirmsOnceAndDuplicateReturnsSafeStatusWithoutReviewedBytes() {
        DraftPrPreviewStore.Stored stored = persistPreview();

        DraftPrConfirmation.Result first = service.confirm(
                actor, task, stored.id(), digest, BROWSER, GRANT);

        assertThat(first).isInstanceOf(DraftPrConfirmation.Confirmed.class);
        DraftPrConfirmation.Confirmed confirmed = (DraftPrConfirmation.Confirmed) first;
        assertThat(confirmed.request()).isEqualTo(request);
        assertThat(confirmed.admitted()).isSameAs(admitted);
        assertThat(confirmed.base().ref()).isEqualTo("main");
        assertThat(confirmed.base().sha()).isEqualTo(BASE_SHA);
        assertThat(confirmed.base().treeSha()).isEqualTo(TREE_SHA);
        assertThat(confirmed.reviewed().diff()).isEqualTo(DIFF);
        assertThat(confirmed.reviewed().files().get("src/a.txt"))
                .isEqualTo("naïve\n".getBytes(StandardCharsets.UTF_8));
        assertThat(confirmed.operation().stage()).isEqualTo(DraftPrOperation.Stage.CLAIMED);
        assertThat(confirmed.operation().leaseEpoch()).isEqualTo(1L);
        assertThat(confirmed.operation().leaseUntil()).isEqualTo(NOW.plusSeconds(30));
        assertThat(confirmed.operation().resumeUntil()).isEqualTo(stored.expiresAt());

        DraftPrConfirmation.Result second = service.confirm(
                actor, task, stored.id(), digest, BROWSER, GRANT);

        assertThat(second).isInstanceOf(DraftPrConfirmation.Duplicate.class);
        DraftPrConfirmation.Duplicate duplicate = (DraftPrConfirmation.Duplicate) second;
        assertThat(duplicate.status()).isEqualTo(confirmed.operation());
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM github_draft_operations WHERE preview_id=?", Long.class, stored.id()))
                .isEqualTo(1L);
    }

    @Test
    void rejectsDigestMismatchExpiryAndAuthorityDrift() {
        DraftPrPreviewStore.Stored mismatch = persistPreview();
        String wrong = "0".repeat(64);
        assertThat(wrong).isNotEqualTo(digest);
        assertGitCiFailure(() -> service.confirm(actor, task, mismatch.id(), wrong, BROWSER, GRANT),
                "DRAFT_PREVIEW_STALE");
        assertThat(operationCount()).isZero();

        DraftPrPreviewStore.Stored expired = persistPreview();
        DraftPrConfirmationService lateService = new DraftPrConfirmationService(
                jdbc, transactions, admission, operationStore, oauth,
                Clock.fixed(NOW.plusSeconds(600), ZoneOffset.UTC));
        assertGitCiFailure(() -> lateService.confirm(actor, task, expired.id(), digest, BROWSER, GRANT),
                "DRAFT_PREVIEW_STALE");

        DraftPrPreviewStore.Stored drift = persistPreview();
        doThrow(GitCiReadException.draftStale())
                .when(admission).requireCurrent(any(DraftPrAdmission.Request.class), eq(admitted));
        assertGitCiFailure(() -> service.confirm(actor, task, drift.id(), digest, BROWSER, GRANT),
                "DRAFT_PREVIEW_STALE");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM github_draft_operations WHERE preview_id=?", Long.class, drift.id()))
                .isZero();
    }

    @Test
    void cancelRaceRespectsLockOrderInBothDirections() throws Exception {
        DraftPrPreviewStore.Stored confirmedFirst = persistPreview();
        assertThat(service.confirm(actor, task, confirmedFirst.id(), digest, BROWSER, GRANT))
                .isInstanceOf(DraftPrConfirmation.Confirmed.class);
        assertDraftPreviewFailure(() -> previewStore.cancel(actor, task, confirmedFirst.id()),
                409, "DRAFT_PR_CONFLICT");

        DraftPrPreviewStore.Stored cancelFirst = persistPreview();
        CountDownLatch enteredAdmission = new CountDownLatch(1);
        CountDownLatch releaseAdmission = new CountDownLatch(1);
        doAnswer(invocation -> {
            enteredAdmission.countDown();
            if (!releaseAdmission.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out");
            }
            return admitted;
        }).when(admission).admit(any(DraftPrAdmission.Request.class));

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<DraftPrConfirmation.Result> future = executor.submit(
                    () -> service.confirm(actor, task, cancelFirst.id(), digest, BROWSER, GRANT));
            assertThat(enteredAdmission.await(5, TimeUnit.SECONDS)).isTrue();
            previewStore.cancel(actor, task, cancelFirst.id());
            releaseAdmission.countDown();
            Throwable failure = futureFailure(future);
            assertThat(failure).isInstanceOfSatisfying(GitCiReadException.class, error -> {
                assertThat(error.status().value()).isEqualTo(409);
                assertThat(error.code()).isEqualTo("DRAFT_PREVIEW_STALE");
            });
        } finally {
            releaseAdmission.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void transitionsAreFencedAndReachSuccessOrReconciliation() {
        DraftPrPreviewStore.Stored first = persistPreview();
        DraftPrConfirmation.Confirmed confirmed = (DraftPrConfirmation.Confirmed)
                service.confirm(actor, task, first.id(), digest, BROWSER, GRANT);
        UUID operationId = confirmed.operation().id();
        String tree = "1".repeat(40);
        String commit = "2".repeat(40);

        DraftPrOperation.Status pending = operationStore.transition(operationId, 1L,
                new DraftPrOperation.Update(DraftPrOperation.Stage.CLAIMED,
                        DraftPrOperation.Stage.TREE_PENDING, null, null, null), request, admitted);
        assertThat(pending.stage()).isEqualTo(DraftPrOperation.Stage.TREE_PENDING);

        assertDraftPreviewFailure(() -> operationStore.transition(operationId, 1L,
                new DraftPrOperation.Update(DraftPrOperation.Stage.CLAIMED,
                        DraftPrOperation.Stage.TREE_READY, tree, null, null), request, admitted),
                409, "DRAFT_PR_CONFLICT");

        operationStore.transition(operationId, 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.TREE_PENDING, DraftPrOperation.Stage.TREE_READY,
                tree, null, null), request, admitted);
        operationStore.transition(operationId, 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.TREE_READY, DraftPrOperation.Stage.COMMIT_PENDING,
                null, null, null), request, admitted);
        operationStore.transition(operationId, 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.COMMIT_PENDING, DraftPrOperation.Stage.COMMIT_READY,
                null, commit, null), request, admitted);
        operationStore.transition(operationId, 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.COMMIT_READY, DraftPrOperation.Stage.REF_PENDING,
                null, null, null), request, admitted);
        operationStore.transition(operationId, 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.REF_PENDING, DraftPrOperation.Stage.REF_READY,
                null, null, null), request, admitted);
        operationStore.transition(operationId, 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.REF_READY, DraftPrOperation.Stage.PR_PENDING,
                null, null, null), request, admitted);
        operationStore.transition(operationId, 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.PR_PENDING, DraftPrOperation.Stage.PR_READY,
                null, null, 77L), request, admitted);
        DraftPrOperation.Status succeeded = operationStore.transition(operationId, 1L,
                new DraftPrOperation.Update(DraftPrOperation.Stage.PR_READY,
                        DraftPrOperation.Stage.SUCCEEDED, null, null, null), request, admitted);
        assertThat(succeeded.stage()).isEqualTo(DraftPrOperation.Stage.SUCCEEDED);
        assertThat(succeeded.expectedTreeSha()).isEqualTo(tree);
        assertThat(succeeded.expectedCommitSha()).isEqualTo(commit);
        assertThat(succeeded.prNumber()).isEqualTo(77L);
        assertThat(succeeded.leaseUntil()).isNull();
        assertThat(succeeded.terminalAt()).isEqualTo(NOW);
        assertThat(operationStore.status(actor, task, operationId)).contains(succeeded);
        assertThat(operationStore.status(UUID.randomUUID(), task, operationId)).isEmpty();

        DraftPrPreviewStore.Stored second = persistPreview();
        DraftPrConfirmation.Confirmed secondConfirmed = (DraftPrConfirmation.Confirmed)
                service.confirm(actor, task, second.id(), digest, BROWSER, GRANT);
        UUID secondId = secondConfirmed.operation().id();
        assertDraftPreviewFailure(() -> operationStore.transition(secondId, 2L,
                new DraftPrOperation.Update(DraftPrOperation.Stage.CLAIMED,
                        DraftPrOperation.Stage.TREE_PENDING, null, null, null), request, admitted),
                409, "DRAFT_PR_CONFLICT");
        DraftPrOperationStore lateStore = new DraftPrOperationStore(
                jdbc, transactions, admission, Clock.fixed(NOW.plusSeconds(31), ZoneOffset.UTC));
        assertDraftPreviewFailure(() -> lateStore.transition(secondId, 1L,
                new DraftPrOperation.Update(DraftPrOperation.Stage.CLAIMED,
                        DraftPrOperation.Stage.TREE_PENDING, null, null, null), request, admitted),
                409, "DRAFT_PR_CONFLICT");

        DraftPrPreviewStore.Stored third = persistPreview();
        DraftPrConfirmation.Confirmed thirdConfirmed = (DraftPrConfirmation.Confirmed)
                service.confirm(actor, task, third.id(), digest, BROWSER, GRANT);
        UUID thirdId = thirdConfirmed.operation().id();
        operationStore.transition(thirdId, 1L, new DraftPrOperation.Update(
                DraftPrOperation.Stage.CLAIMED, DraftPrOperation.Stage.TREE_PENDING,
                null, null, null), request, admitted);
        DraftPrOperation.Status unknown = operationStore.transition(thirdId, 1L,
                new DraftPrOperation.Update(DraftPrOperation.Stage.TREE_PENDING,
                        DraftPrOperation.Stage.RECONCILIATION_REQUIRED, null, null, null), request, admitted);
        assertThat(unknown.stage()).isEqualTo(DraftPrOperation.Stage.RECONCILIATION_REQUIRED);
        assertThat(unknown.leaseUntil()).isNull();
        assertThat(unknown.terminalAt()).isNull();

        DraftPrPreviewStore.Stored fourth = persistPreview();
        DraftPrConfirmation.Confirmed fourthConfirmed = (DraftPrConfirmation.Confirmed)
                service.confirm(actor, task, fourth.id(), digest, BROWSER, GRANT);
        UUID fourthId = fourthConfirmed.operation().id();
        doThrow(GitCiReadException.draftStale())
                .when(admission).requireCurrent(any(DraftPrAdmission.Request.class), eq(admitted));
        assertGitCiFailure(() -> operationStore.transition(fourthId, 1L,
                new DraftPrOperation.Update(DraftPrOperation.Stage.CLAIMED,
                        DraftPrOperation.Stage.TREE_PENDING, null, null, null), request, admitted),
                "DRAFT_PREVIEW_STALE");
        assertThat(operationStore.status(actor, task, fourthId).orElseThrow().stage())
                .isEqualTo(DraftPrOperation.Stage.CLAIMED);
    }

    private DraftPrPreviewStore.Stored persistPreview() {
        byte[] before = "café\n".getBytes(StandardCharsets.UTF_8);
        DraftPrPatch.Result patch = DraftPrPatch.parse(DIFF).apply(Map.of("src/a.txt", before));
        digest = patch.digest();
        DraftPrBaseClient.Base base = new DraftPrBaseClient.Base(
                "main", BASE_SHA, TREE_SHA, Map.of("src/a.txt", before));
        return previewStore.save(request, admitted, patch, base);
    }

    private long operationCount() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM github_draft_operations", Long.class);
        return count == null ? 0L : count;
    }

    private static void assertGitCiFailure(
            org.assertj.core.api.ThrowableAssert.ThrowingCallable callable, String code) {
        assertThatThrownBy(callable).isInstanceOfSatisfying(GitCiReadException.class, failure -> {
            assertThat(failure.status().value()).isEqualTo(409);
            assertThat(failure.code()).isEqualTo(code);
        });
    }

    private static void assertDraftPreviewFailure(
            org.assertj.core.api.ThrowableAssert.ThrowingCallable callable,
            int status, String code) {
        assertThatThrownBy(callable).isInstanceOfSatisfying(DraftPrPreviewException.class, failure -> {
            assertThat(failure.status().value()).isEqualTo(status);
            assertThat(failure.code()).isEqualTo(code);
        });
    }

    private static Throwable futureFailure(Future<?> future) throws Exception {
        try {
            future.get(5, TimeUnit.SECONDS);
            throw new AssertionError("Expected future failure");
        } catch (ExecutionException failure) {
            return failure.getCause();
        }
    }
}
