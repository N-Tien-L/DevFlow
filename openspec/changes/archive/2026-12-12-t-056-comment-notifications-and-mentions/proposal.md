# Proposal

## Why

Task comments currently persist as sanitized plain text and refresh the task detail, but they do not notify collaborators or support targeted mentions. Adding validated, bounded mentions and post-commit notifications makes discussion discoverable without sending alerts for uncommitted comments or exposing workspaces to non-members.

- **Author:** Tien Lam (@tienlam15)
- **Trello:** [T-056](https://trello.com/c/ctujkJPV/75-t-056-implement-comment-notifications-mention-support) (To Do)

Acceptance criteria from the ticket:
- “Add `TaskCommentedEvent` implementing `DevFlowEvent` in `:common` (after-commit pattern, carrying `eventId`, `workspaceId`, `boardId`, `taskId`, `taskKey`, `commentId`, `actorId`, `assigneeId`, `mentionedUserIds`, bounded excerpt).”
- “Validate mentioned user IDs against workspace membership (prevent IDOR / mentioning non-members; cap max mentions per comment to prevent notification spam).”
- “`notification-impl` consumes `TaskCommentedEvent`, deduplicates by `eventId`, excludes actor, sends in-app + `/user/queue/notifications` realtime alerts distinguishing mention vs task comment.”
- “Frontend: `@mention` autocomplete picker in `TaskDetailModal` comment input + highlight mentioned users + notification item click navigates to task.”

## What Changes

- Add a Board-owned comment-mention contract with bounded mention count, current-workspace membership checks, persisted mention references, and a stable `task.commented` event published only after the comment transaction commits.
- Deliver one deduplicated in-app and realtime notification per eligible recipient: mentioned members receive a mention alert and an unmentioned assignee receives a task-comment alert. The author is excluded.
- Add member autocomplete and rendered mention highlighting to task details, and make comment notifications open the referenced task.
- Keep comment text plain and sanitized, and bound the event excerpt so notification content never carries unbounded user input.

## Capabilities

### New Capabilities

- `task-comment-notifications`: comment mention validation and rendering, after-commit event behavior, recipient selection, deduplication, and task navigation.

### Modified Capabilities

None. The existing MCP and GitHub identity capabilities are unrelated.

## Impact

| Module | Change | Owner |
|---|---|---|
| `common` | Add `TaskCommentedEvent` and `EventTypes.TASK_COMMENTED` | Tien Lam |
| `board-impl` | Validate/persist mention references and publish after-commit event; add comment response/request data | Tien Lam |
| `notification-impl` | Consume comment event and deliver per-recipient mention/comment alerts | Tien Lam |
| `frontend` | Mention picker, highlighted comment mentions, and task notification navigation | Tien Lam |

**Schema:** A Board-owned table may store validated mention references and render positions. Any Flyway migration uses the **next free number** and raw user UUIDs; no foreign key crosses module ownership.

**Out of scope:** Email delivery (P1), watcher subscriptions (P1), and changing comment authorization or task permissions beyond mention membership validation.
