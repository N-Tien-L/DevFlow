package io.devflow.gitci.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class DraftPrConfirmationService {
    private final JdbcTemplate jdbc;
    private final DraftPrAdmission admission;
    private final DraftPrOperationStore operations;
    private final GitHubAppOAuthConfig oauth;
    private final Clock clock;
    private final TransactionTemplate tx;

    DraftPrConfirmationService(JdbcTemplate jdbc, PlatformTransactionManager transactions,
            DraftPrAdmission admission, DraftPrOperationStore operations,
            GitHubAppOAuthConfig oauth, Clock clock) {
        this.jdbc = jdbc;
        this.admission = admission;
        this.operations = operations;
        this.oauth = oauth;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
    }

    DraftPrConfirmation.Result confirm(UUID actorId, UUID taskId, UUID previewId,
            String digest, String browser, String grantHandle) {
        if (actorId == null) {
            throw GitCiReadException.authenticationRequired();
        }
        if (taskId == null || previewId == null || digest == null
                || !digest.matches("[0-9a-f]{64}")) {
            throw GitCiReadException.validationFailed("A task, preview and exact digest are required.");
        }

        Lookup lookup = lookup(actorId, taskId, previewId);
        if (lookup.cancelled() || !clock.instant().isBefore(lookup.expiresAt())) {
            throw GitCiReadException.draftStale();
        }

        DraftPrAdmission.Request request = new DraftPrAdmission.Request(
                actorId, taskId, lookup.pipelineId(), browser, grantHandle);
        DraftPrAdmission.Admitted admitted = admission.admit(request);
        if (admitted == null || admitted.scope() == null
                || !actorId.equals(admitted.scope().actorId())
                || !taskId.equals(admitted.scope().taskId())
                || !lookup.pipelineId().equals(admitted.scope().pipelineId())) {
            throw GitCiReadException.draftStale();
        }

        DraftPrConfirmation.Result result = tx.execute(status ->
                confirmLocked(previewId, digest, request, admitted));
        if (result == null) {
            throw new IllegalStateException("Draft confirmation unavailable");
        }
        return result;
    }

    private DraftPrConfirmation.Result confirmLocked(UUID previewId, String digest,
            DraftPrAdmission.Request request, DraftPrAdmission.Admitted admitted) {
        admission.requireCurrent(request, admitted);
        DraftPrAdmission.Scope scope = admitted.scope();
        Preview preview = lockPreview(previewId, scope);
        Instant now = clock.instant();
        if (!now.isBefore(preview.expiresAt())) {
            throw GitCiReadException.draftStale();
        }
        if (!preview.digest().equals(digest)) {
            throw GitCiReadException.draftStale();
        }

        DraftPrPreviewPayload.Decoded decoded;
        try {
            String context = DraftPrPreviewStore.context(scope, previewId, preview.baseRef(),
                    preview.baseSha(), preview.baseTreeSha(), preview.expiresAt(), preview.digest());
            String plaintext = oauth.open(context, preview.envelope());
            decoded = DraftPrPreviewPayload.decode(plaintext);
            List<String> parsedPaths = DraftPrPatch.parse(decoded.diff()).paths();
            TreeSet<String> payloadPaths = new TreeSet<>(decoded.files().keySet());
            if (!parsedPaths.equals(List.copyOf(payloadPaths))) {
                throw new IllegalStateException("Draft preview paths do not match");
            }
        } catch (IllegalStateException | IllegalArgumentException invalid) {
            throw GitCiReadException.draftStale();
        }

        DraftPrOperation.Status existing = operations.findByPreview(previewId).orElse(null);
        if (existing != null) {
            if (!scope.actorId().equals(existing.actorId())
                    || !scope.taskId().equals(existing.taskId())) {
                throw GitCiReadException.draftStale();
            }
            return new DraftPrConfirmation.Duplicate(existing);
        }

        DraftPrOperation.Status operation = operations.create(
                scope, previewId, preview.baseSha(), preview.expiresAt());
        DraftPrConfirmation.Base base = new DraftPrConfirmation.Base(
                preview.baseRef(), preview.baseSha(), preview.baseTreeSha());
        DraftPrConfirmation.Reviewed reviewed = new DraftPrConfirmation.Reviewed(
                decoded.diff(), decoded.files());
        return new DraftPrConfirmation.Confirmed(request, admitted, operation, base, reviewed);
    }

    private Lookup lookup(UUID actorId, UUID taskId, UUID previewId) {
        List<Lookup> rows = jdbc.query("""
                SELECT p.pipeline_id,p.expires_at,f.actor_id,p.patch_envelope IS NULL AS cancelled
                FROM github_draft_previews p
                JOIN github_app_flows f
                  ON f.id=p.flow_id AND f.expires_at=p.grant_expires_at
                 AND f.repository_id=p.repository_id AND f.task_id=p.task_id
                WHERE p.id=? AND p.task_id=?
                """, (rs, index) -> new Lookup(
                        rs.getObject("pipeline_id", UUID.class),
                        rs.getTimestamp("expires_at").toInstant(),
                        rs.getObject("actor_id", UUID.class), rs.getBoolean("cancelled")),
                previewId, taskId);
        if (rows.isEmpty() || !actorId.equals(rows.get(0).actorId())) {
            throw DraftPrPreviewException.previewNotFound();
        }
        return rows.get(0);
    }

    private Preview lockPreview(UUID previewId, DraftPrAdmission.Scope scope) {
        List<Preview> rows = jdbc.query("""
                SELECT base_ref,base_sha,base_tree_sha,digest,patch_envelope,expires_at
                FROM github_draft_previews
                WHERE id=? AND task_id=? AND flow_id=? AND repository_id=? AND pipeline_id=?
                  AND run_attempt=? AND binding_revision=? AND opt_in_revision=? AND grant_expires_at=?
                  AND patch_envelope IS NOT NULL
                FOR UPDATE
                """, (rs, index) -> new Preview(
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

    private static Instant microseconds(Instant value) {
        return value.truncatedTo(ChronoUnit.MICROS);
    }

    private record Lookup(UUID pipelineId, Instant expiresAt, UUID actorId, boolean cancelled) {
    }

    private record Preview(String baseRef, String baseSha, String baseTreeSha,
                           String digest, byte[] envelope, Instant expiresAt) {
        @Override
        public String toString() {
            return "Locked draft preview";
        }
    }
}
