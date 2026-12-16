package io.devflow.gitci.api;

import java.time.Instant;
import java.util.UUID;

/**
 * Read-only view of one failed CI attempt that DevFlow has linked to a task through the
 * authoritative {@code ci_failed_task_links} snapshot table. Exposes identifiers, timestamps and
 * log lifecycle status only: the raw log text never leaves the Git &amp; CI module and is served
 * exclusively through the authorized {@code CiFailureLogReadRequestedEvent} contract
 * (ARCHITECTURE.md Section 10).
 *
 * <p>{@code failureId}, {@code logStatus}, {@code logErrorCode}, {@code commitSha} and
 * {@code occurredAt} are nullable: an attempt may have no aggregate {@code workflow-run}
 * {@code ci_failures} row, and legacy rows may predate some columns. {@code pipelineId} is the
 * internal attempt UUID and is always present; {@code providerRunId} and {@code runAttempt}
 * identify the provider run and its attempt number.
 */
public record TaskFailedCiAttempt(
        UUID pipelineId,
        String providerRunId,
        int runAttempt,
        UUID failureId,
        String logStatus,
        String logErrorCode,
        String commitSha,
        String repoName,
        Instant occurredAt) {
}
