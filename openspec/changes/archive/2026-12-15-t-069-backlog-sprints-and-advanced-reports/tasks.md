# Tasks

## 1. Schema, LexoRank, and transition persistence

- [x] 1.1 Write Testcontainers PostgreSQL migration tests verifying `sprints` constraints and `uq_sprints_one_active_per_board` partial unique index, `tasks.sprint_id` / `tasks.backlog_rank` backfill, `task_status_transitions` backfill and indexes, cascade deletes, and GDPR `sprints.created_by` anonymization.
- [x] 1.2 Write unit tests for `LexoRankUtil` covering initial generation, midpoint insertions, boundary prepend/append, and rebalance fallback on long keys.
- [x] 1.3 Add the next free number Flyway migration, `SprintEntity`/`SprintRepository`, `TaskStatusTransitionEntity`/`Repository`, `LexoRankUtil`, `TaskEntity` fields (`sprintId`, `backlogRank`), transition recording hooks in `TaskManagementService` and `TaskMoveExecutor`, and `AccountCleanupProcessor` update. Verify unit and Testcontainers migration tests pass.

## 2. Backlog ranking and sprint lifecycle API

- [x] 2.1 Write H2 API and Testcontainers PostgreSQL concurrency tests covering `GET /boards/{id}/backlog`, `PATCH /boards/{id}/backlog/rank`, `GET/POST /boards/{id}/sprints`, `PATCH /sprints/{id}`, `POST/DELETE /sprints/{id}/tasks`, `POST /sprints/{id}/start` (including concurrent start rejection `409 ACTIVE_SPRINT_EXISTS`), `POST /sprints/{id}/complete` (`MOVE_TO_BACKLOG` vs `MOVE_TO_NEXT_SPRINT`), membership IDOR (`404`), archived board (`409`), and rate limiting (`429` + `Retry-After`).
- [x] 2.2 Implement backlog & sprint DTOs, `BoardMutationType.SPRINT_UPDATED` / `BACKLOG_UPDATED`, `BacklogService`/`BacklogController`, and `SprintService`/`SprintController`. Verify H2 and PostgreSQL tests pass.

## 3. Advanced progress and workload report API

- [x] 3.1 Write deterministic-fixture integration tests covering `GET /api/v1/boards/{id}/reports/{cycle-time|lead-time|cfd|burndown|workload}`, asserting exact computed Cycle Time, Lead Time, CFD daily series, Burndown ideal vs actual remaining story points/tasks, Workload per-developer task/point counts and `overloaded` flags, invalid params (`400`), foreign board/sprint (`404`), and rate limiting (`429`).
- [x] 3.2 Implement report response DTOs, `BoardReportsService` (SQL-aggregated read-only queries with 5s timeout and Micrometer timers/counters), and `BoardReportsController`. Verify backend report tests pass.

## 4. Frontend Backlog/Sprint Planning and Reports pages

- [x] 4.1 Write Vitest tests covering `boardApi` backlog/sprint/report calls, `BacklogSprintPage` (backlog drag/reorder persistence, sprint creation, start/complete modal with unfinished-task disposition selector, active-sprint conflict error), and `BoardReportsPage` (Cycle Time, Lead Time, CFD, Burndown, and Workload overload alert rendering).
- [x] 4.2 Implement `BacklogSprintPage.tsx`, `BoardReportsPage.tsx`, board sub-navigation links (`Board` / `Backlog & Sprints` / `Reports`), and route registration in `App.tsx`. Verify Vitest tests pass.

## 5. Verification

- [x] 5.1 Run `./gradlew check` (including `:verifyModuleBoundaries` and Testcontainers) from `backend/`.
- [x] 5.2 Run `npm run lint`, `npm test`, and `npm run build` from `frontend/`.
- [x] 5.3 Run `openspec validate t-069-backlog-sprints-and-advanced-reports --strict` and verify all tasks are complete.
- [x] 5.4 Open the implementation PR targeting `develop` with test evidence and link it on Trello T-069 ([PR #85](https://github.com/N-Tien-L/DevFlow/pull/85) merged).

## Workflow follow-up

- Archive the change with `/openspec-archive-change` after the PR merges into `develop` and move Trello T-069 to `Done`.
