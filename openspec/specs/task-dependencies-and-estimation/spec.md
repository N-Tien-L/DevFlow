# task-dependencies-and-estimation Specification

## Purpose

Lets workspace members model directed blocking dependencies between tasks on a board without cycles, surface blocked status automatically, and classify tasks with issue types and Fibonacci story points.

## Requirements

### Requirement: Board members can manage directed blocking links without cycles
Workspace members SHALL list, create, and delete same-board blocking links via `GET` and `POST /api/v1/tasks/{taskId}/links` and `DELETE /api/v1/tasks/{taskId}/links/{linkId}`. Each link SHALL store one directed `blocker -> blocked` edge exposed from both perspectives (`BLOCKS` and `BLOCKED_BY`). Self-links, duplicate edges, cross-board links, and any link introducing a direct or transitive cycle SHALL be rejected.

#### Scenario: Creating and deleting a blocking link exposes both directions
- **WHEN** a board member links task A as blocking task B on the same active board
- **THEN** the create endpoint returns 201, task A lists task B under `blocks`, task B lists task A under `blockedBy`, and deleting the link returns 204 and removes it from both tasks

#### Scenario: Cycles, self-links, duplicates, and cross-board links are rejected
- **WHEN** a member submits a self-link, a duplicate edge, a link whose target creates a cycle `A -> B -> C -> A`, or a target task from another board
- **THEN** the API returns RFC 7807 `ProblemDetail` (`400`/`409`/`422` for self/duplicate/cycle with a clear cycle code, or generic `404` for cross-board or non-member access) and persists no link

#### Scenario: Capacity cap and archived state reject mutations
- **WHEN** a task exceeds the maximum allowed links (25 per direction) or either task or the parent board is archived
- **THEN** the API returns `409` with safe `ProblemDetail` and leaves existing links unchanged

### Requirement: Blocked status updates automatically without N+1 queries
Task list items and task details SHALL include `blockedByCount` (count of active blocking dependencies not in a `DONE` column) and `blocked` (`blockedByCount > 0`). Board and column task reads SHALL compute blocked counts via batch queries so query count stays constant regardless of card count. Moving a blocking task into or out of a `DONE` column, archiving/restoring it, or deleting it SHALL update dependent cards' blocked status in real time via STOMP.

#### Scenario: Blocking card finishes and unblocks dependent card
- **WHEN** task A blocks task B and a member moves task A into a `DONE` column
- **THEN** task B's `blockedByCount` drops by one, `blocked` becomes false when zero open blockers remain, and authorized STOMP subscribers refresh task B's column and card badge automatically

#### Scenario: Loading a busy board avoids N+1 dependency queries
- **WHEN** a member loads a column page with 20 tasks that have multiple blocking dependencies
- **THEN** the server fetches blocked counts in a single batch query rather than issuing one dependency query per task

#### Scenario: Unauthorized or rolled-back status change leaks no updates
- **WHEN** a non-member subscribes or a link/move transaction rolls back
- **THEN** no unauthorized dependency metadata is disclosed and no STOMP invalidation is emitted

### Requirement: Tasks persist validated issue types and Fibonacci story points
Every task SHALL have an `issueType` from `TASK`, `BUG`, `FEATURE`, or `CHORE` (defaulting to `TASK`) and an optional `storyPoints` value restricted to Fibonacci values `1, 2, 3, 5, 8, 13, 21` (or `null`). Members SHALL update estimation fields via `PATCH /api/v1/tasks/{taskId}` with `If-Match` ETag as well as existing task create and replace endpoints. Responses SHALL return both fields on cards and task details.

#### Scenario: Updating issue type and story points persists and renders on UI
- **WHEN** a member patches a task with `issueType: "BUG"` and `storyPoints: 5` using the current `If-Match` ETag
- **THEN** the API returns 200 with a new ETag, persists both fields, broadcasts a board update, and the UI displays the issue type chip and story points badge on the card and modal

#### Scenario: Invalid story points, stale ETag, or missing precondition fails safely
- **WHEN** a caller submits `storyPoints: 4` or `storyPoints: 34`, an unknown `issueType`, a missing `If-Match`, or a stale ETag
- **THEN** the API returns `400` for invalid values, `428` for missing `If-Match`, or `412` for stale version with safe `ProblemDetail` and leaves the task unchanged

### Requirement: Dependency and estimation operations enforce access and rate limits
All link and estimation endpoints SHALL require JWT authentication, current workspace membership, and per-actor mutation rate limiting. Failures SHALL return RFC 7807 `ProblemDetail` without leaking cross-workspace task identifiers or stack traces.

#### Scenario: Rate-limited or non-member caller is blocked
- **WHEN** a caller exceeds the board mutation budget or targets a task in a workspace they do not belong to
- **THEN** the API returns `429` with `Retry-After` or generic `404` respectively with no persisted change
