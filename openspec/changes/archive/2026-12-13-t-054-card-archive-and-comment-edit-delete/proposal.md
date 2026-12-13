# Proposal

Trello: [T-054](https://trello.com/c/BYKbBO2M/73-t-054-implement-card-archive-restore-comment-edit-delete) (To Do)

## Why

Teams need to remove cards from active work while keeping their history and restoring them when needed. Comment authors need to correct their own comments, and workspace owners and admins need a way to remove comments.

### Acceptance criteria from the dispatch

> Soft-archive tasks (`is_archived`, `archived_at`, `archived_by`) via "next free number" Flyway migration; restore archived tasks; default board view excludes archived tasks; archived drawer/list endpoint with pagination; audit events & STOMP broadcast.
>
> Comment edit (`PATCH /api/v1/tasks/{taskId}/comments/{commentId}`, stores `edited_at`) and delete (`DELETE`), enforcing author-only for edit and author-or-workspace-admin/owner for delete, preserving auditability and optimistic/validation checks.

## What Changes

- Add reversible card archiving, an archived-card drawer and explicit archive and restore APIs. Preserve the separately confirmed permanent delete flow for active cards.
- Add versioned comment edits and deletes, edited timestamps, audit records and realtime invalidation.

## Capabilities

### New Capabilities

- `card-archive-and-comments` covers card archival, restoration and comment management.

### Modified Capabilities

- `deadline-risk-detection` excludes archived tasks from candidate selection.
- `mcp-server` excludes archived tasks from the existing `getMyTasks` result.

## Impact

| Area | Owner | Impact |
|---|---|---|
| `board-api` | Xuan Le | Additive archive and comment response fields and realtime types |
| `board-impl` | Xuan Le | Archive services, list predicates, comment preconditions, audit and realtime |
| Frontend | Xuan Le | Archive drawer, restore controls and comment edit/delete |
| Board schema via `app` | Xuan Le | Archive metadata, comment edit metadata and version |
| AI/MCP, Auth and Git/CI | Tien Lam (AI/MCP and Auth), Xuan Le (Git/CI) | Regression checks for existing public reads and Auth role data |

The permanent bulk purge scheduler and comment version history UI are out of scope.
