# Proposal

Trello: [T-055](https://trello.com/c/GJbXthny/74-t-055-implement-workspace-global-search-my-tasks-view) (To Do)

## Why

Developers need to find cards across a workspace without opening each board. They also need a single view of the cards assigned to them across their workspaces.

### Acceptance criteria from the dispatch

> Cross-board workspace search endpoint (`GET /api/v1/workspaces/{workspaceId}/tasks/search?q=...`) matching task key `T-###`, title, description (case-insensitive / trigram or indexed search, excluding archived by default), strictly scoped to workspaces where caller is a member, paginated & rate-limited.
>
> Dedicated `GET /api/v1/tasks/me` (or workspace-scoped `/my-tasks`) endpoint in `board-impl` returning tasks assigned to the caller across accessible boards (due date/priority/status sorting & filtering), cleanly separated from `ai-impl`.
>
> Frontend: `Ctrl/Cmd+K` global search modal + `/my-tasks` page.

## What Changes

- Add workspace-scoped task search with indexed matching, bounded pagination and direct card navigation.
- Add a Board-owned My Tasks API and page supporting filters and sorting across authorized boards.

## Capabilities

### New Capabilities

- `workspace-task-discovery` covers workspace search and the caller’s assignments.

### Modified Capabilities

None.

## Impact

| Area | Owner | Impact |
|---|---|---|
| `board-api` | Xuan Le | Search and assignment page DTOs |
| `board-impl` | Xuan Le | Scoped, indexed task queries and rate limits |
| Frontend | Xuan Le | Global search dialog, navigation and My Tasks page |
| Board schema via `app` | Xuan Le | PostgreSQL search indexes |
| Auth and AI/MCP | Tien Lam | Reuse the Auth public membership read. The MCP tool keeps its existing interface. |

T-054 provides the task archive flag used by both queries. Elasticsearch/OpenSearch, JQL and saved filter presets are out of scope.
