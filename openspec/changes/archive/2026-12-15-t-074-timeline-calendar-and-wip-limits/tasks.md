# Tasks

## 1. Schema and entity updates

- [x] 1.1 Write Testcontainers PostgreSQL migration tests verifying `tasks.start_date` range check (`start_date <= due_date`), `columns.wip_limit` range check (`1..500`), schedule index, and existing-row compatibility.
- [x] 1.2 Add the next free number Flyway migration and update `TaskEntity` (`startDate`) and `ColumnEntity` (`wipLimit`) with H2/PostgreSQL parity. Verify Testcontainers migration tests pass.

## 2. Backend WIP limit & task schedule APIs

- [x] 2.1 Write H2 API integration tests covering `wipLimit` create/update/clear (`1..500`, invalid `0`/`501`/float rejected `400`, soft overload allows moving beyond WIP), `startDate` create/update/`PATCH /tasks/{id}/schedule` (`If-Match`, `startDate > dueDate` -> `400`, year bounds, STOMP `CARD_UPDATED`), and `GET /boards/{id}/schedule` (overlap window, single-date milestones, `unscheduledCount`, `blockedByTaskIds`, `>366` days -> `400`, foreign board `404`, rate limit `429`).
- [x] 2.2 Implement DTOs in `:board-api`, strict deserializers in `BoardJacksonConfiguration`, `TaskRequestSizeLimitFilter` coverage, `BoardManagementService` WIP support, `TaskManagementService` schedule PATCH, and `BoardScheduleService`/`BoardScheduleController` with Micrometer metrics. Verify backend tests pass.

## 3. Frontend Timeline, Calendar, and WIP UI

- [x] 3.1 Write Vitest tests covering `ColumnModal` WIP configuration, `BoardColumnView` WIP overload badge without blocking Kanban, `CreateTaskModal` / `TaskDetailModal` `startDate` validation, `BoardTimelineView` (Gantt bars, zoom, schedule edit, filters), `BoardCalendarView` (month/week grid, period navigation), and `BoardPage` switching across `kanban | list | timeline | calendar`.
- [x] 3.2 Implement `BoardTimelineView.tsx`, `BoardCalendarView.tsx`, WIP controls/warnings in `ColumnModal.tsx` & `BoardColumnView.tsx`, `startDate` inputs in `CreateTaskModal.tsx` & `TaskDetailModal.tsx`, API client methods in `boardApi.ts`, and `BoardPage.tsx` integration. Verify Vitest tests pass.

## 4. Verification

- [x] 4.1 Run `./gradlew check` (including `:verifyModuleBoundaries` and Testcontainers) from `backend/`.
- [x] 4.2 Run `npm run lint`, `npm test`, and `npm run build` from `frontend/`.
- [x] 4.3 Run `openspec validate t-074-timeline-calendar-and-wip-limits --strict` and verify all tasks are complete.
- [x] 4.4 Open the implementation PR targeting `develop` with test evidence and link it on Trello T-074 ([PR #86](https://github.com/N-Tien-L/DevFlow/pull/86) merged).

## Workflow follow-up

- Archive the change with `/openspec-archive-change` after the PR merges into `develop` and move Trello T-074 to `Done`.
