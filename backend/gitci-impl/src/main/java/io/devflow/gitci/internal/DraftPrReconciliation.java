package io.devflow.gitci.internal;

import java.util.Objects;

final class DraftPrReconciliation {
    private DraftPrReconciliation() {
    }

    sealed interface Observation permits VerifiedPullRequest, Progress, Conflict {
    }

    record VerifiedPullRequest(long number, String url, boolean baseDrift) implements Observation {
        VerifiedPullRequest(long number, String url) {
            this(number, url, false);
        }

        VerifiedPullRequest {
            if (number <= 0 || url == null || url.isEmpty()) {
                throw new IllegalArgumentException("Invalid verified pull request");
            }
        }

        @Override
        public String toString() {
            return "Verified draft pull request observation";
        }
    }

    record Progress(DraftPrOperation.Stage stage, String treeSha, String commitSha)
            implements Observation {
        Progress {
            if (stage == null) {
                throw new IllegalArgumentException("Invalid proven draft progress");
            }
        }

        boolean provesRestart(DraftPrOperation.Status operation) {
            if (operation.prNumber() != null
                    || !Objects.equals(treeSha, operation.expectedTreeSha())
                    || !Objects.equals(commitSha, operation.expectedCommitSha())) {
                return false;
            }
            if (stage != DraftPrOperation.Stage.CLAIMED && stage != DraftPrOperation.Stage.TREE_READY
                    && stage != DraftPrOperation.Stage.COMMIT_READY && stage != DraftPrOperation.Stage.REF_READY) {
                return false;
            }
            if (stage == operation.stage()) {
                return true;
            }
            return switch (operation.stage()) {
                case COMMIT_READY -> stage == DraftPrOperation.Stage.REF_READY;
                case REF_PENDING -> verifiedRefProgress();
                case RECONCILIATION_REQUIRED -> operation.reconciliationFrom() == DraftPrOperation.Stage.REF_PENDING
                        && verifiedRefProgress();
                default -> false;
            };
        }

        private boolean verifiedRefProgress() {
            return treeSha != null && commitSha != null
                    && (stage == DraftPrOperation.Stage.REF_READY || stage == DraftPrOperation.Stage.COMMIT_READY);
        }

        @Override
        public String toString() {
            return "Proven draft pull request progress";
        }
    }

    record Conflict(Reason reason) implements Observation {
        Conflict {
            if (reason == null) {
                throw new IllegalArgumentException("Invalid reconciliation conflict");
            }
        }

        @Override
        public String toString() {
            return "Draft PR reconciliation conflict: " + reason.name();
        }

        enum Reason {
            REPOSITORY_DRIFT,
            BASE_DRIFT,
            CONFLICTING_REFERENCE,
            UNKNOWN_COMMIT,
            TREE_MISMATCH,
            COMMIT_MISMATCH,
            PULL_REQUEST_DRIFT,
            PULL_REQUEST_MISSING,
            PULL_REQUEST_NOT_DRAFT,
            PULL_REQUEST_UNRESOLVED,
            DUPLICATE_PULL_REQUEST,
            PAGINATION_EXHAUSTED,
            MALFORMED_RESPONSE,
            UNVERIFIED_STATE
        }
    }
}
