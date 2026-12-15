package io.devflow.ai.api;

import java.util.UUID;

/**
 * Public interface of the AI service module — the single shared brain behind BOTH the
 * in-app chat assistant and the MCP server (ARCHITECTURE.md Section 3, PRODUCT_SPEC.md
 * Section 9: "a single shared capability with two client types — avoid implementing
 * duplicate logic for each").
 *
 * <p>Both access paths in the API layer (chat WebSocket gateway and MCP server) are thin
 * adapters that call these methods; any new capability belongs here so both paths get it
 * (ARCHITECTURE.md Section 10).
 */
public interface AiServiceApi {

    /** Read-only computation for scoped, sanitized CI signatures. */
    default EmbeddingResult embed(EmbeddingInput input) {
        return EmbeddingResult.unavailable();
    }

    /**
     * Natural-language project Q&amp;A — "how many tasks are left this sprint?",
     * "who owns the payments module?" (PRODUCT_SPEC Section 5.2b; also exposed to coding
     * agents via MCP, Section 5.2c). Answers only from the project's board data.
     *
     * @param userId    the authenticated caller; must be a member of {@code projectId}, checked before
     *                  any project data is read
     * @param projectId the project (workspace) asked about
     * @param question  at most {@link ProjectQueryRequest#MAX_QUESTION_LENGTH} characters; treated as data
     */
    ProjectQueryAnswer answerProjectQuery(UUID userId, UUID projectId, String question);

    /**
     * Turns a requirement or error log into an editable proposal of 3-5 subtasks
     * (PRODUCT_SPEC Section 5.2b — task creation &amp; breakdown from description). Never creates tasks.
     *
     * @param userId      the authenticated caller; must be a member of {@code workspaceId}
     * @param workspaceId workspace the proposal is for (membership check, per-user AI rate limit)
     * @param description at most {@link TaskBreakdownRequest#MAX_DESCRIPTION_LENGTH} characters; treated as data
     */
    TaskBreakdownProposal proposeTaskBreakdown(UUID userId, UUID workspaceId, String description);

    /**
     * Returns the stored likely-cause summary of a failed CI run (PRODUCT_SPEC Section 5.2a; queried in-editor via
     * MCP, Section 5.2c). Read-only: never starts a new summarization (summaries are produced when the failure is
     * detected).
     *
     * @param userId      the authenticated caller; must be a member of {@code workspaceId}, checked before any read
     * @param workspaceId the workspace the failure was recorded for
     * @param pipelineId  CI provider run id
     * @throws RuntimeException not found when no summary is recorded for that pipeline in that workspace (including
     *                          summaries of other workspaces and legacy summaries without a workspace)
     */
    CiFailureSummary lookupCiFailureSummary(UUID userId, UUID workspaceId, String pipelineId);

    /**
     * "What am I working on": the caller's assigned tasks that are not done (PRODUCT_SPEC Section 5.2c), earliest
     * due date first, capped with a truncation flag. No model call.
     *
     * @param userId      the authenticated caller
     * @param workspaceId one workspace (the caller must be a member), or {@code null} for every workspace the caller
     *                    belongs to
     * @throws RuntimeException forbidden for a foreign workspace; unavailable when board or workspace data cannot be
     *                          read (never a partial list)
     */
    MyTasks getMyTasks(UUID userId, UUID workspaceId);
}
