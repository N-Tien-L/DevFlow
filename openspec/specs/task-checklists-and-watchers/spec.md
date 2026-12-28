# task-checklists-and-watchers Specification

## Purpose

Lets workspace members track granular progress on tasks through ordered checklists with real-time card counters and subscribe as watchers to receive task notifications without self-notification loops.

## Requirements

### Requirement: Board members can manage ordered task checklist items
Workspace members SHALL list, create, update, reorder, and delete checklist items on an active task via `GET/POST /api/v1/tasks/{taskId}/checklist-items` and `PATCH/DELETE /api/v1/tasks/{taskId}/checklist-items/{itemId}`. Each item SHALL have a non-blank plain-text title (1–255 characters, stored as typed), a completion boolean, and a contiguous zero-based position. A task SHALL have at most 50 checklist items.

#### Scenario: Creating, toggling, reordering, and deleting checklist items updates card progress
- **WHEN** a member creates two checklist items, marks one completed, and reorders or deletes an item
- **THEN** the API persists the exact order and completion flags, returns updated `checklistCompleted` / `checklistTotal` counts on task list and detail responses, and broadcasts a STOMP update so the card displays `x/y` in real time

#### Scenario: Invalid title, excess capacity, archived state, or wrong task scope is rejected
- **WHEN** a member submits blank/oversized text, a 51st item, an item ID belonging to another task, or mutates an archived card/board
- **THEN** the API returns safe RFC 7807 `ProblemDetail` (`400` for invalid input, `409` for capacity or archived state, generic `404` for wrong task scope) and makes no change

#### Scenario: Unauthorized caller cannot read or mutate checklists
- **WHEN** a non-member of the task's workspace calls any checklist endpoint
- **THEN** the API returns generic `404` (or `403` when membership is denied by board rules) without leaking checklist contents

### Requirement: Workspace members can subscribe and unsubscribe as task watchers
Workspace members SHALL view watcher status and subscribe or unsubscribe via `GET/POST/DELETE /api/v1/tasks/{taskId}/watchers`. Subscriptions SHALL be idempotent per `(task_id, user_id)`, bounded to at most 100 watchers per task, and persisted durably across reloads. Subscribing SHALL publish an after-commit `TaskWatcherSubscribedEvent` over the Spring Event Bus.

#### Scenario: Subscribing and unsubscribing persists and is idempotent
- **WHEN** a workspace member subscribes twice to a task and later unsubscribes twice
- **THEN** each valid call succeeds without duplicate rows, `watching` reflects the caller's subscription state, and `watcherCount` matches distinct active watchers

#### Scenario: Capacity cap, archived board, or non-member access fails safely
- **WHEN** a 101st distinct watcher attempts to subscribe, a caller targets a foreign workspace task, or the board/task is archived
- **THEN** the API returns `409` for capacity/archived state or `403`/`404` for unauthorized access with safe `ProblemDetail` and publishes no event

#### Scenario: Rolled-back subscription publishes no domain event
- **WHEN** watcher persistence fails and rolls back
- **THEN** no `TaskWatcherSubscribedEvent` is published

### Requirement: Task watchers receive notifications for task updates without self-notification loops
When a task's status changes, receives a linked PR event, CI failure analysis, or deadline risk alert, the notification module SHALL deliver an in-app and real-time `/user/queue/notifications` alert to each current workspace-member watcher in addition to the assignee, deduplicating per `(event_id, recipient_id)` and never notifying the actor who triggered the change.

#### Scenario: Watcher receives status-change alert triggered by another member
- **WHEN** user B watches a task assigned to user C and user A moves the task to another column
- **THEN** user B and user C each receive one notification for that event, and user A receives none

#### Scenario: Actor watching their own task triggers no self-notification loop
- **WHEN** user A watches a task and moves, comments on, or subscribes themselves to that task
- **THEN** user A receives zero notifications for their own action

#### Scenario: Former workspace member or duplicate event delivery is suppressed
- **WHEN** a stored watcher has been removed from the workspace before delivery, or an event is replayed
- **THEN** no notification is delivered to the former member and no duplicate row is created

### Requirement: Checklist and watcher endpoints enforce rate limits and batch card reads
All checklist and watcher reads and mutations SHALL require authentication, enforce per-actor rate limiting on mutations (`429` with `Retry-After`), and load card progress counters (`checklistCompleted`, `checklistTotal`) in batch so board pages do not trigger N+1 queries.

#### Scenario: Burst mutations are throttled cleanly
- **WHEN** a member exceeds the mutation rate limit while toggling checklist items or watchers
- **THEN** the API returns `429` with `Retry-After` and leaves stored state unchanged
