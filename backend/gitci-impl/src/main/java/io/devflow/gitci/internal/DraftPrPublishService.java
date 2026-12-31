package io.devflow.gitci.internal;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
class DraftPrPublishService {
    private static final Logger AUDIT =
            LoggerFactory.getLogger("gitci.audit.draft_pr");
    private static final String METRIC = "gitci.draft_pr.publish";
    private static final long MAX_RETRY_SECONDS = 3_600L;

    private final DraftPrConfirmationService confirmations;
    private final DraftPrOperationStore operations;
    private final DraftPrAdmission admission;
    private final DraftPrGitObjects gitObjects;
    private final DraftPrPublishClient publisher;
    private final GitCiReadRateLimiter statusQuota;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final DraftPrRecoveryService recovery;

    DraftPrPublishService(DraftPrConfirmationService confirmations,
            DraftPrOperationStore operations, DraftPrAdmission admission,
            DraftPrGitObjects gitObjects, DraftPrPublishClient publisher,
            GitCiReadRateLimiter statusQuota, Clock clock, MeterRegistry metrics) {
        this(confirmations, operations, admission, gitObjects, publisher,
                statusQuota, clock, metrics, null);
    }

    @Autowired
    DraftPrPublishService(DraftPrConfirmationService confirmations,
            DraftPrOperationStore operations, DraftPrAdmission admission,
            DraftPrGitObjects gitObjects, DraftPrPublishClient publisher,
            GitCiReadRateLimiter statusQuota, Clock clock, MeterRegistry metrics,
            DraftPrRecoveryService recovery) {
        this.confirmations = confirmations;
        this.operations = operations;
        this.admission = admission;
        this.gitObjects = gitObjects;
        this.publisher = publisher;
        this.statusQuota = statusQuota;
        this.clock = clock;
        this.metrics = metrics;
        this.recovery = recovery;
    }

    View confirm(UUID actorId, UUID taskId, UUID previewId, String digest,
            String browser, String grantHandle) {
        if (actorId == null) {
            throw GitCiReadException.authenticationRequired();
        }
        if (taskId == null || previewId == null || digest == null
                || !digest.matches("[0-9a-f]{64}")) {
            throw GitCiReadException.validationFailed(
                    "A task, preview and exact digest are required.");
        }

        DraftPrOperation.Status completed = operations.findByPreview(previewId)
                .filter(candidate -> actorId.equals(candidate.actorId()) && taskId.equals(candidate.taskId())
                        && candidate.stage() == DraftPrOperation.Stage.SUCCEEDED
                        && candidate.digest() != null)
                .orElse(null);
        if (completed != null) {
            statusQuota.check(actorId);
            View known = visibleView(completed);
            if (!digest.equals(completed.digest())) {
                throw GitCiReadException.draftStale();
            }
            return known;
        }

        DraftPrConfirmation.Result result = confirmations.confirm(
                actorId, taskId, previewId, digest, browser, grantHandle);
        if (result instanceof DraftPrConfirmation.Duplicate duplicate) {
            DraftPrOperation.Status existing = requireStatus(duplicate.status());
            metric(existing, "duplicate");
            return visibleView(existing);
        }
        if (result instanceof DraftPrConfirmation.Confirmed confirmed) {
            DraftPrOperation.Status initial = requireStatus(confirmed.operation());
            audit(initial, "confirmed");
            metric(initial, "confirmed");
            return visibleView(publish(confirmed, initial));
        }
        throw GitCiReadException.unavailable();
    }

    Latest latest(UUID actorId, UUID taskId) {
        statusQuota.check(actorId);
        var task = recovery.requireTaskAccess(actorId, taskId);
        DraftPrOperation.Status operation = operations.latest(
                actorId, taskId, task.workspaceId(), task.boardId()).orElse(null);
        if (operation == null) {
            return recovery.latestPreview(actorId, taskId, task);
        }
        boolean canStart = canStartNewPreview(operation);
        boolean resolution = resolutionRequired(operation);
        if (canStart && recovery != null) {
            Latest preview = recovery.latestPreview(actorId, taskId, task);
            if (preview != null) {
                PriorOperation prior = new PriorOperation(operation.id(), operation.previewId(),
                        operation.stage(), operation.prNumber(),
                        operation.stage() == DraftPrOperation.Stage.SUCCEEDED ? operation.prUrl() : null,
                        operation.stage() == DraftPrOperation.Stage.SUCCEEDED, resolution);
                return new Latest(preview.previewId(), null, null, null, null, false,
                        null, preview.expiresAt(), true, false, prior);
            }
        }
        View view = visibleView(operation);
        String digest = !view.succeeded() && clock.instant().isBefore(operation.resumeUntil())
                ? operation.digest() : null;
        return new Latest(view.previewId(), view.operationId(), view.stage(), view.pullRequestNumber(),
                view.pullRequestUrl(), view.succeeded(), digest, operation.resumeUntil(),
                canStart, resolution, null);
    }

    View status(UUID actorId, UUID taskId, UUID previewId) {
        return status(actorId, taskId, previewId, null, null);
    }

    View status(UUID actorId, UUID taskId, UUID previewId, String browser, String grantHandle) {
        if (actorId == null) {
            throw GitCiReadException.authenticationRequired();
        }
        if (taskId == null || previewId == null) {
            throw GitCiReadException.validationFailed("A task and preview are required.");
        }
        statusQuota.check(actorId);
        DraftPrOperation.Status operation = ownOperation(actorId, taskId, previewId);
        if (recovery == null || operation.stage() == DraftPrOperation.Stage.SUCCEEDED) {
            return visibleView(operation);
        }
        DraftPrRecoveryService.Observed observed = recovery.observe(operation, browser, grantHandle);
        return visibleView(observed.operation(), observed.baseDrift());
    }

    private DraftPrOperation.Status ownOperation(UUID actorId, UUID taskId, UUID previewId) {
        return operations.findByPreview(previewId)
                .filter(candidate -> actorId.equals(candidate.actorId()) && taskId.equals(candidate.taskId()))
                .orElseThrow(DraftPrPreviewException::previewNotFound);
    }

    View resume(UUID actorId, UUID taskId, UUID previewId, String digest,
            String browser, String grantHandle) {
        if (actorId == null) {
            throw GitCiReadException.authenticationRequired();
        }
        if (taskId == null || previewId == null || digest == null
                || !digest.matches("[0-9a-f]{64}")) {
            throw GitCiReadException.validationFailed(
                    "A task, preview and exact digest are required.");
        }
        statusQuota.check(actorId);
        DraftPrOperation.Status operation = ownOperation(actorId, taskId, previewId);
        if (operation.stage() == DraftPrOperation.Stage.SUCCEEDED) {
            View known = visibleView(operation);
            if (operation.digest() != null && !operation.digest().equals(digest)) {
                throw GitCiReadException.draftStale();
            }
            return known;
        }
        if (recovery == null) {
            throw GitCiReadException.unavailable();
        }

        DraftPrRecoveryService.ResumeOutcome outcome =
                recovery.resume(operation, digest, browser, grantHandle);
        if (outcome instanceof DraftPrRecoveryService.ResumeCompleted completed) {
            return visibleView(completed.operation(), completed.baseDrift());
        }
        if (outcome instanceof DraftPrRecoveryService.ResumeReady ready) {
            return visibleView(continuePublish(ready));
        }
        throw GitCiReadException.unavailable();
    }

    private DraftPrOperation.Status publish(DraftPrConfirmation.Confirmed confirmed,
            DraftPrOperation.Status initial) {
        DraftPrAdmission.Request request = confirmed.request();
        DraftPrConfirmation.Base base = confirmed.base();
        DraftPrConfirmation.Reviewed reviewed = confirmed.reviewed();
        if (request == null || base == null || reviewed == null) {
            throw GitCiReadException.unavailable();
        }

        DraftPrGitObjects.Operation operation;
        try {
            operation = new DraftPrGitObjects.Operation(
                    initial.id(), initial.createdAt(), base.ref(), base.sha(),
                    base.treeSha(), reviewed.files());
        } catch (DraftPrGitObjects.PublishFailure failure) {
            throw translate(failure);
        }

        DraftPrOperation.Status current = createTree(initial, request, operation);
        current = createCommit(current, request, operation);
        current = createRef(current, request, operation);
        return createPullRequest(current, request, operation);
    }

    private DraftPrOperation.Status continuePublish(DraftPrRecoveryService.ResumeReady ready) {
        if (ready.operation() == null || ready.request() == null
                || ready.base() == null || ready.reviewed() == null) {
            throw GitCiReadException.unavailable();
        }
        DraftPrGitObjects.Operation operation;
        try {
            operation = new DraftPrGitObjects.Operation(
                    ready.operation().id(), ready.operation().createdAt(),
                    ready.base().ref(), ready.base().sha(), ready.base().treeSha(),
                    ready.reviewed().files());
        } catch (DraftPrGitObjects.PublishFailure failure) {
            throw translate(failure);
        }
        DraftPrOperation.Status current = ready.operation();
        if (current.stage() == DraftPrOperation.Stage.CLAIMED) {
            current = createTree(current, ready.request(), operation);
        }
        if (current.stage() == DraftPrOperation.Stage.TREE_READY) {
            current = createCommit(current, ready.request(), operation);
        }
        if (current.stage() == DraftPrOperation.Stage.COMMIT_READY) {
            current = createRef(current, ready.request(), operation);
        }
        if (current.stage() == DraftPrOperation.Stage.REF_READY) {
            return createPullRequest(current, ready.request(), operation);
        }
        throw DraftPrPreviewException.conflict();
    }

    private DraftPrOperation.Status createTree(DraftPrOperation.Status current,
            DraftPrAdmission.Request request, DraftPrGitObjects.Operation operation) {
        Fenced fenced = begin(current, DraftPrOperation.Stage.CLAIMED,
                DraftPrOperation.Stage.TREE_PENDING, request);
        try {
            DraftPrGitObjects.Tree tree = gitObjects.createTree(
                    fenced.admitted().scope(), fenced.admitted().credential(), operation, guard(fenced, request));
            if (tree == null) {
                throw DraftPrGitObjects.uncertain();
            }
            return finish(fenced, DraftPrOperation.Stage.TREE_READY,
                    tree.sha(), null, null, null);
        } catch (DraftPrGitObjects.PublishFailure failure) {
            stopAfterFailure(fenced.status(), failure,
                    failure.code() == DraftPrGitObjects.FailureCode.UNCERTAIN);
            throw translate(failure);
        }
    }

    private DraftPrOperation.Status createCommit(DraftPrOperation.Status current,
            DraftPrAdmission.Request request, DraftPrGitObjects.Operation operation) {
        DraftPrGitObjects.Tree tree;
        try {
            tree = new DraftPrGitObjects.Tree(current.expectedTreeSha());
        } catch (DraftPrGitObjects.PublishFailure failure) {
            throw translate(failure);
        }
        Fenced fenced = begin(current, DraftPrOperation.Stage.TREE_READY,
                DraftPrOperation.Stage.COMMIT_PENDING, request);
        try {
            DraftPrGitObjects.Commit commit = gitObjects.createCommit(
                    fenced.admitted().scope(), fenced.admitted().credential(), operation, tree, guard(fenced, request));
            if (commit == null) {
                throw DraftPrGitObjects.uncertain();
            }
            return finish(fenced, DraftPrOperation.Stage.COMMIT_READY,
                    null, commit.sha(), null, null);
        } catch (DraftPrGitObjects.PublishFailure failure) {
            stopAfterFailure(fenced.status(), failure,
                    failure.code() == DraftPrGitObjects.FailureCode.UNCERTAIN);
            throw translate(failure);
        }
    }

    private DraftPrOperation.Status createRef(DraftPrOperation.Status current,
            DraftPrAdmission.Request request, DraftPrGitObjects.Operation operation) {
        DraftPrGitObjects.Tree tree;
        DraftPrGitObjects.Commit commit;
        try {
            tree = new DraftPrGitObjects.Tree(current.expectedTreeSha());
            commit = new DraftPrGitObjects.Commit(
                    current.expectedCommitSha(), tree.sha());
        } catch (DraftPrGitObjects.PublishFailure failure) {
            throw translate(failure);
        }
        Fenced fenced = begin(current, DraftPrOperation.Stage.COMMIT_READY,
                DraftPrOperation.Stage.REF_PENDING, request);
        try {
            DraftPrGitObjects.Head head = gitObjects.createRef(
                    fenced.admitted().scope(), fenced.admitted().credential(),
                    operation, tree, commit, guard(fenced, request));
            if (head == null) {
                throw DraftPrGitObjects.uncertain();
            }
            return finish(fenced, DraftPrOperation.Stage.REF_READY,
                    null, null, null, null);
        } catch (DraftPrGitObjects.PublishFailure failure) {
            stopAfterFailure(fenced.status(), failure,
                    failure.code() == DraftPrGitObjects.FailureCode.UNCERTAIN);
            throw translate(failure);
        }
    }

    private DraftPrOperation.Status createPullRequest(DraftPrOperation.Status current,
            DraftPrAdmission.Request request, DraftPrGitObjects.Operation operation) {
        DraftPrGitObjects.Tree tree;
        DraftPrGitObjects.Commit commit;
        try {
            tree = new DraftPrGitObjects.Tree(current.expectedTreeSha());
            commit = new DraftPrGitObjects.Commit(
                    current.expectedCommitSha(), tree.sha());
        } catch (DraftPrGitObjects.PublishFailure failure) {
            throw translate(failure);
        }
        Fenced fenced = begin(current, DraftPrOperation.Stage.REF_READY,
                DraftPrOperation.Stage.PR_PENDING, request);
        try {
            DraftPrPublishClient.Link link = publisher.createDraftPullRequest(
                    fenced.admitted().scope(), fenced.admitted().credential(),
                    operation, commit, guard(fenced, request));
            if (link == null) {
                throw DraftPrGitObjects.uncertain();
            }
            DraftPrOperation.Status succeeded = finish(fenced, DraftPrOperation.Stage.SUCCEEDED,
                    null, null, link.number(), link.url());
            metric(succeeded, "succeeded");
            audit(succeeded, "succeeded");
            return succeeded;
        } catch (DraftPrGitObjects.PublishFailure failure) {
            stopAfterFailure(fenced.status(), failure,
                    failure.code() == DraftPrGitObjects.FailureCode.UNCERTAIN);
            throw translate(failure);
        }
    }

    private Fenced begin(DraftPrOperation.Status current,
            DraftPrOperation.Stage expected, DraftPrOperation.Stage pending,
            DraftPrAdmission.Request request) {
        if (current.stage() != expected) {
            throw DraftPrPreviewException.conflict();
        }
        DraftPrAdmission.Admitted admitted = admission.admit(request);
        DraftPrOperation.Status renewed = operations.renewLease(
                current.id(), current.leaseEpoch(), request, admitted);
        if (renewed == null) {
            throw DraftPrPreviewException.conflict();
        }
        DraftPrOperation.Status staged = operations.transition(
                current.id(), current.leaseEpoch(),
                new DraftPrOperation.Update(expected, pending, null, null, null),
                request, admitted);
        if (staged == null) {
            throw DraftPrPreviewException.conflict();
        }
        metric(staged, "pending");
        audit(staged, "pending");
        return new Fenced(staged, admitted);
    }

    private Runnable guard(Fenced fenced, DraftPrAdmission.Request request) {
        return () -> {
            DraftPrOperation.Status pending = fenced.status();
            try {
                operations.requireMutationAllowed(
                        pending.id(), pending.leaseEpoch(), pending.stage(), request, fenced.admitted());
            } catch (RuntimeException failure) {
                stopAfterFailure(pending, failure, false);
                throw failure;
            }
        };
    }

    private DraftPrOperation.Status finish(Fenced fenced,
            DraftPrOperation.Stage next, String treeSha, String commitSha,
            Long pullRequestNumber, String verifiedPrUrl) {
        DraftPrOperation.Status pending = fenced.status();
        DraftPrOperation.Status ready = operations.recordOutcome(pending,
                new DraftPrOperation.Update(pending.stage(), next, treeSha, commitSha, pullRequestNumber),
                verifiedPrUrl);
        metric(ready, "ready");
        audit(ready, "ready");
        return ready;
    }

    private void stopAfterFailure(DraftPrOperation.Status pending, RuntimeException failure, boolean ambiguous) {
        DraftPrOperation.Stage next = ambiguous ? DraftPrOperation.Stage.RECONCILIATION_REQUIRED
                : pending.stage().beforeMutation();
        try {
            DraftPrOperation.Status recorded = operations.recordOutcome(pending,
                    new DraftPrOperation.Update(pending.stage(), next, null, null, null), null);
            metric(recorded, ambiguous ? "reconciliation" : "failed");
            audit(recorded, ambiguous ? "reconciliation" : "released");
        } catch (RuntimeException persistenceFailure) {
            failure.addSuppressed(persistenceFailure);
            metric(pending, "failed");
        }
    }

    private RuntimeException translate(DraftPrGitObjects.PublishFailure failure) {
        DraftPrGitObjects.FailureCode code = failure.code();
        if (code == DraftPrGitObjects.FailureCode.DENIED) {
            return GitCiReadException.draftAccessDenied();
        }
        if (code == DraftPrGitObjects.FailureCode.RATE_LIMITED) {
            return DraftPrPreviewException.providerRateLimited(
                    retryAfterSeconds(failure.retryAt()));
        }
        if (code == DraftPrGitObjects.FailureCode.DRIFT) {
            return GitCiReadException.draftStale();
        }
        if (code == DraftPrGitObjects.FailureCode.CONFLICT) {
            return DraftPrPreviewException.conflict();
        }
        if (code == DraftPrGitObjects.FailureCode.REJECTED) {
            return DraftPrPreviewException.providerRejected();
        }
        if (code == DraftPrGitObjects.FailureCode.INVALID
                || code == DraftPrGitObjects.FailureCode.UNSAFE) {
            return DraftPrPreviewException.unusable();
        }
        return GitCiReadException.unavailable();
    }

    private long retryAfterSeconds(Instant retryAt) {
        if (retryAt == null) {
            return 60L;
        }
        long seconds = Duration.between(clock.instant(), retryAt).getSeconds();
        return Math.max(1L, Math.min(seconds, MAX_RETRY_SECONDS));
    }

    private static DraftPrOperation.Status requireStatus(DraftPrOperation.Status status) {
        if (status == null) {
            throw GitCiReadException.unavailable();
        }
        return status;
    }

    private View visibleView(DraftPrOperation.Status status) {
        return visibleView(status, false);
    }

    private View visibleView(DraftPrOperation.Status status, boolean baseDrift) {
        if (recovery != null) {
            recovery.requireVisible(status);
        }
        return view(status, baseDrift);
    }

    private View view(DraftPrOperation.Status status, boolean baseDrift) {
        boolean succeeded = status.stage() == DraftPrOperation.Stage.SUCCEEDED;
        return new View(status.id(), status.previewId(), status.stage(),
                status.prNumber(), succeeded ? status.prUrl() : null, succeeded,
                canStartNewPreview(status), resolutionRequired(status), baseDrift);
    }

    private boolean canStartNewPreview(DraftPrOperation.Status operation) {
        if (operation.stage() == DraftPrOperation.Stage.SUCCEEDED) {
            return true;
        }
        if (clock.instant().isBefore(operation.resumeUntil())) {
            return false;
        }
        return operation.stage() == DraftPrOperation.Stage.CLAIMED
                || operation.stage() == DraftPrOperation.Stage.TREE_READY
                || operation.stage() == DraftPrOperation.Stage.COMMIT_READY;
    }

    private static boolean resolutionRequired(DraftPrOperation.Status operation) {
        return operation.stage() == DraftPrOperation.Stage.RECONCILIATION_REQUIRED
                || operation.stage() == DraftPrOperation.Stage.REF_PENDING
                || operation.stage() == DraftPrOperation.Stage.REF_READY
                || operation.stage() == DraftPrOperation.Stage.PR_PENDING
                || operation.stage() == DraftPrOperation.Stage.PR_READY;
    }

    private void metric(DraftPrOperation.Status status, String outcome) {
        metrics.counter(METRIC,
                "stage", status.stage().name(),
                "outcome", outcome).increment();
    }

    private static void audit(DraftPrOperation.Status status, String event) {
        AUDIT.info("Draft PR operation event={} operationId={} stage={} pullRequest={}",
                event, status.id(), status.stage(), status.prNumber());
    }

    record Latest(UUID previewId, UUID operationId, DraftPrOperation.Stage stage,
                  Long pullRequestNumber, String pullRequestUrl, boolean succeeded,
                  String digest, Instant expiresAt, boolean canStartNewPreview,
                  boolean resolutionRequired, PriorOperation priorOperation) {
        Latest(UUID previewId, UUID operationId, DraftPrOperation.Stage stage,
                Long pullRequestNumber, String pullRequestUrl, boolean succeeded,
                String digest, Instant expiresAt) {
            this(previewId, operationId, stage, pullRequestNumber, pullRequestUrl,
                    succeeded, digest, expiresAt, false, false, null);
        }

        @Override
        public String toString() {
            return "Latest draft PR metadata";
        }
    }

    record PriorOperation(UUID operationId, UUID previewId, DraftPrOperation.Stage stage,
                          Long pullRequestNumber, String pullRequestUrl, boolean succeeded,
                          boolean resolutionRequired) {
        @Override
        public String toString() {
            return "Prior draft PR operation";
        }
    }

    record View(UUID operationId, UUID previewId, DraftPrOperation.Stage stage,
                Long pullRequestNumber, String pullRequestUrl, boolean succeeded,
                boolean canStartNewPreview, boolean resolutionRequired, boolean baseDrift) {
        View(UUID operationId, UUID previewId, DraftPrOperation.Stage stage,
                Long pullRequestNumber, String pullRequestUrl, boolean succeeded) {
            this(operationId, previewId, stage, pullRequestNumber, pullRequestUrl,
                    succeeded, false, false, false);
        }

        View(UUID operationId, UUID previewId, DraftPrOperation.Stage stage,
                Long pullRequestNumber, boolean succeeded) {
            this(operationId, previewId, stage, pullRequestNumber, null, succeeded);
        }

        @Override
        public String toString() {
            return "Draft PR operation status";
        }
    }

    private record Fenced(DraftPrOperation.Status status,
                          DraftPrAdmission.Admitted admitted) {
        @Override
        public String toString() {
            return "Fenced draft PR stage";
        }
    }
}
