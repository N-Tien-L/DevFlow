# Proposal

Trello: [T-069](https://trello.com/c/8RNulbvL/96-t-069-implement-backlog-sprint-planning-advanced-progress-workload-reports) (Backlog)

## Why

Scrum masters and tech leads need an ordered product backlog with drag-and-drop prioritization, structured sprint lifecycles (enforcing a single active sprint per board), and data-driven progress and workload reports (Cycle Time, Lead Time, Cumulative Flow, Burndown, and per-developer Workload) to spot bottlenecks and overload using real transition history and story points from T-066.

### Acceptance criteria from Trello

> Backlog has drag-and-drop rank ordering persisted durably; start/complete sprint moves tasks according to user selection.
>
> Cycle Time, Lead Time, Cumulative Flow, and Burndown reports compute accurately on a fixture dataset (verified by automated tests asserting exact numbers).
>
> Workload view displays task count and story points per developer and warns when overloaded.
>
> Starting a sprint is rejected when the board already has an active sprint; completing a sprint handles unfinished tasks according to the user's choice.

## What Changes

- Add fractional-indexed (`backlog_rank`) product backlog ordering (`GET /api/v1/boards/{id}/backlog`, `PATCH /api/v1/boards/{id}/backlog/rank`) so drag-and-drop reprioritization updates a single row without reindexing the entire backlog.
- Add board sprint planning and lifecycle APIs (`GET/POST /api/v1/boards/{id}/sprints`, `PATCH /api/v1/sprints/{id}`, `POST/DELETE /api/v1/sprints/{id}/tasks`, `POST /api/v1/sprints/{id}/start`, `POST /api/v1/sprints/{id}/complete`) enforcing at most one `ACTIVE` sprint per board via a PostgreSQL partial unique index and moving unfinished tasks to backlog or a chosen planned next sprint on completion.
- Add durable `task_status_transitions` tracking and DB-aggregated advanced report endpoints (`GET /api/v1/boards/{id}/reports/{cycle-time|lead-time|cfd|burndown|workload}`) consuming real transition timestamps and story points from T-066.
- Add dedicated frontend routes and pages (`BacklogSprintPage` at `/boards/:boardId/backlog` and `BoardReportsPage` at `/boards/:boardId/reports`) linked from the board navigation bar.

## Capabilities

### New Capabilities

- `backlog-sprints-and-reports`: covers fractional-indexed backlog prioritization, single-active-sprint lifecycle management, status transition recording, and DB-aggregated Cycle Time, Lead Time, CFD, Burndown, and Workload reporting.

### Modified Capabilities

None.

## Impact

| Area | Owner | Impact |
|---|---|---|
| `board-api` | Xuan Le | Backlog rank, sprint CRUD/lifecycle, and 5 report response DTOs, additive `sprintId`/`backlogRank` on task responses, and STOMP invalidation types |
| `board-impl` | Xuan Le | `sprints` & `task_status_transitions` persistence, LexoRank generator, `BacklogController`/`Service`, `SprintController`/`Service`, `BoardReportsController`/`Service`, `TaskMoveExecutor`/`TaskManagementService` transition hooks, and GDPR cleanup |
| Frontend | Xuan Le | `BacklogSprintPage`, `BoardReportsPage`, route wiring in `App.tsx`, board navigation tabs, and `boardApi` clients |
| Board schema via `app` | Xuan Le | Append-only Flyway migration adding `sprints`, `task_status_transitions`, `tasks.sprint_id`, and `tasks.backlog_rank` |

Cross-board multi-team SAFe program increments, velocity forecasting with AI, Timeline/Gantt view (T-074), and CSV/PDF export (T-076) are out of scope.
