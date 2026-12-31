package io.devflow.gitci.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.time.Duration;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;

@Service
class DraftPrRecoveryService {
    private static final Logger AUDIT =
            LoggerFactory.getLogger("gitci.audit.draft_pr_recovery");
    private static final String METRIC = "gitci.draft_pr.recovery";

    private final DraftPrAdmission admission;
    private final DraftPrRecoveryClient client;
    private final DraftPrRecoveryStore store;
    private final JdbcTemplate jdbc;
    private final GitHubAppOAuthConfig oauth;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final AuthApi auth;
    private final BoardApi boards;
    private final GitHubReadBindings readBindings;
    private final TransactionTemplate readAccessTx;

    DraftPrRecoveryService(DraftPrAdmission admission, DraftPrRecoveryClient client,
            DraftPrRecoveryStore store, JdbcTemplate jdbc, GitHubAppOAuthConfig oauth,
            Clock clock, MeterRegistry metrics) {
        this(admission, client, store, jdbc, oauth, clock, metrics, null, null, null, null);
    }

    @Autowired
    DraftPrRecoveryService(DraftPrAdmission admission, DraftPrRecoveryClient client,
            DraftPrRecoveryStore store, JdbcTemplate jdbc, GitHubAppOAuthConfig oauth,
            Clock clock, MeterRegistry metrics, AuthApi auth, BoardApi boards,
            GitHubReadBindings readBindings, PlatformTransactionManager transactions) {
        this.admission = admission;
        this.client = client;
        this.store = store;
        this.jdbc = jdbc;
        this.oauth = oauth;
        this.clock = clock;
        this.metrics = metrics;
        this.auth = auth;
        this.boards = boards;
        this.readBindings = readBindings;
        this.readAccessTx = transactions == null ? null : new TransactionTemplate(transactions);
    }

    Observed observe(DraftPrOperation.Status operation, String browser, String grantHandle) {
        try {
            Observed observed = observeInternal(operation, browser, grantHandle);
            metric("status", observed.pullRequestUrl() == null ? "progress" : "verified");
            return observed;
        } catch (RuntimeException failure) {
            metric("status", "failed");
            throw failure;
        }
    }

    ResumeOutcome resume(DraftPrOperation.Status operation, String digest,
            String browser, String grantHandle) {
        try {
            ResumeOutcome outcome = resumeInternal(operation, digest, browser, grantHandle);
            metric("resume", outcome instanceof ResumeCompleted ? "verified" : "resumed");
            return outcome;
        } catch (RuntimeException failure) {
            metric("resume", "failed");
            throw failure;
        }
    }

    TaskContext requireTaskAccess(UUID actorId, UUID taskId) {
        return readAccessTx.execute(transaction -> {
            if (auth.currentActiveBrowserFamily(actorId).isEmpty()) {
                throw GitCiReadException.draftAccessDenied();
            }
            return boards.findTaskContext(taskId)
                    .filter(TaskContext::active)
                    .filter(task -> task.boardId() != null && auth.isWorkspaceMember(actorId, task.workspaceId()))
                    .orElseThrow(GitCiReadException::taskNotFound);
        });
    }

    void requireVisible(DraftPrOperation.Status operation) {
        if (readAccessTx != null) {
            visibleBinding(operation);
        }
    }

    private ReadBinding visibleBinding(DraftPrOperation.Status operation) {
        TaskContext task = requireTaskAccess(operation.actorId(), operation.taskId());
        if (!task.workspaceId().equals(operation.workspaceId())) {
            throw DraftPrPreviewException.previewNotFound();
        }
        return jdbc.query("""
                SELECT name,remote_repo_id,repository_url FROM repositories
                WHERE workspace_id=? AND id=? AND board_id=? AND binding_revision=?
                  AND provider='GITHUB' AND connection_mode='APP' AND app_access='ACTIVE'
                """, (rs, index) -> new ReadBinding(
                        rs.getString("name"), rs.getString("remote_repo_id"), rs.getString("repository_url")),
                task.workspaceId(), operation.repositoryId(), task.boardId(), operation.bindingRevision())
                .stream().findFirst().orElseThrow(DraftPrPreviewException::previewNotFound);
    }

    DraftPrPublishService.Latest latestPreview(UUID actorId, UUID taskId, TaskContext task) {
        return jdbc.query("""
                SELECT p.id,p.expires_at FROM github_draft_previews p
                JOIN github_app_flows f ON f.id=p.flow_id
                JOIN repositories r ON r.id=p.repository_id AND r.workspace_id=f.workspace_id
                WHERE f.actor_id=? AND p.task_id=? AND r.workspace_id=? AND r.board_id=?
                  AND p.binding_revision=r.binding_revision AND p.opt_in_revision=r.opt_in_revision
                  AND r.provider='GITHUB' AND r.connection_mode='APP' AND r.app_access='ACTIVE' AND r.draft_enabled
                  AND p.expires_at>? AND p.patch_envelope IS NOT NULL
                  AND NOT EXISTS (SELECT 1 FROM github_draft_operations o WHERE o.preview_id=p.id)
                ORDER BY p.created_at DESC,p.id DESC LIMIT 1
                """, (rs, index) -> new DraftPrPublishService.Latest(
                        rs.getObject("id", UUID.class), null, null, null, null, false,
                        null, rs.getTimestamp("expires_at").toInstant()),
                actorId, taskId, task.workspaceId(), task.boardId(), Timestamp.from(clock.instant()))
                .stream().findFirst().orElse(null);
    }

    private Observed observePreviouslyDispatchedPull(DraftPrOperation.Status operation) {
        ReadBinding scoped = visibleBinding(operation);
        try {
            var connection = readBindings.resolve(operation.workspaceId(), operation.repositoryId(),
                    scoped.remoteId(), scoped.url(), operation.bindingRevision());
            var key = readBindings.appKey(connection, GitHubAppInstallationTokens.Scope.PULL_REQUESTS);
            long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
            Runnable guard = () -> readBindings.requireCurrent(connection);
            String credential = readBindings.tokens().token(key, (path, jwt, body) -> {
                try {
                    return readBindings.exchange().exchange(path, jwt, body, Duration.ofSeconds(2));
                } catch (IOException failure) {
                    throw new GitHubAppTransport.ProviderFailure(GitHubAppTransport.Failure.TRANSIENT);
                }
            }, () -> deadline - System.nanoTime(), guard);
            DraftPrReconciliation.Observation result = client.observePullRequest(
                    key.binding().repositoryId(), scoped.name(), credential, operation);
            if (result instanceof DraftPrReconciliation.VerifiedPullRequest verified) {
                Completion completed = complete(operation, verified);
                requireVisible(completed.operation());
                return new Observed(completed.operation(), completed.operation().prUrl(),
                        verified.baseDrift());
            }
            requireVisible(operation);
            throw translate((DraftPrReconciliation.Conflict) result);
        } catch (GitHubAppTransport.ProviderFailure failure) {
            throw DraftPrRecoveryClient.readFailure(failure);
        }
    }

    private static boolean awaitingPullOutcome(DraftPrOperation.Status operation) {
        return operation.stage() == DraftPrOperation.Stage.PR_PENDING
                || operation.stage() == DraftPrOperation.Stage.PR_READY
                || (operation.stage() == DraftPrOperation.Stage.RECONCILIATION_REQUIRED
                    && (operation.reconciliationFrom() == null
                        || operation.reconciliationFrom() == DraftPrOperation.Stage.PR_PENDING));
    }

    private record ReadBinding(String name, String remoteId, String url) {}

    private Observed observeInternal(DraftPrOperation.Status operation,
            String browser, String grantHandle) {
        if (readAccessTx != null) {
            requireVisible(operation);
            Instant now = clock.instant();
            if (operation.stage() == DraftPrOperation.Stage.SUCCEEDED) {
                return new Observed(operation, operation.prUrl(), false);
            }
            if (operation.leaseUntil() != null && now.isBefore(operation.leaseUntil())) {
                return new Observed(operation, null);
            }
            if (operation.baseRef() != null && awaitingPullOutcome(operation)) {
                return observePreviouslyDispatchedPull(operation);
            }
            if (!now.isBefore(operation.resumeUntil()) || browser == null || grantHandle == null) {
                return new Observed(operation, null, false);
            }
        }
        Authorized authorized = authorize(operation, null, browser, grantHandle);
        DraftPrReconciliation.Observation result = client.reconcile(
                authorized.scope(), authorized.admitted().credential(), operation,
                authorized.preview().baseRef());
        if (result instanceof DraftPrReconciliation.VerifiedPullRequest pullRequest) {
            Completion completed = complete(operation, pullRequest);
            requireVisible(completed.operation());
            return new Observed(completed.operation(), completed.operation().prUrl(),
                    pullRequest.baseDrift());
        }
        if (result instanceof DraftPrReconciliation.Progress progress) {
            if (!progress.provesRestart(operation)) {
                throw DraftPrPreviewException.conflict();
            }
            DraftPrOperation.Status advanced = progress.stage() == operation.stage()
                    ? operation : store.advanceObservedProgress(operation, progress);
            requireVisible(advanced);
            return new Observed(advanced, null, false);
        }
        DraftPrReconciliation.Conflict conflict =
                (DraftPrReconciliation.Conflict) result;
        throw translate(conflict);
    }

    private ResumeOutcome resumeInternal(DraftPrOperation.Status operation, String digest,
            String browser, String grantHandle) {
        if (readAccessTx != null && operation.baseRef() != null && awaitingPullOutcome(operation)) {
            requireVisible(operation);
            if (!digest.equals(operation.digest()) || (operation.leaseUntil() != null
                    && clock.instant().isBefore(operation.leaseUntil()))) {
                throw DraftPrPreviewException.conflict();
            }
            Observed observation = observePreviouslyDispatchedPull(operation);
            return new ResumeCompleted(observation.operation(), observation.pullRequestUrl(),
                    observation.baseDrift());
        }
        Authorized authorized = authorize(operation, digest, browser, grantHandle);
        DraftPrReconciliation.Observation result = client.reconcile(
                authorized.scope(), authorized.admitted().credential(), operation,
                authorized.preview().baseRef());
        if (result instanceof DraftPrReconciliation.VerifiedPullRequest pullRequest) {
            Completion completed = complete(operation, pullRequest);
            requireVisible(completed.operation());
            return new ResumeCompleted(completed.operation(), completed.operation().prUrl(),
                    pullRequest.baseDrift());
        }
        if (result instanceof DraftPrReconciliation.Conflict conflict) {
            throw translate(conflict);
        }

        DraftPrReconciliation.Progress progress = (DraftPrReconciliation.Progress) result;
        if (!progress.provesRestart(operation)) {
            throw DraftPrPreviewException.conflict();
        }

        DraftPrConfirmation.Reviewed reviewed = verifyReviewedBytes(
                authorized.scope(), authorized.preview(), digest);
        DraftPrRecoveryStore.ResumeGrant grant = store.resume(
                operation.id(), DraftPrRecoveryStore.Observation.of(operation), progress,
                authorized.request(), authorized.admitted());
        if (!authorized.scope().equals(grant.scope())) {
            throw DraftPrPreviewException.conflict();
        }

        Preview preview = authorized.preview();
        DraftPrRecoveryStore.PreviewSnapshot snapshot = grant.preview();
        if (!preview.baseRef().equals(snapshot.baseRef())
                || !preview.baseSha().equals(snapshot.baseSha())
                || !preview.baseTreeSha().equals(snapshot.baseTreeSha())
                || !preview.digest().equals(snapshot.digest())
                || !preview.expiresAt().equals(snapshot.expiresAt())) {
            throw DraftPrPreviewException.conflict();
        }
        DraftPrConfirmation.Base base = new DraftPrConfirmation.Base(
                preview.baseRef(), preview.baseSha(), preview.baseTreeSha());
        audit("resumed", grant.operation());
        return new ResumeReady(grant.operation(), authorized.request(), base, reviewed);
    }

    private Authorized authorize(DraftPrOperation.Status operation, String digest,
            String browser, String grantHandle) {
        if (operation == null || operation.actorId() == null
                || operation.taskId() == null || operation.previewId() == null) {
            throw GitCiReadException.validationFailed(
                    "A current draft operation is required.");
        }
        Lookup lookup = lookup(operation.actorId(), operation.taskId(), operation.previewId());
        if (!clock.instant().isBefore(lookup.expiresAt())) {
            throw GitCiReadException.draftStale();
        }
        DraftPrAdmission.Request request = new DraftPrAdmission.Request(
                operation.actorId(), operation.taskId(), lookup.pipelineId(),
                browser, grantHandle);
        DraftPrAdmission.Admitted admitted = admission.admit(request);
        DraftPrAdmission.Scope scope = admitted == null ? null : admitted.scope();
        if (scope == null
                || !operation.actorId().equals(scope.actorId())
                || !operation.taskId().equals(scope.taskId())
                || !lookup.pipelineId().equals(scope.pipelineId())) {
            throw GitCiReadException.draftStale();
        }
        if (!operation.workspaceId().equals(scope.workspaceId())
                || !operation.repositoryId().equals(scope.repositoryId())
                || operation.bindingRevision() != scope.bindingRevision()) {
            throw DraftPrPreviewException.conflict();
        }

        Preview preview = loadScoped(scope, operation.previewId());
        if (!clock.instant().isBefore(preview.expiresAt())) {
            throw GitCiReadException.draftStale();
        }
        if (!operation.baseSha().equals(preview.baseSha())) {
            throw GitCiReadException.draftStale();
        }
        if (digest != null && !preview.digest().equals(digest)) {
            throw GitCiReadException.draftStale();
        }
        return new Authorized(request, admitted, scope, preview);
    }

    private Completion complete(DraftPrOperation.Status operation,
            DraftPrReconciliation.VerifiedPullRequest pullRequest) {
        String treeSha = operation.expectedTreeSha();
        String commitSha = operation.expectedCommitSha();
        if (treeSha == null || commitSha == null) {
            throw DraftPrPreviewException.conflict();
        }
        DraftPrOperation.Status completed = store.completeObserved(operation,
                new DraftPrRecoveryStore.VerifiedPullRequest(
                        pullRequest.number(), treeSha, commitSha, pullRequest.url()));
        audit("verified_pull_request", completed);
        return new Completion(completed, pullRequest.baseDrift());
    }

    private DraftPrConfirmation.Reviewed verifyReviewedBytes(
            DraftPrAdmission.Scope scope, Preview preview, String digest) {
        if (!preview.digest().equals(digest)) {
            throw GitCiReadException.draftStale();
        }
        try {
            String context = DraftPrPreviewStore.context(
                    scope, preview.id(), preview.baseRef(), preview.baseSha(),
                    preview.baseTreeSha(), preview.expiresAt(), preview.digest());
            String plaintext = oauth.open(context, preview.envelope());
            DraftPrPreviewPayload.Decoded decoded =
                    DraftPrPreviewPayload.decode(plaintext);
            List<String> parsedPaths = DraftPrPatch.parse(decoded.diff()).paths();
            TreeSet<String> payloadPaths = new TreeSet<>(decoded.files().keySet());
            if (!parsedPaths.equals(List.copyOf(payloadPaths))) {
                throw new IllegalStateException("Draft preview paths do not match");
            }
            return new DraftPrConfirmation.Reviewed(decoded.diff(), decoded.files());
        } catch (IllegalStateException | IllegalArgumentException invalid) {
            throw GitCiReadException.draftStale();
        }
    }

    private Lookup lookup(UUID actorId, UUID taskId, UUID previewId) {
        List<Lookup> rows = jdbc.query("""
                SELECT p.pipeline_id,p.expires_at,f.actor_id
                FROM github_draft_previews p
                JOIN github_app_flows f
                  ON f.id=p.flow_id AND f.expires_at=p.grant_expires_at
                 AND f.repository_id=p.repository_id AND f.task_id=p.task_id
                WHERE p.id=? AND p.task_id=?
                """, (rs, index) -> new Lookup(
                        rs.getObject("pipeline_id", UUID.class),
                        rs.getTimestamp("expires_at").toInstant(),
                        rs.getObject("actor_id", UUID.class)),
                previewId, taskId);
        if (rows.isEmpty() || !actorId.equals(rows.get(0).actorId())) {
            throw DraftPrPreviewException.previewNotFound();
        }
        return rows.get(0);
    }

    private Preview loadScoped(DraftPrAdmission.Scope scope, UUID previewId) {
        List<Preview> rows = jdbc.query("""
                SELECT id,base_ref,base_sha,base_tree_sha,digest,patch_envelope,expires_at
                FROM github_draft_previews
                WHERE id=? AND task_id=? AND flow_id=? AND repository_id=? AND pipeline_id=?
                  AND run_attempt=? AND binding_revision=? AND opt_in_revision=? AND grant_expires_at=?
                  AND patch_envelope IS NOT NULL
                """, (rs, index) -> new Preview(
                        rs.getObject("id", UUID.class),
                        rs.getString("base_ref"),
                        rs.getString("base_sha"),
                        rs.getString("base_tree_sha"),
                        rs.getString("digest"),
                        rs.getBytes("patch_envelope"),
                        rs.getTimestamp("expires_at").toInstant()),
                previewId, scope.taskId(), scope.grantId(), scope.repositoryId(),
                scope.pipelineId(), scope.runAttempt(), scope.bindingRevision(),
                scope.optInRevision(), Timestamp.from(microseconds(scope.grantExpiresAt())));
        if (rows.isEmpty()) {
            throw GitCiReadException.draftStale();
        }
        return rows.get(0);
    }

    private static RuntimeException translate(DraftPrReconciliation.Conflict conflict) {
        DraftPrReconciliation.Conflict.Reason reason = conflict.reason();
        AUDIT.info("Draft PR recovery conflict reason={}", reason.name());
        if (reason == DraftPrReconciliation.Conflict.Reason.BASE_DRIFT
                || reason == DraftPrReconciliation.Conflict.Reason.REPOSITORY_DRIFT) {
            return GitCiReadException.draftStale();
        }
        return DraftPrPreviewException.conflict();
    }

    private void metric(String action, String outcome) {
        metrics.counter(METRIC, "action", action, "outcome", outcome).increment();
    }

    private static void audit(String event, DraftPrOperation.Status operation) {
        AUDIT.info("Draft PR recovery event={} operationId={} stage={}",
                event, operation.id(), operation.stage());
    }

    private static Instant microseconds(Instant value) {
        return value.truncatedTo(ChronoUnit.MICROS);
    }

    record Completion(DraftPrOperation.Status operation, boolean baseDrift) {
    }

    record Observed(DraftPrOperation.Status operation, String pullRequestUrl, boolean baseDrift) {
        Observed(DraftPrOperation.Status operation, String pullRequestUrl) {
            this(operation, pullRequestUrl, false);
        }

        @Override
        public String toString() {
            return "Observed draft PR recovery state";
        }
    }

    sealed interface ResumeOutcome permits ResumeCompleted, ResumeReady {
    }

    record ResumeCompleted(DraftPrOperation.Status operation, String pullRequestUrl,
                           boolean baseDrift) implements ResumeOutcome {
        ResumeCompleted(DraftPrOperation.Status operation, String pullRequestUrl) {
            this(operation, pullRequestUrl, false);
        }

        @Override
        public String toString() {
            return "Completed draft PR recovery";
        }
    }

    record ResumeReady(DraftPrOperation.Status operation, DraftPrAdmission.Request request,
                       DraftPrConfirmation.Base base, DraftPrConfirmation.Reviewed reviewed)
            implements ResumeOutcome {
        @Override
        public String toString() {
            return "Ready draft PR recovery";
        }
    }

    private record Lookup(UUID pipelineId, Instant expiresAt, UUID actorId) {
    }

    private record Preview(UUID id, String baseRef, String baseSha, String baseTreeSha,
                           String digest, byte[] envelope, Instant expiresAt) {
        @Override
        public String toString() {
            return "Scoped draft preview";
        }
    }

    private record Authorized(DraftPrAdmission.Request request,
                              DraftPrAdmission.Admitted admitted,
                              DraftPrAdmission.Scope scope, Preview preview) {
        @Override
        public String toString() {
            return "Authorized draft recovery";
        }
    }
}
