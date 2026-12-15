# Tasks

## 1. Schema and GDPR persistence

- [x] 1.1 Write Testcontainers PostgreSQL migration tests verifying `board_automation_rules`, `board_automation_executions`, `board_task_templates`, `board_recurring_tasks`, and `board_recurring_task_runs` (`uq_recurring_task_run` unique receipt), cascade deletes on board removal, and GDPR cleanup in `AccountCleanupProcessor`.
- [x] 1.2 Add the next free number Flyway migration, JPA entities/repositories with H2/PostgreSQL parity, and `AccountCleanupProcessor` / `BoardManagementService` cleanup updates. Verify Testcontainers migration tests pass.

## 2. Automation rules API and recursion-bounded engine

- [x] 2.1 Write H2 and PostgreSQL integration tests covering rule CRUD (`ADMIN`/`OWNER` vs `MEMBER` `403` vs foreign `404`, 50-rule cap, strict config validation), automatic rule execution on task create/move/priority/assign/checklist complete, recursion-depth blocking (`SKIPPED_DEPTH_LIMIT` on cyclic rules), and non-fatal handling of failing rule actions.
- [x] 2.2 Implement `:board-api` DTOs, strict Jackson deserializers in `BoardJacksonConfiguration`, `TaskRequestSizeLimitFilter` coverage, `BoardAutomationService`, `BoardAutomationEngine` (hooks in `TaskManagementService`, `TaskMoveExecutor`, `TaskChecklistService`), and `BoardAutomationController`. Verify backend tests pass.

## 3. Task templates and idempotent recurring tasks

- [x] 3.1 Write H2 and Testcontainers PostgreSQL integration tests covering built-in `BUG`/`FEATURE` templates, custom template CRUD (`ADMIN`/`OWNER`, built-in delete rejected `409`), atomic `POST /columns/{columnId}/tasks/from-template` (task + checklist items), recurring schedule CRUD, scheduled execution, and concurrent/retry idempotency proving zero duplicate tasks for the same `scheduled_for` slot.
- [x] 3.2 Implement `BoardTaskTemplateService`/`Controller`, `BoardRecurringTaskService`/`Controller`, and `BoardRecurringTaskScheduler` (`FOR UPDATE SKIP LOCKED` + `uq_recurring_task_run` receipt + Micrometer metrics). Verify backend tests pass.

## 4. Frontend Automation Page and CreateTaskModal template picker

- [x] 4.1 Write Vitest tests covering `boardApi` automation/template/recurring helpers, `BoardAutomationPage` (rule CRUD + execution log display, template management, recurring schedule CRUD, non-admin read-only state, `boardId` switch reset), and `CreateTaskModal` creating a task from built-in Bug/Feature templates.
- [x] 4.2 Implement `BoardAutomationPage.tsx`, route `/boards/:boardId/automation` in `App.tsx`, `BoardSubNav.tsx` link, `CreateTaskModal.tsx` template picker, and `boardApi.ts` / `types/board.ts` additions. Verify Vitest tests pass.

## 5. Verification

- [x] 5.1 Run `./gradlew check` (including `:verifyModuleBoundaries` and Testcontainers) from `backend/`.
- [x] 5.2 Run `npm run lint`, `npm test`, and `npm run build` from `frontend/`.
- [x] 5.3 Run `openspec validate t-075-board-automation-and-templates --strict` and verify all tasks are complete.
- [x] 5.4 Open the implementation PR targeting `develop` with test evidence and link it on Trello T-075 ([PR #87](https://github.com/N-Tien-L/DevFlow/pull/87) merged).

## Workflow follow-up

- Archive the change with `/openspec-archive-change` after the PR merges into `develop` and move Trello T-075 to `Done`.
