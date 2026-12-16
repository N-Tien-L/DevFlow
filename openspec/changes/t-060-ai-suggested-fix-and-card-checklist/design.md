# Design

## Context

See `proposal.md` for motivation and verbatim Trello acceptance criteria. Every architectural and product decision
below (D1–D8, O1–O5) is **closed by the owner** and verified against `origin/develop`
(`757eac7dde443be44f467b2792741d6099d958d4`).

Verified baseline facts from the repository:

- **AI LLM pipeline (`ai-impl`):** `AiChatGateway` is the sole LLM entry point. It enforces
  `devflow.ai.chat.max-prompt-chars` (default 16 000 —
  `backend/ai-impl/src/main/java/io/devflow/ai/internal/config/AiProperties.java:562`), wraps calls in Resilience4j
  retry (3 attempts, exponential backoff — `AiProperties.java:718-725`) and circuit breaker
  (`waitDurationInOpenState` 30 s, `slidingWindowSize` 20 — `AiProperties.java:727-740`), uses connect 5 s / read 20 s
  timeouts (`AiProperties.java:649-652`), records Micrometer latency/token metrics, and exposes
  `completeEntity(...)` with a validator. Provider errors map via `AiExceptionHandler.java:38-47` to 503
  `AI_PROVIDER_UNAVAILABLE` + `Retry-After`; unusable structured output maps via `AiApiException.java:44-47` to 502
  `AI_OUTPUT_INVALID`; framework validation/malformed-body errors map via
  `backend/ai-impl/src/main/java/io/devflow/ai/internal/exception/AiApiControllerAdvice.java:36-54`.
- **Existing AI REST pattern:** `TaskBreakdownController` (`POST /api/v1/ai/task-breakdown`) and
  `TaskBreakdownService.java:48-87` establish the read-only proposal order of checks: input validation (400) →
  `AiRateLimiter.check(userId, feature.tag())` (429, shared capacity 10 / 10 min — `AiProperties.java:298-304`) →
  `WorkspaceMembershipChecker.requireMember(userId, workspaceId)` (403/503 fail-closed —
  `WorkspaceMembershipChecker.java:30-51`) → model (`maxOutputTokens` 2048, `maxOutputAttempts` 2 —
  `AiProperties.java:329-334`).
- **Task→CI failure persistence in GitCI:** `V6__gitci_schema.sql:105-128` created `ci_failures.related_task_id`,
  which current ingestion deliberately leaves `NULL`
  (`backend/app/src/test/java/io/devflow/gitci/internal/CiWorkflowWebhookHttpIntegrationTest.java:254-255`). The
  authoritative task link table is `ci_failed_task_links(pipeline_id, task_id)` added in
  `V39__notification_delivery.sql:13-18` and written by `CiWorkflowIngestion.java:189-197` for every failed attempt.
  Current workflow ingestion writes one aggregate `ci_failures` row per attempt with `failure_key = 'workflow-run'`
  (`CiWorkflowIngestion.java:303-307`), enforced by `uq_ci_failures_pipeline_key UNIQUE (pipeline_id, failure_key)`
  (`V6:119`), whereas `uq_ci_failure_attempt_id UNIQUE (pipeline_id, id)` (`V19:16`) allows multiple rows per attempt
  in principle. `V19__ci_failure_ingestion.sql:17-20` defines the closed `ci_failures.log_status` domain:
  `'LEGACY'`, `'PENDING'`, `'FETCHING'`, `'READY'`, `'RETRY_WAIT'`, `'FAILED'`, `'PERMISSION_DENIED'`,
  `'UNAVAILABLE'`, `'EXPIRED'`.
- **Exact-attempt AI summary lookup:** `V14__ai_ci_summaries.sql:6` enforces `pipeline_id VARCHAR(255) NOT NULL UNIQUE`,
  and `V20__ai_ci_summaries_workspace.sql:4-9` adds `workspace_id`, `provider_run_id`, `run_attempt`.
  `CiFailureEventOutbox.java:89` and `CiFailureSummarizerService.java:111, 165` store GitCI's internal attempt UUID
  (`ci_pipelines.id.toString()`) in `ai_ci_summaries.pipeline_id`. `CiSummaryRepository.java:20` already provides
  `findByWorkspaceIdAndPipelineId(UUID workspaceId, String pipelineId)` — exact internal attempt matching without the
  `providerRunId` fallback that `CiSummaryLookupService.java:56-57` appends. Crucially, `CiFailureEventOutbox.java:124-132`
  later transitions `ci_failures.log_status` from `READY` to `EXPIRED` after raw-log retention while the stored row in
  `ai_ci_summaries` remains intact.
- **Module boundaries & Pattern B precedent:** `backend/build.gradle.kts:59-89` (`verifyModuleBoundaries`) allows any
  `:-impl` subproject to depend on `:common`, its own `:-api`, and any other module's `:-api`, while forbidding
  `:common -> *`, `:-api -> anything except :common`, and `non-:app -> :-impl`. Both `ai-api/build.gradle.kts:1-8`
  and `gitci-api/build.gradle.kts:1-7` depend solely on `:common`. `gitci-impl/build.gradle.kts:7` already depends on
  `:ai-api`, and `CiFailureClusterWorker.java:41, 142, 174` already calls `AiServiceApi.embed()` synchronously. Adding
  `implementation(project(":gitci-api"))` to `ai-impl/build.gradle.kts` passes `:verifyModuleBoundaries` and introduces
  zero Gradle dependency cycles.
- **MCP server surface:** `McpToolConfig.DevflowMcpTools` (`McpToolConfig.java:44-100`) currently registers 3 tools:
  `queryProject`, `lookupCiFailure(workspaceId, pipelineId)`, and `getMyTasks(workspaceId?)`. `getMyTasks` prints
  `workspace (<workspaceId>) | task <taskId>` (`McpToolText.java:59-60`). `McpServerIntegrationTest.java:192` checks
  `tools/list` with `.contains("whoami")`, and lines `288-324` (`lookupCiFailureServesOnlyTheCallersWorkspace`) assert
  the shipped `lookupCiFailure` contract. `McpToolErrors.java:27-28, 89-109` maps `AiApiException` statuses
  (`NOT_FOUND`, `FORBIDDEN`, `BAD_REQUEST`, `TOO_MANY_REQUESTS`, etc.) to the 6 stable MCP error codes.
- **Board read/write split:** `BoardApi` (`backend/board-api/src/main/java/io/devflow/board/api/BoardApi.java:20-56`)
  is read-only (`findTaskContext` returns `TaskContext(workspaceId, boardId, assigneeId, active)`; `findTask` returns
  `TaskSummary` without description). `TaskChecklistController.java:40-48` owns
  `POST /api/v1/tasks/{taskId}/checklist-items` (50-item cap, 255-char title cap, `409 CHECKLIST_LIMIT_REACHED`,
  `409 TASK_ARCHIVED`/`BOARD_ARCHIVED`).
- **Frontend baseline:** `TaskDetailModal.tsx` (2 184 lines) mounts `TaskGitActivitySection` at lines `1963-1967` and
  propagates `checklistRefreshVersion` (`BoardPage.tsx:257, 2918`; `TaskDetailModal.tsx:210, 233, 1453-1458`;
  `TaskChecklistSection.tsx:139`). `AuthProvider.tsx:39, 208` and `authApi.ts:19, 36` enforce `REQUEST_TIMEOUT_MS = 10_000`
  (shorter than the 20 s LLM read timeout in `AiProperties.java:652`).
- **No migration:** Highest shipped migration on base is `V39__notification_delivery.sql`; T-060 adds no migration and
  no Caffeine dependency.

## Goals / Non-Goals

**Goals:**

- Resolve a task's linked failed CI attempts cleanly through `GitCiApi` (Pattern B) using `ci_failed_task_links` (V39),
  ranking by attempt chronology and reading `ai_ci_summaries` by exact internal attempt id.
- Share one exact-attempt resolver across both MCP (`lookupTaskFailure`) and REST
  (`POST /api/v1/ai/tasks/{taskId}/suggested-fix`) so selection, task-link verification, and transient/terminal
  missing-summary classification can never drift.
- Keep `lookupCiFailure(workspaceId, pipelineId)` byte-identical and add `lookupTaskFailure(workspaceId, taskId)` as a
  distinct tool with required `workspaceId`.
- Serve bounded structured remediations and reviewable checklist proposals with zero board writes, zero persistence,
  and zero prompt/key/log leakage.
- Keep `TaskDetailModal.tsx` clean (one import + one child mount), give only the two AI calls a 30 s client timeout,
  and ship both copy controls (MCP command + plain-text remediation Markdown treated as untrusted output).

**Non-Goals:**

- No agent-side auto-fix, PR creation, or MCP write tools (`PRODUCT_SPEC.md:85-91`).
- No AI-owned persistence, Caffeine caching, or Flyway migration.
- No backfill of pre-V39 pipelines into `ci_failed_task_links`.
- No modification to `lookupCiFailure`, `TaskChecklistController`, `TaskChecklistSection`, or `BoardApi`.
- No WebSocket streaming for remediation.

## Decisions

All decisions below are **closed by the owner**.

---

### O1 / D1 — Direct synchronous read through `GitCiApi` (Pattern B)

- **Dependency:** Add `implementation(project(":gitci-api"))` to `backend/ai-impl/build.gradle.kts` (**coordinator-owned
  build edit**, never delegated to a worker). Verified against `backend/build.gradle.kts:59-89`: passes
  `:verifyModuleBoundaries` and introduces no Gradle cycle (`ai-impl → gitci-api → common`;
  `gitci-impl → ai-api → common`). Follows Pattern B in `.agents/rules/module-boundaries.md:76-78`, mirroring
  `CiFailureClusterWorker`'s synchronous `AiServiceApi.embed()` call.
- **Boundary split:** `GitCiApi` exposes only non-secret failure metadata (identifiers, timestamps, `logStatus`,
  `logErrorCode`). Raw CI log text remains strictly on the existing `CiFailureLogReadRequestedEvent` contract.
- **Public contract in `gitci-api`:**
  - Add immutable record `TaskFailedCiAttempt(UUID pipelineId, String providerRunId, int runAttempt, UUID failureId, String logStatus, String logErrorCode, String commitSha, String repoName, Instant occurredAt)`.
    (`failureId`, `logStatus`, `logErrorCode` are nullable if no aggregate `workflow-run` row exists.)
  - Add read-only methods on `GitCiApi` (keeping `@Deprecated findFailure` intact for source compatibility):
    - `Optional<TaskFailedCiAttempt> findLatestFailedAttemptForTask(UUID workspaceId, UUID taskId)`
    - `Optional<TaskFailedCiAttempt> findLinkedFailedAttemptForTask(UUID workspaceId, UUID taskId, String pipelineId)`
- **Defense in depth:** The AI caller MUST verify actor membership in `workspaceId` (`WorkspaceMembershipChecker.requireMember`)
  BEFORE invoking `GitCiApi`, and `GitCiService` MUST scope every SQL query by both `r.workspace_id = :workspaceId`
  and `l.task_id = :taskId`. Both controls are tested independently.
- **Owner take:** Tien Lam owns the `gitci-api`/`gitci-impl` changes within T-060; no split ticket or cross-developer
  blocker.

---

### O2 — Newest attempt wins by chronology; exact-attempt summary read; transient vs terminal reporting

**Selection & ranking query (in `gitci-impl` `GitCiService`):**

```sql
SELECT p.id            AS pipeline_id,
       p.pipeline_id   AS provider_run_id,
       p.run_attempt   AS run_attempt,
       f.id            AS failure_id,
       f.log_status    AS log_status,
       f.log_error_code AS log_error_code,
       p.commit_sha    AS commit_sha,
       r.name          AS repo_name,
       COALESCE(p.finished_at, p.started_at, p.created_at) AS occurred_at
FROM ci_failed_task_links l
JOIN ci_pipelines p ON p.id = l.pipeline_id
JOIN repositories r ON r.id = p.repository_id
LEFT JOIN ci_failures f ON f.pipeline_id = p.id AND f.failure_key = 'workflow-run'
WHERE r.workspace_id = :workspaceId
  AND l.task_id = :taskId
  -- only when explicit pipelineId is supplied (O5):
  -- AND (CAST(p.id AS text) = :pipelineId OR p.pipeline_id = :pipelineId)
ORDER BY COALESCE(p.finished_at, p.started_at, p.created_at) DESC,
         p.run_attempt DESC,
         p.id DESC
LIMIT 1
```

Rules enforced by this query:

1. **Authoritative link table only:** Always join `ci_failed_task_links` (V39). Never read `ci_failures.related_task_id`
   (NULL in current ingestion, `CiWorkflowWebhookHttpIntegrationTest.java:255`).
2. **Aggregate failure row:** `LEFT JOIN ci_failures` with `f.failure_key = 'workflow-run'` (unique per attempt via
   `V6:119`).
3. **Chronology first, never global `run_attempt DESC`:** Ordering by `COALESCE(p.finished_at, p.started_at, p.created_at) DESC`
   first ensures a newer run at attempt 1 beats an older run at attempt 2, while `p.run_attempt DESC, p.id DESC` breaks
   ties deterministically within the same run/timestamp.
4. **Select first, classify second:** Never filter `f.log_status = 'READY'` in `WHERE`; select the winning attempt
   first, then inspect its summary and `log_status`.

**Exact-attempt lookup & status classification (shared `TaskCiSummaryResolver` in `ai-impl`):**

1. Call `GitCiApi` (using `findLatestFailedAttemptForTask` or `findLinkedFailedAttemptForTask`).
   - If empty (no linked failure for `(workspaceId, taskId)` or supplied `pipelineId` not linked to `taskId`): throw
     `AiApiException.notFound("CI_SUMMARY_NOT_FOUND", ...)` with fixed text stating no linked CI failure is recorded
     for this task in this workspace (noting failures prior to V39 are not backfilled).
   - If `GitCiApi` throws an unexpected data/runtime failure: fail closed with `503` (`UNAVAILABLE` over MCP).
2. Read `CiSummaryRepository.findByWorkspaceIdAndPipelineId(workspaceId, attempt.pipelineId().toString())` — **exact
   internal attempt UUID only**, NEVER calling `findFirstByWorkspaceIdAndProviderRunIdOrderByRunAttemptDescCreatedAtDesc`.
   - **If a stored summary exists:** return it immediately (even if `attempt.logStatus()` later transitioned to
     `EXPIRED` after the 24-hour raw-log retention window — `CiFailureEventOutbox.java:124-132`).
   - **If no stored summary exists:** classify `attempt.logStatus()` exhaustively across the `V19:17-20` CHECK domain:

| Winning attempt state | Result & fixed message semantics |
|---|---|
| Summary stored in `ai_ci_summaries` for exact `attempt.pipelineId()` | Return stored `CiFailureSummary` (with `providerRunId`, `runAttempt`, `failureId` metadata) |
| No summary; `log_status` ∈ `{PENDING, FETCHING, RETRY_WAIT}` | `NOT_FOUND` (`404 CI_SUMMARY_NOT_FOUND` on REST / `NOT_FOUND:` on MCP) — *"The CI failure log for this attempt is still being processed. Please retry shortly."* |
| No summary; `log_status = READY` | `NOT_FOUND` — *"The CI failure log is ready and is currently being summarized. Please retry shortly."* |
| No summary; `log_status` ∈ `{FAILED, PERMISSION_DENIED, UNAVAILABLE, EXPIRED, LEGACY}` or `null` | `NOT_FOUND` — names the terminal status (fixed server string, e.g. `PERMISSION_DENIED`, `EXPIRED`, `FAILED`, `UNAVAILABLE`) and states explicitly that a summary will not appear for this attempt. |

Regression tests required:
- Newer failed run at attempt 1 after an older failed run at attempt 2 → picks attempt 1 of the newer run.
- Provider run with summarized attempt 1 and unsummarized failed attempt 2 → returns `NOT_FOUND` classified from
  attempt 2's `log_status`, NEVER attempt 1's summary.
- Summarized attempt whose raw log later became `EXPIRED` → still returns the stored summary.

---

### O3 — Separate MCP tool `lookupTaskFailure(workspaceId, taskId)`; `lookupCiFailure` byte-identical

- `McpToolConfig.DevflowMcpTools` keeps `lookupCiFailure(workspaceId, pipelineId)` byte-identical and adds a fourth
  `@Tool` method:
  ```java
  lookupTaskFailure(
      @ToolParam(description = "Workspace UUID the task belongs to") String workspaceId,
      @ToolParam(description = "DevFlow task UUID") String taskId)
  ```
- Delegates to `AiServiceApi.lookupTaskCiFailureSummary(UUID userId, UUID workspaceId, UUID taskId)` → shared
  `TaskCiSummaryResolver` (membership check first → `GitCiApi.findLatestFailedAttemptForTask` → exact-attempt
  `ai_ci_summaries` read + O2 classification) → rendered via `McpToolText.ciFailure(summary)`.
- **Why two tools (verified from the repository):**
  1. Spring AI `@ToolParam` cannot encode XOR constraints (`pipelineId` XOR `taskId`) in JSON Schema; two distinct
     tools keep both parameters strictly required so invalid "pass both / pass neither" calls are unrepresentable.
  2. `getMyTasks` already outputs `workspace (<workspaceId>) | task <taskId>` (`McpToolText.java:59-60`), giving IDE
     agents a direct `getMyTasks → lookupTaskFailure` workflow without needing a CI run id.
  3. Clean semantic separation: `lookupCiFailure` is an AI-table lookup by provider run id (latest stored summary);
     `lookupTaskFailure` is a GitCI-backed exact-attempt lookup with O2 transient/terminal diagnostics.
  4. Zero regression on `lookupCiFailure`, `openspec/specs/mcp-server/spec.md` (pure `ADDED` delta), and
     `McpServerIntegrationTest.lookupCiFailureServesOnlyTheCallersWorkspace`.
- **O3a:** `workspaceId` stays **required** on both tools so the caller explicitly names the tenant scope and
  `WorkspaceMembershipChecker.requireMember` runs before any read (IDOR defense).
- **Ticket naming divergence:** The Trello note `lookupCiFailure(taskId=..., failureId=...)` is intentionally not
  implemented; `lookupTaskFailure(workspaceId, taskId)` is the shipped contract.

---

### O4 — Documented REST vs MCP foreign-task authorization behaviour

- **MCP (`lookupTaskFailure(workspaceId, taskId)`):** Checks `WorkspaceMembershipChecker.requireMember(userId, workspaceId)`
  (`FORBIDDEN` if caller is not a member of `workspaceId`), then queries `GitCiApi` scoped strictly by
  `(workspaceId, taskId)`. A valid `taskId` belonging to another workspace matches zero rows and returns `NOT_FOUND`
  — identical to `lookupCiFailure`'s foreign-`pipelineId` contract. **Rule:** `lookupTaskFailure` MUST NEVER call
  `BoardApi.findTask` or `BoardApi.findTaskContext` to test task existence, which would leak foreign-task existence as
  `FORBIDDEN`.
- **REST (`POST /api/v1/ai/tasks/{taskId}/suggested-fix` and `POST /api/v1/ai/tasks/{taskId}/checklist`):** Workspace
  id is never accepted from the request body, so the server resolves it via `BoardApi.findTaskContext(taskId)`:
  - Unknown task → `404 TASK_NOT_FOUND`
  - Existing task in a foreign workspace → `403 WORKSPACE_ACCESS_DENIED`
  - Unavailable membership decision → fail-closed `503 MEMBERSHIP_CHECK_UNAVAILABLE`
- This intentional difference is accepted by the owner (UUIDs are non-enumerable) and documented explicitly in
  `specs/ai-suggested-fix-and-checklist/spec.md` and `specs/mcp-server/spec.md`.

---

### O5 — Suggested-fix request body: optional `pipelineId` with mandatory task-link verification

- Endpoint: `POST /api/v1/ai/tasks/{taskId}/suggested-fix` with
  `@RequestBody(required = false) @Valid SuggestedFixRequest request`, where `SuggestedFixRequest(String pipelineId)`
  treats `null` / blank as omitted (and rejects over-cap length > 255 with 400 `VALIDATION_FAILED`).
- Both branches execute through the shared O2 `TaskCiSummaryResolver`:
  - **`pipelineId` absent/blank:** resolves the task's newest linked failed attempt via
    `GitCiApi.findLatestFailedAttemptForTask(workspaceId, taskId)`.
  - **`pipelineId` present:** resolves via `GitCiApi.findLinkedFailedAttemptForTask(workspaceId, taskId, pipelineId)`,
    which verifies `ci_failed_task_links` links that attempt (matching either internal attempt UUID `p.id` or provider
    run id `p.pipeline_id`, since `TaskGitCiRunItem.runId` holds the provider run id) to `{taskId}` in `workspaceId`.
    If `pipelineId` belongs to a *different* task in the same workspace, it matches zero rows and returns
    `404 CI_SUMMARY_NOT_FOUND` with zero model calls — closing the Phase 1 cross-task mismatch hole.
- Response echoes `workspaceId`, `taskId`, `pipelineId` (internal attempt id), nullable `providerRunId`, and nullable
  `runAttempt` alongside the structured remediation.

---

### D2 — AI checklist write path: review-then-persist via existing Board endpoint

- `POST /api/v1/ai/tasks/{taskId}/checklist` returns `AiChecklistProposal` only; `ai-impl` has zero write path to Board
  and no `board-api` changes are made.
- `TaskAiFixSection` renders proposed items pre-selected with checkboxes and inline editing, and on confirmation calls
  existing `createTaskChecklistItem` (`POST /api/v1/tasks/{taskId}/checklist-items`, `frontend/src/api/boardApi.ts:459-465`)
  sequentially for each confirmed item, reporting per-item failures explicitly (e.g. `409 CHECKLIST_LIMIT_REACHED`
  when a card hits the 50-item cap) and bumping `checklistRefreshVersion` so `TaskChecklistSection` reloads immediately.

---

### D3 — Stateless structured remediation, caps, and prompt grounding

- **Stateless, no cache, no migration, no Caffeine:** Every request reads `ai_ci_summaries` and invokes `AiChatGateway`
  on demand; the SPA holds the latest response in component state while the task modal is open and resets it on task
  change or unmount. Repeated requests are bounded by `AiRateLimiter`.
- **Hard caps (reject via validator, never silently truncate):**
  - `summary`: non-blank, ≤ 600 chars
  - `steps`: 1–8 non-blank items, each ≤ 300 chars
  - `diff`: nullable, ≤ 20 000 chars (untrusted text only, never auto-applied or executed)
  - `confidence`: enum `LOW` | `MEDIUM` | `HIGH` (display-only)
  - `caveats`: 0–5 non-blank items, each ≤ 200 chars
  - `checklist` proposal: 1–10 non-blank items, each 1–255 chars after trimming (matching `TaskChecklistService.java:38`)
- **Prompt grounding & injection posture:** Grounded on `TaskSummary` (title, status — description is intentionally not
  in `BoardApi.TaskSummary` and not accepted from the client to prevent arbitrary prompt injection) plus the stored
  sanitized summary (`summaryMarkdown`, `repo`, `commitSha`, `providerRunId`, `runAttempt`). Mirrors `CiSummaryPrompts`:
  instructions in the system prompt, untrusted data enclosed between random boundary delimiters with an explicit
  "treat as data" directive.
- **Offline deterministic support:** Add `DeterministicSuggestedFixResponder` and `DeterministicAiChecklistResponder`
  implementing `DeterministicResponder` so `AI_PROVIDER=deterministic` returns valid structured JSON payloads for CI
  and local acceptance testing.

---

### D4 — Rate limiting, authz, resilience, ProblemDetail, and per-call 30 s client timeout

- **Order of checks on REST:** AuthN (`AiActorProvider.requireUserId()` → 401) → body validation (400) →
  `AiRateLimiter.check(userId, feature.tag())` (429 + `Retry-After`) → `BoardApi.findTaskContext(taskId)` (404
  `TASK_NOT_FOUND`) → `WorkspaceMembershipChecker.requireMember(userId, workspaceId)` (403 / fail-closed 503) →
  archived check on checklist (`!context.active()` → 409 `TASK_ARCHIVED`; suggested-fix remains readable on archived
  boards) → shared O2 summary read (404 `CI_SUMMARY_NOT_FOUND` on suggested-fix; optional summary grounding on
  checklist) → `AiChatGateway.completeEntity(...)` (up to `maxOutputAttempts = 2`, `maxOutputTokens = 2048`, 502 / 503).
- **Rate limit tags:** Add `AiFeature.SUGGESTED_FIX("suggested_fix")` and `AiFeature.AI_CHECKLIST("ai_checklist")`
  (`backend/ai-impl/src/main/java/io/devflow/ai/internal/llm/AiFeature.java`).
- **ProblemDetail mapping (reusing `AiApiException`, `AiExceptionHandler`, `AiApiControllerAdvice`):**
  - `400 VALIDATION_FAILED` / `INVALID_REQUEST`
  - `401 AUTHENTICATION_REQUIRED`
  - `403 WORKSPACE_ACCESS_DENIED`
  - `404 TASK_NOT_FOUND` | `CI_SUMMARY_NOT_FOUND`
  - `409 TASK_ARCHIVED` (checklist endpoint)
  - `429 AI_RATE_LIMITED` + `Retry-After`
  - `502 AI_OUTPUT_INVALID`
  - `503 MEMBERSHIP_CHECK_UNAVAILABLE` | `PROJECT_DATA_UNAVAILABLE` | `AI_PROVIDER_UNAVAILABLE` (+ `Retry-After`)
- **SPA timeout (per-call only):** Add a 30 s timeout option used **only** by `requestSuggestedFix` and
  `requestAiChecklist` in `frontend/src/api/aiApi.ts` (via an optional per-call timeout parameter on the authenticated
  request helper or dedicated fetch wrapper reusing `getValidAccessToken()`). **Do NOT change** `REQUEST_TIMEOUT_MS = 10_000`
  in `frontend/src/auth/AuthProvider.tsx:39` or `frontend/src/api/authApi.ts:19`. Status-0 timeouts remain retryable in
  the panel.
- **Observability:** Reuse `AiMetrics` (`devflow.ai.requests`, `devflow.ai.request.latency`, `devflow.ai.tokens`,
  `devflow.ai.rate_limited`) and `McpToolErrors` (`devflow.ai.mcp.tool`, `devflow.ai.mcp.tool.duration`). Add bounded
  feature counters (`devflow.ai.suggested_fix{result=...}`, `devflow.ai.checklist_proposal{result=...}`). Log only
  `correlationId`, `userId`, `taskId`, `feature`, counts/lengths — never prompts, keys, summary text, or model output.

---

### D5, D6, D7, D8 — Frontend architecture, two copy controls, and security review

- **D5 (Component boundary):** `TaskAiFixSection.tsx` + `frontend/src/api/aiApi.ts` + `frontend/src/types/ai.ts`,
  mounted once beside `TaskGitActivitySection` (`TaskDetailModal.tsx:1963-1967`), wired to `checklistRefreshVersion`.
  `TaskDetailModal.tsx` grows by the import and the mount only.
- **D6 (Primary copy control — MCP handoff):** `frontend/src/components/board/aiFixCommand.ts` exports
  `buildMcpCommand(workspaceId: string, taskId: string): string` returning:
  ```text
  lookupTaskFailure(workspaceId="<workspaceId>", taskId="<taskId>")
  ```
  Two non-nullable parameters, zero `providerRunId?`/`pipelineId` nullable branching, 3 Vitest cases (command shape,
  clipboard success, clipboard refused → manual selectable field). Keeps `navigator.clipboard.writeText` + hidden
  `textarea`/`document.execCommand('copy')` fallback + selectable read-only field. UI wording frames the button as a
  convenience, never implying it is mandatory (agents can resolve task ids via `getMyTasks`).
- **D7 (Secondary copy control — remediation Markdown):** Same helper exports `formatRemediationMarkdown(fix)` building
  plain-text Markdown (`summary`, numbered `steps`, fenced `diff` when non-null, `caveats`), wired to a second copy
  button using the same `copyText` helper (+1 Vitest case, ~10 lines, zero backend/MCP change). **Strict security
  requirement:** all remediation fields are untrusted model output — render and copy as plain text only, never pass to
  HTML parsers or `dangerouslySetInnerHTML`, never auto-execute or auto-apply diffs.
- **D8 (Mandatory security pass):** Group 7 includes a dedicated security review over the diff covering prompt-injection
  boundaries, untrusted-output rendering (no `dangerouslySetInnerHTML`), IDOR/workspace scoping across MCP and REST,
  and zero prompt/key/summary text in responses or logs.

## Events and Schema

- **Events:** None added or modified. `ci.failure_detected` → `AiEventListeners` → `ai_ci_summaries` remains the sole
  summary producer. Cross-module read uses Pattern B (`GitCiApi`), not a new event.
- **Schema:** None. Zero Flyway migrations; reads existing `ci_failed_task_links` (V39), `ci_pipelines` / `ci_failures`
  (V6/V19), and `ai_ci_summaries` (V14/V20).

## Risks / Trade-offs

- **Pre-V39 CI failures have no `ci_failed_task_links` rows** → accepted (no backfill); empty state explicitly informs
  the developer.
- **Partial batch failure when confirming checklist items** (e.g. card at 49/50 items) → panel reports exact created
  vs failed items, keeps uncreated items selected, and maps `409 CHECKLIST_LIMIT_REACHED`.
- **Reopening the modal triggers a fresh LLM call** → accepted under stateless design (D3); bounded by `AiRateLimiter`.
- **Prompt grounding excludes task description** → accepted read-only `BoardApi.TaskSummary` boundary; avoids client
  prompt-injection vector and is reflected in `caveats`.
- **Untrusted model output in UI & Markdown copy** → mitigated by strict plain-text rendering/copying, zero
  `dangerouslySetInnerHTML`, no apply/execute action, and explicit security-review gate (D8).
- **One extra MCP tool (3 → 4)** → ~75 extra tokens per agent turn; accepted for zero-ambiguity schema and byte-identical
  `lookupCiFailure`.

## Migration Plan

Additive only — zero schema changes, zero config migrations, zero data backfill:

1. Coordinator applies the 1-line `implementation(project(":gitci-api"))` edit in `backend/ai-impl/build.gradle.kts`.
2. Backend: `GitCiApi`/`GitCiService` read contract → `ai-api` DTOs/methods → shared O2 resolver + MCP
   `lookupTaskFailure` → `SuggestedFix*` + `AiChecklist*` services/controllers + `Deterministic*Responder` beans.
3. Frontend: `types/ai.ts`, `api/aiApi.ts` (30 s per-call timeout), `aiFixCommand.ts`, `TaskAiFixSection.tsx`, single
   mount in `TaskDetailModal.tsx`.
4. Docs: `docs/ARCHITECTURE.md` §5 and `docs/MCP_CLIENT_SETUP.md`.
5. Rollback: revert frontend mount or PR cleanly; zero persisted schema state to unwind.

## Open Questions

None. All decisions (D1–D8, O1–O5) are closed by the owner.
