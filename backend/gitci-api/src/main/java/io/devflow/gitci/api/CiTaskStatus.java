package io.devflow.gitci.api;

import java.time.Instant;
import java.util.UUID;

/** Whether the CI of a task fails or has passed again. All fields but the state and the question are null for NONE. */
public record CiTaskStatus(State state, UUID failureId, UUID pipelineId, String label, String repositoryName,
                           String branch, String commitSha, String runId, Integer runAttempt, String runUrl,
                           Instant failedAt, Instant fixedAt, String fixedCommitSha, String fixedRunUrl,
                           boolean askToSave) {
    public enum State { NONE, FAILING, FIXED }

    public static CiTaskStatus none() {
        return new CiTaskStatus(State.NONE, null, null, null, null, null, null, null, null, null, null, null, null,
                null, false);
    }
}
