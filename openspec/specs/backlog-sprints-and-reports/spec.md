# backlog-sprints-and-reports Specification

## Purpose

Lets workspace teams prioritize an ordered backlog with fractional ranking, run structured sprints with a single-active-sprint invariant, and analyze Cycle Time, Lead Time, Cumulative Flow, Burndown, and developer Workload from recorded task transitions.

## Requirements

### Requirement: Backlog ordering persists fractional ranks without full reindexing
Workspace members SHALL list active backlog tasks (`sprint_id IS NULL`) ordered by `backlog_rank` via `GET /api/v1/boards/{boardId}/backlog` and reorder a task relative to neighbors via `PATCH /api/v1/boards/{boardId}/backlog/rank`. Reprioritizing SHALL compute a lexicographic fractional key between adjacent ranks so ordinary drag-and-drop updates a single task row and persists across reloads.

#### Scenario: Dragging a backlog task between neighbors updates its rank durably
- **WHEN** a member moves task C between task A and task B via `PATCH /api/v1/boards/{boardId}/backlog/rank`
- **THEN** task C receives a rank strictly between A and B, subsequent `GET` calls return order `A, C, B`, and sibling rows remain untouched unless rebalance depth is reached

#### Scenario: Invalid anchor, archived board/task, foreign board, or rate limit is rejected
- **WHEN** a caller references a task or anchor outside the board, targets an archived board/task, or exceeds the mutation rate budget
- **THEN** the API returns safe RFC 7807 `ProblemDetail` (`400`, generic `404`, `409`, or `429` with `Retry-After`) and leaves backlog order unchanged

### Requirement: Sprint lifecycle enforces one active sprint per board and handles unfinished tasks on completion
Workspace members SHALL create, view, edit, assign/remove tasks, start, and complete sprints via `/api/v1/boards/{boardId}/sprints` and `/api/v1/sprints/{sprintId}/{start|complete|tasks}`. A board SHALL have at most one `ACTIVE` sprint at any time (enforced in both service logic and database partial unique index). Completing an active sprint SHALL require choosing `MOVE_TO_BACKLOG` or `MOVE_TO_NEXT_SPRINT` (with a valid `PLANNED` target sprint on the same board) for unfinished active tasks.

#### Scenario: Starting and completing a sprint moves unfinished tasks as selected
- **WHEN** a member starts a planned sprint, finishes one task (`DONE`), leaves another open, and completes the sprint selecting `MOVE_TO_NEXT_SPRINT` (or `MOVE_TO_BACKLOG`)
- **THEN** the sprint transitions `PLANNED -> ACTIVE -> COMPLETED`, completed tasks remain linked to the completed sprint, and unfinished tasks move atomically to the selected target

#### Scenario: Starting a second active sprint or completing with invalid target is rejected
- **WHEN** a member attempts to start a sprint while another sprint on the board is already `ACTIVE`, tries to complete a non-active sprint, or specifies a missing/non-planned target sprint
- **THEN** the API returns `409` (`ACTIVE_SPRINT_EXISTS` / `INVALID_SPRINT_STATE`) or `400`/`404` with safe `ProblemDetail` and performs no partial mutation

### Requirement: Advanced progress reports compute Cycle Time, Lead Time, CFD, and Burndown from transition history
Workspace members SHALL query DB-aggregated reports via `GET /api/v1/boards/{boardId}/reports/{cycle-time|lead-time|cfd|burndown}`. Cycle Time SHALL measure hours from first `IN_PROGRESS` entry to `DONE` completion, Lead Time SHALL measure creation to `DONE` completion, CFD SHALL aggregate daily category counts, and Burndown SHALL compute daily remaining tasks and remaining story points across the sprint window versus ideal burn.

#### Scenario: Reports return exact aggregated metrics for a known fixture dataset
- **WHEN** a member queries Cycle Time, Lead Time, CFD, and Burndown for a board with seeded task creations, story points, and status transitions
- **THEN** each endpoint returns `200` with deterministic averages, medians, p85, daily CFD series, and burndown points matching the fixture transitions

#### Scenario: Invalid window/sprint parameters, non-member access, or throttling fails safely
- **WHEN** a caller supplies out-of-range days, a foreign sprint ID, lacks workspace membership, or exceeds analytics rate limits
- **THEN** the API returns `400`, generic `404`, or `429` with `Retry-After` and leaks no cross-workspace data

### Requirement: Workload report aggregates tasks and story points per developer with overload warnings
Workspace members SHALL query `GET /api/v1/boards/{boardId}/reports/workload` (optionally scoped to a sprint and configurable `maxTasks` / `maxPoints` thresholds, defaulting to 5 tasks / 13 story points). The response SHALL report each assignee's active task count, total story points, overdue count, unassigned totals, and an `overloaded` flag whenever task count or story points exceed thresholds.

#### Scenario: Overloaded developer is flagged in Workload report and UI
- **WHEN** developer A has active non-done tasks totaling 16 story points (threshold 13) and developer B has 3 story points
- **THEN** Workload reports `overloaded: true` for developer A and `overloaded: false` for developer B, and the Reports page highlights developer A with an overload warning

#### Scenario: Unauthorized or invalid threshold request is rejected
- **WHEN** a caller supplies non-positive thresholds or targets a foreign board
- **THEN** the API returns `400` or generic `404` with safe `ProblemDetail`
