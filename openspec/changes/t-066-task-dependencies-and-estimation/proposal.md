# Proposal

Trello: [T-066](https://trello.com/c/TxFBh2wo/93-t-066-implement-task-dependencies-blocks-blocked-by-issue-type-story-points) (Backlog)

## Why

Teams planning sprints need to express blocking dependencies between cards, classify work by issue type, and estimate effort with story points. Without explicit dependency links and cycle checks, blocked work is hidden on the Kanban board and downstream sprint reporting lacks structured estimation data.

### Acceptance criteria from Trello

> Create/delete `blocks`/`blocked by` links works; creating a cycle is rejected with a 4xx error and clear message.
>
> Card displays a `Blocked` badge when at least one blocking dependency is not Done and updates automatically when the dependency moves to Done.
>
> Issue Type (`TASK`/`BUG`/`FEATURE`/`CHORE`) and Story Points are persisted accurately, validated against the allowed range, and displayed on the UI.
>
> Loading a board with many tasks and dependencies does not trigger N+1 queries (verified by query count).

## What Changes

- Add directed same-board task dependency links (`blocks` / `blocked by`) with DFS cycle detection, workspace membership and IDOR checks, and batch query projections so board reads stay free of N+1 queries.
- Add `issueType` (`TASK`, `BUG`, `FEATURE`, `CHORE`, default `TASK`) and optional Fibonacci `storyPoints` (`1, 2, 3, 5, 8, 13, 21`) to tasks via `PATCH /api/v1/tasks/{taskId}` as well as additive fields on existing task create/replace/read contracts.
- Surface `Blocked` badges, issue type chips, and story point badges on Kanban cards with automatic STOMP updates when a blocking dependency enters or leaves a `DONE` column, and manage links and estimation fields inside `TaskDetailModal`.

## Capabilities

### New Capabilities

- `task-dependencies-and-estimation`: covers directed blocking links with cycle prevention, N+1-free blocked state derivation, and task issue type and story point management.

### Modified Capabilities

None.

## Impact

| Area | Owner | Impact |
|---|---|---|
| `board-api` | Xuan Le | `TaskIssueType`, dependency link DTOs, partial task estimation patch request, additive fields on `TaskListItem` / `TaskResponse` / `CreateTaskRequest` / `UpdateTaskRequest`, and STOMP invalidation types |
| `board-impl` | Xuan Le | `task_links` persistence, DFS cycle detection, batch `TaskLinkReader` projections, `TaskLinkController` / `TaskLinkService`, `PATCH /api/v1/tasks/{taskId}`, move/archive dependent-column invalidation, audit, and rate limiting |
| Frontend | Xuan Le | `TaskDependenciesSection`, estimation selectors in `TaskDetailModal` and `CreateTaskModal`, blocked/type/points indicators on `TaskCard`, and STOMP refresh wiring |
| Board schema via `app` | Xuan Le | Append-only Flyway migration adding `tasks.issue_type`, `tasks.story_points`, and `task_links` |

Cross-board dependencies, Gantt timeline scheduling (T-074), and sprint burndown/workload charts (T-069) are out of scope for this change.
