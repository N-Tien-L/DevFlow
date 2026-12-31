package io.devflow.gitci.internal;

import static io.devflow.gitci.internal.GitHubAppOAuthConfig.hash;

import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Resolves and rechecks the scope needed before generating a Draft PR preview. */
@Service
class DraftPrAdmission {
    private final JdbcTemplate jdbc;
    private final AuthApi auth;
    private final BoardApi boards;
    private final GitCiService gitCi;
    private final DraftPrSettingsService settings;
    private final GitHubAppOAuthConfig oauth;
    private final GitHubAppCatalog catalog;
    private final WorkspaceWriteFence fence;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final GitCiReadRateLimiter actorQuota = new GitCiReadRateLimiter(10, 60);
    private final GitCiReadRateLimiter workspaceQuota = new GitCiReadRateLimiter(60, 60);

    DraftPrAdmission(JdbcTemplate jdbc, AuthApi auth, BoardApi boards, GitCiService gitCi,
            DraftPrSettingsService settings, GitHubAppOAuthConfig oauth, GitHubAppCatalog catalog,
            WorkspaceWriteFence fence, PlatformTransactionManager transactions, Clock clock, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.auth = auth;
        this.boards = boards;
        this.gitCi = gitCi;
        this.settings = settings;
        this.oauth = oauth;
        this.catalog = catalog;
        this.fence = fence;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
        this.metrics = metrics;
    }

    record Request(UUID actorId, UUID taskId, UUID pipelineId, String browser, String grantHandle) {
        @Override public String toString() { return "Draft PR admission request"; }
    }

    record Scope(UUID actorId, UUID workspaceId, UUID boardId, UUID taskId, UUID pipelineId,
                 String providerRunId, int runAttempt, String failedCommitSha,
                 UUID repositoryId, long remoteId, long installationId, String repositoryName,
                 long bindingRevision, long optInRevision, UUID grantId, Instant grantExpiresAt) {}

    static final class Admitted {
        private final Snapshot snapshot;

        private Admitted(Snapshot snapshot) {
            this.snapshot = snapshot;
        }

        Scope scope() { return snapshot.scope(); }

        /** Git & CI provider use only. Keep this value out of API responses, logs and AI inputs. */
        String credential() { return snapshot.grant().token(); }
    }

    private record Grant(UUID id, Instant expiresAt, String token) {
        @Override public String toString() { return "Scoped GitHub grant"; }
    }

    private record Snapshot(Scope scope, Grant grant) {}

    Admitted admit(Request request) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.hasResource(jdbc.getDataSource())) {
            throw new IllegalStateException("Draft PR permission verification requires a caller outside a transaction");
        }
        if (request.actorId() == null) throw GitCiReadException.authenticationRequired();
        if (request.taskId() == null || request.pipelineId() == null) {
            throw GitCiReadException.validationFailed("A task and an exact failed attempt are required.");
        }
        Timer.Sample timing = Timer.start(metrics);
        String outcome = "denied";
        try {
            actorQuota.check(request.actorId());
            Snapshot before = tx.execute(status -> snapshot(request, true));
            Scope scope = before.scope();
            catalog.verifyDraftWrite(before.grant().token(), scope.installationId(), scope.remoteId(),
                    scope.repositoryName());
            var admitted = new Admitted(before);
            requireCurrent(request, admitted);
            outcome = "admitted";
            return admitted;
        } catch (GitHubAppOAuthService.Failure provider) {
            throw GitCiReadException.draftProvider(provider);
        } finally {
            timing.stop(metrics.timer("gitci.draft_pr.admission", "outcome", outcome));
        }
    }

    /**
     * Recheck local scope after provider I/O or within the caller's short preview-persistence transaction.
     * Within a write transaction call this before locking a preview or operation. Admission
     * takes the actor/session and workspace fences, then the repository binding and draft grant,
     * in the same parent-before-child order used by lifecycle and account erasure.
     */
    void requireCurrent(Request request, Admitted admitted) {
        tx.executeWithoutResult(status -> {
            if (!admitted.snapshot.equals(snapshot(request, false))) throw GitCiReadException.draftStale();
        });
    }

    private Snapshot snapshot(Request request, boolean chargeWorkspace) {
        if (!settings.enabled()) throw GitCiReadException.draftDisabled();
        UUID actor = request.actorId();
        UUID family = auth.currentActiveBrowserFamily(actor).orElseThrow(GitCiReadException::draftAccessDenied);
        UUID workspace = boards.findTaskWorkspaceId(request.taskId())
                .orElseThrow(GitCiReadException::taskNotFound);
        try {
            fence.require(workspace);
        } catch (WorkspaceWriteDeniedException denied) {
            throw GitCiReadException.taskNotFound();
        }
        if (!auth.lockWorkspaceMembership(actor, workspace)) throw GitCiReadException.taskNotFound();
        TaskContext task = boards.findTaskContextForUpdate(request.taskId())
                .filter(TaskContext::active)
                .filter(context -> workspace.equals(context.workspaceId()))
                .orElseThrow(GitCiReadException::taskNotFound);
        if (chargeWorkspace) workspaceQuota.check(workspace);

        var attempt = gitCi.findDraftAttempt(workspace, request.taskId(), request.pipelineId())
                .orElseThrow(GitCiReadException::draftIneligible);
        var binding = settings.lockBinding(workspace, attempt.repositoryId());
        if (!binding.active() || !binding.optedIn() || binding.optInRevision() <= 0
                || binding.bindingRevision() <= 0 || binding.installationId() == null || binding.installationId() <= 0) {
            throw GitCiReadException.draftDisabled();
        }
        if (task.boardId() == null || !task.boardId().equals(binding.boardId()) || attempt.runAttempt() <= 0) {
            throw GitCiReadException.draftIneligible();
        }
        long remoteId = positiveId(binding.remoteId());
        positiveId(attempt.providerRunId());
        Grant grant = lockGrant(request, workspace, attempt.repositoryId(), family);
        var scope = new Scope(actor, workspace, task.boardId(), request.taskId(), request.pipelineId(),
                attempt.providerRunId(), attempt.runAttempt(), attempt.commitSha(), attempt.repositoryId(), remoteId,
                binding.installationId(), binding.name(), binding.bindingRevision(), binding.optInRevision(),
                grant.id(), grant.expiresAt());
        return new Snapshot(scope, grant);
    }

    private Grant lockGrant(Request request, UUID workspace, UUID repository, UUID family) {
        if (!opaque(request.browser()) || !opaque(request.grantHandle())) throw GitCiReadException.draftGrantRequired();
        String browserHash = hash(request.browser());
        return jdbc.query("""
                SELECT id,expires_at,token_envelope FROM github_app_flows
                WHERE intent='DRAFT' AND consumed_at IS NOT NULL AND token_envelope IS NOT NULL
                    AND workspace_id=? AND actor_id=? AND task_id=? AND repository_id=?
                    AND browser_hash=? AND continuation_hash=?
                FOR UPDATE
                """, (rs, index) -> {
            UUID id = rs.getObject("id", UUID.class);
            Instant expires = rs.getTimestamp("expires_at").toInstant();
            if (!clock.instant().isBefore(expires)) throw GitCiReadException.draftGrantRequired();
            String credential;
            try {
                credential = oauth.open(grantContext(id, workspace, request.actorId(), request.taskId(),
                        repository, browserHash), rs.getBytes("token_envelope"));
            } catch (IllegalStateException invalidEnvelope) {
                throw GitCiReadException.draftGrantRequired();
            }
            String[] parts = credential.split(":", 2);
            if (parts.length != 2 || !family.toString().equals(parts[0]) || !parts[1].matches("[a-zA-Z0-9._~-]{8,4096}")) {
                throw GitCiReadException.draftGrantRequired();
            }
            return new Grant(id, expires, parts[1]);
        }, workspace, request.actorId(), request.taskId(), repository, browserHash, hash(request.grantHandle()))
                .stream().findFirst().orElseThrow(GitCiReadException::draftGrantRequired);
    }

    /** The Draft OAuth issuer seals familyId:providerToken in this scope. */
    static String grantContext(UUID flow, UUID workspace, UUID actor, UUID task, UUID repository, String browserHash) {
        return "grant:" + flow + ":" + workspace + ":" + actor + ":DRAFT:" + browserHash + ":" + repository + ":" + task;
    }

    private static boolean opaque(String value) {
        return value != null && value.matches("[a-zA-Z0-9_-]{43}");
    }

    private static long positiveId(String value) {
        if (value != null && value.matches("[1-9][0-9]{0,18}")) {
            try {
                return Long.parseLong(value);
            } catch (NumberFormatException invalid) {
                throw GitCiReadException.draftIneligible();
            }
        }
        throw GitCiReadException.draftIneligible();
    }
}
