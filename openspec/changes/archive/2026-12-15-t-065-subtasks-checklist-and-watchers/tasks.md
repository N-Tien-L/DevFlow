# Tasks

## 1. Schema, entities, and cross-module event contract

- [x] 1.1 Write Testcontainers PostgreSQL migration tests verifying `task_checklist_items` (constraints, position ordering, cascade delete), `task_watchers` (composite PK, user index, cascade delete), and GDPR user account cleanup (`task_watchers` removal and `created_by` anonymization).
- [x] 1.2 Add the next free number Flyway migration, `TaskWatcherSubscribedEvent` and `EventTypes.TASK_WATCHER_SUBSCRIBED` in `:common` (documenting in `docs/ARCHITECTURE.md` Section 4), `BoardApi.findTaskWatcherIds(UUID)` in `:board-api`, entities/repositories, and `AccountCleanupProcessor` updates. Verify Testcontainers migration tests and `:verifyModuleBoundaries` pass.

## 2. Checklist API and batch card progress

- [x] 2.1 Write H2 API tests covering `GET/POST /api/v1/tasks/{taskId}/checklist-items`, `PATCH/DELETE /api/v1/tasks/{taskId}/checklist-items/{itemId}`, ordering/reordering, sanitization, 50-item cap, archived task/board conflicts, cross-task IDs, membership `403`/`404` checks, rate limits, STOMP `CARD_CHECKLIST_CHANGED`, and N+1-free batch `checklistCompleted`/`checklistTotal` loading on column pages.
- [x] 2.2 Implement checklist DTOs, `TaskChecklistReader`, `TaskChecklistService`, `TaskChecklistController`, and additive card progress fields on `TaskListItem` / `TaskResponse`. Verify backend checklist tests pass.

## 3. Watcher subscriptions and notification delivery

- [x] 3.1 Write H2 API and multi-module integration tests covering `GET/POST/DELETE /api/v1/tasks/{taskId}/watchers` (idempotency, 100-watcher cap, membership checks, rollback suppressing `TaskWatcherSubscribedEvent`), plus `NotificationEventListeners` tests proving watchers receive status, comment, PR, CI, and risk alerts, never duplicate mention/assignee alerts, skip former members, and never notify the actor (no notification loop).
- [x] 3.2 Implement `TaskWatcherService`, `TaskWatcherController`, `TaskEventPublisher.publishWatcherSubscribed`, `BoardService.findTaskWatcherIds`, and watcher recipient fan-out in `NotificationEventListeners`. Verify all `board-impl`, `notification-impl`, and cross-module `app` tests pass.

## 4. Frontend checklist section, watcher toggle, and card counter

- [x] 4.1 Write Vitest tests covering `boardApi` checklist/watcher methods, `TaskChecklistSection` (add, toggle, edit, reorder, delete, cap/error handling), watcher toggle button state in `TaskDetailModal`, and live `x/y` progress counter on `TaskCard` updated via STOMP.
- [x] 4.2 Implement `TaskChecklistSection.tsx`, add watcher toggle to `TaskDetailModal.tsx`, display `x/y` checklist counter on `TaskCard.tsx`, and wire `CARD_CHECKLIST_CHANGED` in `boardMutation.ts` / `useBoardSync.ts`. Verify Vitest tests pass.

## 5. Verification

- [x] 5.1 Run `./gradlew check` (including `:verifyModuleBoundaries` and Testcontainers) from `backend/`.
- [x] 5.2 Run `npm run lint`, `npm test`, and `npm run build` from `frontend/`.
- [x] 5.3 Run `openspec validate t-065-subtasks-checklist-and-watchers --strict` and verify all tasks are complete.
- [x] 5.4 Open the implementation PR targeting `develop` with test evidence and link it on Trello T-065 ([PR #82](https://github.com/N-Tien-L/DevFlow/pull/82) merged).

## Workflow follow-up

- Archive the change with `/openspec-archive-change` after the PR merges into `develop` and move Trello T-065 to `Done`.
