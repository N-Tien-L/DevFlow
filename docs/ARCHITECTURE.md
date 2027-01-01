# DevFlow — Architecture

> 🌐 **Language:** **English** (Authoritative Agent Architecture Specification) | [Bản Tiếng Việt (Dành cho Developer)](ARCHITECTURE_VI.md)
>
> Companion to `PRODUCT_SPEC.md` / `PRODUCT_SPEC_VI.md`. Read that first for *what* and *why*; this document covers *how* the system is structured.
>
> **Status:** Architecture style, module boundaries, and tech stack are decided (see Section 9). The system is moving from the modular monolith to five services under T-085. Sections 1 to 7 describe the monolith unless they say otherwise. For the split runtime, the [T-085 design](../openspec/changes/archive/2026-12-31-t-085-five-service-migration/design.md) takes precedence.

---

## 1. Architecture style & rationale

**Original decision: modular monolith.** One codebase, one deployable backend service, internally split into modules with strict boundaries. The table below records the reasoning at that time.

**Current direction (T-085, implementation merged, acceptance tasks open): five services.** The module boundaries made the extraction path in [Section 8](#8-scaling-path--extracting-a-module) usable, so Auth, Board, GitCI, AI and Notification are being split into separate services behind one gateway. Each service has its own database, and distributed events go through RabbitMQ. `backend/app` keeps the monolith as an isolated comparison build.

**Why, given the constraints (2-person team, one semester, must ship a real, working, deployable product):**

| Option | Operational cost | Risk if time runs short | Verdict |
|---|---|---|---|
| Modular monolith | Low — one deploy pipeline, one database, no inter-service network | Low — cut scope inside a module, other modules unaffected | **Chosen** |
| Real microservices | High — N deploy pipelines, service discovery, distributed failure modes | High — one unfinished service can block everything that depends on it | Not chosen at the start; adopted later through T-085 |

The priority for this project is **shipping a working, real, deployable product**, not maximizing the number of independently deployed services. A modular monolith still demonstrates service-oriented thinking — clear module boundaries, explicit communication contracts, and a documented path to extraction — without taking on distributed-systems risk that two people can't absorb in one semester.

**What makes this still "service-oriented" rather than a plain monolith:** modules never call each other's internals directly. All cross-module communication goes through an **in-process event bus**. This is the seam along which any module could later be extracted into a standalone service without the other modules changing — see [Section 8](#8-scaling-path--extracting-a-module).

## 2. Module map

```mermaid
graph TD
    subgraph Clients
        WC[Web client]
        AGENT[AI coding agent]
        GITCI[Git / CI provider]
    end

    subgraph API["API layer"]
        REST[REST API]
        WS[Chat WebSocket gateway]
        MCP[MCP server]
    end

    subgraph Backend["Backend service — modular monolith"]
        AUTH[Auth module]
        BOARD[Board module]
        GITMOD["Git & CI module"]
        AI[AI service module]
        NOTIF[Notification module]
        BUS[("Event bus — in-process pub/sub")]
    end

    DB[(PostgreSQL)]

    WC --> REST
    WC --> WS
    AGENT --> MCP
    GITCI --> REST

    REST --> AUTH
    REST --> BOARD
    REST --> GITMOD
    REST --> AI
    REST --> NOTIF
    WS --> AI
    MCP --> AI

    AUTH <--> BUS
    BOARD <--> BUS
    GITMOD <--> BUS
    AI <--> BUS
    NOTIF <--> BUS

    AUTH --> DB
    BOARD --> DB
    GITMOD --> DB
    AI --> DB
    NOTIF --> DB
```

All three client types (web app, AI coding agent, Git/CI provider) enter through the API layer. No client and no module reaches into another module's internals — everything crosses the event bus.

## 3. Module responsibilities

| Module | Owns | Does not own |
|---|---|---|
| **Auth** | Accounts, workspaces, membership, permissions | Task/board data |
| **Board** | Boards, lists, cards/tasks, assignees, due dates, comments, activity history | Git/CI data, AI logic |
| **Git & CI** | Git webhook ingestion, commit/PR → task linking, CI log ingestion | Task display logic, AI summarization |
| **AI service** | Task breakdown from text, conversational Q&A, CI/CD failure summarization — the single shared brain behind both the chat UI and the MCP server | Direct database writes to Board (it requests changes via events, it doesn't own Board's data) |
| **Notification** | Notification delivery (in-app, push), deadline risk alerts | Deciding *what* counts as risky — that logic lives in AI service or Board, Notification only delivers |

**Why AI service is one module, not split by feature:** task breakdown, Q&A, and CI summarization all sit on the same underlying capability (an LLM reasoning over project context) and are consumed by two different client types (chat UI, MCP server) that must never diverge in behavior. Splitting it would risk duplicated logic between the two access paths — see `PRODUCT_SPEC.md` Section 9.

## 4. Communication contract — event bus

Modules publish and subscribe to typed events. This table is the contract; treat it as the source of truth when implementing a module that reacts to another module's state.

| Event | Published by | Consumed by | Payload (conceptual) |
|---|---|---|---|
| `workspace.membership_check_requested` | Board (synchronous request) | Auth | correlation id, actor id, workspace id; Auth records exactly one membership decision before publication returns; never handle asynchronously |
| `task.references_resolve_requested` | Git & CI (synchronous request) | Board | binding workspace, bounded canonical task keys, correlation id; exactly one complete immutable key/UUID/eligibility response; Board holds board/task share locks through the receipt transaction; no user attribution |
| `task.workspace_check_requested` | Git & CI (synchronous request) | Board | correlation id, workspace id and task id. Board records exactly one task/workspace decision, including archived tasks. GitCI requires a match before reading linked PR data. |
| `task.references_removed` | Board (inside task/board deletion transaction) | Git & CI, AI service | batches of at most 100 task UUIDs; remove associations and restore scalar compatibility mirrors in the same transaction; AI service deletes the tasks' deadline-risk flags and completion-pace rows in the same transaction (T-037); no PII. In the split stack it travels through the outbox, both consumers clean up after the commit and remember the IDs, and unsent Git events stay |
| `task.created` | Board | AI service, Notification | taskId, projectId (workspace id), boardId, columnId, description, eventId, correlationId, actorId, occurredAt |
| `task.assigned` | Board (after commit) | Notification | eventId, workspaceId, boardId, taskId, assigneeId, actorId, correlationId, occurredAt on non-null reassignment |
| `ci.task_failed` | Git & CI (after commit) | Notification | Stable eventId per attempt and linked task, workspaceId, repositoryId, pipelineId, taskId, correlationId, occurredAt. Independent of log access and summarization. |
| `task.commented` | Board (after commit) | Notification | taskId, boardId, workspaceId, taskKey, commentId, eventId (stable, equals commentId), actorId, assigneeId (nullable), at most 10 validated mentioned user ids, bounded plain-text excerpt (at most 160 code points), occurredAt. One committed comment produces one event; the alert is advisory and best effort |
| `task.status_changed` | Board (manual or Git-triggered transition) | Notification, AI service | taskId, boardId, workspaceId, sourceColumnId, destinationColumnId, oldStatus/newStatus (column names), oldStatusCategory/newStatusCategory, cause (manual / git), eventId, correlationId, actorId (nullable for system automation), occurredAt |
| `task.watcher_subscribed` | Board (after commit, T-065) | Notification | eventId, taskId, boardId, workspaceId, watcherUserId, actorId, correlationId, occurredAt; best-effort after-commit signal on newly persisted watcher subscriptions (never emitted on idempotent repeats or rollbacks). Self-subscriptions (`watcherUserId == actorId`) trigger zero notification; cross-actor watcher additions verify workspace membership before delivery |
| `git.commit_linked` | Git & CI | Board | task id, commit sha, repo (owner/name), optional validated GitHub author username, occurredAt (provider commit timestamp) |
| `git.pr_opened` / `git.pr_merged` | Git & CI | Board, Notification | task id, PR url, repo, occurredAt, actorId (nullable DevFlow user UUID for the opener/merger) |
| `git.task_activity_changed` | Git & CI (after commit, T-026) | Board | eventId, workspaceId, repositoryId, bounded batch of at most 100 taskIds, kind (`COMMIT_LINKED` / `PR_UPDATED` / `CI_UPDATED`), occurredAt; best-effort signal triggering Board STOMP `CARD_UPDATED` (`changedFields=["gitActivity"]`) without acquiring Board write locks |
| `ci.failure_recorded` | Git & CI (after READY commits) | Git & CI clustering | eventId, workspaceId, repositoryId, pipelineId, failureId, correlationId, occurredAt. Wake-up only. The durable job handles recovery. |
| `ci.failure_detected` | Git & CI | AI service | Stable event ID, internal pipeline attempt UUID, repository and workspace IDs, provider run/attempt, commit SHA, provider time, opaque sanitized log reference |
| `ci.failure_log_read_requested` | AI service | Git & CI | Synchronous request with persisted event provenance or current workspace membership, returning one bounded sanitized excerpt or a status |
| `ci.failure_summarized` | AI service | Board, Notification | pipeline id, summary text, related task id (if resolved) |
| `ci.analysis_finished` | AI service | Notification | workspace id, pipeline id, linked task ids, result, whether the failure repeats. No text. Notification holds the alert of `ci.task_failed` until this event or for 5 minutes |
| `risk.deadline_flagged` | AI service (hourly deadline-risk scan, T-037) | Notification | task id (`sprintId` always null today), fixed-template reason without user data, severity LOW/MEDIUM/HIGH. Published only after the transaction that records the flag in `ai_deadline_risk_flags` committed, outside any transaction; Notification's listener (`@TransactionalEventListener(AFTER_COMMIT, fallbackExecution = true)`) then alerts the assignee. At most once per task, assignee, severity and due date; best effort, no outbox |
| `user.account_deleted` | Auth (inside the deletion transaction) | Board, GitCI (Notification, AI service: see note) | userId, occurredAt — **no PII**. Board sets `tasks.assignee_id` to NULL, deletes the user's `task_watchers` rows, and replaces the user in comment authors / checklist creators / audit actors with `DeletedUser.ID` (shown as "Người dùng đã xoá"), keeping group content; GitCI sets the user columns of `ci_failure_resolutions` to NULL in the same transaction; Notification's rows go with the user through the `notifications` recipient FK `ON DELETE CASCADE` (T-040A); AI service has no per-user conversation history yet (TODO when it does). Board records a durable cleanup job in the same transaction and runs it after commit, retrying failures with backoff (`board_account_cleanup_jobs`); its write paths and the cleanup serialise on a per-user advisory lock. Consumers must be idempotent (T-009) |
| `workspace.deleted` | Auth (inside the deletion transaction) | Board, AI service | workspaceId, deletedByUserId, occurredAt. Board deletes the workspace's boards (cascading columns, tasks, comments, tags) and its audit rows, through the same durable job mechanism (T-009). AI service deletes the workspace's deadline-risk flags and completion-pace rows synchronously inside the deleting transaction (T-037) |
| `workspace.erasure_requested` | Auth (inside explicit `DELETE /api/v1/workspaces/{id}` transaction, T-064) | Board, Git & CI, AI service, Notification | workspaceId, occurredAt, synchronized single-ack tracking for all four required participants (`@Transactional(MANDATORY)`). Missing or duplicate acknowledgements fail closed and roll back the entire deletion (`503 WORKSPACE_ERASURE_UNAVAILABLE`). Board enqueues dual staging/permanent keys for `PENDING` attachments and evicts STOMP presence `AFTER_COMMIT` |
| `workspace.write_access_requested` | Board, Git & CI, AI service, Notification (synchronous Pattern C, T-064) | Auth | workspaceId, occurredAt, single synchronous `GRANTED` / `DENIED` decision. Auth acquires shared `WorkspaceLifecycleLock (0x7064)` and verifies existence via plain `existsById` without locking the `workspaces` row. Callers fail closed on `DENIED`, `PENDING`, or `AMBIGUOUS` |

T-022 also consumes `workspace.deleted` synchronously in Git & CI: deleting the workspace's repositories cascades its Git rows, associations and receipts inside the deleting transaction. Board owns `tasks.task_number`, its immutable `key_workspace_id` and `board_task_key_counters` (V15). PostgreSQL allocates numbers atomically on every task insert; counters retain namespace tombstones so deletion never recycles a number. The REST task key renders as T-001 through T-9999. Cross-workspace task/parent moves are rejected. Git & CI owns the two association tables in V16; task UUIDs remain soft references, with no cross-module FK/JPA relationship. A legacy scalar link is backfilled with source LEGACY; new ingest uses MESSAGE/TITLE/BRANCH. Scalar `task_id` mirrors only exactly one association. This ticket emits no `git.*` business events and never transitions a task.

**Git notification attribution:** Notification excludes the event's `actorId` and never infers a Git actor from the request `SecurityContext`. A null `actorId` means the actor is unknown, so self-notification cannot be excluded reliably. Existing Git event constructors remain compatible and set it to null. Git & CI populates `actorId` (T-049): the webhook's `sender.id` (humans only, `sender.type = User`) is stored on the PR outbox row, and when the outbox publishes `git.pr_opened` / `git.pr_merged` it resolves that id through `AuthApi.findUserIdByGitHubId` and `AuthApi.isWorkspaceMember` to the DevFlow user who opened or merged the PR, never the PR author. Unlinked, non-member, bot, missing or malformed senders and any lookup failure keep `actorId` null; resolution failures never block or duplicate delivery (metric `devflow.gitci.actor_resolution`). The GitHub id stays inside `git_domain_event_outbox.actor_github_id` and is never placed in an event, API response or log.

**Git event delivery (T-023):** Authenticated webhook receipt, Git rows, associations and `git_domain_event_outbox` (V17, owned by GitCI) commit atomically. Each newly inserted commit/task pair produces `git.commit_linked`. Only a newly inserted PR with action `opened` produces `git.pr_opened`; only a transition into terminal `MERGED` with action `closed` produces `git.pr_merged`. Metadata updates, reopen, close without merge, stale snapshots and equal-version replays emit no new event. No historical backfill occurs. PR times use provider `created_at`/`merged_at`, falling back to validated `updated_at` only when absent/null. Malformed relevant timestamps reject the entire delivery. `actorId` is the DevFlow user linked to the webhook sender when that user is a workspace member (T-049), otherwise null. Payloads exclude email, message/title, raw webhook and secrets.

The worker claims at most 10 rows per batch (`devflow.gitci.outbox.batch-size`, default `10`) with `FOR UPDATE SKIP LOCKED`, commits a 120-second lease (`devflow.gitci.outbox.lease-seconds`, validated `>= batchSize * 6s` per T-047) and token, renews the batch lease before publishing each row, and publishes typed records through `ApplicationEventPublisher` outside the ingest/claim transaction. It checks ownership/deletion before publishing and fences completion/retry by token. Eight attempts, exponential backoff with jitter, `FAILED`, audited workspace-admin requeue endpoints (`GET /api/v1/gitci/workspaces/{workspaceId}/outbox/failed`, `POST .../failed/{eventId}/requeue`, `POST .../failed/requeue`), and expired lease recovery provide at-least-once delivery across failures. A crash after publish can repeat the same immutable payload; Notification deduplicates it. `PUBLISHED` means the synchronous bus returned, not that every consumer's internally caught error was retried. Consumers need their own failure metrics. Board T-024 must apply changes idempotently in its own transaction and prevent backward transitions under reordered delivery.

Task/board deletion removes outbox rows via `task.references_removed` in the deleting transaction; repository/workspace deletion cascades. A deletion between the worker check and publish remains possible; consumers must tolerate missing tasks. Retention (`clean()`) purges at most 1,000 `PUBLISHED` rows older than 7 days (`published-retention-days`), alerts on `FAILED` rows older than 1 day (`failed-alert-after-days`, gauge `devflow.gitci.outbox.failed.aged` + `WARN` log + `failed_alert` counter) before purging `FAILED` rows older than 30 days (`failed-retention-days`, T-047). Commit uniqueness/PR terminal state prevent re-enqueue after retention. The worker pause switch leaves enqueue active. See [T-023 operations](xuan/13_phat_su_kien_git_operations.md) for rollout, metrics and failed-event recovery.

**Rule:** per the active workspace instructions, cross-module communication uses typed events extending `DevFlowEvent`; modules never import another module's internals or call its public interfaces directly. A synchronous request/decision event must be handled on the publishing thread, return exactly one decision, and fail closed when no valid response is received. Domain notifications remain ordinary typed events.

**Git-driven Board transitions (T-024):** V18 snapshots `workspaceId` in the GitCI outbox (with `ix_git_outbox_claim_token` for batch-lease renewal before each published row); its row UUID is the stable `eventId` and `repositoryId` comes from that row. Legacy Git record constructors retain null provenance and cannot authorize Board mutation. The synchronous Board listener calls a REQUIRES_NEW transaction (6s), locks the Board, verifies tenant, and uses category-based forward-only progression: commit → IN_PROGRESS, PR opened → IN_REVIEW, merge → DONE. Only transient failures (full column `TARGET_FULL`, lock/statement timeouts, DB errors) and payload conflicts (`EVENT_CONFLICT`) throw into the bounded GitCI retry queue. Permanent outcomes return without throwing so sibling listeners such as Notification are never blocked and the outbox does not burn retries: `DISABLED` (flag off), `INVALID_EVENT`, and `TENANT_MISMATCH` skip without writing a receipt, while `SKIPPED_TARGET_MISSING` and `SKIPPED_TARGET_AMBIGUOUS` record a terminal receipt. Automation is gated by `devflow.board.git.auto-transition-enabled` (default false).

Board owns `board_git_event_receipts` and `tasks.last_manual_status_changed_at`. Receipt ID/fingerprint prevents replay even after manual reopen; an ID with different payload fails closed. Git provider time at or before the manual column-change watermark is stale; same-column reorder leaves that watermark unchanged. V18 conservatively backfills existing tasks from updated_at. Mutation, positions, MOVE audit (cause GIT, null system actor, source event ID), and receipt are atomic. Task events and CARD_MOVED reuse the existing best-effort after-commit publishers; no durable Board downstream outbox was added. See [T-024 operations](xuan/14_tu_dong_chuyen_trang_thai_task_operations.md) and [verification](xuan/14_tu_dong_chuyen_trang_thai_task_results.md).

**CI failure ingestion and durable events (T-025):** V19 stores completed workflow attempts independently. A failed attempt and its log-fetch job commit with the authenticated receipt. Fetching and redaction run outside the database transaction. A READY excerpt and its CI outbox event commit together. The publisher delivers at least once using the stable event ID. The typed log lookup verifies the stored detection provenance or checks workspace membership through Auth. Legacy constructors preserve source compatibility and cannot grant log access. See the [T-025 runbook](xuan/15_tiep_nhan_loi_ci_operations.md).

**Task Git & CI badges and realtime activity signals (T-026):** V24 adds validated `pull_requests.head_sha` and `head_sha_updated_at` so CI runs triggered on a PR head commit correlate accurately to linked tasks without matching mutable branch names or letting metadata-only PR edits supersede newer commits. Non-transition PR updates, CI completions, and skipped/WIP-full Board transitions emit best-effort `git.task_activity_changed` after commit; `BoardGitActivityRealtimeListener` maps workspace-scoped task IDs to STOMP `CARD_UPDATED` frames (`changedFields=["gitActivity"]`) so clients refresh only affected badge summaries.

**Task event delivery:** Board captures task state as an immutable event snapshot and publishes `task.created` / `task.status_changed` after the database transaction commits. Reordering a task within the same column does not change its status and does not emit `task.status_changed`. Spring's event bus is in-process and synchronous; delivery is not durable across process failure, does not guarantee FIFO across concurrent commits, and has no automatic retry. Use a transactional outbox and idempotent consumers in a separately scoped change before these events trigger side effects that must not be lost.

**Comment mentions and alerts (T-056):** Board validates every submitted mention userId against the task's current workspace membership through `AuthApi` before persisting the comment and its `task_comment_mentions` ranges. A comment carries at most 10 distinct ids and every range must wrap an `@` token, stay within the sanitized UTF-16 text and not overlap another range; failures return one generic `INVALID_MENTION` error and persist no comment or event. The mention table keeps a same-module FK to `task_comments` with `ON DELETE CASCADE`; user ids remain soft references. After commit Board publishes one `task.commented` event whose eventId is the comment id and whose excerpt is capped at 160 code points. Notification rechecks each recipient's current membership at delivery, notifies mentioned members as `task.comment_mentioned`, notifies the assignee as `task.commented` only when not already mentioned, excludes the actor, and relies on the existing `(event_id, recipient_id)` uniqueness for deduplication. Realtime send is best effort after persistence, so a STOMP failure never rolls back the comment or removes the stored notification.

**Task checklists and watcher subscriptions (T-065):** Board owns `task_checklist_items` (capped at 50 items per task, ordered contiguously from 0 under the Board write lock, batch-counted per page without N+1 queries, broadcasting STOMP `CARD_CHECKLIST_CHANGED`) and `task_watchers` (composite PK `(task_id, user_id)`, capped at 100 watchers per task, idempotent subscribe/unsubscribe). Newly persisted watcher subscriptions publish after-commit `task.watcher_subscribed` via `TaskEventPublisher`. Notification reads current watcher user IDs exclusively through read-only `BoardApi.findTaskWatcherIds(UUID)` and fans out alerts for `task.status_changed`, `task.commented`, `git.pr_opened`, `git.pr_merged`, `ci.failure_summarized`, and `risk.deadline_flagged` in priority order (`mention > assignee > watcher`), rechecking workspace membership, deduplicating per `(event_id, recipient_id)`, isolating per-recipient failures, and always excluding `actorId` to prevent self-notification loops.
**Workspace chat webhooks (T-063): no new event.** Notification consumes the four existing events — `ci.task_failed`, `git.pr_opened`, `git.pr_merged` and `risk.deadline_flagged` — through after-commit listeners (`fallbackExecution = true`, same pattern as the email listeners) and renders each into the platform's native payload at enqueue time, so a retry is byte-identical. Workspace chat delivery is workspace-scoped and deliberately independent of the recipient-oriented preferences, mutes and email settings: it never consults a user's `notification_channels`. `risk.deadline_flagged` carries neither a workspace nor an event id, so the workspace is resolved through `BoardApi.findTaskContext(UUID)` and a deterministic legacy event id is derived for `UNIQUE (destination_id, event_id)` deduplication; a sprint-only flag (`taskId == null`) or a task that no longer resolves counts as `skipped`, never as a provider failure. The delivery itself is a durable `chat_webhook_deliveries` row drained by a leased worker, so the in-process bus is not relied on for durability. Design and configuration: [NOTIFICATION_DELIVERY.md](NOTIFICATION_DELIVERY.md).

## 5. API layer

Three access paths, all backed by the same underlying modules — no duplicated business logic per client type:

- **REST API** — CRUD and domain operations consumed by the web client and Git/CI webhooks:
  - **Auth (`/api/v1/auth`):** `POST /register`, `/verify-email`, `/resend-verification`, `/forgot-password`, `/reset-password`, `/login`, `/refresh`; `GET`/`DELETE /me`; `GET`/`POST /workspaces`, `GET /workspaces/{workspaceId}/members`, `PATCH /workspaces/{workspaceId}/members/{memberId}/role`, `DELETE /workspaces/{workspaceId}/members/{memberId}`, `POST /workspaces/{workspaceId}/transfer-ownership`; invitations (`POST`/`GET`/`DELETE /workspaces/{workspaceId}/invitations`, `POST /invitations/accept`); personal access tokens (`POST`/`GET`/`DELETE /tokens`); optional GitHub OAuth when `GITHUB_OAUTH_ENABLED=true` (`GET /providers`, `POST /oauth/github/{authorize,link,reauth}`, `GET /oauth/github/callback`, `POST /oauth/exchange`, `GET /me/sign-in-methods`, `DELETE /identities/github`; native app: `POST /oauth/mobile/{authorize,exchange,complete}`).
  - **Board (`/api/v1`):** boards (`POST /boards`, `GET /workspaces/{workspaceId}/boards`, `GET`/`PATCH`/`DELETE /boards/{boardId}`), columns (`POST`/`GET /boards/{boardId}/columns`, `GET`/`PATCH`/`DELETE /columns/{columnId}`, `PATCH /columns/{columnId}/reorder`), tasks & comments (`POST`/`GET /columns/{columnId}/tasks`, `GET`/`PUT`/`DELETE /tasks/{taskId}`, `PATCH /tasks/{taskId}/move`, `GET`/`POST /tasks/{taskId}/comments`), plus analytics/history read endpoints backed strictly by Board tables (T-052):
    - `GET /api/v1/boards/{boardId}/progress?days=14` (board-wide completion rate, status/priority/column counts, overdue/unassigned totals, and daily created/completed/Git-automation series for `7..90` UTC days; read-only transaction after membership check and dedicated per-actor rate limit).
    - `GET /api/v1/boards/{boardId}/activity?page=0&size=20` and `GET /api/v1/tasks/{taskId}/activity?page=0&size=15` (paginated privacy-safe activity history backed by `board_audit_events`, supporting `MANUAL`, `GIT`, and GDPR `DeletedUser.ID` actors while omitting `client_ip` and `correlation_id`).
    - **HTTP concurrency:** `PUT /api/v1/tasks/{taskId}` requires `If-Match: "task-{id}-v{version}"` (optimistic locking on `tasks.version`). A missing header returns `428 Precondition Required` (`PRECONDITION_REQUIRED`), and a mismatched ETag returns `412 Precondition Failed` (`TASK_CHANGED`). `PATCH /api/v1/tasks/{taskId}/move` uses Board-level locking; lock or data contention returns `409 Conflict` (`BOARD_BUSY` or `DATA_CONFLICT`).
  - **Git & CI (`/api/v1/gitci`):** inbound GitHub webhook (`POST /api/v1/gitci/webhook/github`), workspace-admin outbox ops (`GET /workspaces/{workspaceId}/outbox/failed`, `POST .../failed/{eventId}/requeue`, `POST .../failed/requeue`), and workspace-scoped read endpoints backed strictly by GitCI tables (T-026):
    - `GET /api/v1/gitci/workspaces/{workspaceId}/task-summaries?taskIds=...` (batched up to 50 distinct task UUIDs per call; returns commit/PR/CI badge summaries with canonical GitHub URL allowlisting and per-actor rate limiting).
    - `GET /api/v1/gitci/workspaces/{workspaceId}/tasks/{taskId}/activity` (bounded commit, PR, and latest-attempt CI run breakdown for the task detail modal).
    - `GET`/`POST /api/v1/gitci/workspaces/{workspaceId}/repositories`, `POST .../{repositoryId}/rotate-secret` (OWNER or ADMIN), `POST .../{repositoryId}/test` and `DELETE .../{repositoryId}` (OWNER only; a disconnect erases secrets and keeps Git history). See `docs/GITHUB_REPOSITORY_ONBOARDING.md`.
    - GitCI owns `ci_failed_task_links`, a snapshot of task links for each failed attempt.
    - *Legacy note:* `POST /api/v1/gitci/webhooks/git` and `POST /api/v1/gitci/webhooks/ci` remain unimplemented stubs (`501 Not Implemented`) and are not part of the active API contract.
  - **[CI failure clustering](CI_FAILURE_CLUSTERING.md)** uses GitCI-owned `ci_failure_clusters`, `ci_failure_cluster_jobs` and per-failure membership, with read-only AI embeddings. POST `/api/v1/gitci/failures/cluster` and GET `/api/v1/gitci/failures/clusters` require workspace and repository scope. A member can write down how a grouped failure was solved; the whole group shows that one fix at once, without an approval (`/workspaces/{workspaceId}/failures/{failureId}/resolution`, table `ci_failure_resolutions`). The CI state of a task, the one question after recovery and the failures of a board are under `/workspaces/{workspaceId}/tasks/{taskId}/ci-status`, `.../failures/{failureId}/fix-prompt/dismissal` and `.../boards/{boardId}/failure-groups`. Fixes are off unless `DEVFLOW_GITCI_RESOLUTIONS_ENABLED=true`.
  - **Notification (`/api/v1/notifications`):** `GET /`, `GET /unread-count`, `PATCH /{id}/read`, `POST /read-all`. [Channel preferences and delivery](NOTIFICATION_DELIVERY.md) add `GET/PUT /preferences`, `GET/POST /mute`, `GET /digest/preview`. Notification owns `notification_preferences`, `notification_channels`, `notification_mutes`, `notification_receipts`, `notification_email_outbox` and `notification_digest_runs`. Explicit recipient choices govern inbox and email for assignment, comment, mention, CI failure and deadline risk after recipient selection.
  - **Workspace chat webhooks (`/api/v1/workspaces/{workspaceId}/webhooks`):** `GET` and `POST` (create `201`), `PUT`/`DELETE /{webhookId}` (`204`), `POST /{webhookId}/test` (one sample send, always `200` with the attempt outcome and breaker state). `OWNER`/`ADMIN` only (`403 WORKSPACE_ADMIN_REQUIRED` for a `MEMBER`, `404 WORKSPACE_NOT_FOUND` for a non-member). The destination URL is the credential: AES-256-GCM at rest with `workspaceId:webhookId` AAD, only a server-derived mask such as `https://hooks.slack.com/services/…/****abcd` is ever returned, and a `PUT` that omits `url` preserves the stored ciphertext. Admission and connect time enforce HTTPS/443, the non-public IP and metadata matrix, a configurable provider host allow-list and pinned DNS (`httpclient5`) with redirects never followed (`WEBHOOK_REDIRECT_BLOCKED`). Notification owns `chat_webhook_destinations`, `chat_webhook_destination_events` and `chat_webhook_deliveries`. Operations, configuration keys and rollback: [NOTIFICATION_DELIVERY.md](NOTIFICATION_DELIVERY.md).
  - **AI (`/api/v1/ai`):** `POST /task-breakdown`, `POST /project-query`, plus "Ask the project" and the T-060 remediation pair:
    - `GET /features` says which AI features are on. `GET /project-home`, `POST /project-questions` and `POST /project-questions/explanation` answer from Board and GitCI facts for a workspace member. Rules read the question; the model only turns an odd question into a filter or explains sprint figures. With `DEVFLOW_AI_PROJECT_ASK_ENABLED=false` the last three answer `404`.
    - `POST /plans` turns a request into tasks to review: it answers with similar open or finished tasks found without a model, with one to three questions when the request is vague, or with proposed tasks. Board creates the reviewed tasks with `POST /boards/{boardId}/planned-tasks`, all or none; a retry with the same `planId` creates nothing twice. With `DEVFLOW_AI_PLANNING_ENABLED=false`, `/plans` answers `404` and the earlier breakdown stays.
    - `GET /tasks/{taskId}/blockers` says what blocks a task from Board and GitCI facts, without a model. `GET` and `POST /tasks/{taskId}/saved-summary` read and make one summary per task and language, shared by all members; the model is called only when the task has changed. With `DEVFLOW_AI_TASK_HELP_ENABLED=false` they answer `404`.
    - `POST /tasks/{taskId}/suggested-fix` (optional `{ pipelineId }` body; returns the structured `SuggestedFix` — summary, 1–8 steps, optional untrusted diff, display-only confidence, caveats — for the task's newest linked failed CI attempt, or that exact attempt when `pipelineId` is given).
    - `POST /tasks/{taskId}/checklist` (optional `{ pipelineId }` body; returns a reviewable `AiChecklistProposal` of 1–10 items). AI never writes checklist items: only the existing Board endpoints `POST/PATCH/DELETE /api/v1/tasks/{taskId}/checklist-items` persist them, one confirmed item per call. Both routes resolve the workspace from Board (`findTaskContext`) and check membership before any model call; `409 TASK_ARCHIVED` applies to the checklist route while the suggested fix stays readable on archived tasks.
    - `PUT /workspaces/{workspaceId}/answers/{answerId}/outcome` (`{ outcome }`: `ACCEPTED`, `CHANGED` or `REJECTED`; 204). A suggested fix and a checklist carry an `answerId` only while `devflow.ai.outcomes.enabled` is true (off by default). It has its own limit of 30 per user and minute and uses no AI quota. Table: `ai_answer_outcomes`.
    - Reading those CI failures is a Pattern B synchronous `api` read, not an event: `GitCiApi.findLatestFailedAttemptForTask(workspaceId, taskId)` and `GitCiApi.findLinkedFailedAttemptForTask(workspaceId, taskId, pipelineId)` return only the exact linked attempt (its internal `pipelineId`), so no provider-run fallback and no cross-module table access.
- **Chat & Realtime WebSocket gateway (STOMP)** — real-time AI chat (`/app/chat`, `/app/chat/cancel` → `/user/queue/chat`), live board sync (`/topic/boards/{boardId}`), and user notifications (`/user/queue/notifications`). Calls into AI service the same way MCP does. The server stores no conversation: the web app may send the time zone and up to three finished previous turns with a question. AI treats those turns as untrusted text and never as evidence for an answer.
- **MCP server** — thin adapter exposing AI service's query/analysis capabilities to AI coding agents (Cursor, Claude Code). Implements the same underlying function calls as the chat gateway; it does not reimplement AI logic.
  - **Transport and auth:** SSE (`GET /sse`, `POST /mcp/message`), personal access tokens only (T-038). Each tool runs as the token's owner, and each session is bound to the user who opened it (T-035).
  - **Tools:** `queryProject(projectId, question)` (project Q&A), `lookupCiFailure(workspaceId, pipelineId)` (stored CI failure summary of that run in that workspace), `getMyTasks(workspaceId?)` (the caller's open assigned tasks) and `lookupTaskFailure(workspaceId, taskId)` (the stored summary of the task's newest linked failed attempt and, when turned on, the evidence from its full log; `lookupCiFailure` is unchanged for callers that already have the run id). Tools that take a workspace id check membership first. `lookupTaskFailure` is the tool the task modal's copy control emits, but agents can also resolve task ids with `getMyTasks`, so the button is a convenience rather than a requirement.
  - **Errors:** coded and content-free (`UNAUTHENTICATED`, `FORBIDDEN`, `NOT_FOUND`, `INVALID_INPUT`, `RATE_LIMITED`, `UNAVAILABLE`). Client setup: [MCP_CLIENT_SETUP.md](MCP_CLIENT_SETUP.md).

## 6. Data layer

Single shared PostgreSQL database for the MVP. Each module owns its own tables conceptually (e.g. Board owns `tasks`, `boards`; Auth owns `users`, `workspaces`, `refresh_tokens`) even though they live in one physical database — this keeps the eventual "split the database per service" step (if ever needed) mechanical rather than a redesign.

**Notification service tables:** the inbox/delivery set (`notification_preferences`, `notification_channels`, `notification_mutes`, `notification_receipts`, `notification_email_outbox`, `notification_digest_runs`) is user-scoped and cascades from `users`. **Workspace chat webhooks (T-063, `V41__chat_webhook_alerts.sql`)** add three workspace-scoped tables with no user recipient: `chat_webhook_destinations` (one row per Slack/Discord/Teams destination: `url_ciphertext`, write-derived `masked_url`, `host`, `url_key_version`, `enabled`, `version`, unique `(workspace_id, lower(label))`), `chat_webhook_destination_events` (subscribed family per destination, `PRIMARY KEY (destination_id, event_type)` over `CI_FAILURE`/`PR_OPENED`/`PR_MERGED`/`DEADLINE_RISK`, `ON DELETE CASCADE`), and `chat_webhook_deliveries` (the dedicated outbox: `payload TEXT` capped at 16384, `status` `PENDING`/`PROCESSING`/`SENT`/`FAILED`/`CANCELLED`, `attempts`, `claim_token`, `lease_until`, `UNIQUE (destination_id, event_id)` for deduplication). Every delivery query filters by `workspace_id`; raw URLs are never selected on read paths.

**AI service tables:** `ai_ci_summaries` (T-031/T-035), plus `ai_task_completions` and `ai_deadline_risk_flags` (T-037, deadline risk detection). The two T-037 tables hold raw Board/Auth ids with no foreign keys. `ai_task_completions` keeps one row per task currently in a DONE column, written from committed `task.status_changed` events and purged after 30 days; it gives each workspace's recent completion pace. `ai_deadline_risk_flags` keeps the highest severity already published per `(task_id, due_date, assignee_id)`, so a conditional upsert decides whether `risk.deadline_flagged` is published. Flags are purged once their due date is more than 4 days past (the scan's 3-day overdue window plus a one-day margin). The scan reads its candidates through `BoardApi.findOpenAssignedTasksDueBetween`. Details: [DATABASE_DESIGN.md](DATABASE_DESIGN.md) section 3.4.

## 7. Deployment & infrastructure

- **Local / dev:** Docker Compose — backend, frontend, PostgreSQL, Prometheus, Grafana as services in one `docker-compose.yml`. `frontend/nginx.conf` sets `X-Real-IP`, `X-Forwarded-For` (`$proxy_add_x_forwarded_for`), and `X-Forwarded-Proto` (`$scheme`) on `/api/`, `/api/v1/gitci/webhook/github`, `/api/v1/auth/oauth/github/callback`, `/ws`, `/sse`, and `/mcp/`.
- **Client IP trust boundary (T-046):** `server.forward-headers-strategy=native` activates Tomcat `RemoteIpValve`, configured with `server.tomcat.remoteip.internal-proxies` matching only loopback, RFC 1918 private networks, link-local, and RFC 6598 PaaS internal meshes (`100.64.0.0/10`). Untrusted public peers cannot spoof `X-Forwarded-For` to bypass per-IP rate limits (`WebhookQuota`, `RateLimitingInterceptor`, `PersonalAccessTokenAuthenticationFilter`). For Cloudflare + PaaS deployments, keep `X-Forwarded-For` behind the platform proxy or set `TOMCAT_REMOTE_IP_HEADER=CF-Connecting-IP` only when direct internet access to the origin is blocked.
- **Production:** deploy the single backend service + frontend to a simple PaaS (e.g. Render, Railway, Fly.io) with a managed PostgreSQL add-on. This satisfies the course requirement of a real, deployable, publicly reachable application without taking on Kubernetes-level operational overhead that a modular monolith doesn't need.
- **Observability:** Prometheus + Grafana run as an ordinary Compose service scraping the backend's metrics endpoint — no Kubernetes dependency required for monitoring. Actuator listens on a separate internal management port (`MANAGEMENT_PORT`, default 8081) that is never published or proxied: the public API port and nginx serve no `/actuator` path, so metrics and health details (which name the failing component during an outage) stay inside the private network (T-050).
- **Request threads (T-050):** Tomcat handles HTTP requests on Java 21 virtual threads (`SPRING_THREADS_VIRTUAL_ENABLED`, default `true`); roll back by setting it to `false` and restarting. Nothing else switches: there is no `applicationTaskExecutor` (the STOMP broker's `Executor` beans make Boot's back off), so MVC async and the MCP SSE stream keep their defaults. Deliberately bounded pools stay on platform threads because their limits are back-pressure: AI chat streams, CI summarisation, CI log fetching, the deadline-risk scan, transactional mail, GitHub DNS lookups and the STOMP heartbeat. `@Scheduled` jobs fire one at a time from the `devflow-scheduling-` platform scheduler, and STOMP frames are handled on the 4–8-thread inbound/outbound channel pools, apart from heartbeats.
- **Database connections (T-050):** the Hikari pool is the explicit limit on concurrent database work: `DB_POOL_SIZE` (default 20) connections, `DB_CONNECTION_TIMEOUT_MS` (default 5000) to wait for one. A request that cannot get a connection in time gets 503 `DATABASE_BUSY` with `Retry-After` (modules that already report the outage with their own 503 code keep it). Keep instances × `DB_POOL_SIZE` below PostgreSQL `max_connections` (default 100, so 2 staging instances × 20 fit). Small managed tiers with `max_connections` of 25–50 need `DB_POOL_SIZE` 5–10.
- **Overload contract (T-050):** clients treat `Retry-After` as a floor. Automatic retries of idempotent reads wait `max(Retry-After, min(30 s, 2 s · 2^attempt))` plus up to 50 % jitter (`frontend/src/api/retryDelay.ts`); mutations are never retried automatically. Code must never hold a pooled connection across an outbound call: run Turnstile, DNS, OAuth and LLM calls before the transaction opens (see `RegistrationService`, `PasswordResetService.forgotPassword`), and keep `spring.jpa.open-in-view: false`.
- **Connection budget when instances or services multiply:** the rule is per database, summed over everything that connects to it: `Σ(instances × DB_POOL_SIZE) + reserve ≤ max_connections`, where the reserve covers Flyway, admin sessions and replication. Size a pool from Little's law: connections ≈ peak requests per second × mean connection hold time (for example 400 req/s × 25 ms = 10). A bigger pool than that only moves the queue into PostgreSQL. When the sum stops fitting (autoscaling, or the services extracted in §8), put PgBouncer in transaction mode in front of PostgreSQL. Flyway then needs its own direct connection (`spring.flyway.url`), because it uses session advisory locks, and prepared statements need PgBouncer 1.21+ with `max_prepared_statements` (or pgjdbc `prepareThreshold=0`). Each extracted service should own its database, so one service's saturation cannot exhaust another's connections. Read-heavy paths such as the board listing are the first candidates for a read replica or a cache.

Kubernetes was considered (the team already has hands-on experience with it) but intentionally not used here: Kubernetes exists to orchestrate *many independently scaled services*, and applying it to a single modular monolith adds operational surface area without a corresponding benefit for this project's scope.

## 8. Scaling path — extracting a module

This is the concrete argument for "designed to scale" — worth having ready for defense/demo. Example: extracting **AI service** into a standalone service once load justifies it.

1. AI service already only communicates via the event bus and a narrow public interface — no other module imports its internals.
2. Replace the in-process event bus implementation with a real message broker (e.g. RabbitMQ or Kafka) for the events AI service publishes/subscribes to. Other modules' code does not change — they still just publish/subscribe to the same event names.
3. Move the AI service module's code into its own deployable unit, pointed at the broker instead of the in-process bus.
4. The API layer's calls into AI service (from the chat gateway and MCP server) switch from an in-process function call to an HTTP/RPC call — this is the only integration point that changes.

Because the module never had a direct dependency on another module's internals, this extraction touches the event bus wiring and the API layer's call site — not the business logic of Board, Auth, or Notification.

## 9. Tech stack

**Backend language: Java 21 LTS.** Chosen deliberately over the earlier Node.js draft — the team is standardizing on Java/Spring for career-relevant SWE experience. This does not change the architecture in Section 1–8: Spring Boot fits the modular-monolith style well (module boundaries via Gradle subprojects + dependency injection, in-process pub/sub via `ApplicationEventPublisher`).

| Concern | Choice | Why |
|---|---|---|
| Backend runtime & framework | **Java 21 LTS, Spring Boot 3.4.5** | Industry-standard Java backend with virtual threads; one framework covers REST, WebSocket, DI, security, observability |
| Database | **PostgreSQL 17**, via **Spring Data JPA** (Hibernate) & Flyway | Already familiar to the team; strong relational integrity and transactional DDL migrations |
| REST API | Spring Web (MVC) | Built into Spring Boot |
| Chat WebSocket | Spring WebSocket (STOMP) | Built into Spring Boot, no extra dependency |
| In-process event bus | Spring `ApplicationEventPublisher` / `@EventListener` | Built-in Spring pub/sub — matches the in-process event bus design in Section 4 exactly; swappable for a real broker per Section 8 without changing publisher/subscriber code |
| MCP server | Official MCP Java SDK via **Spring AI 1.0.0** (`spring-ai-starter-mcp-server-webmvc`) | Official SDK, drops directly into Spring Boot |
| LLM calls (AI service module) | **Spring AI 1.0.0** (`spring-ai-starter-model-openai`) | Same ecosystem as the MCP starter; provider-agnostic interface (OpenAI & Gemini OpenAI-compatible endpoint) |
| Auth | **Spring Security** | Standard for Spring apps; keeps auth logic inside the Auth module, not delegated to a third party (see Section 9.1) |
| Frontend | **React 19 + TypeScript 5.8 + Vite 6**, TailwindCSS 4, React Router 7 | Team already knows React/Tailwind (see `PRODUCT_SPEC.md` origin). Vite, not Next.js — DevFlow is an authenticated internal tool with no SEO/SSR need, so a plain SPA build is simpler and avoids framework overhead Next.js exists for |
| Local/dev infra | Docker Compose | Matches Section 7 |
| Production hosting | Render / Railway / Fly.io (pick one) | Simple git-push deploy, managed Postgres available |
| Monitoring | Prometheus + Grafana, via **Spring Boot Actuator + Micrometer** | Actuator exposes a Prometheus-format metrics endpoint with minimal setup |
| DNS / CDN / frontend hosting | **Cloudflare** (DNS + proxy in front of the domain, Cloudflare Pages for the frontend build) | Low effort, free tier: HTTPS, basic DDoS protection, fast static hosting — makes the deployed app closer to production-grade for minimal cost |

### 9.1 Third parties considered and infrastructure decisions

- **Supabase — not used.** Supabase bundles hosted Postgres, Auth, and Realtime, aimed at apps that call it directly from the frontend. This project already owns Auth as a Spring Security-backed module and Postgres via the PaaS's managed database — adding Supabase Auth would create a second, competing auth system and break the "each module owns its own concern" boundary from Section 3.
- **Redis — planned for rate limiting and distributed caching.** Initially, in-memory implementations (Bucket4j in-memory, Caffeine cache) serve development and initial staging. As production traffic scales or when multi-instance backend deployment is required, Redis will serve as the distributed token-bucket rate limiter, cache store, and ephemeral token repository.

### 9.2 Cross-Cutting Concerns & NFR Implementation

To satisfy the Quality Standards & NFRs defined in `PRODUCT_SPEC.md` Section 8, the following architectural mechanisms and libraries are integrated across the backend:

| NFR Domain | Technical Implementation in DevFlow Stack |
|---|---|
| **Rate Limiting** | `bucket4j-spring-boot-starter` or custom `HandlerInterceptor` with token-bucket algorithm per IP / User ID on sensitive routes (`/api/v1/auth/**`, `/api/v1/ai/**`). |
| **Input Validation** | Jakarta Bean Validation (`jakarta.validation.*`: `@Valid`, `@NotBlank`, `@Email`, `@Size`, `@Pattern`) + custom domain validators; sanitized at DTO boundary. |
| **Email Verification** | Dedicated `verification_tokens` entity with secure random tokens, expiry timestamps, scheduled purge; transactional emails dispatched asynchronously via external SMTP/API (AWS SES / SendGrid / Resend). |
| **Bot Detection / CAPTCHA** | Cloudflare Turnstile token validation on public mutation endpoints (registration, password reset); verified server-side against Cloudflare Siteverify API. |
| **Session Revocation (T-008, auth-hardening)** | Every access and refresh JWT carries `users.token_version` (claim `tv`); a password reset increments it, so all earlier tokens fail the REST filter, `/refresh` and STOMP CONNECT. Refresh tokens also carry a `jti` tracked in `refresh_tokens` (auth module) by `family_id`, rotate on every use with a configurable 30 s grace window (`devflow.jwt.refresh-reuse-grace` / `JWT_REFRESH_REUSE_GRACE`), revoke the whole family on reuse after the grace window, and reject pre-rotation tokens without `jti` with 401 `INVALID_TOKEN`. Expired rows are purged daily by `RefreshTokenCleanupJob`. After commit the reset also closes the user's open STOMP sockets, and every SUBSCRIBE / SEND re-checks the version. **Single-instance scope:** the socket registry and the version cache (Caffeine, 30 s TTL) are per instance; with several instances, sockets on another instance keep their existing subscriptions until the access token expires, and new SUBSCRIBE / SEND are refused within the cache TTL. Cross-instance close needs a shared channel (e.g. Redis pub/sub). |
| **GitHub Sign-in (T-049)** | Optional, behind `GITHUB_OAUTH_ENABLED` (default off: the SPA hides the button and every `/api/v1/auth/oauth/**` endpoint answers 404). Hand-rolled OAuth 2.0 authorization-code flow with PKCE (S256), not `oauth2Login()`, so the chain stays stateless: `POST /oauth/github/{authorize,link,reauth}` stores an `oauth_flows` row (SHA-256 of `state` and of an HttpOnly `SameSite=Lax` binding-cookie nonce, PKCE verifier, intent, 10-minute expiry) and returns the GitHub URL; `GET /oauth/github/callback` consumes the row atomically once, requires the same cookie (login CSRF), exchanges the code, reads `/user` and `/user/emails` and discards the GitHub token (2 s / 5 s timeouts, 64 KiB cap, `github-oauth` circuit breaker, no retry). The SPA gets a 60-second single-use handoff code in the URL fragment and trades it at `POST /oauth/exchange` for the usual JWTs; the code is bound to an HttpOnly `SameSite=Strict` cookie set on the callback response, so a handoff link opened in another browser is refused (no session swap), and no JWT ever appears in a URL. A first sign-in creates an `ACTIVE` password-less account from GitHub's primary verified email; a verified email matching an existing active account is refused with `GITHUB_ACCOUNT_LINK_REQUIRED` (never linked silently). Linking happens only from an authenticated session; unlinking needs a password, bumps `token_version` and revokes personal access tokens. Invitations also match the identity's verified emails. **Re-auth limitation:** only an account without a password may use GitHub re-authentication (accounts with a password must re-enter it); account deletion for a password-less user accepts a 5-minute single-use grant from a fresh GitHub round trip with the linked account (`prompt=select_account`); GitHub has no forced-login parameter, so this proves control of the linked GitHub account in this browser, not a fresh secret entry. **Native app (M-003, M-022):** `POST /oauth/mobile/authorize` binds the flow to the app's PKCE challenge instead of a cookie and redirects to an allow-listed deep link. `LOGIN` codes are traded at `/oauth/mobile/exchange`. For `LINK` and `REAUTH` the callback changes nothing: it parks the proven identity for 60 seconds in `oauth_mobile_completions`, and only the signed-in user who started the flow can confirm it at `/oauth/mobile/complete` with the code and the verifier. Setup: `docs/GITHUB_OAUTH_SETUP.md`. |
| **Structured Logging** | Default Spring Boot Logback with MDC (Mapped Diagnostic Context) propagating `correlationId`, `userId`, and `clientIp` across HTTP filters, async executors, and scheduled jobs. Structured JSON log encoding is a target enhancement (not yet implemented). |
| **Circuit Breaker & Retry** | Resilience4j (`resilience4j-spring-boot3`) wrapping external network dependencies (Spring AI LLM providers, Git host APIs, email provider) with circuit breakers, timeouts, and exponential backoff retries. |
| **Audit Logging** | Module-scoped durable audit tables: `BoardAuditService` persists board/column/task mutations (including `MOVE` with `MANUAL` / `GIT` cause, `source_event_id`, `changed_fields`, `correlation_id`, `client_ip`) into `board_audit_events`; GDPR account erasure records anonymized events into `account_deletion_audit`. There is no generic AOP audit aspect or shared audit table. |
| **Caching Layer** | Spring Cache abstraction (`@Cacheable`, `@CacheEvict`) backed by Caffeine for single-instance, ready for Spring Data Redis in clustered deployment. |

### 9.3 LLM provider per environment

The AI module builds one `ChatModel` at startup. `AI_PROVIDER` selects it; every provider keeps its own key and model, so moving between environments changes one variable instead of rewriting the key, model and URL. Gemini is called through its OpenAI-compatible endpoint, so OpenAI and Gemini share the same Spring AI client, timeouts, retry and circuit breaker.

| Stage | `AI_PROVIDER` | Model | Notes |
|---|---|---|---|
| Build / CI (`./gradlew check`) | `deterministic` | Fixed offline answers | Forced by the test configs; CI holds no provider key. Provider tests use a local HTTP stub. |
| Local dev (default) | `deterministic` | Fixed offline answers | `.env.example` default; the app boots without any key. |
| Dev on AI features / system testing | `gemini` | `GEMINI_MODEL` (default `gemini-3.5-flash-lite`) | Free tier with per-project rate limits. Under the Gemini API terms, free-tier prompts and responses are used to improve Google products and may be read by human reviewers, so use demo data only. |
| Pre-deploy smoke test | `openai` | `OPENAI_MODEL` | A few calls on the production model: structured answers (task breakdown) can differ between models. |
| Deployment | `openai` + `AI_REQUIRE_PROVIDER=true` | `OPENAI_MODEL` (default `gpt-4o-mini`) | Paid. Keys live in the host's secrets, one key per environment, with a spend limit on the OpenAI project. |

| Variable | Default | Purpose |
|---|---|---|
| `AI_PROVIDER` | `deterministic` | `deterministic`, `gemini` or `openai`; any other value fails startup. |
| `AI_REQUIRE_PROVIDER` | `false` | `true` fails startup when the selected provider is unusable (missing key or model, or `deterministic`), instead of silently serving offline answers. |
| `GEMINI_API_KEY`, `GEMINI_MODEL` | empty, `gemini-3.5-flash-lite` | Google AI Studio key and model id. Free quota (AI Studio, 2026-12-01): 15 RPM / 500 RPD per project for `gemini-3.5-flash-lite` and its fallback `gemini-3.1-flash-lite`; Flash models allow only 20 RPD. Retries count against the quota. |
| `OPENAI_API_KEY`, `OPENAI_MODEL` | empty, `gpt-4o-mini` | OpenAI key and model id. |
| `GEMINI_BASE_URL`, `OPENAI_BASE_URL` | provider's public host | Override only for a proxy or a stub. |
| `AI_MAX_TOKENS` | `1024` | Completion token cap shared by both providers. |

Without `AI_REQUIRE_PROVIDER=true`, a missing key falls back to the deterministic model and only logs a warning. After each deployment, check `/actuator/health` on the internal management port (8081, e.g. `docker compose exec backend curl -s localhost:8081/actuator/health`): `components.aiProvider.details.provider` must be `openai`. A 429 from the provider (including Gemini's daily free quota, `RESOURCE_EXHAUSTED`) is retried as transient, so repeated quota errors open the circuit breaker and health shows `DEGRADED` until calls succeed again.

## 10. Notes for AI coding agents

- Respect module boundaries strictly: never write code in one module folder that imports another module's internal files (models, repositories, services) directly. Cross-module interaction goes through the event bus or an explicitly exported public interface function.
- When adding a new cross-module interaction, first check [Section 4](#4-communication-contract--event-bus) for an existing event that fits. If none fits, propose a new event following the same naming pattern (`domain.event_past_tense`) rather than reaching into another module directly.
- The AI service module is the single implementation behind both the chat gateway and the MCP server — when adding a capability to one, check whether it belongs in AI service so both access paths get it, rather than implementing it twice.
- The approved deployables are the monolith `app`, the five `service-*` runners and `gateway`, with RabbitMQ as the broker of the split runtime (T-085). Do not add Kubernetes, another broker or more deployables unless explicitly asked. Do not add a broker to the monolith.
- The backend is Java/Spring Boot, not Node.js — do not generate Node/Express code for the backend even if earlier context or training data defaults there.
- Always apply production-grade standards per Section 9.2 and `PRODUCT_SPEC.md` Section 8: validation, error handling, rate limiting, and observability are mandatory requirements for every endpoint.
- Do not add Supabase. For Redis, adhere to the staged approach in Section 9.1 (in-memory first, Redis when distributed coordination is needed).

