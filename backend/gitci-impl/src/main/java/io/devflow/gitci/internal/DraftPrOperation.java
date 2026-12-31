package io.devflow.gitci.internal;

import java.time.Instant;
import java.util.UUID;

final class DraftPrOperation {
    private DraftPrOperation() {
    }

    enum Stage {
        CLAIMED,
        TREE_PENDING,
        TREE_READY,
        COMMIT_PENDING,
        COMMIT_READY,
        REF_PENDING,
        REF_READY,
        PR_PENDING,
        PR_READY,
        SUCCEEDED,
        RECONCILIATION_REQUIRED;

        Stage beforeMutation() {
            return switch (this) {
                case TREE_PENDING -> CLAIMED;
                case COMMIT_PENDING -> TREE_READY;
                case REF_PENDING -> COMMIT_READY;
                case PR_PENDING -> REF_READY;
                default -> throw DraftPrPreviewException.conflict();
            };
        }
    }

    record Update(Stage expectedStage, Stage nextStage, String expectedTreeSha,
                  String expectedCommitSha, Long prNumber) {
        @Override
        public String toString() {
            return "Draft PR operation update";
        }
    }

    record Status(UUID id, UUID previewId, UUID workspaceId, UUID repositoryId, UUID taskId,
                  UUID actorId, long bindingRevision, String baseSha, String expectedTreeSha,
                  String expectedCommitSha, Long prNumber, Stage stage, long leaseEpoch,
                  Instant leaseUntil, Instant createdAt, Instant resumeUntil, Instant terminalAt,
                  String baseRef, String digest, String prUrl, Stage reconciliationFrom) {
        Status(UUID id, UUID previewId, UUID workspaceId, UUID repositoryId, UUID taskId,
                UUID actorId, long bindingRevision, String baseSha, String expectedTreeSha,
                String expectedCommitSha, Long prNumber, Stage stage, long leaseEpoch,
                Instant leaseUntil, Instant createdAt, Instant resumeUntil, Instant terminalAt) {
            this(id, previewId, workspaceId, repositoryId, taskId, actorId, bindingRevision,
                    baseSha, expectedTreeSha, expectedCommitSha, prNumber, stage, leaseEpoch,
                    leaseUntil, createdAt, resumeUntil, terminalAt, null, null, null, null);
        }

        @Override
        public String toString() {
            return "Draft PR operation";
        }
    }
}
