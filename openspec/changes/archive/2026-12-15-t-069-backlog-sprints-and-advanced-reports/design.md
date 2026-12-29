# Design

## Context

See `proposal.md` for motivation. After Wave 1 (`T-066`), `tasks` includes `issue_type` and Fibonacci `story_points`, and `BoardAnalyticsService` already serves basic board progress (`GET /api/v1/boards/{id}/progress`) using read-only `TransactionTemplate` (5s timeout) and `BoardAnalyticsRateLimiter`. Currently DevFlow has no `sprints` table, no fractional backlog rank column, and only `board_audit_events` for moves (which is not indexed by status category for fast SQL aggregation).

## Goals / Non-Goals

**Goals:**
- Provide O(1)-row backlog reprioritization via deterministic base-36 LexoRank strings (`LexoRankUtil`) with safe automatic rebalance only when key length exceeds 48 characters.
- Enforce the single-active-sprint-per-board invariant atomically in both service code (under Board `FOR UPDATE` lock) and PostgreSQL (`CREATE UNIQUE INDEX ... WHERE status = 'ACTIVE'`).
- Record every task creation and status-category transition into a dedicated indexed `task_status_transitions` table so Cycle Time, Lead Time, CFD, and Burndown queries run via bounded SQL aggregates without scanning `board_audit_events`.
- Keep `BoardPage.tsx` uncluttered by mounting `BacklogSprintPage` (`/boards/:boardId/backlog`) and `BoardReportsPage` (`/boards/:boardId/reports`) as dedicated sibling routes accessible from board sub-navigation.

**Non-Goals:**
- Multi-board shared sprints or cross-workspace portfolio analytics.
- Custom configurable workflow state machines beyond DevFlow's 4 `ColumnStatusCategory` values (`TODO`, `IN_PROGRESS`, `IN_REVIEW`, `DONE`).

## Decisions

### D1. Fractional LexoRank backlog ordering

Add `tasks.backlog_rank VARCHAR(64) NULL` (populated on task creation and backfilled deterministically in the migration as zero-padded base-36 spaced keys like `000010`, `000020`, ...).
- `LexoRankUtil.between(String before, String after)` computes a strictly ordered midpoint string in alphabet `0-9a-z` under the Board write lock (`findByIdForUpdate`).
- If adjacent keys become too close (resulting length > 48), perform a single bounded rebalance of the board's backlog rows within the same Board-locked transaction so ranking never overflows `VARCHAR(64)`.

### D2. Sprint schema, single-active-sprint enforcement, and completion semantics

Create Board-owned `sprints (id, board_id, name, goal, status, start_date, end_date, started_at, completed_at, created_by, created_at, updated_at)` with `status IN ('PLANNED', 'ACTIVE', 'COMPLETED')` and PostgreSQL partial unique index:
`CREATE UNIQUE INDEX uq_sprints_one_active_per_board ON sprints(board_id) WHERE status = 'ACTIVE'`.
Add `tasks.sprint_id UUID NULL REFERENCES sprints(id) ON DELETE SET NULL` + index `(sprint_id, is_archived)`.
- `POST /api/v1/sprints/{sprintId}/start`: acquires Board write lock, verifies sprint is `PLANNED` and board has no `ACTIVE` sprint (returning `409 ACTIVE_SPRINT_EXISTS` otherwise; DB partial unique index also guards against any race), sets `status = 'ACTIVE'`, `started_at = now` (and `start_date`/`end_date` defaults if unset).
- `POST /api/v1/sprints/{sprintId}/complete`: acquires Board write lock, verifies sprint is `ACTIVE`. Requires `{ unfinishedAction: "MOVE_TO_BACKLOG" | "MOVE_TO_NEXT_SPRINT", targetSprintId? }`. Leaves `DONE` tasks linked to the completed sprint (preserving historical burndown/velocity accuracy). Moves all active non-`DONE` tasks either to `sprint_id = null` (assigning sequential tail `backlog_rank`s) or to `targetSprintId` (verifying `targetSprintId` is a `PLANNED` sprint on the same board). Marks sprint `COMPLETED`, `completed_at = now`.
- Broadcast `BoardMutationType.SPRINT_UPDATED` / `BACKLOG_UPDATED` after commit via `BoardRealtimePublisher`.

### D3. Status transition table and DB-aggregated report queries

Create Board-owned `task_status_transitions (id UUID PRIMARY KEY, board_id UUID NOT NULL REFERENCES boards(id) ON DELETE CASCADE, task_id UUID NOT NULL REFERENCES tasks(id) ON DELETE CASCADE, from_category VARCHAR(50) NULL, to_category VARCHAR(50) NOT NULL, occurred_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP)` with indexes `(board_id, occurred_at)` and `(task_id, occurred_at)`.
- Migration backfills one initial `(NULL -> current column status_category, tasks.created_at)` row for existing tasks.
- `TaskManagementService.createTask` inserts `(NULL -> column.statusCategory, now)` inside the task creation transaction; `TaskMoveExecutor.move` inserts `(source.statusCategory -> destination.statusCategory, now)` whenever `source.statusCategory != destination.statusCategory` (covering manual moves, Git auto-transitions, and bulk moves!).
- **Report calculations (read-only TX timeout 5s, `BoardAnalyticsRateLimiter`):**
  - **Cycle Time (`cycle-time`):** SQL aggregate per completed task entering `DONE` inside `[windowStart, now]` computing `EXTRACT(EPOCH FROM (done_at - first_in_progress_at)) / 3600.0` (only tasks that have an `IN_PROGRESS` entry <= `done_at`), returning `completedCount`, `averageHours`, `medianHours`, `p85Hours`, and bucket histogram.
  - **Lead Time (`lead-time`):** SQL aggregate computing hours from `tasks.created_at` to `done_at` for tasks completing within `[windowStart, now]`, returning `completedCount`, `averageHours`, `medianHours`, `p85Hours`, and bucket histogram.
  - **CFD (`cfd`):** SQL query of task transition events up to `now` constructing daily end-of-day counts for `TODO`, `IN_PROGRESS`, `IN_REVIEW`, `DONE` across `[firstDate..today]` (window 7..90 days).
  - **Burndown (`burndown`):** For the requested sprint (or active/most-recent sprint on the board), loads sprint scope (`tasks` assigned to `sprint_id` plus transitions) to produce daily `(date, idealRemainingPoints, actualRemainingPoints, idealRemainingTasks, actualRemainingTasks)` from `startDate` to `endDate` (using `story_points` from T-066, treating `null` story points as 0 for points series while still counting in tasks series).
  - **Workload (`workload`):** SQL `GROUP BY assignee_id` over active non-`DONE` tasks (for the board or specified `sprintId`) computing `taskCount`, `storyPoints` (`COALESCE(SUM(story_points), 0)`), `overdueCount`, and `overloaded = taskCount > maxTasks || storyPoints > maxPoints` (defaults: `maxTasks = 5`, `maxPoints = 13`), plus separate `unassignedTaskCount` / `unassignedStoryPoints`.

### D4. Schema, GDPR, and cross-module events

- **Flyway migration (next free number, append-only, Board-owned):** adds `sprints`, partial unique index `uq_sprints_one_active_per_board`, `tasks.sprint_id`, `tasks.backlog_rank`, and `task_status_transitions` (with entity `@ColumnDefault` / nullable defaults for H2 parity).
- **GDPR:** Update `AccountCleanupProcessor` (`USER` kind) to anonymize `sprints.created_by` to `DeletedUser.ID`.
- **Cross-module `DevFlowEvent`:** No new or changed `DevFlowEvent`. Existing fail-closed `WorkspaceMembershipCheckRequestedEvent` (Board -> Auth) and after-commit `TaskStatusChangedEvent` remain unchanged.

### D5. Security, Observability, Resilience

- **Security:** JWT + workspace membership checks on every backlog, sprint, and report endpoint (before opening read/write transactions on reports, and before/after Board lock on mutations); generic `404` for foreign boards/sprints/tasks; sanitized sprint names (1–120 chars) and goals (max 1,000 chars); rate limits via `TaskMutationRequestGuard` (writes) and `BoardAnalyticsRateLimiter` (reports) returning `429` + `Retry-After`.
- **Observability:** Micrometer counters `devflow.board.sprints{action,outcome}`, `devflow.board.backlog.reorders{outcome}`, and extended `devflow.board.analytics.requests` / `.duration` tagged by report type (`cycle_time`, `lead_time`, `cfd`, `burndown`, `workload`). Logs carry IDs and counts only — zero task titles, sprint goals, or user PII.
- **Resilience:** Bounded 5s read / 6s write transaction timeouts, indexed SQL aggregates, no external network calls, no blocking I/O inside `synchronized` (T-050 compliant).

## Risks / Trade-offs

- **LexoRank key growth under repeated insertions at identical spot** → Bounded auto-rebalance when midpoint key exceeds 48 chars under the Board lock guarantees constant-time normal reorders and zero overflow.
- **H2 vs PostgreSQL partial unique index behavior** → H2 does not enforce PostgreSQL partial unique index syntax identically; enforce the active-sprint guard in `SprintService` under the Board write lock AND verify the PostgreSQL partial unique index + concurrent start race via Testcontainers PostgreSQL 17!

## Migration Plan

Apply the append-only Flyway migration (additive tables/columns + backfill of `backlog_rank` and initial `task_status_transitions`), deploy backend, then deploy frontend `BacklogSprintPage` and `BoardReportsPage`. Rollback leaves additive tables/columns harmlessly unused.
