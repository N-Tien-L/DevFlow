# Tasks

## Lane Plan & Dependency Map

| Lane | Owner | Task IDs | Depends on | Allowed edit globs | Parallelizable? |
|---|---|---|---|---|---|
| **L0 — Coordinator (Approval, `-api`, Test Doubles, Board Migration)** | Coordinator (Tien Lam) | `1.1–1.4` | Owner approval (`1.1`) | `backend/ai-api/**`, `backend/board-api/**`, `backend/gitci-api/**`, `backend/ai-impl/src/test/java/io/devflow/ai/internal/support/TestBoardDirectory.java`, `backend/ai-impl/src/test/java/io/devflow/ai/internal/support/TestGitCiDirectory.java`, `backend/app/src/main/resources/db/migration/V*__board_draft_save_idempotency.sql`, `backend/app/src/test/java/io/devflow/board/schema/**` | Must finish first (serial) |
| **L1 — Board Read & Atomic Draft Save** | Xuan Le | `2.1–2.4` | `L0` | `backend/board-impl/src/**` | Parallel with `L2`, `L3`, `L4` |
| **L2 — GitCI Internal Read Separation** | Xuan Le | `3.1–3.2` | `L0` | `backend/gitci-impl/src/**` | Parallel with `L1`, `L3`, `L4` |
| **L3 — AI Task Summary & AI Board Draft (Merged AI Lane)** | Tien Lam | `4.1–4.5` | `L0` | `backend/ai-impl/src/main/**`, `backend/ai-impl/src/test/**` (excl. coordinator-owned `TestBoardDirectory.java` & `TestGitCiDirectory.java`), `backend/app/src/main/resources/application.yml` *(only if Coordinator delegates config keys; default Coordinator-reviewed)* | Parallel with `L1`, `L2`, `L4` |
| **L4 — Frontend Review UI & Clients** | Tien Lam | `5.1–5.2` | `L0` (frozen REST/DTO contract) | `frontend/src/**` | Parallel with `L1`, `L2`, `L3` |
| **L5 — Coordinator Cross-Module Integration, Gates & Fresh Review** | Coordinator (Tien Lam) | `6.1–6.4` | `L1–L4` | `backend/app/src/test/**`, `backend/app/src/main/resources/application.yml`, `openspec/changes/t-073-ai-summarizer-and-board-generator/**` | Serial after all worker lanes integrate |

**Why AI summary and AI board draft are merged into one lane (`L3`):** Both touch `AiService` (`implements AiServiceApi`), `AiFeature`, `AiProperties`, the shared `AiTextSanitizer`, and `DeterministicResponder` registration. Running them in a single owner's lane (Tien Lam) prevents merge conflicts on shared AI wiring; if split later, they must run serially.

**Worker scope rules (`devflow-apply`):**
- Workers MUST NOT edit build files (`*.gradle.kts`, `package.json`, lockfiles), Flyway migrations, `:common`, or any `-api` module (`ai-api`, `board-api`, `gitci-api`). Coordinator owns all `-api` files, `application.yml` defaults (or reviews diff in L0/L5), and shared test doubles (`TestBoardDirectory`, `TestGitCiDirectory`).
- **Cross-ticket overlap with T-064 (`feature/T-064-workspace-settings-and-audit-log-ui`):** Both tickets live in separate worktrees and touch `BoardApi` (`board-api`), `BoardService` (`board-impl`), `TestBoardDirectory` (`ai-impl` tests), `backend/app/src/test/**`, and Flyway migrations (`V<next free>`). **Recommended integration order:** Merge whichever finishes first into `develop`, then rebase the second branch onto `origin/develop` before its final integration lane (T-073 `L5` / T-064 `L7`), renumbering the second Flyway migration and reconciling additive methods on `BoardApi` and `TestBoardDirectory`.
- **Local port constraint:** Run only one local Docker Compose / `bootRun` stack at a time (ports 8080/5432).
- **Model selection policy (`AGENTS.md` Section 8):** Recommend per-lane models at dispatch time based on complexity/risk (high-reasoning model for L0/L1/L3/L5 contract design, atomic idempotency, prompt security, and fresh reviewer; mid-tier model for bounded L2/L4 slices) and record actual runtime model IDs only once dispatched.

---

## L0 — Coordinator Only: Final Plan Sign-Off, Frozen Contracts, `-api`, Test Doubles & Board Migration

- **Owner:** Coordinator (Tien Lam) | **Depends on:** Final owner plan sign-off (`1.1`)
- **Input contracts:** `proposal.md`, `specs/ai-task-summary-and-board-generation/spec.md`, `design.md`
- **Allowed globs:** `backend/ai-api/**`, `backend/board-api/**`, `backend/gitci-api/**`, `backend/ai-impl/src/test/java/io/devflow/ai/internal/support/TestBoardDirectory.java`, `backend/ai-impl/src/test/java/io/devflow/ai/internal/support/TestGitCiDirectory.java`, `backend/app/src/main/resources/db/migration/V*__board_draft_save_idempotency.sql`, `backend/app/src/test/java/io/devflow/board/schema/**`, `backend/app/src/main/resources/application.yml`
- **Narrow check:** `cd backend && ./gradlew :verifyModuleBoundaries :ai-api:test :board-api:test :gitci-api:test :ai-impl:compileTestJava` + PG17 migration test
- **Done criteria:** Final owner sign-off logged against updated artifact hashes; all additive `-api` methods and DTOs compile with zero cross-`-api` dependencies; T-060 signatures untouched; `TestBoardDirectory` and `TestGitCiDirectory` compile cleanly; PG17 migration test passes.

- [x] 1.1 **Owner final sign-off gate (blocking before dispatch):** Record final owner sign-off against the updated artifact hashes locking the 4 resolved decisions: (a) **Retry idempotency = Option A** (`board_draft_save_receipts` 24h table + `Idempotency-Key` + one Board Flyway migration), (b) **Archived task/board summary = Reject `409 TASK_ARCHIVED`** (after membership check), (c) **AI rate limit = Shared per-user `AiRateLimiter` bucket** (aligned with T-084 Billing), and (d) **Unplannable description = `plannable=false` -> `400 AI_DESCRIPTION_UNPLANNABLE`** (with prompt guidance keeping terse legitimate briefs plannable).
- [x] 1.2 **Re-read T-060 surfaces & add frozen `-api` contracts:** Re-read `AiServiceApi.java`, `McpToolConfig.java`, and `GitCiApi.java` on `origin/develop` and preserve `suggestedFix`, `proposeChecklist`, and `lookupTaskFailure` verbatim (`D10`). Add additive methods and DTOs in `ai-api` (`AiServiceApi.summarizeTask`, `AiServiceApi.proposeBoardDraft`, `TaskSummaryRequest`, `TaskSummaryProposal`, `TaskSummaryGitContext`, `TaskSummarySelectionStrategy`, `BoardDraftRequest`, `BoardDraftProposal`, `ProposedBoardColumn`, `BoardDraftColumnCategory`, `ProposedBoardTask`), `board-api` (`BoardApi.findTaskCommentThread`, `TaskCommentThread`, `TaskCommentExcerpt`, `CreateBoardFromDraftRequest`, `DraftColumnInput`, `DraftTaskInput`), and `gitci-api` (`GitCiApi.findTaskGitSummaries`). Update `TestBoardDirectory.java` and `TestGitCiDirectory.java`. Verify `./gradlew :verifyModuleBoundaries` (`AGENTS.md:44-53`).
- [x] 1.3 **Confirm Gradle dependencies & `application.yml` defaults:** Confirm `:ai-impl` already depends on `:board-api` and `:gitci-api` (`backend/ai-impl/build.gradle.kts:5-11`) and `:board-impl` already depends on `:auth-api`; verify via `./gradlew :ai-impl:dependencies :board-impl:dependencies`. Add `devflow.ai.task-summary` (`max-output-tokens: 1024`, `max-output-attempts: 2`) and `devflow.ai.board-draft` (`max-output-tokens: 2048`, `max-output-attempts: 2`) defaults in `backend/app/src/main/resources/application.yml`.
- [x] 1.4 **Add Board idempotency migration & PG17 schema test:** Resolve `max(origin/develop)` at apply time (never hardcode a version in this plan; currently `V41` on `e6ad9ea`) and add `V<next free>__board_draft_save_idempotency.sql` creating `board_draft_save_receipts(workspace_id, actor_id, idempotency_key, request_fingerprint, board_id REFERENCES boards(id) ON DELETE CASCADE, created_at, expires_at)` with `PRIMARY KEY (workspace_id, actor_id, idempotency_key)` and `expires_at` index, plus a PG17 Testcontainers migration test.

---

## L1 — Board Read & Atomic Draft Save

- **Owner:** Xuan Le | **Depends on:** `L0`
- **Input contracts:** Frozen `BoardApi.findTaskCommentThread`, `CreateBoardFromDraftRequest`, `ColumnStatusCategory`, `board_draft_save_receipts` idempotency contract
- **Allowed globs:** `backend/board-impl/src/**`
- **Narrow check:** `cd backend && ./gradlew :board-impl:test`
- **Done criteria:** Comment-thread read returns task fields + newest-first comments with `AuthApi` display names (no emails, fail-open fallback); atomic draft save preserves `BoardRateLimiter`, `ColumnStatusCategory`, `TaskStatusTransitionEntity`, `backlogRank`, audit events, full rollback, and idempotency replay/conflict behaviour.

- [x] 2.1 **TDD — Comment-thread read tests:** Write failing H2 and PG17 tests for `BoardService.findTaskCommentThread`: workspace isolation (foreign workspace returns empty), unknown task returns empty, task title/description/status/active returned, empty thread, `200`-comment cap + `totalCommentCount` + `truncated` flag, deterministic `createdAt DESC, id DESC` tie-breaking, batch `AuthApi.findUsers` display names without email, `DeletedUser.ID` -> `DeletedUser.DISPLAY_NAME`, fail-open fallback to `"Thành viên"` on `AuthApi` failure, and unchanged existing comment REST response (`TaskCommentService.java:53,92-114,228-243`).
- [x] 2.2 **Implement `BoardService.findTaskCommentThread`:** Inject `AuthApi` into `BoardService` and implement the bounded read-only contract without changing existing comment endpoints.
- [x] 2.3 **TDD — Atomic draft save & idempotency tests:** Write failing tests for `POST /api/v1/workspaces/{workspaceId}/boards/from-draft`: valid save creates board, ordered columns (with `ColumnStatusCategory`), ordered tasks (`columnIndex`), initial `TaskStatusTransitionEntity` rows, `backlogRank`, and audit rows in one transaction (`201 Created`); `BoardRateLimiter` `429` enforcement; invalid caps, duplicate case-insensitive column names, out-of-range `columnIndex`, and injected persistence failure at column/task step roll back to zero rows; non-member/deleted workspace refused (`403`/`404`); identical `Idempotency-Key` + same payload replays `200 OK` with same `boardId`; same key + altered payload returns `409 IDEMPOTENCY_KEY_CONFLICT`; concurrent identical retries on PG17 create only 1 board; expired receipt purge works.
- [x] 2.4 **Implement `POST /api/v1/workspaces/{workspaceId}/boards/from-draft`:** Implement controller, service, receipt repository/purge, sanitization, and transactional creation preserving all Board invariants.

---

## L2 — GitCI Internal Read Separation

- **Owner:** Xuan Le | **Depends on:** `L0`
- **Input contracts:** Frozen `GitCiApi.findTaskGitSummaries`, `TaskGitSummaryBatchResponse`
- **Allowed globs:** `backend/gitci-impl/src/**`
- **Narrow check:** `cd backend && ./gradlew :gitci-impl:test`
- **Done criteria:** Shared internal query helper strictly enforces workspace+task scope, skips PG-only `SET LOCAL statement_timeout` on H2 while running it on PostgreSQL, leaves HTTP GitCI endpoints/quotas unchanged, and `GitCiApi.findTaskGitSummaries` never reads `SecurityContextHolder` or consumes `GitCiReadRateLimiter`.

- [x] 3.1 **TDD — GitCI internal read & isolation tests:** Write failing H2 and PG17 Testcontainers tests for `GitCiApi.findTaskGitSummaries`: same-workspace task returns typed commit/PR/CI fields; foreign-workspace task returns empty `items`; unlinked task returns empty; batch > 50 rejected; `SecurityContextHolder` empty does not fail; calling `GitCiApi.findTaskGitSummaries` repeatedly does NOT consume `GitCiReadRateLimiter` quota; PostgreSQL branch executes `SET LOCAL statement_timeout = '3s'` cleanly while H2 branch skips it; existing HTTP `GitCiReadController` auth/quota behaviour remains unchanged (`GitCiReadService.java:137-148,487-527`).
- [x] 3.2 **Extract `GitCiTaskSummaryQuery` and wire `GitCiService`:** Extract the pure workspace+task SQL read helper from `GitCiReadService`, guard `SET LOCAL statement_timeout` by PostgreSQL database product check, keep HTTP auth/membership/rate-limit in `GitCiReadService.getTaskSummaries`, and wire `GitCiService.findTaskGitSummaries` to the shared helper.

---

## L3 — AI Task Summary & AI Board Draft (Merged AI Lane)

- **Owner:** Tien Lam | **Depends on:** `L0`
- **Input contracts:** Frozen `AiServiceApi`, `ai-api` DTOs, `BoardApi.findTaskCommentThread`, `GitCiApi.findTaskGitSummaries`, `AiProperties` (`maxPromptChars`, `maxOutputTokens`, `maxOutputAttempts`)
- **Allowed globs:** `backend/ai-impl/src/main/**`, `backend/ai-impl/src/test/**` (excluding coordinator-owned `TestBoardDirectory.java` and `TestGitCiDirectory.java`)
- **Narrow check:** `cd backend && ./gradlew :ai-impl:test`
- **Done criteria:** Both AI endpoints, dynamic prompt budgeter, shared sanitizer, split internal/public DTO validators, `DeterministicResponder` beans, metrics, and adversarial injection tests pass with zero repository writes or board events.

- [x] 4.1 **TDD — Shared sanitizer & dynamic prompt budgeter tests:** Write failing tests for `AiTextSanitizer` (HTML stripping, ASCII control stripping preserving `\n`/`\t`, `\p{Cf}` / bidi / Unicode tag stripping, `256`-char single-token cap) and `TaskSummaryPromptBudgeter` (all comments fit -> `ALL` & `truncated=false`; >200 comments or >`maxPromptChars` -> `NEWEST_FIRST` selecting newest `createdAt DESC, id DESC`, rendered `createdAt ASC, id ASC`, `truncated=true`; single 5,000-code-point comment trimmed without triggering `AI_PROMPT_TOO_LARGE`; final `systemPrompt.length() + userPrompt.length() <= maxPromptChars` invariant).
- [x] 4.2 **TDD — Task summary service & controller tests:** Write failing tests for `POST /api/v1/ai/tasks/{taskId}/summary`: uniform `403 WORKSPACE_ACCESS_DENIED` on missing task, non-member, or mismatched optional `workspaceId` (without calling `findTaskCommentThread`, `findTaskGitSummaries`, or LLM); `409 TASK_ARCHIVED` when an authorized member targets an archived task/board (while non-members still get `403`); `400 AI_SUMMARY_NO_INPUT` when 0 comments and no Git context; optional Git/CI context projection without GitCI quota use; model attempting to spoof counts/flags ignored because server fills public DTO; schema-violating output retried up to `maxOutputAttempts` then `502 AI_INVALID_RESPONSE`; `429` shared per-user rate limit with zero LLM call; timeout/circuit-breaker `503`; adversarial prompt-injection comments ignored; zero writes/events.
- [x] 4.3 **TDD — Board draft service & controller tests:** Write failing tests for `POST /api/v1/ai/board-drafts`: valid draft (2–6 unique columns with valid `BoardDraftColumnCategory`, 1–12 tasks with valid `columnIndex`), terse legitimate brief (e.g. `"Todo app"`) stays `plannable=true`, max-size 6-column/12-task draft fitting within `maxOutputTokens = 2048`, blank or >4,000-char description (`400 VALIDATION_ERROR`), `plannable=false` (`400 AI_DESCRIPTION_UNPLANNABLE` without retry), duplicate/blank columns or out-of-range `columnIndex` retried then `502`, foreign workspace (`403`), adversarial prompt-injection brief, and zero board writes.
- [x] 4.4 **Implement AI summary, board draft, config & `DeterministicResponder` beans:** Implement `AiTextSanitizer`, `TaskSummaryPromptBudgeter`, `TaskSummaryPrompts`, `TaskSummaryValidator`, `TaskSummaryService`, `TaskSummaryController`, `BoardDraftPrompts`, `BoardDraftValidator`, `BoardDraftService`, `BoardDraftController`, `AiProperties.TaskSummary`, `AiProperties.BoardDraft`, `AiFeature` tags, `DeterministicTaskSummaryResponder`, `DeterministicBoardDraftResponder`, and wire `AiService` (`implements AiServiceApi`).
- [x] 4.5 **Verify offline deterministic mode & metrics hygiene:** Verify `AI_PROVIDER=deterministic` produces valid JSON for both endpoints and `AiMetrics` records outcome/duration without logging prompt text, comment bodies, or user identifiers.

---

## L4 — Frontend Review UI & Clients

- **Owner:** Tien Lam | **Depends on:** `L0` (frozen REST/DTO contracts)
- **Input contracts:** Frozen REST schemas for `POST /api/v1/ai/tasks/{taskId}/summary`, `POST /api/v1/ai/board-drafts`, `POST /api/v1/workspaces/{workspaceId}/boards/from-draft` (`Idempotency-Key`), `ProblemDetail` mapping
- **Allowed globs:** `frontend/src/**`
- **Narrow check:** `cd frontend && npm run lint && npm test && npm run build`
- **Done criteria:** Single-owner `aiApi.ts` / `types/ai.ts` / `boardApi.ts` clients with runtime validation and `AbortSignal`; single MVP **Tóm tắt** trigger with coverage/truncation banner; board draft review modal/panel with `ColumnStatusCategory` selector, edit/regenerate/discard/explicit save, `Idempotency-Key` reuse on Retry and regeneration on edit, inert plain-text rendering, and navigation to created board.

- [x] 5.1 **TDD — Vitest tests for API parsers & review flows:** Write failing Vitest tests for `frontend/src/types/ai.ts` runtime parsers, `frontend/src/api/aiApi.ts` (`AI_REQUEST_TIMEOUT_MS` + `AbortSignal`), `frontend/src/api/boardApi.ts` (`Idempotency-Key`), summary panel (single **Tóm tắt** button, coverage banner `"Tóm tắt dựa trên X/Y bình luận, ưu tiên bình luận mới nhất"` + partial-coverage note when `truncated=true`, optional Git/CI display, editable plain-text fields, inert rendering of HTML/scripts), and board draft flow (edit board name, column name, `statusCategory`, task title/description/column; regenerate; discard; failure preserving edits + Retry reusing same `Idempotency-Key`; edit generating new `Idempotency-Key`; scope switch aborting in-flight request; successful save navigating to created board).
- [x] 5.2 **Implement frontend clients & review UI:** Implement `summarizeTask` and `proposeBoardDraft` in `frontend/src/api/aiApi.ts`, response parsers in `frontend/src/types/ai.ts`, `createBoardFromDraft` in `frontend/src/api/boardApi.ts`, task summary review panel, and workspace board-draft generator/review UI (`frontend/src/api/aiApi.ts`, `frontend/src/api/boardApi.ts:100-425`, `.agents/skills/frontend-dev/SKILL.md:37-49`).

---

## L5 — Coordinator Cross-Module Integration, Verification Gates & Fresh Review

- **Owner:** Coordinator (Tien Lam) | **Depends on:** `L1–L4` merged/integrated and reviewed by Coordinator
- **Input contracts:** Integrated worktree, `devflow-apply` gates
- **Allowed globs:** `backend/app/src/test/**`, `openspec/changes/t-073-ai-summarizer-and-board-generator/**`
- **Narrow check:** Full backend + frontend + OpenSpec gates below
- **Done criteria:** All cross-module app integration tests green on H2 and PG17, all gates pass, fresh reviewer & AI security review pass with zero unresolved blockers/majors, and all checkboxes verified.

- [x] 6.1 **Cross-module app integration tests (`backend/app/src/test/**`):** Add end-to-end tests exercising: (a) authenticated member summarizing a real card with comments + linked Git/CI records via `DeterministicChatModel` (verifying zero GitCI quota consumption and no DB writes), (b) cross-workspace uniform `403` isolation, (c) generating a board draft -> editing -> saving via `POST /api/v1/workspaces/{workspaceId}/boards/from-draft` -> verifying board/columns/categories/tasks/transitions/ranks + idempotent retry replay & conflict on PG17 Testcontainers, and (d) verifying T-060 endpoints (`suggestedFix`, `proposeChecklist`, `lookupTaskFailure`) remain green.
- [x] 6.2 **Backend & frontend verification gates:** Run `cd backend && ./gradlew :verifyModuleBoundaries && ./gradlew check` (H2 + PG17 Testcontainers where applicable); run `cd frontend && npm run lint && npm test && npm run build`; exercise summary and board-draft save in a browser at desktop and mobile widths (running only one local stack on ports 8080/5432).
- [x] 6.3 **Fresh `devflow-reviewer` & AI security review:** Run a fresh independent reviewer pass per `devflow-apply` plus focused security review (`differential-review`) covering IDOR / cross-workspace oracle prevention, prompt injection & sanitizer bypasses, output-cap enforcement, `Idempotency-Key` replay/conflict safety, and T-060 non-regression.
- [x] 6.4 **OpenSpec & completeness check:** Run `openspec validate t-073-ai-summarizer-and-board-generator --strict`, re-check rebase against `origin/develop` (and Flyway migration numbering if T-064 merged first), verify all 4 Trello acceptance criteria and all implementation tasks are complete.

## Workflow follow-up

- PR creation against `develop` (`gh pr create --base develop`), merge, Trello updates, and `/openspec-archive-change` are separate coordinator actions after owner approval and implementation; they do not count toward task checkbox progress.
