# board-automation-and-templates Specification

## Purpose

Provides admin-governed board automation rules with bounded recursion depth, reusable Bug/Feature and custom task templates, and retry-safe recurring task schedules with idempotent execution receipts.

## Requirements

### Requirement: Workspace admins manage board if-this-then-that automation rules
Workspace `ADMIN` and `OWNER` roles SHALL create, update, toggle, and delete board automation rules via `/api/v1/boards/{boardId}/automation-rules` (capped at 50 rules per board), while all board members SHALL list rules and recent execution logs. Rules SHALL validate trigger/action targets against the board and workspace, and reject non-admin writes with `403` and foreign boards with generic `404`.

#### Scenario: Admin creates an automation rule that fires automatically on task move
- **WHEN** a workspace admin creates a rule (`TASK_MOVED_TO_CATEGORY: IN_REVIEW` -> `SET_PRIORITY: HIGH`) and a member moves a task into `In Review`
- **THEN** the engine executes the rule, updates the task priority to `HIGH`, records a `SUCCEEDED` execution log, and broadcasts STOMP updates

#### Scenario: Regular member mutation, invalid target, cap, or foreign board is rejected
- **WHEN** a `MEMBER` attempts to create/update/delete a rule, an admin references a foreign column/label/non-member assignee, exceeds 50 rules, targets an archived board, or accesses a foreign board
- **THEN** the API returns safe RFC 7807 `ProblemDetail` (`403`, `400`, `409`, or generic `404`) and persists no change

### Requirement: Automation rule chains halt strictly at the configured recursion depth limit
The automation engine SHALL track execution depth and visited `(ruleId, taskId)` pairs across chained rule triggers and SHALL halt any chain reaching `devflow.board.automation.max-depth` (default `3`, configurable `1..5`). Blocked invocations SHALL record a `SKIPPED_DEPTH_LIMIT` execution entry and Micrometer metric without rolling back the originating user mutation or looping indefinitely.

#### Scenario: Chained rules stop cleanly when depth reaches the configured maximum
- **WHEN** rules form a chain or cycle (e.g., Column A -> Column B -> Column C -> Column A) with `max-depth = 2` and a task enters Column A
- **THEN** the engine executes only up to depth 2, halts further chained rules, logs `SKIPPED_DEPTH_LIMIT`, and leaves the task in a consistent state

#### Scenario: Failing downstream automation action never breaks the triggering user action
- **WHEN** a rule action targets a deleted label or full column (`TASK_LIMIT_REACHED`)
- **THEN** the engine records a `FAILED` execution log safely and the user's original task mutation still succeeds

### Requirement: Members instantiate tasks from built-in Bug/Feature and custom templates
Every board SHALL expose built-in `BUG` and `FEATURE` templates plus up to 30 `ADMIN`/`OWNER`-managed custom templates via `/api/v1/boards/{boardId}/task-templates`. Board members SHALL create tasks atomically from a template via `POST /api/v1/columns/{columnId}/tasks/from-template`, populating title, sanitized description, issue type, priority, story points, and checklist items in one transaction.

#### Scenario: Creating a task from built-in Bug or Feature template populates fields and checklist
- **WHEN** a member selects the built-in `BUG` or `FEATURE` template in `CreateTaskModal` and submits a title
- **THEN** the API creates the task with template defaults and ordered checklist items atomically and broadcasts STOMP updates

#### Scenario: Non-admin custom template write, built-in deletion, or archived board is rejected
- **WHEN** a `MEMBER` tries to create/edit/delete a custom template, an admin tries to delete a built-in template, or a caller targets an archived/foreign board
- **THEN** the API returns `403`, `409`, or generic `404` with safe `ProblemDetail`

### Requirement: Recurring task schedules create tasks on schedule with retry-safe idempotency
Workspace `ADMIN` and `OWNER` roles SHALL manage `DAILY`, `WEEKLY`, and `MONTHLY` recurring schedules (max 30 per board) via `/api/v1/boards/{boardId}/recurring-tasks`. The scheduler SHALL claim due rows via `FOR UPDATE SKIP LOCKED` and persist a `UNIQUE (recurring_task_id, scheduled_for)` run receipt before creating each task so retries or concurrent polls never create duplicate tasks.

#### Scenario: Due recurring schedule creates exactly one task even across retries
- **WHEN** a recurring schedule becomes due and the scheduler executes twice concurrently or retries for the same `scheduled_for` slot
- **THEN** the first run writes the run receipt, creates one task (with template checklist if linked), advances `next_run_at`, and the retry skips cleanly with zero duplicate tasks

#### Scenario: Invalid recurrence config, non-admin write, or disabled/archived board is skipped or rejected
- **WHEN** a `MEMBER` mutates a schedule, an admin submits invalid `dayOfWeek`/`dayOfMonth`/`intervalValue`, or the target board/column is archived when due
- **THEN** invalid API calls return `403`/`400`/`409`/`404`, and the scheduler skips archived boards without crashing or leaking duplicate rows
