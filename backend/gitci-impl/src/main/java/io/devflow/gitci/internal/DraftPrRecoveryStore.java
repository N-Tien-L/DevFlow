package io.devflow.gitci.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class DraftPrRecoveryStore {
    private static final long LEASE_SECONDS = 30L;
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");
    private final JdbcTemplate jdbc;
    private final DraftPrAdmission admission;
    private final Clock clock;
    private final TransactionTemplate tx;

    DraftPrRecoveryStore(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            DraftPrAdmission admission, Clock clock) {
        this.jdbc = jdbc;
        this.admission = admission;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
    }

    record Observation(long leaseEpoch, DraftPrOperation.Stage stage,
                       String expectedTreeSha, String expectedCommitSha, Long prNumber) {
        static Observation of(DraftPrOperation.Status status) {
            if (status == null) {
                throw GitCiReadException.validationFailed(
                        "A current draft operation observation is required.");
            }
            return new Observation(status.leaseEpoch(), status.stage(),
                    status.expectedTreeSha(), status.expectedCommitSha(), status.prNumber());
        }

        @Override
        public String toString() {
            return "Draft PR operation observation";
        }
    }

    record VerifiedPullRequest(long number, String treeSha, String commitSha, String url) {
        VerifiedPullRequest(long number, String treeSha, String commitSha) {
            this(number, treeSha, commitSha, null);
        }

        @Override
        public String toString() {
            return "Verified existing draft pull request";
        }
    }

    record PreviewSnapshot(UUID id, String baseRef, String baseSha, String baseTreeSha,
                           String digest, Instant expiresAt) {
        @Override
        public String toString() {
            return "Draft preview snapshot";
        }
    }

    record ResumeGrant(DraftPrOperation.Status operation, DraftPrAdmission.Scope scope,
                       PreviewSnapshot preview) {
        @Override
        public String toString() {
            return "Draft PR resume grant";
        }
    }

    ResumeGrant resume(UUID operationId, Observation observation,
            DraftPrAdmission.Request request, DraftPrAdmission.Admitted admitted) {
        return resume(operationId, observation, new DraftPrReconciliation.Progress(
                observation.stage(), observation.expectedTreeSha(), observation.expectedCommitSha()), request, admitted);
    }

    ResumeGrant resume(UUID operationId, Observation observation, DraftPrReconciliation.Progress progress,
            DraftPrAdmission.Request request, DraftPrAdmission.Admitted admitted) {
        if (operationId == null || observation == null || observation.stage() == null) {
            throw GitCiReadException.validationFailed(
                    "A current draft operation and observation are required.");
        }
        ResumeGrant result = tx.execute(status ->
                doResume(operationId, observation, progress, request, admitted));
        if (result == null) {
            throw new IllegalStateException("Draft operation resume unavailable");
        }
        return result;
    }

    DraftPrOperation.Status completeVerifiedPullRequest(UUID operationId,
            Observation observation, VerifiedPullRequest verified,
            DraftPrAdmission.Request request, DraftPrAdmission.Admitted admitted) {
        if (operationId == null || observation == null || observation.stage() == null
                || verified == null || verified.number() <= 0
                || !validSha(verified.treeSha()) || !validSha(verified.commitSha())) {
            throw GitCiReadException.validationFailed(
                    "A verified existing pull request is required.");
        }
        DraftPrOperation.Status result = tx.execute(status -> {
            DraftPrAdmission.Scope scope = validScope(request, admitted);
            admission.requireCurrent(request, admitted);
            return doComplete(find(operationId, scope, true), observation, verified);
        });
        if (result == null) {
            throw new IllegalStateException("Draft operation completion unavailable");
        }
        return result;
    }

    DraftPrOperation.Status completeExistingPullRequest(UUID operationId,
            Observation observation, VerifiedPullRequest verified,
            DraftPrAdmission.Request request, DraftPrAdmission.Admitted admitted) {
        return completeVerifiedPullRequest(operationId, observation, verified, request, admitted);
    }

    private ResumeGrant doResume(UUID operationId, Observation observation,
            DraftPrReconciliation.Progress progress, DraftPrAdmission.Request request, DraftPrAdmission.Admitted admitted) {
        DraftPrAdmission.Scope scope = validScope(request, admitted);
        admission.requireCurrent(request, admitted);
        // Resolve the immutable operation scope without a row lock, then lock the parent preview first.
        PreviewSnapshot preview = lockLivePreview(find(operationId, scope, false), scope);
        DraftPrOperation.Status current = find(operationId, scope, true);

        Instant now = microseconds(clock.instant());
        if (!now.isBefore(current.resumeUntil())
                || !now.isBefore(preview.expiresAt())) {
            throw GitCiReadException.draftStale();
        }
        if (!matches(current, observation)) {
            throw DraftPrPreviewException.conflict();
        }
        if (!progress.provesRestart(current)) {
            throw DraftPrPreviewException.conflict();
        }
        if (current.leaseUntil() != null && now.isBefore(current.leaseUntil())) {
            throw DraftPrPreviewException.conflict();
        }
        if (current.leaseEpoch() == Long.MAX_VALUE) {
            throw DraftPrPreviewException.conflict();
        }

        Instant leaseUntil = now.plusSeconds(LEASE_SECONDS);
        if (leaseUntil.isAfter(current.resumeUntil())) {
            leaseUntil = current.resumeUntil();
        }
        int changed = jdbc.update("""
                UPDATE github_draft_operations
                SET lease_epoch=lease_epoch+1,lease_until=?,stage=?,reconciliation_from=NULL
                WHERE id=? AND lease_epoch=? AND stage=?
                  AND expected_tree_sha IS NOT DISTINCT FROM ?
                  AND expected_commit_sha IS NOT DISTINCT FROM ?
                  AND pr_number IS NOT DISTINCT FROM ?
                  AND (lease_until IS NULL OR lease_until<=?)
                  AND resume_until>?
                """, timestamp(leaseUntil), progress.stage().name(), operationId, current.leaseEpoch(),
                current.stage().name(), current.expectedTreeSha(),
                current.expectedCommitSha(), current.prNumber(),
                Timestamp.from(now), Timestamp.from(now));
        if (changed != 1) {
            throw DraftPrPreviewException.conflict();
        }
        return new ResumeGrant(find(operationId, scope, false), scope, preview);
    }

    DraftPrOperation.Status advanceObservedProgress(
            DraftPrOperation.Status observed, DraftPrReconciliation.Progress progress) {
        return tx.execute(transaction -> {
            DraftPrOperation.Status current = findObserved(observed, true);
            if (!matches(current, Observation.of(observed)) || !progress.provesRestart(current)) {
                throw DraftPrPreviewException.conflict();
            }
            Instant now = microseconds(clock.instant());
            if (current.leaseUntil() != null && now.isBefore(current.leaseUntil())) {
                return current;
            }
            int changed = jdbc.update("""
                    UPDATE github_draft_operations
                    SET stage=?,lease_epoch=lease_epoch+1,lease_until=NULL,reconciliation_from=NULL
                    WHERE id=? AND stage=? AND lease_epoch=? AND lease_epoch<?
                    """, progress.stage().name(), current.id(), current.stage().name(),
                    current.leaseEpoch(), Long.MAX_VALUE);
            if (changed != 1) {
                throw DraftPrPreviewException.conflict();
            }
            return findObserved(observed, false);
        });
    }

    DraftPrOperation.Status completeObserved(DraftPrOperation.Status observed, VerifiedPullRequest verified) {
        return tx.execute(transaction -> doComplete(findObserved(observed, true), Observation.of(observed), verified));
    }

    private DraftPrOperation.Status doComplete(DraftPrOperation.Status current,
            Observation observation, VerifiedPullRequest verified) {
        if (current.stage() != DraftPrOperation.Stage.SUCCEEDED && !matches(current, observation)) {
            throw DraftPrPreviewException.conflict();
        }
        if (!Objects.equals(current.expectedTreeSha(), verified.treeSha())
                || !Objects.equals(current.expectedCommitSha(), verified.commitSha())) {
            throw DraftPrPreviewException.conflict();
        }
        Long pullRequest = Long.valueOf(verified.number());
        if (current.prNumber() != null && !current.prNumber().equals(pullRequest)) {
            throw DraftPrPreviewException.conflict();
        }
        if (current.stage() == DraftPrOperation.Stage.SUCCEEDED) {
            if (current.prNumber() == null || !current.prNumber().equals(pullRequest)) {
                throw DraftPrPreviewException.conflict();
            }
            return current;
        }
        if (current.stage() != DraftPrOperation.Stage.PR_PENDING
                && current.stage() != DraftPrOperation.Stage.PR_READY
                && !(current.stage() == DraftPrOperation.Stage.RECONCILIATION_REQUIRED
                    && (current.reconciliationFrom() == null
                        || current.reconciliationFrom() == DraftPrOperation.Stage.PR_PENDING))) {
            throw DraftPrPreviewException.conflict();
        }

        Instant now = microseconds(clock.instant());
        // A read can resolve an expired operation without extending its original retention horizon.
        Instant terminalAt = now.isBefore(current.resumeUntil()) ? now : current.resumeUntil();
        int changed = jdbc.update("""
                UPDATE github_draft_operations
                SET stage=?,pr_number=?,pr_url=?,lease_until=NULL,terminal_at=?,reconciliation_from=NULL
                WHERE id=? AND lease_epoch=? AND stage=?
                  AND expected_tree_sha IS NOT DISTINCT FROM ?
                  AND expected_commit_sha IS NOT DISTINCT FROM ?
                  AND pr_number IS NOT DISTINCT FROM ?
                  AND terminal_at IS NOT DISTINCT FROM ?
                """, DraftPrOperation.Stage.SUCCEEDED.name(), pullRequest, verified.url(),
                timestamp(terminalAt), current.id(), current.leaseEpoch(),
                current.stage().name(), current.expectedTreeSha(),
                current.expectedCommitSha(), current.prNumber(),
                timestamp(current.terminalAt()));
        if (changed != 1) {
            throw DraftPrPreviewException.conflict();
        }
        return findObserved(current, false);
    }

    private DraftPrOperation.Status findObserved(DraftPrOperation.Status observed, boolean lock) {
        return findScoped(observed.id(), observed.actorId(), observed.taskId(), observed.workspaceId(),
                observed.repositoryId(), observed.bindingRevision(), lock);
    }

    private PreviewSnapshot lockLivePreview(DraftPrOperation.Status operation,
            DraftPrAdmission.Scope scope) {
        PreviewSnapshot preview = jdbc.query("""
                SELECT p.id,p.base_ref,p.base_sha,p.base_tree_sha,p.digest,p.expires_at
                FROM github_draft_previews p
                WHERE p.id=? AND p.flow_id=? AND p.repository_id=? AND p.task_id=?
                  AND p.pipeline_id=? AND p.run_attempt=? AND p.binding_revision=?
                  AND p.opt_in_revision=? AND p.grant_expires_at=? AND p.expires_at=?
                FOR UPDATE
                """, (rs, index) -> new PreviewSnapshot(
                        rs.getObject("id", UUID.class),
                        rs.getString("base_ref"),
                        rs.getString("base_sha"),
                        rs.getString("base_tree_sha"),
                        rs.getString("digest"),
                        rs.getTimestamp("expires_at").toInstant()),
                operation.previewId(), scope.grantId(), scope.repositoryId(),
                scope.taskId(), scope.pipelineId(), scope.runAttempt(),
                scope.bindingRevision(), scope.optInRevision(),
                Timestamp.from(microseconds(scope.grantExpiresAt())),
                Timestamp.from(microseconds(operation.resumeUntil())))
                .stream().findFirst().orElseThrow(GitCiReadException::draftStale);
        if (!operation.baseSha().equals(preview.baseSha())) {
            throw DraftPrPreviewException.conflict();
        }
        return preview;
    }

    private DraftPrOperation.Status find(UUID operationId, DraftPrAdmission.Scope scope, boolean lock) {
        return findScoped(operationId, scope.actorId(), scope.taskId(), scope.workspaceId(),
                scope.repositoryId(), scope.bindingRevision(), lock);
    }

    private DraftPrOperation.Status findScoped(UUID operationId, UUID actorId, UUID taskId, UUID workspaceId,
            UUID repositoryId, long bindingRevision, boolean lock) {
        return jdbc.query("SELECT " + DraftPrOperationStore.COLUMNS
                        + """
                         FROM github_draft_operations o
                        WHERE o.id=? AND o.actor_id=? AND o.task_id=? AND o.workspace_id=?
                          AND o.repository_id=? AND o.binding_revision=?
                        """ + (lock ? " FOR UPDATE" : ""),
                (rs, index) -> DraftPrOperationStore.map(rs), operationId, actorId, taskId,
                workspaceId, repositoryId, bindingRevision)
                .stream().findFirst().orElseThrow(DraftPrPreviewException::conflict);
    }

    private static DraftPrAdmission.Scope validScope(DraftPrAdmission.Request request,
            DraftPrAdmission.Admitted admitted) {
        if (request == null || admitted == null || admitted.scope() == null) {
            throw GitCiReadException.draftStale();
        }
        DraftPrAdmission.Scope scope = admitted.scope();
        if (!Objects.equals(request.actorId(), scope.actorId())
                || !Objects.equals(request.taskId(), scope.taskId())
                || !Objects.equals(request.pipelineId(), scope.pipelineId())
                || scope.workspaceId() == null || scope.repositoryId() == null
                || scope.grantId() == null || scope.grantExpiresAt() == null) {
            throw GitCiReadException.draftStale();
        }
        return scope;
    }

    private static boolean matches(DraftPrOperation.Status current, Observation observation) {
        return current.leaseEpoch() == observation.leaseEpoch()
                && current.stage() == observation.stage()
                && Objects.equals(current.expectedTreeSha(), observation.expectedTreeSha())
                && Objects.equals(current.expectedCommitSha(), observation.expectedCommitSha())
                && Objects.equals(current.prNumber(), observation.prNumber());
    }

    private static boolean validSha(String value) {
        return value != null && SHA.matcher(value).matches();
    }

    private static Timestamp timestamp(Instant value) {
        return value == null ? null : Timestamp.from(microseconds(value));
    }

    private static Instant microseconds(Instant value) {
        return value.truncatedTo(ChronoUnit.MICROS);
    }
}
