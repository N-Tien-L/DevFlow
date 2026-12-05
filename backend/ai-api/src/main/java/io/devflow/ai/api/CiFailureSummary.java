package io.devflow.ai.api;

import java.time.Instant;
import java.util.UUID;

/**
 * A stored summary of a failed CI run, recorded for one workspace (PRODUCT_SPEC.md Section 5.2a; queried in-editor
 * via MCP, Section 5.2c).
 *
 * @param pipelineId      DevFlow's internal id of the failed attempt
 * @param workspaceId     workspace the failure was detected in
 * @param providerRunId   the CI provider's run id (e.g. GitHub Actions run id), when known
 * @param runAttempt      attempt number of that run, when known
 * @param repo            repository name, when known
 * @param commitSha       failing commit, when known
 * @param summaryMarkdown short likely-cause summary (3 bullets)
 * @param recordedAt      when the summary was stored
 */
public record CiFailureSummary(String pipelineId, UUID workspaceId, String providerRunId, Integer runAttempt,
        String repo, String commitSha, String summaryMarkdown, Instant recordedAt) {
}
