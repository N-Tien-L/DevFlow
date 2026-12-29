# Proposal: T-074 — Timeline (Gantt), Calendar View & Column WIP Limits

## Why

Teams managing delivery schedules in DevFlow can currently inspect tasks as Kanban cards or a flat sortable list (T-068), but have no time-based visualization to plan overlapping task spans, spot schedule slippage, or balance work-in-progress across workflow columns. Without per-column WIP limits and visual overload alerts, bottlenecks in `IN_PROGRESS` or `IN_REVIEW` accumulate unnoticed.

## What Changes

- Add optional `start_date` (`TIMESTAMPTZ NULL`) to `tasks` (with `start_date <= due_date` validation) and optional `wip_limit` (`INTEGER NULL`, range `1..500`) to `columns`.
- Extend task create/update endpoints plus add `PATCH /api/v1/tasks/{taskId}/schedule` (optimistic locking with `If-Match`) for editing task start/due dates cleanly from Timeline and Calendar views.
- Extend column create/update endpoints (`POST /api/v1/boards/{boardId}/columns`, `PATCH /api/v1/columns/{columnId}`) to set or clear per-column `wipLimit` and expose `wipLimit` in `ColumnResponse`.
- Add `GET /api/v1/boards/{boardId}/schedule?from=YYYY-MM-DD&to=YYYY-MM-DD` returning scheduled tasks overlapping the requested window, unscheduled count, column WIP metadata, and dependency references (`blockedByTaskIds`).
- Extend `BoardViewSwitcher` (`kanban | list | timeline | calendar`) with interactive `BoardTimelineView` (Gantt bars by start/due date with zoom & dependency badges) and `BoardCalendarView` (month/week grid with period navigation), both sharing board filters and live STOMP sync.
- Update `ColumnModal` and `BoardColumnView` to configure per-column WIP limits and render accessible overload warning badges/highlights whenever active tasks exceed `wipLimit`, without blocking existing Kanban operations.

## Capabilities

### New Capabilities
- `board-timeline-calendar-and-wip`: Task start/due schedule persistence and query API, per-column soft WIP limits with overload alerts, and synchronized Timeline (Gantt) and Calendar board views.

### Modified Capabilities
- None. Existing Kanban and List workflows remain fully functional and backward-compatible.

## Impact

- **Backend:** `:board-api` (schedule DTOs, additive `startDate` on task DTOs, `wipLimit` on column DTOs), `:board-impl` (Flyway migration, `ColumnEntity`/`TaskEntity`, `BoardManagementService`, `TaskManagementService`, `BoardScheduleService`/`BoardScheduleController`, `BoardJacksonConfiguration`, `TaskRequestSizeLimitFilter`), `:app` (H2 + Testcontainers PostgreSQL 17 integration & migration tests).
- **Frontend:** `BoardViewSwitcher`, `BoardTimelineView`, `BoardCalendarView`, `ColumnModal`, `BoardColumnView`, `CreateTaskModal`, `TaskDetailModal`, `BoardPage`, `boardApi.ts`, and Vitest coverage.
- **Database:** One append-only Board-owned Flyway migration (next free number) adding `tasks.start_date` and `columns.wip_limit` with check constraints and schedule index.
