# Tasks

## 1. Schema and task entity mapping

- [x] 1.1 Write Testcontainers PostgreSQL schema migration tests verifying `tasks.issue_type` default `'TASK'`, `tasks.story_points` Fibonacci check constraint, `task_links` uniqueness/no-self-loop constraints, cascade deletes, and H2 entity defaults.
- [x] 1.2 Add the next free number Flyway migration and update `TaskEntity`, `TaskLinkEntity`, `TaskLinkRepository`, and `AccountCleanupProcessor` (`created_by` anonymization). Verify Testcontainers migration tests pass.

## 2. Dependency links, cycle detection, and N+1-free reads

- [x] 2.1 Write H2 API and query-count integration tests covering `GET/POST/DELETE /api/v1/tasks/{taskId}/links`, direct and transitive DFS cycle rejection (`4xx` ProblemDetail), self-link/duplicate/cross-board/capacity/archived rejections, membership IDOR checks, rate limiting, and verifying constant SQL query count (no N+1) when loading a 20-task column page with dependencies.
- [x] 2.2 Implement `TaskIssueType`, link DTOs, `TaskLinkReader`, `TaskLinkService`, `TaskLinkController`, STOMP `CARD_LINKS_CHANGED`, and dependent-column `affectedColumns` invalidation in `TaskMoveExecutor` / `TaskManagementService` when a blocker crosses `DONE` or is archived/restored/deleted. Verify H2 API tests and Testcontainers concurrent-cycle race test pass.

## 3. Issue type and story points API

- [x] 3.1 Write H2 API tests covering `PATCH /api/v1/tasks/{taskId}` (with `If-Match` ETag, partial update, clearing `storyPoints` to `null`, invalid values like `4`/`34`, missing/stale `If-Match`), plus additive `issueType` and `storyPoints` handling on `POST /columns/{id}/tasks`, `PUT /tasks/{id}`, and `GET` responses.
- [x] 3.2 Implement `PatchTaskEstimationRequest` / `PATCH /api/v1/tasks/{taskId}` and additive fields on `CreateTaskRequest`, `UpdateTaskRequest`, `TaskListItem`, and `TaskResponse`. Verify backend tests pass.

## 4. Frontend dependency UI and estimation badges

- [x] 4.1 Write Vitest tests for `boardApi` link/estimation calls, `TaskDependenciesSection` (adding/removing links, rendering cycle/validation ProblemDetail errors), estimation controls in `TaskDetailModal`/`CreateTaskModal`, and `Blocked` / issue type / story points badges on `TaskCard` including STOMP refresh when a blocker moves to Done.
- [x] 4.2 Implement `TaskDependenciesSection.tsx`, wire estimation selectors into `TaskDetailModal.tsx` and `CreateTaskModal.tsx`, render `Blocked`, issue type, and story points badges on `TaskCard.tsx`, and update `boardMutation.ts` / `useBoardSync.ts`. Verify Vitest tests pass.

## 5. Verification

- [x] 5.1 Run `./gradlew check` (including `:verifyModuleBoundaries` and Testcontainers) from `backend/`.
- [x] 5.2 Run `npm run lint`, `npm test`, and `npm run build` from `frontend/`.
- [x] 5.3 Run `openspec validate t-066-task-dependencies-and-estimation --strict` and verify all tasks are complete.
- [x] 5.4 Open the implementation PR targeting `develop` with test evidence and link it on Trello T-066 ([PR #81](https://github.com/N-Tien-L/DevFlow/pull/81) merged).

## Workflow follow-up

- Archive the change with `/openspec-archive-change` after the PR merges into `develop` and move Trello T-066 to `Done`.
