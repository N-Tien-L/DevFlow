# Proposal

Trello: [T-060](https://trello.com/c/49s97CyY/85-t-060-build-ai-suggested-fix-ui-1-click-mcp-fix-flow-ai-card-checklist) (`6b1cd827035fe03c90cd2d69`) — T-060: Build AI Suggested Fix UI, 1-Click MCP Fix Flow & AI Card Checklist.

## Why

A developer whose task is linked to a failed CI run can already see the stored likely-cause summary
(`ai_ci_summaries`) and, from an IDE agent, look up a run by its provider run id over MCP. Between reading that
summary and applying a fix they still hand-write the agent prompt, look up run ids manually, and break the fix into
checklist items by hand. T-060 closes that loop: surface a bounded remediation suggestion in the task detail modal,
hand the current task's exact MCP command (or the remediation itself) to an IDE agent in one click, and turn the same
context into real checklist items after the user reviews them.

### Acceptance criteria from Trello (verbatim)

> 1. TaskDetailModal hiển thị gợi ý fix của AI cho task gắn CI failure, có trạng thái loading, empty và lỗi rõ ràng.
> 2. Nút copy MCP command tạo đúng chuỗi `lookupCiFailure(...)` với tham số của task hiện tại và copy chính xác vào clipboard.
> 3. Nút "Generate AI checklist" tạo checklist thật trong card và checklist xuất hiện ngay trong TaskDetailModal.
> 4. Không lộ API key/prompt nội bộ; khi LLM lỗi hoặc timeout, client nhận `ProblemDetail` 4xx/5xx thân thiện và UI không crash.

Ticket technical notes, restated as constraints:

- Remediation renders as a unified diff when one is available, otherwise as step-by-step instructions, with loading,
  empty and error states in `TaskDetailModal`.
- The copy control produces the exact one-line MCP command for the current task and copies it via the clipboard API
  with a fallback.
- "Generate AI checklist" produces real card checklist items after user review and the UI refreshes immediately.
- Internal prompts and API keys never reach the client; LLM failures map to a friendly RFC 7807 `ProblemDetail` with
  `ai` module timeout and retry.

### MCP tool name alignment (closed owner decision O3)

A new, dedicated MCP tool `lookupTaskFailure(workspaceId, taskId)` is registered alongside the existing
`lookupCiFailure(workspaceId, pipelineId)`, leaving `lookupCiFailure` byte-identical and keeping `workspaceId` required
on both tools as an IDOR guard. Criterion 2 asks for a copy button carrying the current task's parameters; after O3
the copied command `lookupTaskFailure(workspaceId="…", taskId="…")` literally carries the current task's `workspaceId`
and `taskId`, making the handoff faithful to the task context without breaking existing `lookupCiFailure` callers or
accepting ambiguous optional parameters. The ticket's literal `lookupCiFailure(taskId=..., failureId=...)` shape is
deliberately not implemented; the tool-name difference and its rationale are documented in `design.md` (O3).

## What Changes

- **Git & CI synchronous read contract (O1, O2):** Add a read-only, workspace-scoped lookup on `GitCiApi` (implemented
  in `gitci-impl`) that resolves a task's linked failed CI attempts through `ci_failed_task_links` (V39) joined to
  `ci_pipelines`, `repositories`, and the aggregate `workflow-run` row in `ci_failures` — never `ci_failures.related_task_id`.
  `ai-impl` adds `implementation(project(":gitci-api"))` (coordinator-owned build edit).
- **Exact-attempt summary resolver with transient/terminal status (O2):** Add a shared resolver in `ai-impl` that picks
  the newest linked failed attempt by attempt chronology (`COALESCE(finished_at, started_at, created_at) DESC`, then
  attempt, then stable id — never global `run_attempt DESC`), checks `ai_ci_summaries` by exact internal attempt id
  (`pipeline_id`) first so an older attempt's summary is never returned for a newer rerun, and when absent classifies
  the attempt's `log_status` into retryable processing/summarizing vs terminal non-availability.
- **New MCP tool `lookupTaskFailure(workspaceId, taskId)` (O3, O4):** Register a fourth tool on `McpToolConfig` backed
  by the shared O2 resolver. `lookupCiFailure(workspaceId, pipelineId)` and its integration test remain byte-identical.
- **Suggested-fix REST endpoint (O4, O5, D3, D4):** Add `POST /api/v1/ai/tasks/{taskId}/suggested-fix` with optional
  `{ "pipelineId": "…" }` body. Absent `pipelineId` resolves the task's newest failed attempt via the O2 resolver;
  present `pipelineId` verifies the run is actually linked to `{taskId}` in the task's workspace before reading its
  exact attempt summary (closing cross-task mismatch). Returns a bounded structured remediation (`summary`, `steps[]`,
  nullable unified `diff`, `confidence`, `caveats[]`) plus echoed identifiers. Stateless, no board write, no cache, no
  migration.
- **Checklist proposal REST endpoint (D2, D3, D4):** Add `POST /api/v1/ai/tasks/{taskId}/checklist` returning a
  reviewable proposal of 1–10 items (1–255 chars each). Never writes board rows; the UI persists confirmed items via
  existing `POST /api/v1/tasks/{taskId}/checklist-items` (T-065).
- **AI plumbing reuse & client timeout (D4):** Add two `AiFeature` tags (`SUGGESTED_FIX`, `AI_CHECKLIST`) on the
  existing `AiRateLimiter`, `WorkspaceMembershipChecker` (fail-closed 503), `AiChatGateway` and RFC 7807 advice. Raise
  the SPA timeout to 30 s **per call for these two AI endpoints only**, leaving global `REQUEST_TIMEOUT_MS` (10 s)
  untouched.
- **Frontend UI & two copy controls (D5, D6, D7):** Add `TaskAiFixSection.tsx` + `frontend/src/api/aiApi.ts` +
  `frontend/src/types/ai.ts`, mounted once beside `TaskGitActivitySection` in `TaskDetailModal.tsx` and refreshing via
  `checklistRefreshVersion`. Include:
  1. One-click MCP handoff copy control emitting `lookupTaskFailure(workspaceId="…", taskId="…")` (`buildMcpCommand`
     with two non-nullable args, clipboard API + `textarea`/`execCommand` fallback + manual selectable field).
  2. Secondary copy control copying the remediation as plain-text Markdown (`summary`, numbered steps, fenced diff when
     present, caveats), treated strictly as untrusted text (no HTML, no `dangerouslySetInnerHTML`, no diff execution).

**BREAKING**: none. Both REST endpoints and `lookupTaskFailure` are additive; `lookupCiFailure` is byte-identical.

## Capabilities

### New Capabilities

- `ai-suggested-fix-and-checklist`: covers the suggested-fix and checklist proposal REST endpoints, optional linked
  `pipelineId` verification, exact-attempt O2 summary resolution and transient/terminal messaging, bounded structured
  payloads, task/workspace authorization (including the documented REST vs MCP foreign-task difference), RFC 7807
  failure mapping, the two copy controls (MCP handoff command and plain-text remediation Markdown), and the
  `TaskDetailModal` states.

### Modified Capabilities

- `mcp-server`: adds an **ADDED** requirement for `lookupTaskFailure(workspaceId, taskId)` with O2 exact-attempt
  selection and transient/terminal missing-summary classification. All existing `lookupCiFailure` requirements remain
  unmodified.

Checked and deliberately left unchanged:

- `task-checklists-and-watchers` — the card write path stays on the already-shipped
  `POST /api/v1/tasks/{taskId}/checklist-items` (`backend/board-impl/src/main/java/io/devflow/board/internal/TaskChecklistController.java:40-48`).
  Its validation, 50-item cap, 255-character title cap and rate limiting do not change; the AI module never writes
  checklist rows (D2).

## Impact

| Area | Owner (AGENTS.md 1.1) | Impact |
|---|---|---|
| `gitci-api` / `gitci-impl` | Baseline: Xuan Le; **Tien Lam owns this ticket's gitci slice (D1/O1)** | Add read-only `GitCiApi` task-failure lookup method + `TaskFailedCiAttempt` DTO; implement workspace-scoped `ci_failed_task_links` query in `GitCiService`. Raw log access remains on `CiFailureLogReadRequestedEvent`. |
| `ai-api` | Tien Lam | Add `SuggestedFixRequest`, `SuggestedFix`, `AiChecklistRequest`, `AiChecklistProposal` records; add `lookupTaskCiFailureSummary`, `suggestedFix`, and `proposeChecklist` to `AiServiceApi`. |
| `ai-impl` | Tien Lam | Add `implementation(project(":gitci-api"))` (**coordinator-owned build edit**); add shared O2 task-failure summary resolver; add `lookupTaskFailure` `@Tool` on `McpToolConfig` (3 → 4 tools); add `SuggestedFixController`/`Service`/`Prompts`/`Validator`/`DeterministicSuggestedFixResponder`, `AiChecklistController`/`Service`/`Prompts`/`Validator`/`DeterministicAiChecklistResponder`, and `AiFeature.SUGGESTED_FIX` / `AI_CHECKLIST`. |
| `frontend` | Tien Lam | Add `api/aiApi.ts` (30 s per-call timeout), `types/ai.ts`, `aiFixCommand.ts` (MCP command + plain-text Markdown copy + clipboard fallback), `TaskAiFixSection.tsx` + tests; one import + mount in `TaskDetailModal.tsx`. |
| `board-api` / `board-impl` | Xuan Le (read-only use) | No change. Reuses `BoardApi.findTaskContext` / `findTask` and `POST /api/v1/tasks/{taskId}/checklist-items`. |
| Database | Tien Lam | **No migration.** Zero tables, zero columns, zero Caffeine dependency. |
| Docs | Tien Lam | Update `docs/ARCHITECTURE.md` §5 and `docs/MCP_CLIENT_SETUP.md` (3 → 4 MCP tools, `lookupTaskFailure`, AI REST routes). |

**Effort note:** Still `M`, at the top of the band (expanded by the `gitci-api` read contract, `lookupTaskFailure` MCP
tool + `mcp-server` ADDED spec, and the two copy controls). No Trello effort edit is required for T-060.

### Out of scope

- Agent-driven CI auto-fix (pushing a fix PR without a human asking): deferred by `docs/PRODUCT_SPEC.md:85-91` and
  listed "Later" at `docs/PRODUCT_SPEC.md:127`.
- Persisting generated remediation or checklist proposals server-side, Caffeine caching in `ai-impl`, or any database
  migration.
- Backfilling `ci_failed_task_links` for pipelines ingested before V39 (the empty state states that only post-V39
  linked failures are tracked).
- Modifying `lookupCiFailure(workspaceId, pipelineId)` or implementing the ticket's literal
  `lookupCiFailure(taskId=..., failureId=...)` shape.
- Editing `TaskChecklistSection`, the Board checklist write endpoint, or the Board schema.
- Streaming remediation token by token over the chat WebSocket.
- Non-English UI copy changes outside the new section (the SPA's UI copy is Vietnamese).
