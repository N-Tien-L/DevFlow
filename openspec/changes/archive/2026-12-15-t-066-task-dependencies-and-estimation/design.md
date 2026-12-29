# Design

## Context

See `proposal.md` for motivation. `TaskEntity` currently stores title, description, priority, assignee, due date, position, archive metadata, and optimistic `@Version`. `TaskManagementService` batch-loads labels via `TaskLabelReader` to avoid N+1 queries and locks the owning `BoardEntity` (`findByIdForUpdate`) before mutating board-scoped state. `TaskController` currently exposes `POST /columns/{columnId}/tasks`, `PUT /tasks/{taskId}` (requiring `If-Match`), `PATCH /tasks/{taskId}/move`, and `DELETE /tasks/{taskId}`.

## Goals / Non-Goals

**Goals:**
- Enforce directed acyclic dependency graphs (DAG) atomically under the Board write lock so concurrent link creations cannot race into a cycle.
- Keep board/column list queries O(1) in SQL statement count via batch projection (`TaskLinkReader`).
- Support both `PATCH /api/v1/tasks/{taskId}` (partial estimation updates with `If-Match`) and additive fields on existing create/replace/list/detail DTOs without breaking current clients.

**Non-Goals:**
- Cross-board or cross-workspace links.
- Blocking drag-and-drop moves of a blocked task (blocked status is informational, not a hard workflow lock).
- Sprint burndown or workload aggregation (deferred to T-069, which consumes `storyPoints` from this change).

## Decisions

### D1. Single-direction edge storage and atomic DFS cycle detection

Store every dependency as one normalized row in Board-owned `task_links (blocker_task_id, blocked_task_id)`. The API accepts `direction: "BLOCKS" | "BLOCKED_BY"` and `targetTaskId` on `POST /api/v1/tasks/{taskId}/links`, normalizes into `(blocker, blocked)`, acquires the Board write lock (`findByIdForUpdate`), verifies both tasks exist on that same active board and neither is archived, rejects self-links (`blocker == blocked`), checks duplicate edge and per-direction cap (25), then runs iterative DFS over the board's active edges starting from `blocked` to verify `blocker` is not reachable.

**Alternatives considered:** Storing two mirrored rows per link (doubles write/consistency complexity); running DFS outside the board lock (vulnerable to concurrent two-edge cycle race).

### D2. Batch-loaded blocked counts and dependent-column STOMP invalidation

Define `blockedByCount` as the number of `task_links` rows where `blocked_task_id = task.id` and the blocker task is active (`is_archived = false`) and its column's `status_category <> 'DONE'`. `TaskLinkReader.blockedByCountByTaskIds(Collection<UUID>)` executes one grouped JPQL/SQL query per task page (mirroring `TaskLabelReader`).

When `TaskMoveExecutor.move(...)` transitions a task into or out of a `DONE` status category, or when `TaskManagementService` archives, restores, or deletes a task, query distinct column IDs of active tasks that have this task as a blocker and merge those column IDs into `BoardMutationData.affectedColumns` so subscribed clients automatically refresh blocked badges on affected cards. Add `BoardMutationType.CARD_LINKS_CHANGED` for link create/delete broadcasts targeting both tasks' columns and `TASK_DETAIL`.

### D3. Issue Type & Story Points contracts

Add `TaskIssueType` (`TASK`, `BUG`, `FEATURE`, `CHORE`) to `board-api` and `board-impl`. Restrict `storyPoints` to `null` or Fibonacci set `{1, 2, 3, 5, 8, 13, 21}` via both bean/service validation and a SQL `CHECK` constraint.

Provide `PATCH /api/v1/tasks/{taskId}` (with `If-Match`, accepting optional `issueType` and `storyPoints` with explicit field-presence detection like `PatchColumnRequest`/`CreateTaskRequest` so omitted fields are preserved while explicit `storyPoints: null` clears points). Also add optional additive `issueType` / `storyPoints` fields to `CreateTaskRequest` and `UpdateTaskRequest` (defaulting to `TASK` / preserving existing values when omitted by legacy clients) and include `issueType`, `storyPoints`, `blockedByCount`, and `blocked` on `TaskListItem` and `TaskResponse`.

### D4. Schema and cross-module events

- **Flyway migration (next free number, append-only, Board-owned):**
  - `ALTER TABLE tasks ADD COLUMN issue_type VARCHAR(20) NOT NULL DEFAULT 'TASK'` with `CHECK (issue_type IN ('TASK','BUG','FEATURE','CHORE'))`. Set `private TaskIssueType issueType = TaskIssueType.TASK;` and `@ColumnDefault("'TASK'")` on `TaskEntity` for H2 parity.
  - `ALTER TABLE tasks ADD COLUMN story_points INT NULL` with `CHECK (story_points IS NULL OR story_points IN (1,2,3,5,8,13,21))`.
  - `CREATE TABLE task_links (id UUID PRIMARY KEY, board_id UUID NOT NULL REFERENCES boards(id) ON DELETE CASCADE, blocker_task_id UUID NOT NULL REFERENCES tasks(id) ON DELETE CASCADE, blocked_task_id UUID NOT NULL REFERENCES tasks(id) ON DELETE CASCADE, created_by UUID, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, CONSTRAINT uq_task_links_edge UNIQUE (blocker_task_id, blocked_task_id), CONSTRAINT ck_task_links_no_self CHECK (blocker_task_id <> blocked_task_id))` plus indexes on `(board_id)`, `(blocked_task_id)`, and `(blocker_task_id)`.
  - Extend `AccountCleanupProcessor` (`USER` cleanup) to anonymize `task_links.created_by` to `DeletedUser.ID`.
- **Cross-module `DevFlowEvent`:** No new or changed `DevFlowEvent` is required; all dependency and estimation state stays inside `board`. The existing synchronous fail-closed `WorkspaceMembershipCheckRequestedEvent` (Board -> Auth) and after-commit `TaskStatusChangedEvent` remain unchanged.

### D5. Security, Observability, Resilience

- **Security:** Every endpoint requires JWT authentication and current workspace membership checked both before and after acquiring the Board lock. Cross-board/cross-workspace task IDs return generic `404` (IDOR prevention). Mutations go through `TaskMutationRequestGuard` (`BoardRateLimiter`, `429` + `Retry-After`). Audit history logs `LINK_CREATED`, `LINK_DELETED`, and `UPDATE` (`issueType`, `storyPoints`) with IDs only.
- **Observability:** Reuse `BoardApiMetricsInterceptor` and `BoardTaskMutationMetrics`; add Micrometer counter `devflow.board.task_links` tagged by `action` (`create|delete`) and `outcome` (`success|cycle_rejected|conflict|not_found`). Structured logs include `correlationId`, `boardId`, `taskId`, and error code only — never task titles or user PII.
- **Resilience:** All operations are local database transactions bounded by transaction timeouts (6s writes, 4s reads) under Hikari pool limits; no external network provider is called, so outbound retries and provider circuit breakers do not apply. No blocking I/O occurs inside `synchronized` blocks (T-050 compliant).

## Risks / Trade-offs

- **Large board DFS traversal** → Bound board graph reads to `(blocker_task_id, blocked_task_id)` UUID projection indexed by `board_id` and cap links at 25 per direction per task; DFS finishes in sub-millisecond memory.
- **Dependent-column fan-out on DONE moves** → Deduplicate `affectedColumns` before STOMP broadcast so clients coalesce column refreshes cleanly.

## Migration Plan

Apply the append-only Flyway migration (additive columns with defaults + new `task_links` table), deploy backend, then deploy frontend UI. Rolling back frontend or backend leaves additive columns/table harmlessly intact.
