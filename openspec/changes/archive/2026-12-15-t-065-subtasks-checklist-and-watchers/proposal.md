# Proposal

Trello: [T-065](https://trello.com/c/4HezCWI2/92-t-065-implement-task-subtasks-checklist-watcher-subscriptions) (Backlog)

## Why

Developers need to break cards into trackable checklist items with visible card progress and subscribe as watchers to tasks they care about without being the assignee. Today only assignees and explicitly mentioned users receive task notifications, and granular subtask progress is trapped in free-text Markdown descriptions.

### Acceptance criteria from Trello

> Create/edit/delete checklist items in a task works properly; card displays `x/y` progress and updates in real time on changes.
>
> Watcher subscribe/unsubscribe is persisted durably and publishes an event so watchers receive notifications when the task changes.
>
> API verifies board membership before adding/editing checklist items or watchers, returning appropriate 403/404 responses.
>
> The actor performing a change does not receive a notification for their own action (no notification loop).

## What Changes

- Add ordered, bounded task checklist items (`POST/PATCH/DELETE /api/v1/tasks/{taskId}/checklist-items` plus list endpoint) with batch-loaded `checklistCompleted` / `checklistTotal` counters on task list and detail responses and real-time STOMP updates.
- Add persistent task watcher subscriptions (`GET/POST/DELETE /api/v1/tasks/{taskId}/watchers`), publish after-commit `TaskWatcherSubscribedEvent` in `:common`, expose read-only `BoardApi.findTaskWatcherIds(UUID)`, and extend `notification-impl` to notify current member watchers on task activity while excluding the actor and deduplicating recipients.
- Add `TaskChecklistSection`, watcher toggle controls in `TaskDetailModal`, and live `x/y` checklist progress counters on `TaskCard`.

## Capabilities

### New Capabilities

- `task-checklists-and-watchers`: covers ordered task checklist items, real-time card progress counters, watcher subscriptions, `TaskWatcherSubscribedEvent`, and watcher delivery on task lifecycle changes.

### Modified Capabilities

- `task-comment-notifications`: extends comment alert delivery so current member watchers (excluding the actor and already-notified mentioned users or assignees) also receive comment notifications.

## Impact

| Area | Owner | Impact |
|---|---|---|
| `common` | Xuan Le | New `TaskWatcherSubscribedEvent` implementing `DevFlowEvent` and `EventTypes.TASK_WATCHER_SUBSCRIBED` |
| `board-api` | Xuan Le | Checklist and watcher DTOs, `BoardApi.findTaskWatcherIds`, additive card progress/watcher fields, and STOMP invalidation types |
| `board-impl` | Xuan Le | `task_checklist_items` and `task_watchers` persistence, checklist/watcher controllers and services, batch readers, STOMP broadcasts, and GDPR account cleanup |
| `notification-impl` | Tien Lam (review) / Xuan Le (integration) | `NotificationEventListeners` handling `TaskWatcherSubscribedEvent` and fan-out to watchers across task, comment, Git/CI, and risk events without cross-impl imports |
| Frontend | Xuan Le | `TaskChecklistSection`, watch toggle button in `TaskDetailModal`, `x/y` badge on `TaskCard`, and STOMP sync |
| Board schema via `app` | Xuan Le | Append-only Flyway migration adding `task_checklist_items` and `task_watchers` |

Nested sub-cards with separate assignees/due dates, AI checklist generation (T-060), and email/chat webhook delivery (T-062, T-063) are out of scope.
