# Design

## Context

See `proposal.md` for motivation. DevFlow's Board module already centralizes task creation (`TaskManagementService.createTask`), moves (`TaskMoveExecutor`), updates (`TaskManagementService.updateTask`), checklist mutations (`TaskChecklistService`), label assignment (`BoardLabelService`), comments (`TaskCommentService`), and role checks via `AuthApi` / `WorkspaceMembershipPermissionService`. This change layers a bounded Butler-lite automation engine, reusable templates, and idempotent recurring schedules strictly inside `board-impl` with zero cross-module `-impl` dependencies.

## Goals / Non-Goals

**Goals:**
- Provide deterministic, admin-governed automation rules with strict recursion-depth & cycle protection (`devflow.board.automation.max-depth`).
- Provide built-in **Bug** and **Feature** templates on every board immediately (no manual seeding required) plus custom board templates.
- Guarantee zero duplicate tasks from recurring schedules across concurrent pods, crash restarts, or scheduler retries via database-enforced unique run receipts.

**Non-Goals:**
- Arbitrary user-supplied scripting/expressions, outbound webhooks, or email templates.
- Cron expression parsing with sub-daily (minute/hourly) schedules (daily/weekly/monthly covers SaaS team routines safely without storm risk).

## Decisions

### D1. Automation rule model, triggers, actions, and recursion guard

Add Board-owned `board_automation_rules (id, board_id, name, enabled, trigger_type, trigger_config_json, action_type, action_config_json, created_by, created_at, updated_at)` and `board_automation_executions (id, board_id, rule_id, trigger_task_id, depth, status, reason, executed_at)`:
- Triggers: `TASK_CREATED`, `TASK_MOVED_TO_COLUMN` (`columnId`), `TASK_MOVED_TO_CATEGORY` (`statusCategory`), `TASK_PRIORITY_CHANGED` (`priority`), `TASK_ASSIGNED` (`assigneeId` optional), `CHECKLIST_COMPLETED` (fires when checklist transitions to `completed == total && total > 0`).
- Actions: `MOVE_TO_COLUMN` (`columnId`), `SET_PRIORITY` (`priority`), `ASSIGN_USER` (`assigneeId`), `ADD_LABEL` (`labelId`), `ADD_COMMENT` (`content`, Jsoup-sanitized, max 1,000 chars).
- Trigger/action config is strictly validated against typed DTOs and stored canonically as `TEXT` JSON (H2 + PostgreSQL 17 parity).
- **Recursion guard (`BoardAutomationEngine`):** Uses an explicit call-stack context (`AutomationChainContext(int depth, Set<RuleTaskKey> visited)`) passed/tracked per invocation (no virtual-thread pinning `synchronized` blocks). On rule match:
  1. If `depth >= maxDepth` (property `devflow.board.automation.max-depth: 3`, clamped `1..5`) or `visited.contains((ruleId, taskId))`, persist `board_automation_executions` with `status = 'SKIPPED_DEPTH_LIMIT'`, increment `devflow.board.automation.executions{outcome=depth_blocked}`, and stop.
  2. Otherwise run the rule action in a nested savepoint / isolated `REQUIRES_NEW` or bounded inner execution (`6s` timeout) under the Board lock so any action failure (e.g., deleted label, column at hard cap 500) records `status = 'FAILED'` and NEVER rolls back the user's originating mutation!
  3. Any resulting mutation invokes `BoardAutomationEngine.evaluate(..., depth + 1, visited + (ruleId, taskId))`.
- Cap: max 50 rules per board; `board_automation_executions` query returns latest 50 rows per board.

### D2. Built-in Bug/Feature templates and custom board templates

Add Board-owned `board_task_templates (id, board_id, name, description_template, default_issue_type, default_priority, default_story_points, checklist_items_json, built_in_key, created_by, created_at, updated_at)`:
- Built-in templates (`BUG` and `FEATURE`) are served deterministically for every active board (synthesized cleanly with stable deterministic UUIDs per `(boardId, builtInKey)` or lazily materialized — serving deterministic built-ins in `BoardTaskTemplateService` avoids polluting every existing board on migration while supporting `POST /columns/{columnId}/tasks/from-template` seamlessly, and prevents deleting built-ins with `409 BUILT_IN_TEMPLATE_IMMUTABLE`!).
- Custom templates: `ADMIN`/`OWNER` CRUD, max 30 per board, case-insensitive unique name per board, optional checklist array (max 20 items, each max 200 chars, Jsoup-sanitized), Fibonacci `defaultStoryPoints` validation matching T-066.
- `POST /api/v1/columns/{columnId}/tasks/from-template`: acquires Board write lock, validates column/template/membership, creates task (allowing optional title/assignee/dueDate override) + all template checklist items atomically in one transaction, triggers `TASK_CREATED` automation rules, and broadcasts STOMP updates.

### D3. Retry-safe idempotent recurring task scheduler

Add Board-owned `board_recurring_tasks (id, board_id, column_id, template_id, title, description, priority, issue_type, story_points, assignee_id, cadence, interval_value, day_of_week, day_of_month, next_run_at, last_run_at, enabled, created_by, created_at, updated_at)` and `board_recurring_task_runs (id, recurring_task_id, scheduled_for, task_id, created_at, CONSTRAINT uq_recurring_task_run UNIQUE (recurring_task_id, scheduled_for))`:
- Cadences: `DAILY` (`intervalValue` 1..30), `WEEKLY` (`intervalValue` 1..12, `dayOfWeek` 1..7 ISO), `MONTHLY` (`intervalValue` 1..12, `dayOfMonth` 1..28 so every month has a valid deterministic date!).
- `BoardRecurringTaskScheduler` (`@Scheduled(fixedDelayString = "${devflow.board.recurring.poll-interval:PT1M}")`, toggleable via `devflow.board.recurring.enabled: true` and directly invocable via `runDueNow()` in integration tests):
  1. Queries due enabled schedule IDs (`next_run_at <= now`, batch 25).
  2. For each schedule inside `REQUIRES_NEW` (`timeout = 6s`): locks the schedule row via `FOR UPDATE SKIP LOCKED`, locks the Board row (`findByIdForUpdate`), skips cleanly if board is archived or schedule disabled/already advanced.
  3. Inserts `(recurring_task_id, scheduled_for)` into `board_recurring_task_runs` FIRST (flushed; a unique constraint violation on retry/duplicate slot immediately exits idempotently without creating a task!).
  4. Creates the task (plus template checklist if `template_id` is present), links `task_id` on the run row, sets `last_run_at = scheduled_for`, advances `next_run_at` to the next future slot strictly `> now` (preventing catch-up flood after downtime), emits STOMP `CARD_CREATED`, and records Micrometer `devflow.board.recurring.runs{outcome}`.

### D4. Schema, GDPR, Security, Observability, Resilience

- **Flyway migration (next free number, append-only, Board-owned):** creates all 5 tables with check constraints, foreign keys (`ON DELETE CASCADE` on `boards(id)`, `ON DELETE SET NULL` on optional `template_id`/`task_id`), partial unique indexes, and H2/PostgreSQL `@ColumnDefault` parity. Zero hardcoded version numbers.
- **GDPR (`AccountCleanupProcessor`):** `USER` deletion anonymizes `created_by` on `board_automation_rules`, `board_task_templates`, and `board_recurring_tasks` to `DeletedUser.ID`, clears `assignee_id = NULL` on `board_recurring_tasks`, and clears any matching `assigneeId` reference in rule action configs if applicable (or `ASSIGN_USER` gracefully logs `FAILED` if assignee is no longer a workspace member!). `WORKSPACE` deletion cascades cleanly.
- **Security:** `ADMIN`/`OWNER` check (`403` for `MEMBER`, generic `404` for outsiders) on all rule/template/recurring mutations; Jsoup sanitization on names/descriptions/comments/checklist titles; strict Jackson deserializers in `BoardJacksonConfiguration` (`:board-api` stays Jackson-free); `TaskRequestSizeLimitFilter` coverage on all new write endpoints; `TaskMutationRequestGuard` rate limiting (`429` + `Retry-After`); zero PII/task titles/comments in logs.
- **Observability:** Micrometer counters `devflow.board.automation.executions{trigger,action,outcome}`, `devflow.board.templates.instantiations{kind,outcome}`, and `devflow.board.recurring.runs{outcome}`.
- **Resilience:** Bounded 6s write TX timeouts, recursion depth cap, `SKIP LOCKED` scheduler isolation, T-050 virtual-thread safe.

### D5. Frontend Architecture

- Add `BoardAutomationPage.tsx` at `/boards/:boardId/automation` (linked via `BoardSubNav`, keyed on `boardId` so switching boards resets state/controllers cleanly) with 3 accessible tabs: **Quy tắc tự động** (CRUD + recent execution history showing `SUCCEEDED`/`SKIPPED_DEPTH_LIMIT`/`FAILED`), **Mẫu công việc** (built-in Bug/Feature badges + custom CRUD), and **Công việc định kỳ** (CRUD + enable/disable toggle + next run display). Non-admins view read-only mode with clear Vietnamese notice.
- Add a lightweight **"Dùng mẫu (Bug / Feature / Tùy chỉnh)"** selector at the top of `CreateTaskModal.tsx` that loads board templates and allows 1-click task instantiation via `createTaskFromTemplate`.

## Risks / Trade-offs

- **Infinite rule loops** -> Bounded by configurable `max-depth` (default `3`) plus `(ruleId, taskId)` visited set, verified with a dedicated cyclic-rule integration test.
- **Downtime catch-up spam on recurring tasks** -> Advance `next_run_at` to the first future slot strictly after `now` after generating one task per due poll, while `UNIQUE (recurring_task_id, scheduled_for)` guarantees retry idempotency.

## Migration Plan

Apply append-only Flyway migration adding the 5 automation/template/recurring tables, deploy backend with `devflow.board.automation.max-depth=3`, then deploy frontend `BoardAutomationPage` and `CreateTaskModal` template selector. Rollback leaves additive tables unused without impacting existing Kanban/List/Sprint flows.
