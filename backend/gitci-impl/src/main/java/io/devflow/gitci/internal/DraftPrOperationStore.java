package io.devflow.gitci.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class DraftPrOperationStore {
    private static final long LEASE_SECONDS = 30L;
    static final String COLUMNS = """
            o.id,o.preview_id,o.workspace_id,o.repository_id,o.task_id,o.actor_id,
            o.binding_revision,o.base_sha,o.expected_tree_sha,o.expected_commit_sha,
            o.pr_number,o.stage,o.lease_epoch,o.lease_until,o.created_at,
            o.resume_until,o.terminal_at,o.base_ref,o.digest,o.pr_url,o.reconciliation_from
            """;

    private final JdbcTemplate jdbc;
    private final DraftPrAdmission admission;
    private final Clock clock;
    private final TransactionTemplate tx;

    DraftPrOperationStore(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            DraftPrAdmission admission, Clock clock) {
        this.jdbc = jdbc;
        this.admission = admission;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
    }

    DraftPrOperation.Status create(DraftPrAdmission.Scope scope, UUID previewId,
            String baseSha, Instant previewExpiresAt) {
        Instant created = microseconds(clock.instant());
        Instant resumeUntil = microseconds(previewExpiresAt);
        if (!resumeUntil.isAfter(created)) {
            throw GitCiReadException.draftStale();
        }
        Instant leaseUntil = created.plusSeconds(LEASE_SECONDS);
        if (leaseUntil.isAfter(resumeUntil)) {
            leaseUntil = resumeUntil;
        }
        UUID id = UUID.randomUUID();
        int createdRows = jdbc.update("""
                INSERT INTO github_draft_operations
                    (id,preview_id,workspace_id,repository_id,task_id,actor_id,binding_revision,
                     base_sha,stage,lease_epoch,lease_until,created_at,resume_until,base_ref,digest)
                SELECT ?,?,?,?,?,?,?,?,?,?,?,?,?,base_ref,digest
                FROM github_draft_previews WHERE id=? AND patch_envelope IS NOT NULL
                """,
                id, previewId, scope.workspaceId(), scope.repositoryId(), scope.taskId(),
                scope.actorId(), scope.bindingRevision(), baseSha,
                DraftPrOperation.Stage.CLAIMED.name(), 1L, Timestamp.from(leaseUntil),
                Timestamp.from(created), Timestamp.from(resumeUntil), previewId);
        if (createdRows != 1) {
            throw GitCiReadException.draftStale();
        }
        return findByPreview(previewId).orElseThrow(DraftPrPreviewException::conflict);
    }

    Optional<DraftPrOperation.Status> findByPreview(UUID previewId) {
        return jdbc.query("SELECT " + COLUMNS
                        + " FROM github_draft_operations o WHERE o.preview_id=?",
                (rs, index) -> map(rs), previewId).stream().findFirst();
    }

    Optional<DraftPrOperation.Status> latest(UUID actorId, UUID taskId, UUID workspaceId, UUID boardId) {
        return jdbc.query("SELECT " + COLUMNS + """
                 FROM github_draft_operations o
                 JOIN repositories r ON r.id=o.repository_id AND r.workspace_id=o.workspace_id
                 LEFT JOIN github_draft_previews p ON p.id=o.preview_id AND p.opt_in_revision=r.opt_in_revision
                 WHERE o.actor_id=? AND o.task_id=? AND o.workspace_id=? AND r.board_id=?
                   AND r.binding_revision=o.binding_revision AND r.provider='GITHUB'
                   AND r.connection_mode='APP' AND r.app_access='ACTIVE'
                 ORDER BY CASE
                     WHEN o.resume_until>? AND r.draft_enabled AND p.patch_envelope IS NOT NULL
                         AND (o.stage IN ('CLAIMED','TREE_READY','COMMIT_READY','REF_PENDING','REF_READY')
                             OR (o.stage='RECONCILIATION_REQUIRED' AND o.reconciliation_from='REF_PENDING')) THEN 0
                     WHEN o.stage IN ('PR_PENDING','PR_READY')
                         OR (o.stage='RECONCILIATION_REQUIRED' AND
                             (o.reconciliation_from IS NULL OR o.reconciliation_from='PR_PENDING')) THEN 1
                     WHEN o.stage='SUCCEEDED' THEN 2
                     ELSE 3 END,
                     o.created_at DESC,o.id DESC LIMIT 1
                 """, (rs, index) -> map(rs), actorId, taskId, workspaceId, boardId,
                Timestamp.from(clock.instant())).stream().findFirst();
    }

    Optional<DraftPrOperation.Status> status(UUID actorId, UUID taskId, UUID operationId) {
        if (actorId == null) {
            throw GitCiReadException.authenticationRequired();
        }
        if (taskId == null || operationId == null) {
            return Optional.empty();
        }
        return jdbc.query("SELECT " + COLUMNS
                        + " FROM github_draft_operations o WHERE o.id=? AND o.actor_id=? AND o.task_id=?",
                (rs, index) -> map(rs), operationId, actorId, taskId).stream().findFirst();
    }

    DraftPrOperation.Status transition(UUID operationId, long leaseEpoch,
            DraftPrOperation.Update update, DraftPrAdmission.Request request,
            DraftPrAdmission.Admitted admitted) {
        DraftPrOperation.Status result = tx.execute(status ->
                doTransition(operationId, leaseEpoch, update, request, admitted));
        if (result == null) {
            throw new IllegalStateException("Draft operation transition unavailable");
        }
        return result;
    }

    DraftPrOperation.Status renewLease(UUID operationId, long leaseEpoch,
            DraftPrAdmission.Request request, DraftPrAdmission.Admitted admitted) {
        DraftPrOperation.Status result = tx.execute(status ->
                doRenew(operationId, leaseEpoch, request, admitted));
        if (result == null) {
            throw new IllegalStateException("Draft operation lease unavailable");
        }
        return result;
    }

    /**
     * Call outside a transaction after preparatory GitHub reads and immediately before dispatch.
     * Rechecks local admission, exact preview, pending stage and absolute deadlines, then durably
     * records the dispatch decision by advancing the operation lease epoch. All locks are released
     * before the caller sends the provider request; a later revocation cannot discard its outcome.
     */
    void requireMutationAllowed(UUID operationId, long leaseEpoch, DraftPrOperation.Stage pendingStage,
            DraftPrAdmission.Request request, DraftPrAdmission.Admitted admitted) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.hasResource(jdbc.getDataSource())) {
            throw new IllegalStateException("Draft PR mutation guard requires a caller outside a transaction");
        }
        if (pendingStage != DraftPrOperation.Stage.TREE_PENDING
                && pendingStage != DraftPrOperation.Stage.COMMIT_PENDING
                && pendingStage != DraftPrOperation.Stage.REF_PENDING
                && pendingStage != DraftPrOperation.Stage.PR_PENDING) {
            throw DraftPrPreviewException.conflict();
        }
        tx.executeWithoutResult(status -> {
            DraftPrAdmission.Scope scope = validScope(request, admitted);
            admission.requireCurrent(request, admitted);
            DraftPrOperation.Status current = lock(operationId, scope);
            requirePreviewScope(current, scope);
            Instant now = microseconds(clock.instant());
            requireLiveLease(current, leaseEpoch, now);
            if (current.stage() != pendingStage) throw DraftPrPreviewException.conflict();
            int recorded = jdbc.update("""
                    UPDATE github_draft_operations
                    SET lease_epoch=lease_epoch+1
                    WHERE id=? AND preview_id=? AND actor_id=? AND task_id=? AND workspace_id=?
                      AND repository_id=? AND binding_revision=? AND stage=? AND lease_epoch=?
                      AND lease_until IS NOT NULL AND lease_until>? AND resume_until>? AND terminal_at IS NULL
                    """, current.id(), current.previewId(), scope.actorId(), scope.taskId(),
                    scope.workspaceId(), scope.repositoryId(), scope.bindingRevision(),
                    pendingStage.name(), leaseEpoch, Timestamp.from(now), Timestamp.from(now));
            if (recorded != 1) {
                throw DraftPrPreviewException.conflict();
            }
        });
    }

    /**
     * Records the result of an already-dispatched mutation, or releases a known no-effect stage.
     * The immutable operation scope and fence own this write even if admission has since expired.
     */
    DraftPrOperation.Status recordOutcome(DraftPrOperation.Status pending, DraftPrOperation.Update update,
            String verifiedPrUrl) {
        DraftPrOperation.Stage preceding = pending.stage().beforeMutation();
        DraftPrOperation.Stage next = update.nextStage();
        boolean ambiguous = next == DraftPrOperation.Stage.RECONCILIATION_REQUIRED;
        boolean completed = next == DraftPrOperation.Stage.SUCCEEDED;
        boolean released = next == preceding || ambiguous || completed;
        if (pending.stage() != update.expectedStage()
                || !(next == preceding || allowed(pending.stage(), next)
                    || (completed && pending.stage() == DraftPrOperation.Stage.PR_PENDING))
                || completed != (verifiedPrUrl != null)) {
            throw DraftPrPreviewException.conflict();
        }
        String tree = mergeSha(pending.expectedTreeSha(), update.expectedTreeSha());
        String commit = mergeSha(pending.expectedCommitSha(), update.expectedCommitSha());
        Long prNumber = mergePr(pending.prNumber(), update.prNumber());
        requireProgress(next, tree, commit, prNumber);
        return tx.execute(transaction -> {
            int changed = jdbc.update("""
                    UPDATE github_draft_operations
                    SET stage=?,expected_tree_sha=?,expected_commit_sha=?,pr_number=?,pr_url=?,
                        lease_until=?,terminal_at=?,reconciliation_from=?
                    WHERE id=? AND preview_id=? AND actor_id=? AND task_id=? AND workspace_id=?
                      AND repository_id=? AND binding_revision=? AND stage=? AND lease_epoch IN (?,?)
                      AND lease_until IS NOT NULL AND terminal_at IS NULL
                    """, next.name(), tree, commit, prNumber, verifiedPrUrl,
                    released ? null : timestamp(pending.leaseUntil()),
                    completed ? timestamp(terminalTime(pending)) : null,
                    ambiguous ? pending.stage().name() : null,
                    pending.id(), pending.previewId(), pending.actorId(), pending.taskId(),
                    pending.workspaceId(), pending.repositoryId(), pending.bindingRevision(),
                    pending.stage().name(), pending.leaseEpoch(), pending.leaseEpoch() + 1);
            if (changed != 1) {
                throw DraftPrPreviewException.conflict();
            }
            return findByPreview(pending.previewId()).orElseThrow(DraftPrPreviewException::conflict);
        });
    }

    private Instant terminalTime(DraftPrOperation.Status operation) {
        Instant now = microseconds(clock.instant());
        return now.isBefore(operation.resumeUntil()) ? now : operation.resumeUntil();
    }

    private DraftPrOperation.Status doTransition(UUID operationId, long leaseEpoch,
            DraftPrOperation.Update update, DraftPrAdmission.Request request,
            DraftPrAdmission.Admitted admitted) {
        if (operationId == null || update == null || request == null || admitted == null) {
            throw GitCiReadException.validationFailed("A current draft operation admission is required.");
        }
        DraftPrAdmission.Scope scope = validScope(request, admitted);
        admission.requireCurrent(request, admitted);
        DraftPrOperation.Status current = lock(operationId, scope);
        requirePreviewScope(current, scope);
        Instant now = microseconds(clock.instant());
        requireLiveLease(current, leaseEpoch, now);
        if (update.expectedStage() == null || update.nextStage() == null) {
            throw invalidMetadata();
        }
        if (!current.stage().equals(update.expectedStage())
                || !allowed(current.stage(), update.nextStage())) {
            throw DraftPrPreviewException.conflict();
        }

        String tree = mergeSha(current.expectedTreeSha(), update.expectedTreeSha());
        String commit = mergeSha(current.expectedCommitSha(), update.expectedCommitSha());
        Long prNumber = mergePr(current.prNumber(), update.prNumber());
        requireProgress(update.nextStage(), tree, commit, prNumber);

        Instant leaseUntil = current.leaseUntil();
        Instant terminalAt = current.terminalAt();
        if (update.nextStage() == DraftPrOperation.Stage.SUCCEEDED) {
            leaseUntil = null;
            terminalAt = now;
        } else if (update.nextStage() == DraftPrOperation.Stage.RECONCILIATION_REQUIRED) {
            leaseUntil = null;
        }

        int changed = jdbc.update("""
                UPDATE github_draft_operations
                SET stage=?,expected_tree_sha=?,expected_commit_sha=?,pr_number=?,
                    lease_until=?,terminal_at=?
                WHERE id=? AND stage=? AND lease_epoch=?
                  AND lease_until IS NOT NULL AND lease_until>? AND resume_until>?
                """,
                update.nextStage().name(), tree, commit, prNumber, timestamp(leaseUntil),
                timestamp(terminalAt), operationId, update.expectedStage().name(), leaseEpoch,
                Timestamp.from(now), Timestamp.from(now));
        if (changed != 1) {
            throw DraftPrPreviewException.conflict();
        }
        return findByPreview(current.previewId()).orElseThrow(DraftPrPreviewException::conflict);
    }

    private DraftPrOperation.Status doRenew(UUID operationId, long leaseEpoch,
            DraftPrAdmission.Request request, DraftPrAdmission.Admitted admitted) {
        if (operationId == null || request == null || admitted == null) {
            throw GitCiReadException.validationFailed("A current draft operation admission is required.");
        }
        DraftPrAdmission.Scope scope = validScope(request, admitted);
        admission.requireCurrent(request, admitted);
        DraftPrOperation.Status current = lock(operationId, scope);
        requirePreviewScope(current, scope);
        Instant now = microseconds(clock.instant());
        requireLiveLease(current, leaseEpoch, now);
        if (current.stage() == DraftPrOperation.Stage.SUCCEEDED
                || current.stage() == DraftPrOperation.Stage.RECONCILIATION_REQUIRED) {
            throw DraftPrPreviewException.conflict();
        }
        Instant leaseUntil = now.plusSeconds(LEASE_SECONDS);
        if (leaseUntil.isAfter(current.resumeUntil())) {
            leaseUntil = current.resumeUntil();
        }
        int changed = jdbc.update("""
                UPDATE github_draft_operations SET lease_until=?
                WHERE id=? AND stage=? AND lease_epoch=?
                  AND lease_until IS NOT NULL AND lease_until>? AND resume_until>?
                """, Timestamp.from(leaseUntil), operationId, current.stage().name(), leaseEpoch,
                Timestamp.from(now), Timestamp.from(now));
        if (changed != 1) {
            throw DraftPrPreviewException.conflict();
        }
        return findByPreview(current.previewId()).orElseThrow(DraftPrPreviewException::conflict);
    }

    private DraftPrOperation.Status lock(UUID operationId, DraftPrAdmission.Scope scope) {
        return jdbc.query("SELECT " + COLUMNS
                        + """
                         FROM github_draft_operations o
                        WHERE o.id=? AND o.actor_id=? AND o.task_id=? AND o.workspace_id=?
                          AND o.repository_id=? AND o.binding_revision=?
                        FOR UPDATE
                        """,
                (rs, index) -> map(rs), operationId, scope.actorId(), scope.taskId(),
                scope.workspaceId(), scope.repositoryId(), scope.bindingRevision())
                .stream().findFirst().orElseThrow(DraftPrPreviewException::conflict);
    }

    private void requirePreviewScope(DraftPrOperation.Status operation, DraftPrAdmission.Scope scope) {
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM github_draft_previews
                WHERE id=? AND flow_id=? AND repository_id=? AND task_id=? AND pipeline_id=?
                  AND run_attempt=? AND binding_revision=? AND opt_in_revision=?
                  AND grant_expires_at=? AND expires_at=? AND patch_envelope IS NOT NULL
                """, Long.class, operation.previewId(), scope.grantId(), scope.repositoryId(),
                scope.taskId(), scope.pipelineId(), scope.runAttempt(), scope.bindingRevision(),
                scope.optInRevision(), Timestamp.from(microseconds(scope.grantExpiresAt())),
                Timestamp.from(operation.resumeUntil()));
        if (count == null || count != 1L) {
            throw GitCiReadException.draftStale();
        }
    }

    private static DraftPrAdmission.Scope validScope(DraftPrAdmission.Request request,
            DraftPrAdmission.Admitted admitted) {
        DraftPrAdmission.Scope scope = admitted == null ? null : admitted.scope();
        if (scope == null || request == null || !Objects.equals(request.actorId(), scope.actorId())
                || !Objects.equals(request.taskId(), scope.taskId())
                || !Objects.equals(request.pipelineId(), scope.pipelineId())
                || scope.workspaceId() == null || scope.repositoryId() == null
                || scope.grantId() == null || scope.grantExpiresAt() == null) {
            throw GitCiReadException.draftStale();
        }
        return scope;
    }

    private static void requireLiveLease(DraftPrOperation.Status operation,
            long leaseEpoch, Instant now) {
        if (operation.leaseEpoch() != leaseEpoch || operation.leaseUntil() == null
                || !now.isBefore(operation.leaseUntil())) {
            throw DraftPrPreviewException.conflict();
        }
        if (!now.isBefore(operation.resumeUntil())) {
            throw GitCiReadException.draftStale();
        }
    }

    private static boolean allowed(DraftPrOperation.Stage current, DraftPrOperation.Stage next) {
        if (next == DraftPrOperation.Stage.RECONCILIATION_REQUIRED) {
            return current != DraftPrOperation.Stage.SUCCEEDED
                    && current != DraftPrOperation.Stage.RECONCILIATION_REQUIRED;
        }
        return (current == DraftPrOperation.Stage.CLAIMED
                    && next == DraftPrOperation.Stage.TREE_PENDING)
                || (current == DraftPrOperation.Stage.TREE_PENDING
                    && next == DraftPrOperation.Stage.TREE_READY)
                || (current == DraftPrOperation.Stage.TREE_READY
                    && next == DraftPrOperation.Stage.COMMIT_PENDING)
                || (current == DraftPrOperation.Stage.COMMIT_PENDING
                    && next == DraftPrOperation.Stage.COMMIT_READY)
                || (current == DraftPrOperation.Stage.COMMIT_READY
                    && next == DraftPrOperation.Stage.REF_PENDING)
                || (current == DraftPrOperation.Stage.REF_PENDING
                    && next == DraftPrOperation.Stage.REF_READY)
                || (current == DraftPrOperation.Stage.REF_READY
                    && next == DraftPrOperation.Stage.PR_PENDING)
                || (current == DraftPrOperation.Stage.PR_PENDING
                    && next == DraftPrOperation.Stage.PR_READY)
                || (current == DraftPrOperation.Stage.PR_READY
                    && next == DraftPrOperation.Stage.SUCCEEDED);
    }

    private static void requireProgress(DraftPrOperation.Stage next, String tree,
            String commit, Long prNumber) {
        boolean valid;
        if (next == DraftPrOperation.Stage.RECONCILIATION_REQUIRED) {
            valid = true;
        } else if (next == DraftPrOperation.Stage.TREE_READY
                || next == DraftPrOperation.Stage.COMMIT_PENDING) {
            valid = tree != null;
        } else if (next == DraftPrOperation.Stage.COMMIT_READY
                || next == DraftPrOperation.Stage.REF_PENDING
                || next == DraftPrOperation.Stage.REF_READY
                || next == DraftPrOperation.Stage.PR_PENDING) {
            valid = tree != null && commit != null;
        } else if (next == DraftPrOperation.Stage.PR_READY) {
            valid = tree != null && commit != null && prNumber != null;
        } else if (next == DraftPrOperation.Stage.SUCCEEDED) {
            valid = tree != null && commit != null && prNumber != null;
        } else {
            valid = true;
        }
        if (!valid) {
            throw invalidMetadata();
        }
    }

    private static String mergeSha(String current, String candidate) {
        if (candidate == null) {
            return current;
        }
        if (!candidate.matches("[0-9a-f]{40}")) {
            throw invalidMetadata();
        }
        if (current != null && !current.equals(candidate)) {
            throw DraftPrPreviewException.conflict();
        }
        return candidate;
    }

    private static Long mergePr(Long current, Long candidate) {
        if (candidate == null) {
            return current;
        }
        if (candidate <= 0) {
            throw invalidMetadata();
        }
        if (current != null && !current.equals(candidate)) {
            throw DraftPrPreviewException.conflict();
        }
        return candidate;
    }

    private static GitCiReadException invalidMetadata() {
        return GitCiReadException.validationFailed("Draft operation progress metadata is invalid.");
    }

    static DraftPrOperation.Status map(ResultSet rs) throws SQLException {
        long prValue = rs.getLong("pr_number");
        Long prNumber = rs.wasNull() ? null : prValue;
        return new DraftPrOperation.Status(
                rs.getObject("id", UUID.class),
                rs.getObject("preview_id", UUID.class),
                rs.getObject("workspace_id", UUID.class),
                rs.getObject("repository_id", UUID.class),
                rs.getObject("task_id", UUID.class),
                rs.getObject("actor_id", UUID.class),
                rs.getLong("binding_revision"),
                rs.getString("base_sha"),
                rs.getString("expected_tree_sha"),
                rs.getString("expected_commit_sha"),
                prNumber,
                DraftPrOperation.Stage.valueOf(rs.getString("stage")),
                rs.getLong("lease_epoch"),
                instant(rs, "lease_until"),
                instant(rs, "created_at"),
                instant(rs, "resume_until"),
                instant(rs, "terminal_at"), rs.getString("base_ref"), rs.getString("digest"),
                rs.getString("pr_url"), stageOrNull(rs.getString("reconciliation_from")));
    }

    private static DraftPrOperation.Stage stageOrNull(String value) {
        return value == null ? null : DraftPrOperation.Stage.valueOf(value);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static Timestamp timestamp(Instant value) {
        return value == null ? null : Timestamp.from(microseconds(value));
    }

    private static Instant microseconds(Instant value) {
        return value.truncatedTo(ChronoUnit.MICROS);
    }
}
