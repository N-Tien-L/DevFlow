# Design

## Context

See `proposal.md` for motivation. Wave 2 (`T-068`) introduced a generic `BoardViewSwitcher` in `BoardPage.tsx` (`kanban | list`) and shared `BoardFilterState`, while Wave 1 (`T-066`) added task dependencies (`blockedByCount`) and estimation (`issueType`, `storyPoints`). Currently `tasks` stores only `due_date` (no `start_date`) and `columns` has no `wip_limit` column.

## Goals / Non-Goals

**Goals:**
- Support optional `tasks.start_date` and `columns.wip_limit` with strict validation, strict Jackson deserialization, and H2 + PostgreSQL 17 schema parity.
- Keep WIP limits non-blocking (soft visual overload warning) so teams keep full Kanban flexibility while immediately seeing congested columns.
- Serve bounded date-window queries (`GET /api/v1/boards/{boardId}/schedule`) and mount interactive Timeline (Gantt) and Calendar views cleanly inside `BoardViewSwitcher` without adding heavy third-party Gantt/Calendar dependencies.

**Non-Goals:**
- Hard blocking moves when a column exceeds `wipLimit` (hard storage safety cap remains 500 tasks/column).
- Resource leveling, critical-path auto-rescheduling, or external `.ics` calendar sync.

## Decisions

### D1. Task schedule field and ETag-protected schedule PATCH

Add `tasks.start_date TIMESTAMPTZ NULL` with DB constraint `ck_tasks_schedule_range CHECK (start_date IS NULL OR due_date IS NULL OR start_date <= due_date)` and partial index `idx_tasks_schedule_dates ON tasks (column_id, start_date, due_date) WHERE is_archived = FALSE AND (start_date IS NOT NULL OR due_date IS NOT NULL)`.
- Extend `CreateTaskRequest`, `UpdateTaskRequest`, `TaskResponse`, and `TaskListItem` additively with `Instant startDate` (preserving backward-compatible overloaded constructors).
- Add `PATCH /api/v1/tasks/{taskId}/schedule` (`PatchTaskScheduleRequest` supporting explicit `startDatePresent`/`startDate` and `dueDatePresent`/`dueDate` so callers can set or clear either date independently), protected by `If-Match` (`BoardEntityTag.require`), `TaskMutationRequestGuard`, `TaskRequestSizeLimitFilter`, and Board write lock (`findByIdForUpdate`, 6s timeout).
- Validate both `startDate` and `dueDate` years in `1..9999` and `startDate <= dueDate` (`400 INVALID_DATE_RANGE`). Emit `CARD_UPDATED` (`changedFields: ["startDate", "dueDate"]`) after commit.

### D2. Per-column soft WIP limits

Add `columns.wip_limit INTEGER NULL` with `CONSTRAINT ck_columns_wip_limit CHECK (wip_limit IS NULL OR (wip_limit >= 1 AND wip_limit <= 500))`.
- Extend `CreateColumnRequest` (`Integer wipLimit`), `PatchColumnRequest` (`wipLimitPresent` + `wipLimit` for explicit clearing to `null`), and `ColumnResponse` (`Integer wipLimit`).
- Enforce strict integer deserialization in `BoardJacksonConfiguration` (rejecting floats like `2.5` or strings like `"3"` while keeping `:board-api` Jackson-free).
- `BoardManagementService.createColumn` / `updateColumn` validates `1..500`, audits `"wipLimit"`, and broadcasts `COLUMN_UPDATED` (`refresh: [COLUMNS]`).
- `BoardColumnView` renders an accessible WIP badge (`{activeCount}/{wipLimit}`, highlighted in amber/rose with `role="status"` / descriptive `aria-label` when `activeCount > wipLimit`) while keeping DnD and task creation fully active.

### D3. Schedule query endpoint

`GET /api/v1/boards/{boardId}/schedule?from=YYYY-MM-DD&to=YYYY-MM-DD`:
- Defaults to current UTC month if `from`/`to` omitted; rejects invalid ISO dates, `from > to`, or span `> 366` days (`400 INVALID_DATE_RANGE`).
- Verifies workspace membership BEFORE opening a read-only 5s `TransactionTemplate` and enforces `BoardAnalyticsRateLimiter` (`429` + `Retry-After`).
- Computes effective span per active task (`effectiveStart = COALESCE(start_date, due_date)`, `effectiveEnd = COALESCE(due_date, start_date)`), returns tasks overlapping `[fromStartUtc, toEndExclusiveUtc]` ordered by `(effectiveStart, effectiveEnd, id)` (capped cleanly), `unscheduledCount`, per-column `{ columnId, name, statusCategory, wipLimit, activeTaskCount, wipExceeded }`, and `blockedByTaskIds` from `TaskLinkRepository` in one batch query (no N+1).

### D4. Timeline (Gantt) and Calendar UI

Extend `BoardViewMode` to `'kanban' | 'list' | 'timeline' | 'calendar'` in `BoardPage.tsx` via `BoardViewSwitcher`:
- `BoardTimelineView.tsx`: Zero-dependency responsive Gantt timeline (Week / Month zoom toggle, previous/next/today controls, column WIP summary strip, horizontal date grid, colored task bars by status/priority with start-to-due span, overdue marker, dependency badge, inline quick date-edit popover calling `patchTaskSchedule` with `If-Match`, click bar to open `TaskDetailModal`). Applies active `BoardFilterState` consistently and refetches on STOMP `CARD_*`/`COLUMN_*`/`BOARD_BULK_MUTATED` changes with `AbortController` and `boardId`-keyed reset.
- `BoardCalendarView.tsx`: Responsive Month / Week calendar grid (Monday-first VN layout) plotting tasks across active dates (with `+N khác` overflow popover per day cell), period navigation (`Trước` / `Hôm nay` / `Sau`), click task to open `TaskDetailModal`, and unscheduled tasks indicator.
- Update `CreateTaskModal.tsx` and `TaskDetailModal.tsx` with optional `"Ngày bắt đầu"` input (validating `startDate <= dueDate`) and `ColumnModal.tsx` with optional `"Giới hạn WIP (1–500)"` input.

### D5. Schema, Security, Observability, Resilience

- **Flyway migration (next free number, append-only, Board-owned):** adds `tasks.start_date`, `ck_tasks_schedule_range`, `idx_tasks_schedule_dates`, `columns.wip_limit`, and `ck_columns_wip_limit`. Zero hardcoded version numbers.
- **Cross-module `DevFlowEvent`:** None required. Reuses `WorkspaceMembershipCheckRequestedEvent` and `BoardRealtimePublisher`.
- **Security:** JWT + membership checks on every endpoint; generic `404` on foreign resources; strict Jackson deserialization; `TaskRequestSizeLimitFilter` covers `PATCH /api/v1/tasks/{taskId}/schedule` and `PATCH /api/v1/columns/{columnId}`; rate limiting (`429` + `Retry-After`); zero PII/titles in logs.
- **Observability:** Micrometer counters/timers `devflow.board.schedule.requests{outcome}` and `devflow.board.wip.updates{outcome}`.
- **Resilience:** Bounded 5s read / 6s write TX timeouts, zero external network calls, T-050 virtual-thread safe.

## Risks / Trade-offs

- **Tasks with only `dueDate` (legacy tasks)** -> Plot as single-day milestones on Timeline and Calendar so existing boards immediately populate without manual backfill.
- **Large multi-month boards** -> Bound `GET /schedule` window to 366 days and keep Calendar/Timeline synchronized with active board filters.

## Migration Plan

Apply append-only Flyway migration adding nullable `tasks.start_date` and `columns.wip_limit`, deploy backend, then deploy frontend Timeline/Calendar views and WIP controls. Rollback leaves additive nullable columns unused without breaking Kanban or List views.
