# Design

## Context

Board owns task persistence and workspace-unique task numbers. `TaskEntity.getTaskKey` formats them with at least three digits and the schema permits 1–9999. `ai-impl` already has `MyTasksService` for chat/MCP. It uses `AuthApi.findWorkspacesForUser`, scans public Board projections and caps the result. Board already renders task detail by ID in `BoardPage`.

## Goals / Non-Goals

Use one bounded, Board-owned task query per result page and keep both discovery reads deterministic and authorization-aware. Leave the AI service contract independent of the UI API.

## Decisions

### D1. Workspace search

Use `AuthenticatedActorProvider` and current workspace membership via `WorkspaceMembershipPermissionService` before reading Board data. Qualify row and count queries on the board's persisted workspace ID, active board and active task. Parse a full `T-[0-9]{3,4}` query into a valid canonical number (e.g. `T-007` or `T-1000`). The existing unique workspace/task-number index serves exact lookup. Use bound, lowercased and LIKE-escaped text against title and description with trigram GIN indexes. Rank exact keys first, then `updated_at DESC, id ASC`. Keep literal text matching available for key-shaped queries and return each matching task once. Treat null descriptions as no match and return no description text by default. Search uses one workspace selected by the authenticated user.

### D2. My Tasks and authority

`GET /api/v1/tasks/me` derives the assignee from the current JWT. Resolve the current workspace set through the public `AuthApi.findWorkspacesForUser` once per request, using a typed UUID array or an equivalent bound set for Board queries. If a workspace filter is supplied, require that it appears in this set. Empty memberships return an empty page without a task query. Authority failures return 503 without partial data. The normal request-time membership snapshot governs reads and no cross-request membership caching applies. Keep joins inside Board tables and expose workspace names from the authorized summaries. The Board service does not call or import AI internals.

Allowlist `sort=dueDate|priority|status` and `direction=asc|desc`. Priority order is LOW, MEDIUM, HIGH, URGENT. Status follows TODO, IN_PROGRESS, IN_REVIEW, DONE. Null due dates sort last in either direction, and task ID ASC breaks ties. Support exact priority/status enum filters and optional ISO date `dueFrom` / `dueTo` using inclusive UTC calendar dates with an exclusive upper instant at the next midnight. Reject inverted ranges and invalid values. A date filter excludes missing due dates. Use explicit status category, priority and typed instants in projections.

### D3. Bounded pagination and schema

Both endpoints use nonnegative zero-based `page`, size 1–50 default 20 and an offset cap of 10,000. Validate before computing or executing the offset. Use the same scope and archive predicates for results and counts and read them from one snapshot. Database statement and transaction timeouts apply to both. Keep the existing task-number unique index and add matching trigram GIN indexes on lowercase title and description for active tasks. Add a selective active assignee/due-date index if representative query plans show a benefit over the existing assignee index. Prefer indexed PostgreSQL queries to an external index that would require synchronization. Board owns the indexes on `tasks`. Use the next free number for the append-only migration and verify `pg_trgm` privileges in the PostgreSQL deployment. Reuse the extension if already installed.

### D4. Frontend navigation and events

Mount a keyboard-accessible search dialog in the authenticated shell. Debounce at 250 ms and start at three trimmed characters. Cancel and generation-guard queries on new input, workspace switch, close or sign-out. Provide an authorized workspace picker when no current workspace is set and an on-screen trigger. Escape closes the dialog and restores focus. Build My Tasks as an authenticated route with typed filter and paging controls. Both use the existing authorized request and ProblemDetail handling. Navigate to `/boards/{boardId}?task={taskId}` and open through the existing task-detail request, verifying the returned task belongs to the route's board even if the card's column page has not loaded. Reject mismatched and revoked targets safely.

No new or changed `DevFlowEvent`. Search reuses `WorkspaceMembershipCheckRequestedEvent` with Board producing and Auth resolving the synchronous decision. My Tasks uses the existing public read-only Auth API. Both are read-only and query current Board state.

## Security, observability, resilience

- Require JWT and current workspace membership. Check before querying and keep scope in every result and count predicate. Validate parameters through Jakarta and typed allowlists, bind all SQL values and escape LIKE metacharacters. Apply independent bounded per-actor read rate limits with 429 and Retry-After. Send private, no-store responses. Keep raw queries out of application, access and tracing logs by recording path templates without query strings.
- Record endpoint latency, returned row counts, throttles and query/access failures using bounded tags and correlate errors by request ID. Omit search terms, titles, descriptions and identities from metric labels and operational messages.
- Use bounded DB execution and return safe 503 on timeout. Manual retry honors Retry-After and client cancellation prevents obsolete responses from appearing. In-process Auth and PostgreSQL reads need no external client retry or provider circuit breaker.

## Risks / Trade-offs

- Trigram indexing costs write and storage overhead. Measure representative title and description workloads and verify PostgreSQL query plans for key, text and assignee paths. Statement limits bound poorly selective terms including punctuation-only input.
- Offset pages can shift during concurrent updates. Use a stable total ordering and refresh the first page on filter changes.
- T-054 must land before this change is applied. This gives both endpoints one active predicate without introducing a second archive migration.

## Migration Plan

Verify extension availability and production build time in staging. Install the extension and build indexes using an approved Flyway strategy for measured lock duration, with nontransactional concurrent index creation if needed and a documented recovery for invalid indexes. Deploy APIs after the archive schema exists and deploy the UI after the APIs. Rolling back the application can retain the additive indexes.
