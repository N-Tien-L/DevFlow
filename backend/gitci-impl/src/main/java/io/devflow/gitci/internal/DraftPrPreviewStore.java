package io.devflow.gitci.internal;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class DraftPrPreviewStore {
    private static final int MAX_ENVELOPE_BYTES = 4_194_304;
    private static final int MAX_DIFFERENTIAL_BYTES = 100_000;
    private static final long PREVIEW_TTL_SECONDS = 900L;

    private final JdbcTemplate jdbc;
    private final DraftPrAdmission admission;
    private final GitHubAppOAuthConfig oauth;
    private final Clock clock;
    private final TransactionTemplate tx;

    DraftPrPreviewStore(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            DraftPrAdmission admission, GitHubAppOAuthConfig oauth, Clock clock) {
        this.jdbc = jdbc;
        this.admission = admission;
        this.oauth = oauth;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
    }

    Stored save(DraftPrAdmission.Request request, DraftPrAdmission.Admitted admitted,
            DraftPrPatch.Result patch, DraftPrBaseClient.Base base) {
        DraftPrAdmission.Scope scope = admitted.scope();
        UUID previewId = UUID.randomUUID();
        Instant createdAt = microseconds(clock.instant());
        Instant grantExpiresAt = microseconds(scope.grantExpiresAt());
        Instant ttlExpiresAt = createdAt.plusSeconds(PREVIEW_TTL_SECONDS);
        Instant expiresAt = grantExpiresAt.isBefore(ttlExpiresAt) ? grantExpiresAt : ttlExpiresAt;
        if (!expiresAt.isAfter(createdAt)) {
            throw GitCiReadException.draftGrantRequired();
        }

        byte[] diffBytes = patch.diff().getBytes(StandardCharsets.UTF_8);
        if (patch.files().size() < 1 || patch.files().size() > 10
                || diffBytes.length < 1 || diffBytes.length > MAX_DIFFERENTIAL_BYTES) {
            throw DraftPrPreviewException.unusable();
        }
        String context = context(scope, previewId, base.branch(), base.baseSha(), base.baseTreeSha(),
                expiresAt, patch.digest());
        byte[] envelope = oauth.seal(context, DraftPrPreviewPayload.encode(patch.diff(), patch.files()));
        if (envelope == null || envelope.length < 1 || envelope.length > MAX_ENVELOPE_BYTES) {
            throw DraftPrPreviewException.unavailable();
        }

        tx.executeWithoutResult(status -> {
            admission.requireCurrent(request, admitted);
            jdbc.update("""
                    INSERT INTO github_draft_previews
                        (id,flow_id,repository_id,task_id,grant_expires_at,pipeline_id,run_attempt,
                         binding_revision,opt_in_revision,base_ref,base_sha,base_tree_sha,digest,
                         file_count,diff_bytes,patch_envelope,created_at,expires_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """,
                    previewId, scope.grantId(), scope.repositoryId(), scope.taskId(),
                    Timestamp.from(grantExpiresAt), scope.pipelineId(), scope.runAttempt(),
                    scope.bindingRevision(), scope.optInRevision(), base.branch(), base.baseSha(),
                    base.baseTreeSha(), patch.digest(), patch.files().size(), diffBytes.length,
                    envelope, Timestamp.from(createdAt), Timestamp.from(expiresAt));
        });
        return new Stored(previewId, expiresAt);
    }

    void cancel(UUID actorId, UUID taskId, UUID previewId) {
        tx.executeWithoutResult(status -> {
            List<UUID> rows = jdbc.query(
                    """
                    SELECT p.id FROM github_draft_previews p
                    WHERE p.id=? AND p.task_id=? AND p.patch_envelope IS NOT NULL
                      AND EXISTS (SELECT 1 FROM github_app_flows f WHERE f.id=p.flow_id AND f.actor_id=?)
                    FOR UPDATE
                    """,
                    (rs, index) -> rs.getObject("id", UUID.class),
                    previewId, taskId, actorId);
            if (rows.isEmpty()) {
                throw DraftPrPreviewException.previewNotFound();
            }
            Long operations = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM github_draft_operations WHERE preview_id=?",
                    Long.class, previewId);
            if (operations != null && operations > 0) {
                throw DraftPrPreviewException.conflict();
            }
            jdbc.update("UPDATE github_draft_previews SET patch_envelope=NULL WHERE id=?", previewId);
        });
    }

    static String context(DraftPrAdmission.Scope scope, UUID previewId, String branch,
            String baseSha, String baseTreeSha, Instant expiresAt, String digest) {
        return "preview:" + previewId + ":" + scope.actorId() + ":" + scope.workspaceId()
                + ":" + scope.boardId() + ":" + scope.taskId() + ":" + scope.pipelineId()
                + ":" + scope.providerRunId() + ":" + scope.runAttempt() + ":" + scope.repositoryId()
                + ":" + scope.remoteId() + ":" + scope.installationId() + ":" + scope.repositoryName()
                + ":" + scope.bindingRevision() + ":" + scope.optInRevision() + ":" + scope.grantId()
                + ":" + microseconds(scope.grantExpiresAt()) + ":" + branch + ":" + baseSha + ":" + baseTreeSha
                + ":" + microseconds(expiresAt) + ":" + digest;
    }

    private static Instant microseconds(Instant value) {
        return value.truncatedTo(ChronoUnit.MICROS);
    }

    record Stored(UUID id, Instant expiresAt) {
        @Override
        public String toString() {
            return "Stored draft preview";
        }
    }
}
