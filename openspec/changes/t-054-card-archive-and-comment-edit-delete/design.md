# Design

## Context

`TaskController` already guards task writes and uses ETags for task replacement. `TaskManagementService`, `TaskMoveExecutor` and `BoardManagementService` use board-level serialization for position and deletion changes. `TaskCommentService` already sanitizes comment content and records task audit and STOMP updates. `CommentEntity` has created and updated timestamps with no edit marker or version.

## Goals / Non-Goals

Keep card identity and relations stable through archive and restore. Keep audit metadata sufficient to identify edits and moderation actions with no historical comment bodies.

## Decisions

### D1. Archive lifecycle and active reads

Reuse the Board write lock and existing task ETag format for archive operations. Parse new endpoint preconditions with the specified 400/428/412 responses while preserving the task replacement endpoint's current error mapping. Check authentication, scope and parent board state under the lock. Parse the required strong ETag and check it on state change. If the state already matches, return its current ETag and representation without a second mutation. Archive removes the card from active positions and compacts remaining positions. Restore clears the metadata and appends to the active sequence in the original column. Position operations and archive/restore always use the same active-only sequence. Reads for archived detail retain the original scope rules and expose archive state. The archived list sorts by `archivedAt DESC, id ASC`, uses bounded pages (size 1–100, default 20) and allows authorized reads of an archived parent board with restore disabled.

Use explicit active queries for board snapshots, column pages and totals, movement, creation, analytics that represent current work, the AI deadline candidate query and the active project task listing used by AI/MCP. Keep archived rows discoverable for direct ID/key lookup and existing reference, cleanup, and historical audit paths. Reject archived task updates, moves (including Git-triggered transitions), comments and ordinary task deletion with a safe conflict. Column deletion must explicitly check all tasks, including archived rows, before relying on FK cascades. Keep existing explicit board/workspace deletion semantics. T-055 uses the same active visibility predicate for discovery.

### D2. Comment concurrency and moderation

Store a separate JPA `@Version` on comments so unrelated task edits do not invalidate a comment. Comment create/list supplies numerical versions for strong ETags before every patch/delete. Check resource scope using task and comment IDs together, then author or current moderator role, and validate the required If-Match precondition in the board-serialized transaction. Return 412 for stale or optimistic locking conflicts. Reuse creation sanitization and its 5,000-code-point limit for edits, plus bounded JSON body and Jakarta validation. Skip writes for identical sanitized content at the current version. Set `editedAt` from the server clock only on a content change. A delete removes the content and keeps an audit row independent of the deleted comment.

Use the existing synchronous Board-to-Auth membership check for all operations. For deleting another author’s comment, use the existing public read `AuthApi.findWorkspacesForUser` and its `WorkspaceSummary.role()` for the exact workspace. Evaluate role on each request within the mutation, with no cache or client role claim. Deny known non-moderators and fail closed if authority is unavailable. Only the author can edit. The frontend derives visible controls from the current user and workspace role, and the API remains authoritative.

### D3. Audit and realtime

In the same write transaction record `ARCHIVE` and `RESTORE` for task archive changes. Record comment edits and deletes under the existing `TASK` resource with `UPDATE` action and structured comment ID and operation metadata. This keeps both identifiers after content removal and avoids counting comment deletion as task deletion in historical analytics. Expose safe comment actions in the existing task activity reader. Publish `CARD_ARCHIVED` or `CARD_RESTORED` after commit with affected column, active-list, detail and archive drawer refresh scopes. Use `CARD_UPDATED` with the existing comments invalidation hint for edit/delete. Board produces the STOMP messages and authorized board subscribers consume them. Clients coalesce updates and reload on reconnect, handling stale modal writes and reconciling a drawer page that becomes empty. No new or changed `DevFlowEvent`. The existing membership check is synchronous and unrelated status and reference-deletion events do not fire for archive/restore. Comment edits and deletes do not publish new-comment notifications.

### D4. Schema

Use the next free number for an append-only migration. Board owns the affected tables.

| Table | Change |
|---|---|
| `tasks` | Add non-null `is_archived` default false and nullable `archived_at` and `archived_by`. Check consistency between state and archive timestamp, requiring active rows to have no archive actor. Keep the actor as a soft user ID and allow it to be cleared by account-deletion cleanup. Add an archived-list partial index covering column, archive time and ID. |
| `task_comments` | Add nullable `edited_at` and non-null optimistic version default zero for existing and new comments. |
| `board_audit_events` | Add nullable `comment_id` and `comment_operation` metadata to existing task audit rows. Enforce that both appear together and only on eligible `TASK` rows. Store no comment content and keep existing retention. |

## Security, observability, resilience

- JWT, persisted membership and scoped IDs gate every board, task and comment operation. Use per-actor mutation quotas and a separate archive read budget. Return non-leaking ProblemDetail with 429 and Retry-After for throttling. Honor account deletion cleanup for soft actor references. Keep raw content and PII out of operational telemetry.
- Reuse Board request timers and count archive, restore, edit, delete, policy denial, stale version and publish outcomes with bounded labels. Use correlation IDs to trace audit writes and STOMP failures.
- Bound DB statement and lock waits and roll back on failures. Retrying archive/restore after an uncertain response is safe. Refresh and re-evaluate versions before a comment retry. No remote dependency or provider circuit breaker applies.

## Risks / Trade-offs

- Treating archived cards as active in a secondary query would leak stale work into search or automation. Review every task query and exercise both active and historical paths in tests.
- A legacy backend can display archived cards and mutate them. Roll forward after archive is used, or coordinate a data-preserving rollback with archive and task writes paused until a compatible backend is restored.

## Migration Plan

Apply the additive migration with existing tasks active and existing comments unedited. Deploy the backend before enabling UI controls. Keep migrated metadata on rollback and follow the compatibility constraint above.
