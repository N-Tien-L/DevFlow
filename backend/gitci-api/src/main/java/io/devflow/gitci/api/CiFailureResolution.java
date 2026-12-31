package io.devflow.gitci.api;

import java.time.Instant;
import java.util.UUID;

/**
 * How a CI failure group was solved. Any member may write it and it is usable at once.
 *
 * @param failureId   the failure that holds the text
 * @param verified    a run of the same workflow passed after the failure
 * @param confirmedBy null after the account is deleted
 * @param canDelete   whether the reader is the author, an owner or an admin
 */
public record CiFailureResolution(UUID failureId, String sign, String cause, String summary, String reference,
                                  int version, boolean verified, UUID confirmedBy, Instant confirmedAt,
                                  boolean canDelete, Source source) {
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
