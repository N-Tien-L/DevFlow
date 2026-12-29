# Proposal

Trello: [T-053](https://trello.com/c/BdGbgVeQ/72-t-053-implement-board-labels-tags-tasktags-advanced-board-filters) (To Do)

## Why

Teams need shared labels for categorizing cards and filters for finding work on busy boards. The Board schema already contains the label and assignment tables.

### Acceptance criteria from the dispatch

> Board-scoped label CRUD (name, hex color validation, unique per board, max label limit per board/task, workspace membership + IDOR checks, rate limiting).
>
> Attach/detach labels on tasks, include labels in task responses, broadcast STOMP board mutation.
>
> Frontend: manage labels, assign chips on cards/modal, advanced board filters (label, due date: overdue/today/this week, unassigned).

## What Changes

- Add board label management and idempotent task label assignment APIs. Include labels on card and detail responses and synchronize updates through the board feed.
- Add label chips, board label management and composable label, due-date and unassigned filters.

## Capabilities

### New Capabilities

- `board-labels-and-filters` covers the label lifecycle, assignments and board filtering.

### Modified Capabilities

None.

## Impact

| Area | Owner | Impact |
|---|---|---|
| `board-api` | Xuan Le | Label DTOs, additive task response fields and invalidation contract |
| `board-impl` | Xuan Le | Board-scoped APIs, audit, authorization, persistence and realtime |
| Frontend | Xuan Le | Board filters, label manager, task card and task modal |
| Board schema via `app` | Xuan Le | Additive constraints on existing label tables |

Cross-board global labels and custom fields are out of scope.
