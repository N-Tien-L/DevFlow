# Design

## Context

AI already provides the structural blueprint this change extends: an immutable proposal DTO with hard caps (`backend/ai-api/src/main/java/io/devflow/ai/api/TaskBreakdownProposal.java:6-35`, `SuggestedFix.java:28-96`), a prompt builder fencing untrusted data behind a per-request random boundary (`backend/ai-impl/src/main/java/io/devflow/ai/internal/breakdown/TaskBreakdownPrompts.java:13-56`), validators re-checking model output (`TaskBreakdownValidator.java:22-50`, `CiSummaryValidator.java:36-60`), and a single-shot gateway with prompt-size guard, retry, and circuit breaker (`backend/ai-impl/src/main/java/io/devflow/ai/internal/llm/AiChatGateway.java:126-175,211-219`).

Two cross-module read gaps must be closed cleanly without violating `:verifyModuleBoundaries` (`<module>-api` may only depend on `:common`, `backend/ai-api/build.gradle.kts:1-8`):
1. `TaskSummary` hides description and comments (`backend/board-api/src/main/java/io/devflow/board/api/TaskSummary.java:6-13`), and `BoardApi` has no comment-thread read (`backend/board-api/src/main/java/io/devflow/board/api/BoardApi.java:19-57`). Moreover, `TaskCommentService` stores comments capped at `5,000` Unicode code points (`TaskCommentService.java:53,239`, whereas `UpdateTaskCommentRequest.java:6-7`'s `@Size(max = 32_768)` is only the raw pre-sanitization HTTP guard) and returns `authorId` UUIDs rather than display names (`TaskCommentService.java:92-114`).
2. `GitCiApi` currently exposes only CI failure lookups (`backend/gitci-api/src/main/java/io/devflow/gitci/api/GitCiApi.java:10-33`). The existing `GitCiReadService.getTaskSummaries` (`backend/gitci-impl/src/main/java/io/devflow/gitci/internal/GitCiReadService.java:137-148,487-527`) is coupled to HTTP request context (`SecurityContextHolder`, `GitCiReadRateLimiter`, and PostgreSQL-only `SET LOCAL statement_timeout = '3s'`), so `GitCiApi` cannot simply delegate to it as-is.

## Goals / Non-Goals

- **Goals:** One reviewable card summary (single MVP **Tóm tắt** action) and one reviewable board draft per prompt, server-side authorization before any read, dynamic prompt budgeting that never trips `AI_PROMPT_TOO_LARGE`, dialect-safe Git/CI internal read without quota collision, Board-owned atomic draft save with `ColumnStatusCategory` and retry idempotency, and strict module boundary compliance.
- **Non-goals:** Caching or storing AI outputs, LLM tool calling or multi-step agents, live board mutation from chat, modifying T-060 contracts (`suggestedFix`, `proposeChecklist`, `lookupTaskFailure`), or post-MVP comment sort modes (`THUMBS_UP` / `👍`, oldest-first, date range).

## Frozen Contracts

### 1. REST Endpoints & Error Codes

| Endpoint | Owner | Request | Success | Errors (`ProblemDetail`) |
|---|---|---|---|---|
| `POST /api/v1/ai/tasks/{taskId}/summary` | `ai-impl` | Optional JSON `{ "workspaceId": UUID? }` (empty body allowed) | `200 OK` -> `TaskSummaryProposal` | `400 AI_SUMMARY_NO_INPUT`, `401`, `403 WORKSPACE_ACCESS_DENIED` (uniform for missing task / mismatch / non-member), `409 TASK_ARCHIVED` (authorized member targeting archived task/board), `429` (`Retry-After`), `502 AI_INVALID_RESPONSE`, `503` |
| `POST /api/v1/ai/board-drafts` | `ai-impl` | `{ "workspaceId": UUID, "description": String (1..4000) }` | `200 OK` -> `BoardDraftProposal` | `400 VALIDATION_ERROR` / `AI_DESCRIPTION_UNPLANNABLE`, `401`, `403 WORKSPACE_ACCESS_DENIED`, `429` (`Retry-After`), `502 AI_INVALID_RESPONSE`, `503` |
| `POST /api/v1/workspaces/{workspaceId}/boards/from-draft` | `board-impl` | Header `Idempotency-Key` (optional UUID; sent by UI for retry safety), body `CreateBoardFromDraftRequest` | `201 Created` -> `BoardResponse` (`200 OK` on idempotent replay) | `400 VALIDATION_ERROR`, `401`, `403`, `404`, `409 IDEMPOTENCY_KEY_CONFLICT`, `429` (`Retry-After`) |

### 2. Frozen `-api` DTOs & Boundary Compliance

Because `ai-api` depends ONLY on `:common` (`backend/ai-api/build.gradle.kts:1-8`), `ai-api` DTOs never import `board-api` or `gitci-api` types:

- **`ai-api` (Coordinator-owned, additive on `AiServiceApi`):**
  - `AiServiceApi.summarizeTask(UUID userId, UUID taskId, TaskSummaryRequest request)` -> `TaskSummaryProposal`
  - `AiServiceApi.proposeBoardDraft(UUID userId, UUID workspaceId, String description)` -> `BoardDraftProposal`
  - `TaskSummaryRequest(UUID workspaceId)` (nullable)
  - `TaskSummarySelectionStrategy` enum: `ALL`, `NEWEST_FIRST`
  - `TaskSummaryGitContext(int commitCount, String latestCommitShortSha, String latestCommitMessagePreview, Instant latestCommitAt, int prCount, int openPrCount, Integer primaryPrNumber, String primaryPrTitle, String primaryPrStatus, String ciStatus, String ciConclusion, boolean ciStaleForLatestCommit)` (projected in `ai-impl` from `gitci-api`'s `TaskGitSummary`)
  - `TaskSummaryProposal(UUID workspaceId, UUID taskId, String overview, List<String> decisions, List<String> openQuestions, List<String> nextActions, int includedCommentCount, int totalCommentCount, boolean truncated, TaskSummarySelectionStrategy selectionStrategy, boolean gitContextIncluded, TaskSummaryGitContext gitContext)`
    - Caps: `overview <= 600` chars (non-blank); each of `decisions`, `openQuestions`, `nextActions` has `0..6` items, each `<= 240` chars (non-blank).
  - `BoardDraftRequest(@NotNull UUID workspaceId, @NotBlank @Size(max = 4000) String description)`
  - `BoardDraftColumnCategory` enum: `TODO`, `IN_PROGRESS`, `IN_REVIEW`, `DONE` (exact wire match to `io.devflow.board.api.ColumnStatusCategory`)
  - `ProposedBoardColumn(String name, BoardDraftColumnCategory statusCategory)` (`name` non-blank, `<= 100` chars)
  - `ProposedBoardTask(int columnIndex, String title, String description)` (`columnIndex` in `0..columns.size()-1`, `title` non-blank `<= 200` chars, `description` optional `<= 1000` chars)
  - `BoardDraftProposal(UUID workspaceId, String sourceDescriptionSummary, String boardName, List<ProposedBoardColumn> columns, List<ProposedBoardTask> tasks)`
    - Caps: `sourceDescriptionSummary <= 300`, `boardName` non-blank `<= 100`, `columns` `2..6` (case-insensitive trimmed unique names), `tasks` `1..12`.
- **`ai-impl` internal LLM structured-output DTOs (separate from public DTOs):**
  - `TaskSummaryLlmDraft(String overview, List<String> decisions, List<String> openQuestions, List<String> nextActions)` — model never populates counts, `truncated`, `selectionStrategy`, or `gitContext`.
  - `BoardDraftLlmOutput(boolean plannable, String unplannableReason, String sourceDescriptionSummary, String boardName, List<ProposedBoardColumn> columns, List<ProposedBoardTask> tasks)` — if `plannable == false`, service throws `400 AI_DESCRIPTION_UNPLANNABLE` immediately without retrying.
- **`board-api` (Coordinator-owned, additive on `BoardApi`):**
  - `default Optional<TaskCommentThread> findTaskCommentThread(UUID workspaceId, UUID taskId, int maxComments) { return Optional.empty(); }` (`maxComments` bounded `1..200`).
  - `TaskCommentThread(UUID taskId, UUID workspaceId, UUID boardId, String title, String description, String status, boolean active, int totalCommentCount, boolean truncated, List<TaskCommentExcerpt> comments)` — comments ordered newest-first (`createdAt DESC, id DESC`), up to `maxComments`.
  - `TaskCommentExcerpt(UUID id, String authorDisplayName, String content, Instant createdAt)`.
  - `CreateBoardFromDraftRequest(@NotBlank @Size(max = 100) String name, @NotNull @Size(min = 2, max = 6) List<@Valid DraftColumnInput> columns, @NotNull @Size(min = 1, max = 12) List<@Valid DraftTaskInput> tasks)` where `DraftColumnInput(@NotBlank @Size(max = 100) String name, @NotNull ColumnStatusCategory statusCategory)` and `DraftTaskInput(@Min(0) int columnIndex, @NotBlank @Size(max = 200) String title, @Size(max = 1000) String description)`.
- **`gitci-api` (Coordinator-owned, additive on `GitCiApi`):**
  - `default TaskGitSummaryBatchResponse findTaskGitSummaries(UUID workspaceId, List<UUID> taskIds) { return new TaskGitSummaryBatchResponse(workspaceId, List.of()); }` (reuses existing `TaskGitSummaryBatchResponse` and 50-task ceiling).

## Decisions

1. **D1 — Uniform workspace resolution & anti-oracle authorization before any read.**
   - On `POST /api/v1/ai/tasks/{taskId}/summary`: if `request != null && request.workspaceId() != null`, call `membershipChecker.requireMember(userId, request.workspaceId())` FIRST. Next call `BoardApi.findTaskContext(taskId)`. If empty, OR if `request.workspaceId() != null && !request.workspaceId().equals(context.workspaceId())`, OR if caller is not a member of `context.workspaceId()`, throw uniform `403 WORKSPACE_ACCESS_DENIED` before reading comments, Git/CI, or calling the model.
   - Archived policy (owner-approved): once workspace membership is verified, if `!context.active()`, reject immediately with `409 TASK_ARCHIVED` before reading comments, Git/CI, or calling the model (matching `proposeChecklist`'s `409 archived task` contract at `AiServiceApi.java:107-108`). Non-members still receive uniform `403 WORKSPACE_ACCESS_DENIED` first so archived state is never leaked to outsiders.
   - On `POST /api/v1/ai/board-drafts`: authorize `membershipChecker.requireMember(userId, request.workspaceId())` before any model call.
   - Evidence: `BoardApi.java:20`, `TaskContext.java:6`, `WorkspaceMembershipChecker.java:32-41`, `TaskBreakdownService.java:64`, `ProjectQueryService.java:86`.

2. **D2 — Board-owned comment-thread read with task fields and privacy-safe display names.**
   - `BoardService.findTaskCommentThread(workspaceId, taskId, maxComments)` enforces `workspaceId` match, loads task title/description/status/active flag, counts total comments, fetches the newest `min(maxComments, 200)` comments ordered `createdAt DESC, id DESC`, and batch-resolves author names via `AuthApi.findUsers(authorIds)` (`board-impl` already depends on `:auth-api`).
   - Deleted authors (`DeletedUser.ID`) map to `DeletedUser.DISPLAY_NAME`. Email addresses are never read or passed. If `AuthApi.findUsers` throws transiently, fail open to `"Thành viên"` (generic non-PII fallback) so a display-name lookup outage never blocks summarization.
   - Coordinator updates `TestBoardDirectory.java` in L0.
   - Post-MVP note: comments already store `createdAt` and reactions including `THUMBS_UP` (`TaskCommentService.java:105-106`), so future sort modes (`THUMBS_UP`, oldest-first, date range) can extend `TaskCommentThread` additively without breaking MVP.
   - Evidence: `TaskSummary.java:6-13`, `BoardApi.java:19-57`, `TaskCommentService.java:53,92-114,228-243`, `ProjectQueryService.java:124`.

3. **D3 — Extract pure internal Git/CI task-summary query decoupled from HTTP context and dialect.**
   - Extract the workspace+task SQL query from `GitCiReadService.java:137-148,487-527` into a package-private read query helper (`GitCiTaskSummaryQuery`) inside `gitci-impl` taking `(UUID workspaceId, List<UUID> taskIds)` (enforcing `1..50` task IDs, strictly filtering every join by `workspace_id = :workspaceId` and `task_id IN (:taskIds)`). Returns empty `items` when nothing matches.
   - Keep `@Transactional(readOnly = true, timeout = 3)` and guard `jdbc.execute("SET LOCAL statement_timeout = '3s'")` by checking the connection's database product name (`PostgreSQL`), skipping it on H2 while verifying the PostgreSQL branch with Testcontainers.
   - `GitCiReadController` -> `GitCiReadService.getTaskSummaries` preserves JWT auth, `requireAuthorizedMember`, and `GitCiReadRateLimiter`, then delegates to `GitCiTaskSummaryQuery`.
   - `GitCiService.findTaskGitSummaries` (`implements GitCiApi`) delegates directly to `GitCiTaskSummaryQuery` — never touches `SecurityContextHolder` and never consumes `GitCiReadRateLimiter`. Coordinator updates `TestGitCiDirectory.java` in L0.
   - Evidence: `GitCiApi.java:10-33`, `TaskGitSummary.java:6-14`, `TaskGitSummaryBatchResponse.java:7-13`, `GitCiReadController.java:16-38`, `GitCiReadService.java:137-148,487-527`, `backend/ai-impl/build.gradle.kts:10-11`.

4. **D4 — Dynamic prompt budgeting & newest-first comment selection within `maxPromptChars`.**
   - `AiChatGateway.java:211-219` rejects prompts where `systemPrompt.length() + userPrompt.length() > properties.getChat().getMaxPromptChars()` (default `16,000` Java UTF-16 `String.length()` units, `AiProperties.java:638-641`).
   - Clarified input bounds: `UpdateTaskCommentRequest.java:6-7`'s `32,768` is only the raw HTTP request guard; stored comments are capped at `5,000` Unicode code points (`TaskCommentService.java:53,239`).
   - Prompt assembly algorithm (`TaskSummaryPromptBudgeter`):
     1. Compute `availableUserChars = properties.getChat().getMaxPromptChars() - systemPrompt.length() - FRAMING_RESERVE`.
     2. Reserve bounded slices for sanitized task metadata (`title <= 200`, `description <= 2,000` chars — setting `truncated = true` if description is shortened) and optional sanitized Git/CI block (`<= 1,200` chars).
     3. Allocate `remainingCommentBudget = availableUserChars - taskBlock.length() - gitBlock.length()`.
     4. Walk Board's newest-first comment list (`createdAt DESC, id DESC`, max `200` comments). Cap each individual sanitized comment to `min(1_000, remainingCommentBudget)` chars (setting `truncated = true` if shortened and stopping once remaining budget cannot hold a meaningful entry, e.g. `< 80` chars).
     5. Reverse the selected comments into chronological order (`createdAt ASC, id ASC`) before rendering into the fenced user prompt.
     6. Set `selectionStrategy = (includedCommentCount < totalCommentCount) ? NEWEST_FIRST : ALL` and `truncated = (includedCommentCount < totalCommentCount) || anyTextTrimmed`.
     7. Assert final `systemPrompt.length() + userPrompt.length() <= maxPromptChars` before calling `AiChatGateway`.
   - Valid long threads are **never** rejected with `400`; only cards with `totalCommentCount == 0 && !gitContextIncluded` return `400 AI_SUMMARY_NO_INPUT`.
   - Single-shot generation remains (`ChatStreamService.java:40-41,221-237`, `McpToolConfig.java:28-39`); no tool loop.

5. **D5 — Split internal LLM output DTOs from public response DTOs & enforce per-feature output caps.**
   - `TaskSummaryLlmDraft` and `BoardDraftLlmOutput` are parsed and validated by `TaskSummaryValidator` and `BoardDraftValidator` (reusing `TaskBreakdownValidator.java:22-50` and `CiSummaryValidator.java:36-60` patterns).
   - Server always constructs `TaskSummaryProposal` by combining validated `TaskSummaryLlmDraft` with server-computed `includedCommentCount`, `totalCommentCount`, `truncated`, `selectionStrategy`, `gitContextIncluded`, and `gitContext`.
   - `BoardDraftLlmOutput.plannable == false` maps directly to `400 AI_DESCRIPTION_UNPLANNABLE` (with `unplannableReason` surfaced cleanly) without wasting a retry attempt (owner-approved simplest option). System prompt explicitly instructs that brief but legitimate software scopes (e.g. `"Todo app"`, `"Internal blog"`) are `plannable = true`, reserving `plannable = false` for gibberish, greetings, or non-project text to minimize false positives. Rejected alternative: clarifying-draft mode (adds a second response variant, nullable draft fields, and an extra UI flow beyond single-shot `D4`).
   - Add dedicated config blocks in `AiProperties`:
     - `devflow.ai.task-summary.max-output-tokens = 1024`, `max-output-attempts = 2`
     - `devflow.ai.board-draft.max-output-tokens = 2048`, `max-output-attempts = 2` (verified against a max-size 6-column / 12-task draft fixture)
   - Add `AiFeature.TASK_SUMMARY("task_summary")` and `AiFeature.BOARD_DRAFT("board_draft")`.

6. **D6 — Board-owned atomic draft save with `ColumnStatusCategory`, full Board invariants, and retry idempotency.**
   - `POST /api/v1/workspaces/{workspaceId}/boards/from-draft` lives in `board-impl` (`BoardController` / `BoardManagementService`).
   - Inside one `@Transactional` boundary:
     1. Enforce `BoardRateLimiter.check(actorId)` (`BoardRateLimiter.java:17-47`) and `permissionService.isMember(actorId, workspaceId)` (acquiring `UserWriteLock`).
     2. Validate & sanitize board name, 2–6 columns (unique case-insensitive trimmed names, valid `ColumnStatusCategory` matching `V2__board_schema.sql:21,27-28`), and 1–12 tasks (`0 <= columnIndex < columns.size()`, sanitized title/description).
     3. **Idempotency receipt (owner-approved Option A — preserves retry without duplicating a save):** compute SHA-256 `request_fingerprint` over canonicalized `(name, columns, tasks)`. If `Idempotency-Key` header (UUID) is present, check/insert into Board-owned `board_draft_save_receipts(workspace_id, actor_id, idempotency_key, request_fingerprint, board_id, created_at, expires_at)` (`PRIMARY KEY (workspace_id, actor_id, idempotency_key)`, `board_id REFERENCES boards(id) ON DELETE CASCADE`, 24h TTL). Same key + same fingerprint -> return existing `BoardResponse` (`200 OK`); same key + different fingerprint -> `409 IDEMPOTENCY_KEY_CONFLICT`; concurrent identical retries serialize on PK conflict / lookup so only 1 board is created. A bounded scheduled task purges expired receipts.
     4. Create `BoardEntity`, ordered `ColumnEntity` rows (with `statusCategory`), ordered `TaskEntity` rows (with `backlogRank` initialized per `TaskManagementService.java:178-235`), initial `TaskStatusTransitionEntity` rows, Board audit events, and after-commit domain events. Any failure rolls back everything atomically.

7. **D7 — Persistence & migration stance.**
   - **AI module persists nothing** (zero AI tables, zero AI caching, zero AI migrations; `docs/ARCHITECTURE.md:181`, `V14__ai_ci_summaries.sql:1-13` untouched).
   - **Board module (owner-approved Option A):** Coordinator adds one small append-only migration `V<next free>__board_draft_save_idempotency.sql` (version resolved from `max(origin/develop)` at apply time, never hardcoded in this plan) for `board_draft_save_receipts` with `ON DELETE CASCADE` on `board_id` so board/workspace deletion cleans it automatically.

8. **D8 — Shared input sanitization & prompt injection hardening.**
   - Add a shared `AiTextSanitizer` in `ai-impl` used by both task summary and board draft (stronger than `TaskBreakdownService.java:85-87`):
     1. Strip HTML tags cleanly without re-interpreting entities as executable markup.
     2. Strip ASCII control characters except `\n` and `\t`.
     3. Strip Unicode format/bidi/tag characters (`\p{Cf}`, `U+E0000–U+E007F`).
     4. Cap any single contiguous non-whitespace token to `256` characters (preventing tokenizer blowup).
   - All instructions stay in the system message; user data is enclosed in a per-request random boundary (`TaskBreakdownPrompts.java:13-56`). UI renders all returned strings as inert plain text.

9. **D9 — Shared rate limiter (aligned with T-084 Billing), resilience, metrics, and offline `DeterministicResponder` beans.**
   - Reuse existing `AiRateLimiter.check(userId, feature)` (`AiRateLimiter.java:20-56`) as a **single shared per-user bucket** (default `10 / 10m`; `feature` is the metric tag only). Keeping one shared bucket aligns directly with **T-084 (Workspace Billing)**, where `AiRateLimiter` enforces a unified per-plan AI allowance (`FREE = 5 req / 10m`, `PRO = 50 req / 10m`); splitting into per-feature buckets would let `FREE` users multiply their quota across features and create rework in T-084.
   - Reuse `AiChatGateway` connect/read timeouts, retries, circuit breaker, and `AiMetrics` counters/timers (`AiChatGateway.java:156-175`, `AiMetrics.java:28-42`). Never log prompt contents, comment text, or user identifiers.
   - Add `DeterministicTaskSummaryResponder` and `DeterministicBoardDraftResponder` implementing `DeterministicResponder` (`DeterministicResponder.java:10-14`) so `AI_PROVIDER=deterministic` produces schema-valid JSON offline and in CI.

10. **D10 — T-060 additive baseline & Frontend client structure.**
    - T-060 (`528a8b7`) is merged on `origin/develop`. `AiServiceApi`, `GitCiApi`, and `McpToolConfig` must be re-read before editing; `suggestedFix`, `proposeChecklist`, and `lookupTaskFailure` remain untouched (`AiServiceApi.java:32-112`, `McpToolConfig.java:28-39`, `GitCiApi.java:10-33`).
    - Frontend (`frontend/src/api/aiApi.ts`, single owner Tien Lam): add `summarizeTask` and `proposeBoardDraft` reusing `AI_REQUEST_TIMEOUT_MS` (`30,000` ms) and `AbortSignal`, with strict runtime parsers in `frontend/src/types/ai.ts`. Add `createBoardFromDraft` in `frontend/src/api/boardApi.ts` with `Idempotency-Key` header and `AbortSignal`.

## Risks / Trade-offs

- **Truncated threads can omit older decisions.** Mitigation: always prefer newest comments when over budget, preserve chronological flow in the prompt, return exact `includedCommentCount`/`totalCommentCount`/`truncated`/`selectionStrategy`, and surface the coverage banner prominently in the UI.
- **Board draft JSON hitting completion-token ceiling at max size (6 columns, 12 tasks).** Mitigation: default `maxOutputTokens = 2048` and test against a worst-case 6-column/12-task fixture.
- **Cross-ticket overlap with T-064.** Mitigation: both tickets touch `BoardApi`, `BoardService`, `TestBoardDirectory`, `backend/app/src/test/**`, and potentially a Flyway migration; sequence merge and rebase the second branch on `origin/develop` before final verification.
- **Prompt injection via comments, Git titles, or project briefs.** Mitigation: shared `AiTextSanitizer` (HTML + `\p{Cf}` + 256-char token cap), random-boundary fencing, split internal/public DTOs, strict output validator, inert UI rendering, and adversarial tests.

## Migration Plan

Deploy backend (with append-only `V<next free>__board_draft_save_idempotency.sql` creating `board_draft_save_receipts`) and frontend together. Because `board_id` has `ON DELETE CASCADE` and expired rows are purged, no backfill is needed; rollback disables the routes and leaves the receipt table inert. AI itself adds zero tables or migrations.
