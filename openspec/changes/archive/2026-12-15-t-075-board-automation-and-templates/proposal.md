# Proposal: T-075 — Board Automation Rules (Butler-lite), Task Templates & Recurring Tasks

## Why

Software teams repeat mechanical board housekeeping every sprint: auto-assigning reviewers when cards move to `IN_REVIEW`, raising priority on urgent tasks, recreating boilerplate Bug/Feature descriptions and checklists, and manually spinning up weekly release or triage tasks. Adding a bounded, admin-governed automation engine, reusable Bug/Feature task templates, and an idempotent recurring-task scheduler standardizes workflow hygiene without turning DevFlow into a complex external workflow engine.

## What Changes

- Add board-scoped **Butler-lite Automation Rules** (`board_automation_rules` + `board_automation_executions`): workspace `ADMIN`/`OWNER` CRUD for if-this-then-that triggers (`TASK_CREATED`, `TASK_MOVED_TO_COLUMN`, `TASK_MOVED_TO_CATEGORY`, `TASK_PRIORITY_CHANGED`, `TASK_ASSIGNED`, `CHECKLIST_COMPLETED`) and actions (`MOVE_TO_COLUMN`, `SET_PRIORITY`, `ASSIGN_USER`, `ADD_LABEL`, `ADD_COMMENT`), with a configurable **recursion depth limit** (`devflow.board.automation.max-depth`, default `3`) and `(ruleId, taskId)` cycle guard.
- Add board **Task Templates** (`board_task_templates`): built-in **Bug** and **Feature** presets available on every board, `ADMIN`/`OWNER` CRUD for custom board templates, and `POST /api/v1/columns/{columnId}/tasks/from-template` to instantiate a task plus its checklist items atomically.
- Add **Recurring Task Schedules** (`board_recurring_tasks` + `board_recurring_task_runs`): `ADMIN`/`OWNER` CRUD for `DAILY`, `WEEKLY`, and `MONTHLY` recurring tasks, executed by a scheduled worker using `FOR UPDATE SKIP LOCKED` and a `UNIQUE (recurring_task_id, scheduled_for)` receipt table so retries and multi-instance runs never create duplicate tasks.
- Add dedicated frontend `BoardAutomationPage` (`/boards/:boardId/automation`, linked from `BoardSubNav`) with tabs for Rules, Templates, and Recurring Tasks, plus a quick "Create from template (Bug / Feature)" picker in `CreateTaskModal`.

## Capabilities

### New Capabilities
- `board-automation-and-templates`: Admin-governed if-this-then-that board automation rules with recursion depth limits, built-in Bug/Feature and custom task templates, and retry-safe idempotent recurring task scheduling.

### Modified Capabilities
- None. Existing manual board mutations, Git auto-transitions, and task creation flows remain fully backward-compatible.

## Impact

- **Backend:** `:board-api` (automation rule, execution log, template, and recurring schedule DTOs), `:board-impl` (Flyway migration, entities/repositories, `BoardAutomationService`, `BoardAutomationEngine`, `BoardTaskTemplateService`, `BoardRecurringTaskService`, `BoardRecurringTaskScheduler`, controllers, `BoardJacksonConfiguration`, `TaskRequestSizeLimitFilter`, `AccountCleanupProcessor` GDPR updates), `:app` (H2 + Testcontainers PostgreSQL 17 integration, recursion-depth, and idempotent-retry tests).
- **Frontend:** `BoardAutomationPage.tsx`, template picker in `CreateTaskModal.tsx`, `BoardSubNav.tsx` link, `App.tsx` route, `boardApi.ts`, `types/board.ts`, and Vitest coverage.
- **Database:** One append-only Board-owned Flyway migration (next free number) adding `board_automation_rules`, `board_automation_executions`, `board_task_templates`, `board_recurring_tasks`, and `board_recurring_task_runs`.
