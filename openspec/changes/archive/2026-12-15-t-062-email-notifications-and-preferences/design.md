# Design

## Context

NotificationEventListeners resolves recipients after commit. NotificationService.deliver inserts into notifications in REQUIRES_NEW, deduplicates on (event_id, recipient_id) and pushes STOMP after commit. TaskSummary.projectId means workspace and lacks board identity. AiEventListeners publishes CI summaries with a null task. Existing spring.mail and Compose Mailpit serve transactional mail.

## Goals / Non-Goals

Support five event categories, independent channel preferences, scoped mutes, immediate email and local daily summaries. Keep current in-app defaults. Exclude marketing, authentication mail changes, arbitrary recipients, historical backfill and provider-specific APIs.

## Decisions

### Sources and module boundaries

- Reuse TaskCreatedEvent for assigned creation, TaskCommentedEvent for comment and mention, and RiskDeadlineFlaggedEvent for deadline. Keep existing stable IDs and deterministic legacy IDs. Add common TaskAssignedEvent (EventTypes.TASK_ASSIGNED = `task.assigned`, UUID eventId, workspaceId, boardId, taskId, assigneeId, actorId, correlationId and Instant occurredAt). Board publishes after commit only on a changed non-null assignee in individual and bulk edits. Skip stale assignments and self-actions.
- Avoid depending on summaries, log access or T-059. On first transition to FAILED, including inserts, GitCI uses CiWorkflowIngestion's repository plus commit SHA / PR head link union. Publish one common CiTaskFailedEvent per distinct linked task after commit (EventTypes.CI_TASK_FAILED = `ci.task_failed`, UUID eventId derived from internal attempt and task, workspaceId, repositoryId, pipelineId, taskId, correlationId and Instant occurredAt). Validate actual repository binding. Apply the same link lookup to new and updated attempts and page large fan-outs. No links means no broadcast. This captures multiple linked tasks without extending the deprecated GitCiApi lookup. Both new records implement DevFlowEvent. Keep the existing summary consumer for legacy in-app only, never enqueue email from summaries. Use the same deterministic attempt/task event ID for linked summaries with an internal attempt UUID so the receipt suppresses duplicates. Legacy non-UUID summaries keep existing IDs.
- Notification consumes through AFTER_COMMIT with fallback for already committed publishers. Use read-only BoardApi.findTaskContext(taskId) returning optional {workspaceId,boardId,assigneeId,active} to avoid changing all TaskSummary callers. Check task visibility and workspace binding. Use BoardApi.findTaskWatcherIds for comment, CI and deadline. Preserve mention over assignee over watcher, deduplicate before routing, exclude actors and recheck AuthApi.isWorkspaceMember. No fallback to a lower-priority category when disabled. Assignment goes to the new assignee only. Other event types retain existing behavior.
- Add read-only AuthApi.findVerifiedEmail(userId) returning Optional<String> for active verified users. Resolve inside the sender only. Notification depends on public APIs and common, never other implementations or foreign tables. Existing NotificationApi callers and auth email services stay independent.

### User contract and UI

Account-wide settings follow the authenticated JWT user. No request accepts userId, address, template, custom link or subject. Under /api/v1/notifications expose:

- GET /preferences returns 200 {version,zoneId,digestTime,channels}. Channels has exactly ASSIGNMENT, COMMENT, MENTION, CI_FAILURE, DEADLINE_RISK, each {inApp:boolean,email:OFF|IMMEDIATE|DAILY}. Defaults version 0, UTC, 08:00, true and OFF. PUT /preferences replaces the full document atomically and returns 200 with incremented version. Require a known IANA zone, strict HH:mm and complete validated map. Reject stale versions with 409.
- POST /mute accepts {workspaceId,scope:BOARD|TASK,targetId,muted:boolean}, idempotent upsert or delete, 204. Validate current membership and actual ownership through BoardApi.findBoard or task context. GET /mute?workspaceId=&scope=&targetId= returns 200 {muted,effectiveMuted} with identical checks. Either board or task mute suppresses both channels of these five categories until removed. Unmuting a task cannot override its board.
- GET /digest/preview returns 200 {zoneId,localDate,scheduledAt,total,items,truncated}, at most 50 authorized entries for the next due run including eligible carryover. Entries contain category, occurredAt, workspaceId and taskId. Never consume, send or mark read. Cache-Control no-store.
- Jakarta validation and existing limiter with separate user mutation and preview quotas. RFC 7807 for 400 invalid input, 401 missing session, 404 inaccessible target, 409 stale version, 429 plus Retry-After and 503 unavailable dependencies. Fail closed on uncertain scope.
- AccountPage provides labelled channel controls, timezone, send time and preview. Board and task menus provide reversible mutes and inherited status. Show loading, empty, validation, stale save and throttling states. Use typed relative clients, AbortSignal, ProblemDetail helpers and clear state on account change.

### Atomicity and suppression

In NotificationService.deliver, serialize decisions per recipient with a short database lock shared with settings changes. Insert a unique event receipt, then optional inbox row and independent eligible email intent in the same transaction. Never gate email on inbox insertion. Preserve suppressed receipts to prevent replay after unmute. Return the inserted inbox row for post-commit STOMP only. No SMTP in a request, listener or database transaction.

Apply current settings and both mutes at intake, preview and immediately before each attempt. Cancel pending items when their channel is disabled, mode changes or scope is muted. Recheck membership, current board after moves, target existence and verified address. Skip revoked or deleted items, retry transient lookup failures without sending. Never resurrect cancelled work. A send already handed to SMTP cannot be recalled.

### Daily scheduling and delivery

Store UTC timestamps. On opt-in initialize the recipient cursor at enrollment. At configured local time include eligible DAILY items by intake time in the previous local calendar day, using half-open local midnight boundaries converted to instants. A gap uses the first valid instant and overlap uses the earlier offset. Scan each minute on a bounded executor. Lock the recipient, create one run per recipient and scheduled local date, attach unclaimed items and advance the durable UTC cutoff atomically. After downtime or zone changes, carry forward all still-unclaimed items from the prior cutoff up to the new local midnight, never move the cutoff backwards. Skip duplicate dates and empty runs. Preview uses the same selector. Freeze item IDs on claim, filter again on retry, never include immediate items. Aggregate counts by category, cap details at 50 and link to the application for the rest.

Use a dedicated bounded executor and short SKIP LOCKED claims with token and lease longer than the transport deadline. Recover expired leases, fence stale completion and send outside transactions. Use JavaMailSender through Notification's EmailSender with spring.mail and external Resend/Brevo credentials, required authenticated STARTTLS and hostname validation outside local Mailpit. Retain 5s connect and 10s read/write limits. Resilience4j breaker, exponential backoff starting at 30s with jitter capped at 1h, five attempts, terminal FAILED on exhaustion or permanent rejection. Stable Message-ID per intent or digest. No blind resend after success. SMTP can duplicate if the relay accepts before a crash.

### Security and observability

Use fixed subjects, a validated single recipient, trusted frontend origin and typed UUID links. Reject CR/LF headers. Escape each HTML value, include a plain-text alternative and exclude comments, logs, task descriptions and AI output. Never persist addresses or rendered bodies in work tables. Disable transport debug. Log only bounded outcomes and MDC correlationId restored and cleared per job. No exception text, email, PII or content. Record devflow.notification.email outcomes, retries, latency, queue age, suppression and breaker health with bounded labels.

## Migration Plan

Add one new Notification-owned Flyway migration at remote maximum plus one after checking T-059 and PR #91. User references follow notifications.recipient_id with ON DELETE CASCADE. Workspace, board and task IDs are soft references. Purge affected work and mutes on workspace deletion and periodically remove inaccessible orphan targets.

- notification_preferences(user_id PK, version, zone_id, digest_time, digest_cutoff_at, next_due_at) and notification_channels(user_id FK cascade, category, in_app, email_mode, PK user/category). Enforce enums and non-null settings. Index next_due_at.
- notification_mutes(user_id, workspace_id, scope, target_id, created_at) with composite primary key excluding created_at and checked scope.
- notification_receipts(event_id, recipient_id, received_at) with composite PK. Seed from existing notifications to prevent historical mail on replay.
- notification_email_outbox(id UUID PK, event_id, recipient_id, workspace_id, board_id, task_id, category, mode, occurred_at, received_at, digest_run_id nullable, correlation_id, status, attempts, next_attempt_at, claim_token, lease_until). Unique (event_id, recipient_id), FK to receipt. Index due work, expired leases and pending recipient/time.
- notification_digest_runs(id UUID PK, recipient_id, local_date, zone_id, cutoff_at, correlation_id and same dispatch fields), unique (recipient_id, local_date). Enforce same recipient on item association. Only immediate items and digest runs are sendable. Check states PENDING, PROCESSING, SENT, CANCELLED, FAILED and nonnegative attempts. Purge terminal work after 30 days and receipts after 90 days when no surviving inbox or work references them.

Deploy additive schema first, then consumers and opt-in UI. Disable dispatch for rollback and retain pending rows for checked recovery. Restore the previous app without dropping data. Coordinate shared EventTypes, configuration, architecture docs and frontend integration with T-059. Preserve the merged watcher behavior represented in the still-active T-065 delta, reconcile archive order without editing that change.

## Risks / Trade-offs

The transactional guarantee starts at Notification intake. The existing in-process after-commit event bus can lose events before intake on process death. Durable producer outboxes across every module would expand the ticket. Receipt retention bounds replay protection. SMTP handoff is at-least-once. Alert on delivery backlog and failed jobs. Timezone changes may delay an item to the next eligible local date.

## Testing strategy and acceptance

Use a fixed clock, PostgreSQL concurrency tests and Mailpit. Demonstrate persisted settings after login, both mute levels, email-only delivery, repeated and rolled-back events, stale membership, moves, retry cancellation, concurrent digest claims, DST, timezone changes, escaped multipart content and redacted diagnostics. Verify real browser settings and preview on desktop/mobile. No live mail provider.
