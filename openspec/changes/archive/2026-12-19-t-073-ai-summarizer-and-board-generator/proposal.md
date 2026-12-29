# Proposal

## Why

Long card threads and related Git activity take time to read, and starting a board from a project brief is manual. `PRODUCT_SPEC` section 5.2b promises an assistant that summarizes and scaffolds work, with AI output editable before anything is created (`docs/PRODUCT_SPEC.md:73-77`). Today AI already proposes a subtask breakdown (`backend/ai-impl/src/main/java/io/devflow/ai/internal/breakdown/TaskBreakdownService.java:48-64`), suggested fixes, and checklists (T-060), but never summarizes a card's comment thread with Git/CI history or drafts a board from a project description.

## What Changes

- Add an AI card summary (`POST /api/v1/ai/tasks/{taskId}/summary`) with one MVP **Tóm tắt** action. It resolves task context server-side, reads bounded task fields + comments via `BoardApi` and optional Git/CI summary via `GitCiApi`, fits the prompt dynamically within `AiChatGateway`'s `maxPromptChars` budget (taking all comments when they fit, or prioritizing the newest comments when exceeding the count or character budget and reporting exact coverage + `truncated`), and returns an editable 4-section structured summary (`overview`, `decisions`, `openQuestions`, `nextActions`) without writing to the board.
- Add an AI board draft generator (`POST /api/v1/ai/board-drafts`) from a project description: proposed board name, 2–6 ordered columns each with a `statusCategory` (`TODO`, `IN_PROGRESS`, `IN_REVIEW`, `DONE`), and 1–12 starter tasks referencing columns by `columnIndex`, returned strictly for human review.
- Add a Board-owned atomic save (`POST /api/v1/workspaces/{workspaceId}/boards/from-draft`) for a user-reviewed draft, preserving Board rate limiting, membership checks, `ColumnStatusCategory`, initial `TaskStatusTransitionEntity` rows, `backlogRank` initialization, audit logging, and full transaction rollback on any failure.
- Preserve retry-without-duplication on draft save via a bounded Board-owned idempotency receipt (`Idempotency-Key` header + 24h TTL `board_draft_save_receipts` table, owner-approved Option A).
- Add a review-and-save UI for both flows (loading, coverage/truncation indicator, regenerate, edit, discard, explicit save, abort on scope change, inert plain-text rendering).
- **Out of scope (MVP):** persisting or caching AI summaries/drafts, LLM tool calling or agent loops, auto-creating boards/tasks without review, cross-workspace reads, Git provider writes, changing T-060 breakdown/chat/MCP/suggested-fix/checklist contracts, and post-MVP comment selection modes (sorting by `THUMBS_UP` / `👍`, oldest-first, or date range — deferred until real demand).

## Acceptance Criteria — [T-073](https://trello.com/c/dWcJRSiY/79-t-073-build-ai-card-comment-summarizer-ai-board-generator-from-prompt)

- Người dùng có thể yêu cầu tóm tắt task có comment thread dài và nhận kết quả dễ đọc.
- Tóm tắt có thể kết hợp lịch sử Git liên quan khi dữ liệu đó được cung cấp.
- Prompt mô tả dự án tạo được board với cột và task khởi đầu.
- Kết quả board do AI tạo được xem xét trước khi người dùng lưu vào workspace.

## Capabilities

### New Capabilities

- `ai-task-summary-and-board-generation`: Reviewed AI summaries of a card's thread and Git/CI context, reviewed AI drafts of a board's columns (with status categories) and starter tasks, and Board-owned atomic draft persistence.

### Modified Capabilities

- None; existing breakdown, chat, suggested-fix, checklist, and MCP contracts keep their behaviour.

## Impact

- **Coordinator (Tien Lam):** Owns all `-api` additions (`ai-api`, `board-api`, `gitci-api`), test-double sync (`TestBoardDirectory`, `TestGitCiDirectory`), Gradle/boundary verification, cross-module app integration tests, and one small Board-owned Flyway migration (`V<next free>__board_draft_save_idempotency.sql`, version resolved from `origin/develop` at apply time, never hardcoded in the plan) for retry idempotency. AI itself persists nothing.
- **`board` (Xuan Le):** Bounded read-only `BoardApi.findTaskCommentThread` (with task fields + `AuthApi.findUsers` display names) and atomic `POST /api/v1/workspaces/{workspaceId}/boards/from-draft` save (`AGENTS.md:17-21`).
- **`gitci` (Xuan Le):** Shared workspace+task-scoped internal query helper (dialect-safe `SET LOCAL statement_timeout`) backing both existing HTTP read and `GitCiApi.findTaskGitSummaries` without reading `SecurityContextHolder` or consuming HTTP GitCI quota (`AGENTS.md:17-21`).
- **`ai` (Tien Lam):** Task summary & board draft services, dynamic prompt budgeter, shared input sanitizer, internal LLM draft vs public response DTO mapping, `AiProperties` output-token/attempt configs, `DeterministicResponder` beans, and metrics (`AGENTS.md:17-21`).
- **Frontend (Tien Lam):** Single-owner edits to `frontend/src/api/aiApi.ts` (`AI_REQUEST_TIMEOUT_MS`), `frontend/src/types/ai.ts`, `frontend/src/api/boardApi.ts` (`Idempotency-Key`), and the summary/board-draft review components (`docs/IMPLEMENTATION_PLAN.md:351`).
- **Baseline:** T-060 (`528a8b7`) is already merged on `origin/develop` (`e6ad9ea`); `AiServiceApi`, `McpToolConfig`, and `GitCiApi` are extended additively only.
