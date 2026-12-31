package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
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

class DraftPrPublishServiceTest {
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

    private final UUID actorId = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private final UUID workspaceId = UUID.fromString("10000000-0000-0000-0000-000000000002");
    private final UUID boardId = UUID.fromString("10000000-0000-0000-0000-000000000003");
    private final UUID taskId = UUID.fromString("10000000-0000-0000-0000-000000000004");
    private final UUID pipelineId = UUID.fromString("10000000-0000-0000-0000-000000000005");
    private final UUID repositoryId = UUID.fromString("10000000-0000-0000-0000-000000000006");
    private final UUID grantId = UUID.fromString("10000000-0000-0000-0000-000000000007");
    private final UUID previewId = UUID.fromString("10000000-0000-0000-0000-000000000008");
    private final UUID operationId = UUID.fromString("10000000-0000-0000-0000-000000000009");

    private DraftPrConfirmationService confirmations;
    private DraftPrOperationStore operations;
    private DraftPrAdmission admission;
    private DraftPrGitObjects gitObjects;
    private DraftPrPublishClient publisher;
    private GitCiReadRateLimiter statusQuota;
    private DraftPrAdmission.Request request;
    private DraftPrAdmission.Scope scope;
    private DraftPrAdmission.Admitted admitted;
    private DraftPrConfirmation.Base base;
    private DraftPrConfirmation.Reviewed reviewed;
    private DraftPrPublishService service;

    @BeforeEach
    void setUp() {
        confirmations = mock(DraftPrConfirmationService.class);
        operations = mock(DraftPrOperationStore.class);
        admission = mock(DraftPrAdmission.class);
        gitObjects = mock(DraftPrGitObjects.class);
        publisher = mock(DraftPrPublishClient.class);
        statusQuota = mock(GitCiReadRateLimiter.class);

        request = new DraftPrAdmission.Request(actorId, taskId, pipelineId, BROWSER, GRANT);
        scope = new DraftPrAdmission.Scope(actorId, workspaceId, boardId, taskId, pipelineId,
                "42", 1, BASE_SHA, repositoryId, 99L, 7L, "acme/repo",
                3L, 4L, grantId, RESUME_UNTIL);
        admitted = mock(DraftPrAdmission.Admitted.class);
        when(admitted.scope()).thenReturn(scope);
        when(admitted.credential()).thenReturn(CREDENTIAL);
        when(admission.admit(request)).thenReturn(admitted);

        base = new DraftPrConfirmation.Base("main", BASE_SHA, BASE_TREE_SHA);
        reviewed = new DraftPrConfirmation.Reviewed("diff", Map.of("src/Example.java", CONTENT));

        when(gitObjects.createTree(eq(scope), eq(CREDENTIAL),
                any(DraftPrGitObjects.Operation.class), any(Runnable.class)))
                .thenReturn(new DraftPrGitObjects.Tree(RESULT_TREE_SHA));
        when(gitObjects.createCommit(eq(scope), eq(CREDENTIAL),
                any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Tree.class), any(Runnable.class)))
                .thenReturn(new DraftPrGitObjects.Commit(RESULT_COMMIT_SHA, RESULT_TREE_SHA));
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
                gitObjects, publisher, statusQuota, clock, new SimpleMeterRegistry());
    }

    @Test
    void publishesExactApprovedContentThroughAllFencedStages() {
        DraftPrOperation.Status initial = initialStatus();
        StoreState state = installStore(initial);
        when(confirmations.confirm(actorId, taskId, previewId, DIGEST, BROWSER, GRANT))
                .thenReturn(new DraftPrConfirmation.Confirmed(request, admitted, initial, base, reviewed));

        DraftPrPublishService.View result = service.confirm(
                actorId, taskId, previewId, DIGEST, BROWSER, GRANT);

        assertThat(result.operationId()).isEqualTo(operationId);
        assertThat(result.previewId()).isEqualTo(previewId);
        assertThat(result.stage()).isEqualTo(DraftPrOperation.Stage.SUCCEEDED);
        assertThat(result.pullRequestNumber()).isEqualTo(17L);
        assertThat(result.pullRequestUrl()).isEqualTo(PULL_REQUEST_URL);
        assertThat(result.succeeded()).isTrue();
        assertThat(state.current().get().stage()).isEqualTo(DraftPrOperation.Stage.SUCCEEDED);
        assertThat(state.transitions()).containsExactly(
                DraftPrOperation.Stage.TREE_PENDING,
                DraftPrOperation.Stage.TREE_READY,
                DraftPrOperation.Stage.COMMIT_PENDING,
                DraftPrOperation.Stage.COMMIT_READY,
                DraftPrOperation.Stage.REF_PENDING,
                DraftPrOperation.Stage.REF_READY,
                DraftPrOperation.Stage.PR_PENDING,
                DraftPrOperation.Stage.SUCCEEDED);

        verify(confirmations).confirm(actorId, taskId, previewId, DIGEST, BROWSER, GRANT);
        verify(admission, times(4)).admit(request);
        ArgumentCaptor<DraftPrGitObjects.Operation> operationCaptor =
                ArgumentCaptor.forClass(DraftPrGitObjects.Operation.class);
        verify(gitObjects).createTree(eq(scope), eq(CREDENTIAL), operationCaptor.capture(), any(Runnable.class));
        DraftPrGitObjects.Operation published = operationCaptor.getValue();
        assertThat(published.operationId()).isEqualTo(operationId);
        assertThat(published.instant()).isEqualTo(NOW);
        assertThat(published.baseBranch()).isEqualTo("main");
        assertThat(published.baseSha()).isEqualTo(BASE_SHA);
        assertThat(published.baseTreeSha()).isEqualTo(BASE_TREE_SHA);
        assertThat(published.files()).containsOnlyKeys("src/Example.java");
        assertThat(published.files().get("src/Example.java")).isEqualTo(CONTENT);

        verify(gitObjects).createCommit(eq(scope), eq(CREDENTIAL),
                any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Tree.class), any(Runnable.class));
        verify(gitObjects).createRef(eq(scope), eq(CREDENTIAL),
                any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Tree.class),
                any(DraftPrGitObjects.Commit.class), any(Runnable.class));
        verify(publisher).createDraftPullRequest(eq(scope), eq(CREDENTIAL),
                any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Commit.class), any(Runnable.class));
        verifyNoInteractions(statusQuota);
    }

    @Test
    void usesPersistedCreationTimeForDeterministicOperationMetadata() {
        Instant persistedAt = Instant.parse("2025-12-31T23:59:59Z");
        DraftPrOperation.Status initial = initialStatusAt(persistedAt);
        installStore(initial);
        when(confirmations.confirm(actorId, taskId, previewId, DIGEST, BROWSER, GRANT))
                .thenReturn(new DraftPrConfirmation.Confirmed(request, admitted, initial, base, reviewed));

        service.confirm(actorId, taskId, previewId, DIGEST, BROWSER, GRANT);

        ArgumentCaptor<DraftPrGitObjects.Operation> operationCaptor =
                ArgumentCaptor.forClass(DraftPrGitObjects.Operation.class);
        verify(gitObjects).createTree(eq(scope), eq(CREDENTIAL), operationCaptor.capture(), any(Runnable.class));
        assertThat(operationCaptor.getValue().instant()).isEqualTo(persistedAt);
        assertThat(operationCaptor.getValue().instant()).isNotEqualTo(NOW);
    }

    @Test
    void duplicateConfirmationObservesExistingOperationWithoutPublishing() {
        DraftPrOperation.Status existing = statusAt(
                DraftPrOperation.Stage.TREE_READY, RESULT_TREE_SHA, null, null);
        when(confirmations.confirm(actorId, taskId, previewId, DIGEST, BROWSER, GRANT))
                .thenReturn(new DraftPrConfirmation.Duplicate(existing));

        DraftPrPublishService.View result = service.confirm(
                actorId, taskId, previewId, DIGEST, BROWSER, GRANT);

        assertThat(result.operationId()).isEqualTo(operationId);
        assertThat(result.stage()).isEqualTo(DraftPrOperation.Stage.TREE_READY);
        assertThat(result.pullRequestNumber()).isNull();
        assertThat(result.pullRequestUrl()).isNull();
        assertThat(result.succeeded()).isFalse();
        verify(operations).findByPreview(previewId);
        verifyNoInteractions(admission, gitObjects, publisher, statusQuota);
    }

    @Test
    void lateRevocationStopsBeforeNextEffectAndLeavesCompletedStageObservable() {
        DraftPrOperation.Status initial = initialStatus();
        StoreState state = installStore(initial);
        when(confirmations.confirm(actorId, taskId, previewId, DIGEST, BROWSER, GRANT))
                .thenReturn(new DraftPrConfirmation.Confirmed(request, admitted, initial, base, reviewed));
        doReturn(admitted).doThrow(GitCiReadException.draftAccessDenied())
                .when(admission).admit(request);

        assertThatThrownBy(() -> service.confirm(
                actorId, taskId, previewId, DIGEST, BROWSER, GRANT))
                .isInstanceOf(GitCiReadException.class)
                .satisfies(failure -> assertThat(((GitCiReadException) failure).status())
                        .isEqualTo(HttpStatus.FORBIDDEN));

        assertThat(state.current().get().stage()).isEqualTo(DraftPrOperation.Stage.TREE_READY);
        assertThat(state.transitions()).containsExactly(
                DraftPrOperation.Stage.TREE_PENDING,
                DraftPrOperation.Stage.TREE_READY);
        verify(admission, times(2)).admit(request);
        verify(gitObjects).createTree(eq(scope), eq(CREDENTIAL),
                any(DraftPrGitObjects.Operation.class), any(Runnable.class));
        verify(gitObjects, never()).createCommit(any(), any(), any(), any(), any(Runnable.class));
        verifyNoInteractions(publisher);
    }

    @Test
    void unknownWriteOutcomeIsNotReplayedAndBecomesReconciliationRequired() {
        DraftPrOperation.Status initial = initialStatus();
        StoreState state = installStore(initial);
        when(confirmations.confirm(actorId, taskId, previewId, DIGEST, BROWSER, GRANT))
                .thenReturn(new DraftPrConfirmation.Confirmed(request, admitted, initial, base, reviewed));
        doThrow(new DraftPrGitObjects.PublishFailure(
                DraftPrGitObjects.FailureCode.UNCERTAIN, null))
                .when(gitObjects).createCommit(eq(scope), eq(CREDENTIAL),
                        any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Tree.class), any(Runnable.class));

        assertThatThrownBy(() -> service.confirm(
                actorId, taskId, previewId, DIGEST, BROWSER, GRANT))
                .isInstanceOf(GitCiReadException.class)
                .satisfies(failure -> assertThat(((GitCiReadException) failure).status())
                        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));

        assertThat(state.current().get().stage())
                .isEqualTo(DraftPrOperation.Stage.RECONCILIATION_REQUIRED);
        assertThat(state.transitions()).containsExactly(
                DraftPrOperation.Stage.TREE_PENDING,
                DraftPrOperation.Stage.TREE_READY,
                DraftPrOperation.Stage.COMMIT_PENDING,
                DraftPrOperation.Stage.RECONCILIATION_REQUIRED);
        verify(gitObjects).createTree(eq(scope), eq(CREDENTIAL),
                any(DraftPrGitObjects.Operation.class), any(Runnable.class));
        verify(gitObjects).createCommit(eq(scope), eq(CREDENTIAL),
                any(DraftPrGitObjects.Operation.class), any(DraftPrGitObjects.Tree.class), any(Runnable.class));
        verify(gitObjects, never()).createRef(any(), any(), any(), any(), any(), any(Runnable.class));
        verifyNoInteractions(publisher);

        DraftPrPublishService.View observed = service.status(actorId, taskId, previewId);
        assertThat(observed.stage())
                .isEqualTo(DraftPrOperation.Stage.RECONCILIATION_REQUIRED);
        assertThat(observed.pullRequestUrl()).isNull();
        assertThat(observed.succeeded()).isFalse();
        verify(statusQuota).check(actorId);
        verify(admission, times(2)).admit(request);
        verifyNoInteractions(publisher);
    }

    @Test
    void statusRejectsNonRequesterWithoutAdmissionOrProviderAccess() {
        StoreState state = installStore(initialStatus());
        UUID otherActor = UUID.fromString("10000000-0000-0000-0000-000000000099");

        assertThatThrownBy(() -> service.status(otherActor, taskId, previewId))
                .isInstanceOf(DraftPrPreviewException.class)
                .satisfies(failure -> assertThat(((DraftPrPreviewException) failure).status())
                        .isEqualTo(HttpStatus.NOT_FOUND));

        assertThat(state.current().get().stage()).isEqualTo(DraftPrOperation.Stage.CLAIMED);
        verify(statusQuota).check(otherActor);
        verify(operations).findByPreview(previewId);
        verifyNoInteractions(admission, gitObjects, publisher, confirmations);
    }

    private StoreState installStore(DraftPrOperation.Status initial) {
        AtomicReference<DraftPrOperation.Status> current = new AtomicReference<>(initial);
        List<DraftPrOperation.Stage> transitions = new CopyOnWriteArrayList<>();

        when(operations.renewLease(any(UUID.class), anyLong(),
                any(DraftPrAdmission.Request.class), any(DraftPrAdmission.Admitted.class)))
                .thenAnswer(invocation -> {
                    DraftPrOperation.Status status = current.get();
                    long epoch = invocation.getArgument(1);
                    assertThat(epoch).isEqualTo(status.leaseEpoch());
                    return status;
                });
        java.util.function.BiFunction<DraftPrOperation.Update, String, DraftPrOperation.Status> applyUpdate =
                (update, url) -> {
                    DraftPrOperation.Status status = current.get();
                    assertThat(update.expectedStage()).isEqualTo(status.stage());

                    String tree = update.expectedTreeSha() == null
                            ? status.expectedTreeSha() : update.expectedTreeSha();
                    String commit = update.expectedCommitSha() == null
                            ? status.expectedCommitSha() : update.expectedCommitSha();
                    Long prNumber = update.prNumber() == null
                            ? status.prNumber() : update.prNumber();
                    Instant leaseUntil = status.leaseUntil();
                    Instant terminalAt = status.terminalAt();
                    if (update.nextStage() == DraftPrOperation.Stage.SUCCEEDED) {
                        leaseUntil = null;
                        terminalAt = NOW;
                    } else if (update.nextStage()
                            == DraftPrOperation.Stage.RECONCILIATION_REQUIRED) {
                        leaseUntil = null;
                    }
                    DraftPrOperation.Status next = new DraftPrOperation.Status(
                            status.id(), status.previewId(), status.workspaceId(),
                            status.repositoryId(), status.taskId(), status.actorId(),
                            status.bindingRevision(), status.baseSha(), tree, commit, prNumber,
                            update.nextStage(), status.leaseEpoch(), leaseUntil,
                            status.createdAt(), status.resumeUntil(), terminalAt,
                            "main", DIGEST, url, null);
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
        when(operations.findByPreview(previewId))
                .thenAnswer(invocation -> Optional.ofNullable(current.get()));
        return new StoreState(current, transitions);
    }

    private DraftPrOperation.Status initialStatus() {
        return initialStatusAt(NOW);
    }

    private DraftPrOperation.Status initialStatusAt(Instant createdAt) {
        return new DraftPrOperation.Status(
                operationId, previewId, workspaceId, repositoryId, taskId, actorId,
                3L, BASE_SHA, null, null, null, DraftPrOperation.Stage.CLAIMED,
                1L, NOW.plusSeconds(30), createdAt, RESUME_UNTIL, null);
    }

    private DraftPrOperation.Status statusAt(DraftPrOperation.Stage stage,
            String tree, String commit, Long prNumber) {
        return new DraftPrOperation.Status(
                operationId, previewId, workspaceId, repositoryId, taskId, actorId,
                3L, BASE_SHA, tree, commit, prNumber, stage,
                1L, NOW.plusSeconds(30), NOW, RESUME_UNTIL, null);
    }

    private record StoreState(AtomicReference<DraftPrOperation.Status> current,
                              List<DraftPrOperation.Stage> transitions) {
    }
}
