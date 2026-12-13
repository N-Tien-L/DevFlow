# Design

## Context

See `proposal.md` for motivation. `BoardPage.tsx` currently renders only the Kanban lane view and filters loaded column tasks client-side via `frontend/src/board/boardFilters.ts` (`BoardFilterState`: text, assigneeId, priority, labelIds, due). `TaskManagementService` and `TaskMoveExecutor` handle single-task mutations under the Board pessimistic write lock (`findByIdForUpdate`), emit `TaskStatusChangedEvent` after commit, and broadcast STOMP invalidations via `BoardRealtimePublisher`.

## Goals / Non-Goals

**Goals:**
- Introduce a clean `BoardViewSwitcher` (`kanban` | `list`) abstraction in `BoardPage` that Wave 3 (`T-074` Timeline/Calendar) can extend without rewriting board state management.
- Persist filter presets cleanly on the server with strict `USER` vs `BOARD` visibility/role enforcement.
- Execute bulk task updates atomically inside a single bounded Board-locked transaction while still reporting per-item failures (partial success for missing/archived tasks in the selection) and coalescing STOMP broadcasts into one message.

**Non-Goals:**
- Server-side full-board search/pagination replacing Kanban hydration (workspace search already exists from T-055).
- Permanent undo history stack persisted across browser reloads.

## Decisions

### D1. Filter preset storage and scope authorization

Add Board-owned `board_filter_presets (id, board_id, owner_user_id, scope, name, criteria_json, created_at, updated_at)`.
- `scope IN ('USER', 'BOARD')`; `owner_user_id` is `NOT NULL` (creator ID, anonymized to `DeletedUser.ID` on `BOARD` presets when user deletes account; `USER` presets deleted on user account deletion in `AccountCleanupProcessor`).
- Uniqueness: case-insensitive name unique per `(board_id, owner_user_id)` for `USER` scope and per `(board_id)` for `BOARD` scope via partial unique indexes.
- Cap: max 25 `USER` presets per `(board_id, user_id)` and max 25 `BOARD` presets per `board_id`.
- `GET /api/v1/boards/{boardId}/filter-presets` and alias `GET /api/v1/boards/{boardId}/filters` return `{ boardId, presets: [...] }` containing the board's `BOARD` presets plus the authenticated caller's own `USER` presets (never leaking another user's private presets).
- `POST` and `DELETE` on `BOARD` scope require workspace role `ADMIN` or `OWNER` (resolved via `AuthApi` / `WorkspaceMembershipPermissionService`), returning `403` for regular members and generic `404` for non-members.
- `criteria_json` is validated server-side against a strict typed DTO (`BoardFilterCriteria`: `text`, `assigneeId`, `priority`, `labelIds` max 20, `due` enum, optional `issueType`, optional `blockedOnly`) and serialized canonically via Jackson (no arbitrary untrusted JSON blobs).

### D2. Bounded bulk actions under one Board write lock

`POST /api/v1/boards/{boardId}/bulk-actions` accepts `{ action: "MOVE" | "ASSIGN" | "PRIORITY" | "ARCHIVE", taskIds: List<UUID>, destinationColumnId?, assigneeId?, priority?, archived? }`.
- Validate request up front: `taskIds` non-empty, `<= 50` distinct IDs, action-specific target validated (e.g., `destinationColumnId` belongs to `boardId`, `assigneeId` is null or current workspace member via `WorkspaceMembershipPermissionService`).
- Acquire Board write lock (`findByIdForUpdate(boardId)`), verify active board & membership.
- Iterate distinct `taskIds` in deterministic request order:
  - Missing/foreign-board task -> per-item `FAILED` (`TASK_NOT_FOUND`).
  - Archived task on `MOVE`/`ASSIGN`/`PRIORITY` -> per-item `FAILED` (`TASK_ARCHIVED`).
  - `ARCHIVE` (`archived = true` or `false` restore): skip already-in-state as idempotent `SUCCEEDED`, or apply archive/restore with position normalization and column capacity check (`TASK_LIMIT_REACHED` -> per-item `FAILED`).
  - `MOVE`: delegate to `TaskMoveExecutor` (which normalizes positions, emits `TaskStatusChangedEvent` after commit, and collects dependent column IDs if crossing `DONE`).
  - `ASSIGN` / `PRIORITY`: update entity fields cleanly and flush.
- Record a concise audit entry per changed task (or bulk batch) with IDs/field names only (no PII) and emit **one** coalesced STOMP invalidation (`BoardMutationType.BOARD_BULK_MUTATED` carrying all deduplicated `affectedColumnIds` and `refresh: [TASK_LISTS, TASK_DETAIL, ARCHIVE_DRAWER]`) after commit so clients refresh affected columns once instead of 50 times!

### D3. Optimistic Undo Toast architecture

Add a lightweight `UndoToast` queue/controller inside `BoardPage`:
- Tracks the most recent undoable action (`MOVE` storing `{ taskId, fromColumnId, fromPosition, toColumnId }`, `ARCHIVE` storing `{ taskId, version }` or `{ taskIds }`, `BULK_MOVE` storing per-task previous `{ taskId, columnId, position }`).
- Displays a 6-second countdown toast (`role="status"` / `aria-live="polite"`) with a keyboard-accessible `"Hoàn tác"` button.
- Clicking Undo cancels the expiry timer, disables the button while executing the inverse REST call (with `AbortSignal`), reconciles state on success, or triggers authoritative `scheduleBoardSync` + localized Vietnamese error notice on `409`/`412`/network error. Once expired, the toast clears cleanly and never executes stale reverts.

### D4. Schema and cross-module events

- **Flyway migration (next free number, append-only, Board-owned):**
  - `CREATE TABLE board_filter_presets (id UUID PRIMARY KEY, board_id UUID NOT NULL REFERENCES boards(id) ON DELETE CASCADE, owner_user_id UUID NOT NULL, scope VARCHAR(16) NOT NULL, name VARCHAR(80) NOT NULL, criteria_json TEXT NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, CONSTRAINT ck_board_filter_presets_scope CHECK (scope IN ('USER', 'BOARD')), CONSTRAINT ck_board_filter_presets_name_nonblank CHECK (length(btrim(name)) > 0))` plus partial unique indexes `uq_board_filter_presets_user (board_id, owner_user_id, lower(name)) WHERE scope = 'USER'` and `uq_board_filter_presets_board (board_id, lower(name)) WHERE scope = 'BOARD'` and lookup index `(board_id, scope, owner_user_id)`. Note: `TEXT` storing canonical validated JSON ensures effortless H2 + PostgreSQL 17 parity without dialect-specific JSONB cast friction.
- **Cross-module `DevFlowEvent`:** No new `DevFlowEvent` class. Bulk `MOVE` reuses existing after-commit `TaskStatusChangedEvent` (`board-impl` -> `notification-impl`, `ai-impl`) and existing fail-closed `WorkspaceMembershipCheckRequestedEvent` (`board-impl` -> `auth-impl`).

### D5. Security, Observability, Resilience

- **Security:** JWT + workspace membership checks on all endpoints; generic `404` on foreign boards/presets; `ADMIN`/`OWNER` check for `BOARD`-scoped presets (`403`); Jsoup text sanitization on preset names; strict 50-task bulk cap; `TaskRequestSizeLimitFilter` coverage; per-actor rate limiting (`TaskMutationRequestGuard` -> `429` + `Retry-After`).
- **Observability:** Micrometer counters `devflow.board.filter_presets{action,scope,outcome}` and `devflow.board.bulk_actions{action,outcome}` plus summary of succeeded/failed items; logs contain only `correlationId`, `boardId`, `action`, and counts (zero filter text or task titles).
- **Resilience:** Bounded 6-second write transaction timeout, 50-task cap preventing long board-lock stalls, no external network calls, no blocking I/O inside `synchronized` (T-050 compliant).

## Risks / Trade-offs

- **Bulk move of 50 tasks across columns** → Coalesce STOMP invalidation into one `BOARD_BULK_MUTATED` frame and cap batch at 50 so board lock hold time stays well under 1s.
- **Concurrent edits during Undo window** → Undo uses authoritative move/restore endpoints (checking current task state/version) and falls back to board resync with clear Vietnamese notice on conflict.

## Migration Plan

Apply append-only Flyway migration adding `board_filter_presets`, deploy backend, then deploy frontend List view, saved filters, bulk toolbar, and Undo toast. Rollback leaves the additive table unused without breaking prior Kanban functionality.
