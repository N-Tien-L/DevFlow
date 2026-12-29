# Design

## Context

See `proposal.md` for motivation. `TaskCommentService.create` currently sanitizes and persists comment text in a Board transaction, records audit data, and publishes a task-detail refresh. Comments have no mention metadata. `TaskCreatedEvent` and task status notifications establish the existing `DevFlowEvent` and after-commit notification patterns; `NotificationRepository` deduplicates on `(event_id, recipient_id)`, and `NotificationService` commits before best-effort STOMP delivery.

## Goals / Non-Goals

**Goals:**
- Keep mention identity and authorization Board-owned and verify it against current Auth membership.
- Publish comment context only after the comment and its mention references commit.
- Reuse existing notification persistence, authorization, deduplication, and realtime delivery.
- Preserve the existing plain-text comment contract and client task-detail refresh.

**Non-Goals:**
- Durable email/push delivery, watcher state, or new public APIs for comment subscriptions.
- Adding cross-module JPA relationships or importing another module's implementation.

## Decisions

### Mention request and persistence

Extend comment create input with mention selections containing `userId` and UTF-16 start/end offsets into the sanitized comment text. Java `String` and browser string indices use UTF-16, so the contract avoids translation; the server additionally rejects offsets that split a surrogate pair, overlap, exceed the text, or do not wrap an `@` token. Keep the existing plain-text content unchanged. Return the authoritative user IDs and ranges with comment responses; the frontend resolves labels from its workspace-member list and renders only validated ranges.

Validate no more than 10 distinct IDs per comment using the existing Auth module's read-only `AuthApi.isWorkspaceMember` contract. Do not query another module's repositories. Re-check the author using the current Board membership guard, reject unknown/non-member IDs with one generic validation error, and fail closed if Auth membership lookup fails. A comment without mentions follows the existing create flow.

Add a Board-owned `task_comment_mentions` table with a same-module FK to `task_comments`, raw `user_id`, and validated start/end offsets; constrain each comment/user pair and range ordering, and index `user_id` for cleanup/lookups. The append-only Flyway migration takes the **next free number**. Comment deletion cascades to its mention rows; user IDs remain soft references, consistent with module boundaries.

### Event and delivery

Add `TaskCommentedEvent` in `:common`, implementing `DevFlowEvent` with event type `task.commented`, `occurredAt`, and the required comment/task context. Use the persisted comment UUID as `eventId`: one comment produces one event, and this ID remains stable if the in-process event is retried. Capture task key, board/workspace IDs, current assignee, actor and validated mentioned IDs from the already-loaded task/comment context. Create a plain-text excerpt of at most 160 Unicode code points; never include a full comment or user labels in logs.

The producer is `board-impl` inside the existing comment transaction. Publish through `ApplicationEventPublisher`; a `@TransactionalEventListener(AFTER_COMMIT)` in `notification-impl` handles it. This is the after-commit pattern, not an outbox: comment alerts are advisory and do not protect cross-module state. A process crash after commit but before the listener runs can lose an alert; use an outbox only if the product later makes comment alert delivery durable.

For recipients, notify each mentioned ID except the actor as `task.comment_mentioned`; notify the assignee as `task.commented` only when they were not already a mention recipient and are not the actor. Recheck each candidate's current workspace membership through `AuthApi` before delivery. Pass the event ID, workspace ID, and task ID to existing `NotificationService.deliver`; the existing unique key deduplicates each recipient independently. The mention alert wins if the assignee was mentioned. Store before sending to `/user/queue/notifications`; a STOMP failure does not undo the notification.

### Frontend

Use the existing Auth workspace member search endpoint for autocomplete, scoped to the task workspace; keep the picker bounded and keyboard accessible. Selecting a result inserts its visible `@name` text and records its range/ID for the comment request. Existing task-comment paging receives mention ranges and renders them as text-only styled spans, not HTML or trusted markdown. The notification already carries a task reference UUID; extend the existing notification selection callback only as needed so both new types open the task detail and retain current not-found handling.

### Security, observability, and resilience

- **Authentication/authorization and IDOR:** keep the existing JWT and Board task/workspace membership checks. Verify every mentioned ID against the task's workspace server-side at write time and verify notification recipients again at delivery. Do not reveal whether a rejected mention ID belongs to an account. No client-supplied workspace/task identity is trusted independently of the resolved task.
- **Input validation / abuse:** retain the current comment text sanitization and 5,000-code-point limit, existing body-size and comment rate limits; enforce at most 10 unique IDs and well-formed non-overlapping ranges before persistence.
- **Observability:** record low-cardinality counters for comment event consume outcome and notification type, using existing event/notification metrics. Logs contain event type, outcome, and exception class only—no comment excerpt, mention IDs, names, email, or token.
- **Resilience:** Auth lookups fail closed for mentions. Notification persistence has an independent transaction and recipient dedupe; realtime send is best-effort and the stored notification remains readable. No external network call is introduced, so no circuit breaker is needed.

## Risks / Trade-offs

- [UTF-16 offsets may be stale if the editor text changes after selection] → Revalidate every range against the submitted sanitized text; remove stale selections client-side and reject malformed submissions.
- [The after-commit event is not durable across process failure] → Accept this for advisory in-app alerts; keep persistent recipient deduplication and revisit an outbox only if delivery becomes a business guarantee.
- [Member membership can change between validation and notification delivery] → Recheck membership in the consumer and skip delivery if the recipient is no longer a member.

## Migration Plan

1. Apply the new Board-owned mention-table migration with code that continues to accept comment requests without mention selections.
2. Deploy the backend before enabling the updated frontend; older clients continue using the existing content-only request shape.
3. Roll back by disabling/reverting the UI and backend release. The additive mention table can remain unused; do not delete user comment content or edit an existing migration.
