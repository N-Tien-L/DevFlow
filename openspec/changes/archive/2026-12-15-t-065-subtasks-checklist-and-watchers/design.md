# Design

## Context

See `proposal.md` for motivation. `TaskManagementService` manages card reads/writes under the Board lock protocol and batch-loads labels via `TaskLabelReader`. `NotificationEventListeners` in `notification-impl` already injects `BoardApi` and `AuthApi` and persists alerts via `NotificationRepository.insert(...)` which enforces `ON CONFLICT (event_id, recipient_id) DO NOTHING`. Currently `NotificationEventListeners.consume(...)` only notifies `summary.assigneeId()`, and `on(TaskCommentedEvent)` notifies `mentionedUserIds` plus `assigneeId`.

## Goals / Non-Goals

**Goals:**
- Provide fast, ordered checklist items with batch-loaded `x/y` progress counters on every card and real-time STOMP sync.
- Keep strict module isolation (`board-impl` never imports `notification-impl` and vice versa): cross-module communication uses `DevFlowEvent` in `:common` and read-only `BoardApi.findTaskWatcherIds(UUID)` in `:board-api`.
- Prevent self-notification loops and duplicate alerts across mentions, assignee, and watchers.

**Non-Goals:**
- Subtasks with independent assignees, due dates, or columns.
- Email/Slack watcher digests (handled downstream in `notification` by T-062/T-063).

## Decisions

### D1. Checklist persistence, ordering, and batch card progress

Create Board-owned `task_checklist_items` with contiguous zero-based `position` maintained under the Board write lock (`findByIdForUpdate`), capped at 50 items per task. Sanitize titles with `Jsoup.clean(..., Safelist.none()).strip()` (1–255 code points). `TaskChecklistReader.progressByTaskIds(Collection<UUID>)` executes one grouped query (`COUNT(*)` and `SUM(CASE WHEN is_completed THEN 1 ELSE 0 END)`) per column page so board loading has zero N+1 queries.

Add `BoardMutationType.CARD_CHECKLIST_CHANGED` carrying `taskId`, `columnId`, `affectedColumns`, and `BoardRefreshTarget.TASK_LISTS` + `TASK_DETAIL`, broadcast via `BoardRealtimePublisher` after commit.

### D2. Watcher persistence and cross-module event/notification architecture

Create Board-owned `task_watchers` with composite primary key `(task_id, user_id)` and cap at 100 watchers per task. `POST /api/v1/tasks/{taskId}/watchers` subscribes the authenticated workspace member (idempotent: already watching returns 200 without re-publishing an event; new subscription persists and registers after-commit `TaskWatcherSubscribedEvent`). `DELETE /api/v1/tasks/{taskId}/watchers` unsubscribes the caller idempotently (`204`). `GET /api/v1/tasks/{taskId}/watchers` returns `watcherCount`, `watching`, and watcher user IDs for authorized board members.

- **New `DevFlowEvent` in `:common`:**
  - `TaskWatcherSubscribedEvent` (`EventTypes.TASK_WATCHER_SUBSCRIBED = "task.watcher_subscribed"`): final immutable class carrying `eventId`, `taskId`, `boardId`, `workspaceId`, `watcherUserId`, `actorId`, `correlationId`, `occurredAt`.
  - **Producer:** `board-impl` (`TaskEventPublisher`, **after-commit** pattern via `TransactionSynchronizationManager`).
  - **Consumer:** `notification-impl` (`NotificationEventListeners` via `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)`). Because self-subscription has `watcherUserId == actorId`, no self-notification is sent; if a future admin-add flow has `watcherUserId != actorId`, `NotificationEventListeners` verifies membership and delivers an alert. Document in `docs/ARCHITECTURE.md` Section 4.
- **Read-only cross-module contract (`board-api`):**
  - Add `List<UUID> findTaskWatcherIds(UUID taskId)` to `BoardApi` (implemented by `BoardService` in `board-impl`, backed by indexed lookup on `task_watchers(task_id)`).
  - Update `NotificationEventListeners.consume(...)` (for `TaskStatusChangedEvent`, `GitPrOpenedEvent`, `GitPrMergedEvent`, `CiFailureSummarizedEvent`, `RiskDeadlineFlaggedEvent`) and `on(TaskCommentedEvent)` to collect candidate recipients in priority order (`mentionedUserIds` -> `assigneeId` -> `board.findTaskWatcherIds(taskId)`), skip `actor` and already-delivered IDs in the event pass, recheck `auth.isWorkspaceMember(recipientId, workspaceId)`, and call `service.deliver(...)` with the same stable `eventId` (relying on the existing `(event_id, recipient_id)` unique constraint for replay idempotency). A delivery failure for one watcher must not block remaining recipients.

### D3. Schema and GDPR cleanup

- **Flyway migration (next free number, append-only, Board-owned):**
  - `CREATE TABLE task_checklist_items (id UUID PRIMARY KEY, task_id UUID NOT NULL REFERENCES tasks(id) ON DELETE CASCADE, title VARCHAR(255) NOT NULL, is_completed BOOLEAN NOT NULL DEFAULT FALSE, position INT NOT NULL, created_by UUID, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, CONSTRAINT ck_task_checklist_position_non_negative CHECK (position >= 0), CONSTRAINT ck_task_checklist_title_nonblank CHECK (length(btrim(title)) > 0))` + index `(task_id, position)`.
  - `CREATE TABLE task_watchers (task_id UUID NOT NULL REFERENCES tasks(id) ON DELETE CASCADE, user_id UUID NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, CONSTRAINT pk_task_watchers PRIMARY KEY (task_id, user_id))` + index `(user_id)`.
- **GDPR account cleanup:** Extend `AccountCleanupProcessor` (`USER` kind) to delete all `task_watchers` rows for the deleted user and anonymize `task_checklist_items.created_by` to `DeletedUser.ID`. Task/board/workspace cascades automatically remove checklist and watcher rows via `ON DELETE CASCADE`.

### D4. Security, Observability, Resilience

- **Security:** Every endpoint requires JWT auth and verifies workspace membership via `WorkspaceMembershipPermissionService` (fail-closed synchronous `WorkspaceMembershipCheckRequestedEvent`). Foreign workspace task IDs return `404`/`403` without disclosing task/checklist/watcher data. All mutations pass through `TaskMutationRequestGuard` (`BoardRateLimiter`, `429` + `Retry-After`). Audit entries record IDs and action types only — never checklist item text.
- **Observability:** Record `devflow.board.checklist.mutations{action,outcome}`, `devflow.board.watchers.mutations{action,outcome}`, `devflow.task.events.dispatch{eventType="task.watcher_subscribed",outcome}`, and `devflow.task.events.consume{eventType,consumer="notification",outcome}`. Logs carry `correlationId`, `taskId`, `boardId`, and counts only — zero checklist text or user PII.
- **Resilience:** All database operations use bounded transaction timeouts and Hikari pool limits; STOMP broadcast and notification delivery run after commit so transient WebSocket or per-recipient notification errors never roll back checklist/watcher commits. No external network provider is called; no blocking I/O occurs inside locks (T-050 compliant).

## Risks / Trade-offs

- **Watcher fan-out latency on high-activity tasks** → Bounded by the hard 100-watcher cap per task and per-recipient independent `REQUIRES_NEW` delivery transactions; membership check uses `AuthApi.isWorkspaceMember` outside board locks.
- **Race between watcher removal and in-flight notification** → `NotificationEventListeners` checks current workspace membership immediately before delivering each alert, and `ON CONFLICT (event_id, recipient_id)` guarantees idempotency on replay.

## Migration Plan

Run the append-only Flyway migration adding `task_checklist_items` and `task_watchers`, deploy backend (`common`, `board`, `notification`), then deploy frontend UI. Rollback leaves the additive tables unused without breaking prior endpoints.
