# Design

## Context

`V2__board_schema.sql` defines Board-owned `task_tags` and `task_tag_mappings`. The dispatch calls the second table `task_tag_links`. Use the actual V2 name. The mapping already has a task-first composite primary key, a reverse tag index and cascading foreign keys. `TaskManagementService` assembles column pages and card detail. `BoardPage` already has a paginated hydration coordinator and local text, assignee and priority filters.

## Goals / Non-Goals

Preserve existing task API shapes through additive fields and keep task ordering independent of display filters. A label has one authoritative catalog row per board.

## Decisions

### D1. Catalog and assignment transactions

Use `BoardManagementService` write conventions throughout. Resolve the workspace from the board or task, verify membership, take the Board write lock, then re-read scope and board state before mutation. Acquire existing actor/account protection before the board lock. Catalog and assignment writers use the same lock, so simultaneous label creates and attaches cannot bypass caps, and a concurrent delete cannot leave orphan assignments. The existing join PK handles assignment uniqueness. Count only distinct mappings after verifying the label and task share a board. A duplicate attach or detach of an absent mapping for an existing same-board label succeeds without mutating. A missing label yields 404. If T-054 has shipped, archived cards remain read-only and restored cards retain their labels. Catalog deletion can remove shared metadata from archived card responses through existing cascading links.

Sanitize and trim visible names before validating, normalize hex to uppercase and use the DB's `lower(name)` equality for duplicate checks. Use Jakarta request validation plus normalized checks. A cap of 50 labels means the entire sorted catalog fits in one response. Use batch projections keyed by task ID for each returned task page or snapshot and a scoped query for detail. Never lazy-load labels once per card. Keep live catalog metadata on reads so a label rename needs no fan-out update to task rows.

### D2. Realtime and audit

Persist Board audit metadata in the mutation transaction with actor, resource and changed fields. Use existing BOARD audit records for catalog changes and TASK records for assignment changes. Reuse the Board invalidation topic and `BoardRealtimePublisher` after-commit callback. Add `LABEL_CATALOG_CHANGED` with a label-catalog refresh target and invalidate loaded pages/details for rename or deletion. Add `CARD_LABELS_CHANGED` with task and column IDs and task-list/detail refresh targets. Use IDs and changed fields in payloads, with membership checks at subscribe and outbound delivery. Treat task labels as a separate assignment resource so updates do not invalidate the task's editable-fields precondition. The producer is `board-impl`, and consumers are authenticated frontend board sessions. Reconnect refetches authoritative data. No new or changed `DevFlowEvent`. The existing synchronous `WorkspaceMembershipCheckRequestedEvent` still runs from Board to Auth and remains fail-closed.

### D3. Frontend filtering

Reuse `boardSyncCoordinator` and the existing guarded hydration path for partially loaded boards. Keep original ordering and the existing filtered-mode drag restrictions. Use a shared predicate for text, assignee, priority and new filter state. Make Unassigned mutually exclusive with a named assignee. Use local calendar midnights with half-open intervals to handle timezone boundaries and daylight savings. Recompute local date boundaries after midnight and on focus. Generation guards prevent stale catalog or task pages from overwriting a new board state. Render label names as text with accessible chip contrast and keyboard-operable controls.

### D4. Schema

One append-only Flyway migration using the next free number adds a unique expression index on `task_tags (board_id, lower(name))` and checks for nonblank trimmed names and six-digit hex colors. Both existing tables remain Board-owned. The migration performs preflight checks for duplicate normalized names, malformed rows, cross-board mappings and over-cap legacy data. If any are found, fail with an actionable operator message and reconcile separately before retry. Do not rewrite the historical migration, rename the join table or drop rows. Reuse the existing mapping FK indexes. Current write paths serialize all cap checks and validate relationships in service code.

## Security, observability, resilience

- Require JWT and current membership. Resolve and compare parent IDs from persisted relationships. Use separate configurable per-actor read and shared mutation budgets, bounded bucket retention and 429 with Retry-After. Use safe ProblemDetail for invalid input, conflicts and unavailable membership. Denials never reveal another board’s labels.
- Extend Board request timers and outcome counters for catalog and assignment operations. Count rejected writes and realtime publish failures with fixed tags. Log correlation IDs and outcome codes, omitting label names, user text and credentials.
- Bound query and write-lock time and return recoverable errors. Retry idempotent reads and assignments in the client with bounded backoff and respect Retry-After. Recover a lost catalog-create response by reloading before resubmitting. No external provider is involved, so network client timeouts and provider circuit breakers do not apply.

## Risks / Trade-offs

- A catalog rename can invalidate many loaded cards. Coalesce refreshes with existing board synchronization and fetch only bounded pages.
- Large boards may exceed the initial hydration cap. Preserve a visible incomplete state and continue via explicit paging or retry.

## Migration Plan

Run the preflight and additive migration, deploy the backend, then enable UI affordances in the frontend deploy. A coordinated UI/backend rollback can leave the label rows and constraints in place until re-deploy.
