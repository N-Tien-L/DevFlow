package io.devflow.ai.api;

import java.time.Instant;
import java.util.UUID;

/**
 * A stored summary of a failed CI run, recorded for one workspace (PRODUCT_SPEC.md Section 5.2a; queried in-editor
 * via MCP, Section 5.2c).
 *
 * @param pipelineId      CI provider run id
 * @param workspaceId     workspace the failure was detected in
 * @param repo            repository name, when known
 * @param commitSha       failing commit, when known
 * @param summaryMarkdown short likely-cause summary (3 bullets)
 * @param recordedAt      when the summary was stored
 */
public record CiFailureSummary(String pipelineId, UUID workspaceId, String repo, String commitSha,
        String summaryMarkdown, Instant recordedAt) {
}
