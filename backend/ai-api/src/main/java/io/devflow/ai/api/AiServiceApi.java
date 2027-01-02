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
    default ProjectQueryAnswer answerProjectQuery(UUID userId, UUID projectId, String question) {
        return answerProjectQuery(userId, projectId, question, null);
    }

    /** @param timeZone IANA zone of the reader, or {@code null} for the configured default */
    ProjectQueryAnswer answerProjectQuery(UUID userId, UUID projectId, String question, String timeZone);

    /**
     * The same question from a coding agent: the rules of the project panel answer what they understand completely,
     * without a model and without the AI budget. Any other question goes to {@link #answerProjectQuery}, so it costs
     * one AI turn at most.
     */
    String answerAgentQuestion(UUID userId, UUID projectId, String question, String timeZone);

    /**
     * What one active task is about, for a coding agent. No model call.
     *
     * @param userId      the authenticated caller; must be a member of {@code workspaceId}, checked before any read
     * @param task        its key, such as {@code T-013}, or its ID
     * @throws RuntimeException forbidden for a foreign workspace; not found, with the same text, for an unknown key, a
     *                          deleted task and a task of another workspace; unavailable when Board cannot be read
     */
    TaskDetails getTask(UUID userId, UUID workspaceId, String task);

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

    /**
     * Returns the stored likely-cause summary and the log evidence of the task's newest linked failed CI attempt in one workspace
     * (T-060 O2/O4; exposed to coding agents as the MCP tool {@code lookupTaskFailure}). Membership is checked before
     * any read; the winning attempt is selected by chronology and its summary is read by exact internal attempt id
     * only, so an older attempt's summary never stands in for a rerun that has none. Missing summaries are reported
     * with fixed text distinguishing transient processing from a terminal log state. Read-only: never starts a
     * summarization and never writes to the board, and never probes Board for task existence.
     *
     * @param userId      the authenticated caller; must be a member of {@code workspaceId}, checked before any read
     * @param workspaceId the workspace the task and its linked CI attempts are scoped to
     * @param taskId      DevFlow task whose newest linked failed CI attempt is resolved
     * @throws RuntimeException forbidden for a foreign workspace; not found when the task has no linked failed
     *                          attempt or that attempt has neither summary nor evidence; unavailable when GitCI data cannot be
     *                          read (fail closed)
     */
    TaskCiFailure lookupTaskCiFailure(UUID userId, UUID workspaceId, UUID taskId);

    /**
     * Proposes a structured remediation for a task's failed CI attempt (T-060 D3; {@code POST
     * /api/v1/ai/tasks/{taskId}/suggested-fix}). Read-only: never writes to the board, never applies the diff and
     * never executes a step. The workspace is resolved from {@code taskId}, never accepted from the client.
     *
     * @param userId  the authenticated caller; must be a member of the task's workspace
     * @param taskId  DevFlow task whose failure is remediated
     * @param request optional explicit {@code pipelineId}; null or blank means the newest linked failed attempt
     * @throws RuntimeException 400 missing task id, 401 missing caller, 403 foreign workspace, 404 unknown task or no
     *                          stored summary, 409 n/a, 429 rate limited, 502 unusable model answer, 503 unavailable
     *                          dependency or provider
     */
    SuggestedFix suggestedFix(UUID userId, UUID taskId, SuggestedFixRequest request);

    /**
     * Proposes a reviewable checklist for a task (T-060 D2; {@code POST /api/v1/ai/tasks/{taskId}/checklist}). It
     * never writes to the board: items are only persisted by the user through the existing Board checklist endpoint.
     *
     * @param userId  the authenticated caller; must be a member of the task's workspace
     * @param taskId  DevFlow task the checklist is proposed for
     * @param request optional explicit {@code pipelineId} used to ground the proposal on one linked failed attempt
     * @throws RuntimeException 400 missing task id, 401 missing caller, 403 foreign workspace, 404 unknown task, 409
     *                          archived task, 429 rate limited, 502 unusable model answer, 503 unavailable dependency
     *                          or provider
     */
    AiChecklistProposal proposeChecklist(UUID userId, UUID taskId, AiChecklistRequest request);

    /**
     * Produces a structured, editable summary of a card's comment thread and optional linked Git/CI context
     * (T-073; {@code POST /api/v1/ai/tasks/{taskId}/summary}). Read-only: never persists output or mutates the board.
     *
     * @param userId  the authenticated caller; must be a live member of the task's workspace
     * @param taskId  DevFlow task to summarize
     * @param request optional request carrying an optional {@code workspaceId} hint
     */
    default TaskSummaryProposal summarizeTask(UUID userId, UUID taskId, TaskSummaryRequest request) {
        throw new UnsupportedOperationException("summarizeTask is not implemented");
    }

    /**
     * Generates a reviewable board draft (columns with status categories and starter tasks) from a project
     * description (T-073; {@code POST /api/v1/ai/board-drafts}). Read-only: never creates boards, columns, or tasks.
     *
     * @param userId  the authenticated caller; must be a live member of the workspace
     * @param request the project brief, and optionally the team size, deadline and language
     */
    default BoardDraftProposal proposeBoardDraft(UUID userId, BoardDraftRequest request) {
        throw new UnsupportedOperationException("proposeBoardDraft is not implemented");
    }
}
