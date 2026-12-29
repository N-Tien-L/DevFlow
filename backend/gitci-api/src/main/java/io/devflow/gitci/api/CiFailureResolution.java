package io.devflow.gitci.api;

import java.time.Instant;
import java.util.UUID;

/**
 * How a person says a CI failure was solved. A {@code PENDING} text is visible at its own failure only.
 *
 * @param confirmedBy null after the account is deleted
 * @param approvedBy  null while the text waits, and after the account is deleted
 */
public record CiFailureResolution(UUID failureId, String summary, Status status, int version, UUID confirmedBy,
                                  Instant confirmedAt, UUID approvedBy, Instant approvedAt, Source source) {
    public enum Status { PENDING, APPROVED }

    /**
     * The failed run that the text belongs to.
     *
     * @param url    null when the repository has no GitHub address
     * @param taskId any one task that the run failed, or null
     */
    public record Source(String repositoryName, String runId, int runAttempt, String commitSha, String url,
                         Instant occurredAt, UUID taskId) {
    }
}
