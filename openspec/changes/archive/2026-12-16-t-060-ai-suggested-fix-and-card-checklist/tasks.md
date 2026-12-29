# Tasks

All design decisions (D1–D8, O1–O5) are closed by the owner. T-060 adds **no Flyway migration** and **no Caffeine
dependency**.

## 0. Coordinator-owned build prerequisite (Lead only — not worker-assignable)

- [x] 0.1 **[Coordinator-owned — do not assign to a coder worker]** Add `implementation(project(":gitci-api"))` to
  `backend/ai-impl/build.gradle.kts` (Pattern B read-only API dependency per O1). Run
  `cd backend && ./gradlew :verifyModuleBoundaries :ai-impl:compileJava` and confirm zero boundary violations and zero
  Gradle dependency cycles.

## 1. Git & CI task-failure read contract (`gitci-api` + `gitci-impl`, owner: Tien Lam per D1/O1)

- [x] 1.1 Add `TaskFailedCiAttempt` record (`pipelineId`, `providerRunId`, `runAttempt`, `failureId`, `logStatus`,
  `logErrorCode`, `commitSha`, `repoName`, `occurredAt`) and read-only methods
  `findLatestFailedAttemptForTask(UUID workspaceId, UUID taskId)` and
  `findLinkedFailedAttemptForTask(UUID workspaceId, UUID taskId, String pipelineId)` to
  `backend/gitci-api/src/main/java/io/devflow/gitci/api/GitCiApi.java` (retaining deprecated `findFailure`). Verify
  `./gradlew :gitci-api:compileJava`.
- [x] 1.2 Write the failing PostgreSQL Testcontainers integration tests first (e.g.
  `backend/app/src/test/java/io/devflow/gitci/internal/GitCiTaskFailureLookupIntegrationTest.java`) covering:
  - joins `ci_failed_task_links` (V39) to `ci_pipelines`, `repositories`, and `LEFT JOIN ci_failures` on
    `failure_key = 'workflow-run'` — never `ci_failures.related_task_id` (assert a row populated only in
    `related_task_id` does NOT match);
  - strict `(workspace_id, task_id)` scoping (task in another workspace returns empty);
  - **O2 chronology regression:** a newer failed run at `run_attempt = 1` wins over an older failed run at
    `run_attempt = 2` (`COALESCE(finished_at, started_at, created_at) DESC, run_attempt DESC, id DESC`);
  - selects the winning attempt BEFORE inspecting `log_status` (returns `PENDING`/`FAILED`/`PERMISSION_DENIED` newest
    attempt instead of filtering `log_status = 'READY'` and falling back to an older `READY` attempt);
  - explicit `pipelineId` matches either internal attempt UUID (`p.id`) or provider run id (`p.pipeline_id`) ONLY when
    linked to `taskId` in `workspaceId`, and returns empty for another task's `pipelineId` in the same workspace;
  - empty result when no `ci_failed_task_links` row exists (pre-V39 unbackfilled task).
- [x] 1.3 Implement both read methods in `backend/gitci-impl/src/main/java/io/devflow/gitci/internal/GitCiService.java`
  (read-only transaction, parameterized SQL) while keeping raw CI log access exclusively on
  `CiFailureLogReadRequestedEvent`. Verify `./gradlew :app:test --tests '*GitCiTaskFailureLookupIntegrationTest'`.

## 2. AI contracts, shared O2 resolver, and MCP `lookupTaskFailure` (`ai-api` + `ai-impl`)

- [x] 2.1 Add `SuggestedFixRequest` (nullable `pipelineId` ≤ 255 chars), `SuggestedFix`, `AiChecklistRequest` and
  `AiChecklistProposal` records to `backend/ai-api/src/main/java/io/devflow/ai/api/` enforcing the D3 caps (`summary`
  ≤ 600, 1–8 `steps` ≤ 300 each, nullable `diff` ≤ 20 000, `confidence` enum `LOW`/`MEDIUM`/`HIGH`, 0–5 `caveats`
  ≤ 200, 1–10 checklist items ≤ 255). Add `lookupTaskCiFailureSummary(UUID userId, UUID workspaceId, UUID taskId)`,
  `suggestedFix(...)`, and `proposeChecklist(...)` (with Javadoc stating "never writes to the board") to `AiServiceApi`,
  and wire delegations in `AiService`. Verify DTO unit tests and `./gradlew :ai-api:test`.
- [x] 2.2 Write failing tests first for the shared O2 task-failure summary resolver (`TaskCiSummaryResolver` in
  `backend/ai-impl/src/test/java/io/devflow/ai/internal/ci/`) covering:
  - membership checked BEFORE calling `GitCiApi` (`WorkspaceMembershipChecker.requireMember` → 403 / 503 with zero
    GitCI or repository interactions);
  - exact internal attempt id read (`CiSummaryRepository.findByWorkspaceIdAndPipelineId` only): **regression test**
    proving an older attempt's stored summary under the same `provider_run_id` is NEVER returned when the newer attempt
    has no summary;
  - stored summary IS returned even when `log_status = 'EXPIRED'`;
  - missing summary classification: `PENDING`/`FETCHING`/`RETRY_WAIT` → `NOT_FOUND` ("still being processed, retry");
    `READY` → `NOT_FOUND` ("being summarized, retry"); `FAILED`/`PERMISSION_DENIED`/`UNAVAILABLE`/`EXPIRED`/`LEGACY`/null
    → `NOT_FOUND` naming the terminal reason ("will not appear");
  - unlinked/foreign task on MCP path → `NOT_FOUND` with pre-V39 guidance and **zero** `BoardApi.findTask` calls (O4);
  - `GitCiApi` runtime failure → fail-closed `503` / `UNAVAILABLE`.
- [x] 2.3 Implement the shared O2 resolver and register `lookupTaskFailure(workspaceId, taskId)` on
  `McpToolConfig.DevflowMcpTools` (`workspaceId` and `taskId` both required UUID strings), leaving
  `lookupCiFailure(workspaceId, pipelineId)` **byte-identical**. Verify unit tests in `ai-impl` and add SSE integration
  tests to `backend/app/src/test/java/io/devflow/ai/McpServerIntegrationTest.java` for `lookupTaskFailure` (summarized
  task, newer attempt 1 beats older attempt 2, rerun without summary does not return attempt 1, transient vs terminal
  `NOT_FOUND`, foreign task → `NOT_FOUND`, non-member → `FORBIDDEN`, invalid UUID → `INVALID_INPUT`), confirming
  `lookupCiFailureServesOnlyTheCallersWorkspace` passes untouched.

## 3. Suggested-fix REST service, controller and tests (`ai-impl` + `app`)

- [x] 3.1 Write failing tests first in `backend/ai-impl/src/test/java/io/devflow/ai/internal/fix/` covering:
  - omitted/blank `pipelineId` resolves newest linked attempt via shared O2 resolver;
  - explicit linked `pipelineId` resolves that exact attempt;
  - explicit `pipelineId` belonging to a *different* task in the same workspace returns `404 CI_SUMMARY_NOT_FOUND` with
    zero model calls (O5);
  - transient vs terminal missing summary returns `404 CI_SUMMARY_NOT_FOUND` with accurate fixed detail and zero model
    calls;
  - unknown task → `404 TASK_NOT_FOUND`; existing task in foreign workspace → `403 WORKSPACE_ACCESS_DENIED` (O4);
    unavailable membership → `503 MEMBERSHIP_CHECK_UNAVAILABLE`;
  - rate limit exhausted → `429 AI_RATE_LIMITED` + `Retry-After`; malformed output after retries → `502 AI_OUTPUT_INVALID`;
    provider unavailable → `503 AI_PROVIDER_UNAVAILABLE`; archived board (`TaskContext.active == false`) still returns
    a suggestion.
- [x] 3.2 Add `AiFeature.SUGGESTED_FIX` (`"suggested_fix"`), `devflow.ai.suggested-fix` properties
  (`max-output-tokens` 2048, `max-output-attempts` 2), `SuggestedFixPrompts` (system prompt + random boundary
  delimiters around summary), `DeterministicSuggestedFixResponder`, `SuggestedFixValidator` (normalize, cap,
  reject-not-truncate, control-character sanitization), and `SuggestedFixService`. Verify with
  `./gradlew :ai-impl:test --tests 'io.devflow.ai.internal.fix.*'`.
- [x] 3.3 Add `SuggestedFixController` (`POST /api/v1/ai/tasks/{taskId}/suggested-fix`,
  `@RequestBody(required = false) @Valid SuggestedFixRequest`, `AiActorProvider.requireUserId()`) and MockMvc
  integration tests in `backend/app/src/test/java/io/devflow/ai/SuggestedFixApiIntegrationTest.java` asserting full
  response shape, echoed ids, optional vs explicit `pipelineId` verification, O4 403/404 behaviour, and that no
  response body or log line leaks prompt text, API keys, or CI summary content. Verify with
  `./gradlew :app:test --tests 'io.devflow.ai.SuggestedFixApiIntegrationTest'`.

## 4. AI checklist proposal service, controller and tests (`ai-impl` + `app`)

- [x] 4.1 Write failing tests first in `backend/ai-impl/src/test/java/io/devflow/ai/internal/fix/`: valid 1–10 items,
  0 items → rejected, 11 items → rejected, 256-char item → rejected, trimmed 255-char item → accepted, archived task
  (`TaskContext.active == false`) → `409 TASK_ARCHIVED`, unknown task → `404 TASK_NOT_FOUND`, foreign-workspace task →
  `403 WORKSPACE_ACCESS_DENIED`, rate limit → `429 AI_RATE_LIMITED`, and zero board write collaborators.
- [x] 4.2 Add `AiFeature.AI_CHECKLIST` (`"ai_checklist"`), `devflow.ai.ai-checklist` properties, `AiChecklistPrompts`,
  `DeterministicAiChecklistResponder`, `AiChecklistValidator`, `AiChecklistService`, and `AiChecklistController`
  (`POST /api/v1/ai/tasks/{taskId}/checklist`). Extend `SuggestedFixApiIntegrationTest` with checklist proposal cases,
  archived `409`, zero leakage, and an end-to-end confirm-and-persist check posting proposed items to
  `POST /api/v1/tasks/{taskId}/checklist-items` (including `409 CHECKLIST_LIMIT_REACHED` at the 51st item). Verify with
  `./gradlew :app:test --tests 'io.devflow.ai.SuggestedFixApiIntegrationTest'`.

## 5. Frontend API client, copy helpers, `TaskAiFixSection` and single mount (`frontend`)

- [x] 5.1 Add `frontend/src/types/ai.ts` and `frontend/src/api/aiApi.ts` with `requestSuggestedFix(request, taskId,
  options?)` (optional `pipelineId`) and `requestAiChecklist(request, taskId, options?)`, `AbortSignal` support, and a
  **30 s per-call timeout** applied only to these two AI calls — do NOT modify `REQUEST_TIMEOUT_MS` (10 000 ms) in
  `frontend/src/auth/AuthProvider.tsx` or `frontend/src/api/authApi.ts`. Keep status 0 retryable. Verify with
  `frontend/src/api/aiApi.test.ts` (success, ProblemDetail code/`retryAfterSeconds`, 30 s timeout override, abort,
  malformed body).
- [x] 5.2 Add `frontend/src/components/board/aiFixCommand.ts` exporting:
  - `buildMcpCommand(workspaceId: string, taskId: string): string` →
    `lookupTaskFailure(workspaceId="<workspaceId>", taskId="<taskId>")` (two non-nullable parameters, no nullable
    `providerRunId?`/`pipelineId` branching);
  - `formatRemediationMarkdown(fix: SuggestedFix): string` → plain-text Markdown (`summary`, numbered `steps`, fenced
    `diff` when present, `caveats`, treated strictly as untrusted plain text);
  - `copyText(text: string)` → `navigator.clipboard.writeText` with hidden `textarea` + `document.execCommand('copy')`
    fallback and discriminated `manual` result.
  Verify with Vitest: 3 MCP command/clipboard cases (command shape, clipboard success, clipboard refused → manual
  field) + 1 remediation Markdown formatting/copy case.
- [x] 5.3 Write `frontend/src/components/board/TaskAiFixSection.test.tsx` first, then implement
  `TaskAiFixSection.tsx`:
  - states: loading (no layout jump), empty (distinguishing no post-V39 linked failure vs transient
    processing/summarizing vs terminal failure), diff-first / steps-fallback result (strictly plain text, zero
    `dangerouslySetInnerHTML`, no auto-apply), and mapped error + retry preserving unsaved task edits;
  - primary copy button emitting `lookupTaskFailure(workspaceId="…", taskId="…")` (worded as a convenience without
    implying it is mandatory, since agents can resolve task ids via `getMyTasks`) + manual selectable field on clipboard
    refusal;
  - secondary copy button copying the remediation as plain-text Markdown (D7, untrusted plain text only);
  - checklist review panel (generate → checkboxes & inline edits → confirm → sequential `createTaskChecklistItem` →
    per-item partial-failure reporting including `409 CHECKLIST_LIMIT_REACHED` → `onChecklistChanged()`; disabled when
    `canEdit === false`).
  Verify with `npx vitest run src/components/board/TaskAiFixSection.test.tsx`.
- [x] 5.4 Mount `TaskAiFixSection` once in `TaskDetailModal.tsx` beside `TaskGitActivitySection` and wire
  `onChecklistChanged` to `checklistRefreshVersion`. Confirm `TaskDetailModal.tsx` grows by the import and mount only,
  and verify `npx vitest run src/components/board/TaskDetailModal.test.tsx src/components/board/TaskChecklistSection.test.tsx`.

## 6. Documentation

- [x] 6.1 Update `docs/ARCHITECTURE.md` Section 5 (AI REST routes `POST /tasks/{taskId}/suggested-fix` and
  `POST /tasks/{taskId}/checklist`, stating AI never writes checklist items; MCP tools updated from 3 to 4 adding
  `lookupTaskFailure(workspaceId, taskId)` with `lookupCiFailure` unchanged; GitCI `GitCiApi` Pattern B read method)
  and `docs/MCP_CLIENT_SETUP.md` (four tools, `lookupTaskFailure` table entry, O2 transient vs terminal `NOT_FOUND`
  guidance). Verify routes and tool names match the implemented code.

## 7. Verification and security review

- [x] 7.1 Run `cd backend && ./gradlew :verifyModuleBoundaries` and `./gradlew check` (Testcontainers with PostgreSQL 17
  enabled) and confirm green with zero boundary violations.
- [x] 7.2 Run `cd frontend && npm run lint && npm test && npm run build` and confirm all are green.
- [x] 7.3 **(D8) Security review:** Check `differential-review` availability first; if unavailable in the local
  environment (absent at Phase 1 revision), perform a documented manual security pass over the full diff focused on:
  prompt-injection boundaries (`SuggestedFixPrompts`, `AiChecklistPrompts`), output-as-untrusted rendering (zero
  `dangerouslySetInnerHTML` or HTML injection in `TaskAiFixSection` / `aiFixCommand`, no diff auto-execution),
  tenant/IDOR scoping across MCP and REST (O1, O3a, O4, O5), and zero prompt/key/summary leakage in responses or logs.
  Record any tool gap explicitly (never label a manual pass as a tool-backed `differential-review`), resolve findings,
  and rerun affected gates.
- [x] 7.4 Walk all four Trello acceptance criteria end to end against a running stack (`AI_PROVIDER=deterministic`)
  including MCP `lookupTaskFailure`, both copy controls, immediate checklist refresh, and forced provider failure
  `ProblemDetail` without modal crash. Record evidence in local verification notes / draft PR body.
- [x] 7.5 Run `openspec validate t-060-ai-suggested-fix-and-card-checklist --strict` and confirm strict-valid.

## Workflow follow-up

- Open the PR against `develop` (`gh pr create --base develop`) following `.github/pull_request_template.md`, citing
  the closed decisions (D1–D8, O1–O5) and 7.3/7.4 evidence (only after explicit owner authorization).
- Archive the change with `/openspec-archive-change` only after the PR merges into `develop` (folding `mcp-server`
  ADDED requirements and `ai-suggested-fix-and-checklist` into `openspec/specs/`).
