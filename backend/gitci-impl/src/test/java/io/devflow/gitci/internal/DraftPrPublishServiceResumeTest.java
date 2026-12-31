package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

class DraftPrPublishServiceResumeTest {
    private static final String BROWSER = "b".repeat(43);
    private static final String GRANT = "g".repeat(43);
    private static final String DIGEST = "a".repeat(64);
    private static final String CREDENTIAL = "synthetic-user-token";
    private static final String BASE_SHA = "b".repeat(40);
    private static final String BASE_TREE_SHA = "c".repeat(40);
    private static final String RESULT_TREE_SHA = "d".repeat(40);
    private static final String RESULT_COMMIT_SHA = "e".repeat(40);
    private static final String PULL_REQUEST_URL =
            "https://github.com/acme/repo/pull/17";
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant RESUME_UNTIL = Instant.parse("2026-01-01T00:20:00Z");
    private static final byte[] CONTENT = "class Example {}\n".getBytes(StandardCharsets.UTF_8);

    private final UUID actorId = UUID.fromString("30000000-0000-0000-0000-000000000001");
    private final UUID workspaceId = UUID.fromString("30000000-0000-0000-0000-000000000002");
    private final UUID boardId = UUID.fromString("30000000-0000-0000-0000-000000000003");
    private final UUID taskId = UUID.fromString("30000000-0000-0000-0000-000000000004");
    private final UUID pipelineId = UUID.fromString("30000000-0000-0000-0000-000000000005");
    private final UUID repositoryId = UUID.fromString("30000000-0000-0000-0000-000000000006");
    private final UUID grantId = UUID.fromString("30000000-0000-0000-0000-000000000007");
    private final UUID previewId = UUID.fromString("30000000-0000-0000-0000-000000000008");
    private final UUID operationId = UUID.fromString("30000000-0000-0000-0000-000000000009");

    private DraftPrConfirmationService confirmations;
    private DraftPrOperationStore operations;
    private DraftPrAdmission admission;
    private DraftPrGitObjects gitObjects;
    private DraftPrPublishClient publisher;
    private GitCiReadRateLimiter statusQuota;
    private DraftPrRecoveryService recovery;
    private DraftPrAdmission.Request request;
    private DraftPrAdmission.Scope scope;
    private DraftPrAdmission.Admitted admitted;
    private DraftPrConfirmation.Base base;
    private DraftPrConfirmation.Reviewed reviewed;
    private DraftPrPublishService service;
    private AtomicReference<DraftPrOperation.Status> current;
    private List<DraftPrOperation.Stage> transitions;

    @BeforeEach
    void setUp() {
        confirmations = mock(DraftPrConfirmationService.class);
        operations = mock(DraftPrOperationStore.class);
        admission = mock(DraftPrAdmission.class);
        gitObjects = mock(DraftPrGitObjects.class);
        publisher = mock(DraftPrPublishClient.class);
        statusQuota = mock(GitCiReadRateLimiter.class);
        recovery = mock(DraftPrRecoveryService.class);

        request = new DraftPrAdmission.Request(actorId, taskId, pipelineId, BROWSER, GRANT);
        scope = new DraftPrAdmission.Scope(actorId, workspaceId, boardId, taskId, pipelineId,
                "42", 1, BASE_SHA, repositoryId, 99L, 7L, "acme/repo",
                3L, 4L, grantId, RESUME_UNTIL);
        admitted = mock(DraftPrAdmission.Admitted.class);
        when(admitted.scope()).thenReturn(scope);
        when(admitted.credential()).thenReturn(CREDENTIAL);
        when(admission.admit(request)).thenReturn(admitted);
        base = new DraftPrConfirmation.Base("main", BASE_SHA, BASE_TREE_SHA);
        reviewed = new DraftPrConfirmation.Reviewed("diff",
                Map.of("src/Example.java", CONTENT));

        when(gitObjects.createCommit(eq(scope), eq(CREDENTIAL),
                any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Tree.class), any(Runnable.class)))
                .thenReturn(new DraftPrGitObjects.Commit(
                        RESULT_COMMIT_SHA, RESULT_TREE_SHA));
        when(gitObjects.createRef(eq(scope), eq(CREDENTIAL),
                any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Tree.class),
                any(DraftPrGitObjects.Commit.class), any(Runnable.class)))
                .thenReturn(new DraftPrGitObjects.Head(
                        "refs/heads/devflow/draft-pr/" + operationId, RESULT_COMMIT_SHA));
        when(publisher.createDraftPullRequest(eq(scope), eq(CREDENTIAL),
                any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Commit.class), any(Runnable.class)))
                .thenReturn(new DraftPrPublishClient.Link(PULL_REQUEST_URL, 17L));

        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        service = new DraftPrPublishService(confirmations, operations, admission,
                gitObjects, publisher, statusQuota, clock, new SimpleMeterRegistry(), recovery);
    }

    @Test
    void explicitResumeSkipsCompletedStagesAndPublishesReviewedBytesOnce() {
        DraftPrOperation.Status initial = installStatus(
                DraftPrOperation.Stage.TREE_READY, RESULT_TREE_SHA, null);
        when(recovery.resume(initial, DIGEST, BROWSER, GRANT))
                .thenReturn(new DraftPrRecoveryService.ResumeReady(
                        initial, request, base, reviewed));

        DraftPrPublishService.View result = service.resume(
                actorId, taskId, previewId, DIGEST, BROWSER, GRANT);

        assertThat(result.stage()).isEqualTo(DraftPrOperation.Stage.SUCCEEDED);
        assertThat(result.pullRequestNumber()).isEqualTo(17L);
        assertThat(result.pullRequestUrl()).isEqualTo(PULL_REQUEST_URL);
        assertThat(result.succeeded()).isTrue();
        assertThat(transitions).containsExactly(
                DraftPrOperation.Stage.COMMIT_PENDING,
                DraftPrOperation.Stage.COMMIT_READY,
                DraftPrOperation.Stage.REF_PENDING,
                DraftPrOperation.Stage.REF_READY,
                DraftPrOperation.Stage.PR_PENDING,
                DraftPrOperation.Stage.SUCCEEDED);
        verify(gitObjects, never()).createTree(any(), any(), any(), any(Runnable.class));
        ArgumentCaptor<DraftPrGitObjects.Operation> operationCaptor =
                ArgumentCaptor.forClass(DraftPrGitObjects.Operation.class);
        verify(gitObjects).createCommit(eq(scope), eq(CREDENTIAL),
                operationCaptor.capture(), any(DraftPrGitObjects.Tree.class), any(Runnable.class));
        assertThat(operationCaptor.getValue().files()).containsOnlyKeys("src/Example.java");
        assertThat(operationCaptor.getValue().files().get("src/Example.java"))
                .isEqualTo(CONTENT);
        verify(gitObjects, times(1)).createRef(eq(scope), eq(CREDENTIAL),
                any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Tree.class),
                any(DraftPrGitObjects.Commit.class), any(Runnable.class));
        verify(publisher, times(1)).createDraftPullRequest(eq(scope), eq(CREDENTIAL),
                any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Commit.class), any(Runnable.class));
        verify(admission, times(3)).admit(request);
    }

    @Test
    void rulesetRejectionStopsWithoutFurtherWrites() {
        DraftPrOperation.Status initial = installStatus(
                DraftPrOperation.Stage.COMMIT_READY, RESULT_TREE_SHA, RESULT_COMMIT_SHA);
        when(recovery.resume(initial, DIGEST, BROWSER, GRANT))
                .thenReturn(new DraftPrRecoveryService.ResumeReady(
                        initial, request, base, reviewed));
        when(gitObjects.createRef(eq(scope), eq(CREDENTIAL),
                any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Tree.class),
                any(DraftPrGitObjects.Commit.class), any(Runnable.class)))
                .thenThrow(new DraftPrGitObjects.PublishFailure(
                        DraftPrGitObjects.FailureCode.REJECTED, null));

        assertThatThrownBy(() -> service.resume(
                actorId, taskId, previewId, DIGEST, BROWSER, GRANT))
                .isInstanceOfSatisfying(DraftPrPreviewException.class, failure -> {
                    assertThat(failure.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(failure.code()).isEqualTo("DRAFT_PR_PROVIDER_REJECTED");
                });

        assertThat(transitions).containsExactly(DraftPrOperation.Stage.REF_PENDING, DraftPrOperation.Stage.COMMIT_READY);
        verify(gitObjects, never()).createTree(any(), any(), any(), any(Runnable.class));
        verify(gitObjects, never()).createCommit(any(), any(), any(), any(), any(Runnable.class));
        verify(publisher, never()).createDraftPullRequest(any(), any(), any(), any(), any(Runnable.class));
    }

    @Test
    void conflictingHeadRefIsRecoverableConflictWithoutProviderWriteReplay() {
        DraftPrOperation.Status initial = installStatus(
                DraftPrOperation.Stage.COMMIT_READY, RESULT_TREE_SHA, RESULT_COMMIT_SHA);
        when(recovery.resume(initial, DIGEST, BROWSER, GRANT))
                .thenReturn(new DraftPrRecoveryService.ResumeReady(
                        initial, request, base, reviewed));
        when(gitObjects.createRef(eq(scope), eq(CREDENTIAL),
                any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Tree.class),
                any(DraftPrGitObjects.Commit.class), any(Runnable.class)))
                .thenThrow(new DraftPrGitObjects.PublishFailure(
                        DraftPrGitObjects.FailureCode.CONFLICT, null));

        assertThatThrownBy(() -> service.resume(
                actorId, taskId, previewId, DIGEST, BROWSER, GRANT))
                .isInstanceOfSatisfying(DraftPrPreviewException.class, failure -> {
                    assertThat(failure.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(failure.code()).isEqualTo("DRAFT_PR_CONFLICT");
                });

        assertThat(transitions).containsExactly(DraftPrOperation.Stage.REF_PENDING, DraftPrOperation.Stage.COMMIT_READY);
        verify(publisher, never()).createDraftPullRequest(any(), any(), any(), any(), any(Runnable.class));
    }

    @Test
    void driftStopsWithStalePreviewAndNoProviderWriteReplay() {
        DraftPrOperation.Status initial = installStatus(
                DraftPrOperation.Stage.COMMIT_READY, RESULT_TREE_SHA, RESULT_COMMIT_SHA);
        when(recovery.resume(initial, DIGEST, BROWSER, GRANT))
                .thenReturn(new DraftPrRecoveryService.ResumeReady(
                        initial, request, base, reviewed));
        when(gitObjects.createRef(eq(scope), eq(CREDENTIAL),
                any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Tree.class),
                any(DraftPrGitObjects.Commit.class), any(Runnable.class)))
                .thenThrow(new DraftPrGitObjects.PublishFailure(
                        DraftPrGitObjects.FailureCode.DRIFT, null));

        assertThatThrownBy(() -> service.resume(
                actorId, taskId, previewId, DIGEST, BROWSER, GRANT))
                .isInstanceOfSatisfying(GitCiReadException.class, failure -> {
                    assertThat(failure.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(failure.code()).isEqualTo("DRAFT_PREVIEW_STALE");
                });

        verify(publisher, never()).createDraftPullRequest(any(), any(), any(), any(), any(Runnable.class));
    }

    @Test
    void lostRefResponseBecomesReconciliationRequiredAndIsNeverReplayed() {
        DraftPrOperation.Status initial = installStatus(
                DraftPrOperation.Stage.COMMIT_READY, RESULT_TREE_SHA, RESULT_COMMIT_SHA);
        when(recovery.resume(initial, DIGEST, BROWSER, GRANT))
                .thenReturn(new DraftPrRecoveryService.ResumeReady(
                        initial, request, base, reviewed));
        when(gitObjects.createRef(eq(scope), eq(CREDENTIAL),
                any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Tree.class),
                any(DraftPrGitObjects.Commit.class), any(Runnable.class)))
                .thenThrow(new DraftPrGitObjects.PublishFailure(
                        DraftPrGitObjects.FailureCode.UNCERTAIN, null));

        assertThatThrownBy(() -> service.resume(
                actorId, taskId, previewId, DIGEST, BROWSER, GRANT))
                .isInstanceOf(GitCiReadException.class);

        assertThat(current.get().stage())
                .isEqualTo(DraftPrOperation.Stage.RECONCILIATION_REQUIRED);
        assertThat(transitions).containsExactly(
                DraftPrOperation.Stage.REF_PENDING,
                DraftPrOperation.Stage.RECONCILIATION_REQUIRED);
        verify(publisher, never()).createDraftPullRequest(any(), any(), any(), any(), any(Runnable.class));
    }

    private DraftPrOperation.Status installStatus(DraftPrOperation.Stage stage,
            String tree, String commit) {
        DraftPrOperation.Status initial = new DraftPrOperation.Status(
                operationId, previewId, workspaceId, repositoryId, taskId, actorId,
                3L, BASE_SHA, tree, commit, null, stage, 2L, NOW.plusSeconds(30),
                NOW, RESUME_UNTIL, null);
        current = new AtomicReference<>(initial);
        transitions = new CopyOnWriteArrayList<>();
        when(operations.findByPreview(previewId))
                .thenAnswer(invocation -> Optional.ofNullable(current.get()));
        when(operations.renewLease(any(UUID.class), anyLong(),
                any(DraftPrAdmission.Request.class), any(DraftPrAdmission.Admitted.class)))
                .thenAnswer(invocation -> current.get());
        java.util.function.BiFunction<DraftPrOperation.Update, String, DraftPrOperation.Status> applyUpdate =
                (update, url) -> {
                    DraftPrOperation.Status status = current.get();
                    String nextTree = update.expectedTreeSha() == null
                            ? status.expectedTreeSha() : update.expectedTreeSha();
                    String nextCommit = update.expectedCommitSha() == null
                            ? status.expectedCommitSha() : update.expectedCommitSha();
                    Long pr = update.prNumber() == null
                            ? status.prNumber() : update.prNumber();
                    Instant lease = status.leaseUntil();
                    Instant terminal = status.terminalAt();
                    if (update.nextStage() == DraftPrOperation.Stage.SUCCEEDED) {
                        lease = null;
                        terminal = NOW;
                    } else if (update.nextStage()
                            == DraftPrOperation.Stage.RECONCILIATION_REQUIRED) {
                        lease = null;
                    }
                    DraftPrOperation.Status next = new DraftPrOperation.Status(
                            status.id(), status.previewId(), status.workspaceId(),
                            status.repositoryId(), status.taskId(), status.actorId(),
                            status.bindingRevision(), status.baseSha(), nextTree, nextCommit,
                            pr, update.nextStage(), status.leaseEpoch(), lease,
                            status.createdAt(), status.resumeUntil(), terminal, "main", DIGEST, url, null);
                    current.set(next);
                    transitions.add(update.nextStage());
                    return next;
                };
        when(operations.transition(any(UUID.class), anyLong(),
                any(DraftPrOperation.Update.class), any(DraftPrAdmission.Request.class),
                any(DraftPrAdmission.Admitted.class)))
                .thenAnswer(invocation -> applyUpdate.apply(invocation.getArgument(2), null));
        when(operations.recordOutcome(any(DraftPrOperation.Status.class),
                any(DraftPrOperation.Update.class), org.mockito.ArgumentMatchers.nullable(String.class)))
                .thenAnswer(invocation -> applyUpdate.apply(invocation.getArgument(1), invocation.getArgument(2)));
        return initial;
    }
}
