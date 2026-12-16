# Design

## Context

Notification already owns the delivery pipeline for in-app and email alerts and already consumes the three event
families this ticket needs. What it does not have is a workspace-level destination concept, an encrypted credential
store, or an outbound HTTP client. Every design decision below (D5–D12) is **closed and approved by the owner** and
verified against `origin/develop` (`757eac7dde443be44f467b2792741d6099d958d4`).

Observed today (paths relative to `backend/` unless noted):

- `notification-impl/src/main/java/io/devflow/notification/internal/NotificationEventListeners.java:83-112` already
  subscribes to `GitPrOpenedEvent`, `GitPrMergedEvent`, `CiTaskFailedEvent` and `RiskDeadlineFlaggedEvent` with
  `@TransactionalEventListener(phase = AFTER_COMMIT, fallbackExecution = true)`.
- `common/src/main/java/io/devflow/common/event/` contains `GitPrOpenedEvent.java`, `GitPrMergedEvent.java`,
  `CiTaskFailedEvent.java` and `RiskDeadlineFlaggedEvent.java`. Note payload shapes:
  - `CiTaskFailedEvent` always carries `eventId`, `workspaceId`, `repositoryId`, `pipelineId`, `taskId`, `correlationId`.
  - `GitPrOpenedEvent` / `GitPrMergedEvent` carry `taskId`, `prUrl`, `repo`, `actorId`, `occurredAt`, plus nullable
    `eventId`, `repositoryId`, `workspaceId` on legacy constructors.
  - `RiskDeadlineFlaggedEvent` carries `(taskId, sprintId, reason, severity, occurredAt)` — no `eventId` and no
    `workspaceId`, so Notification resolves `workspaceId` via `BoardApi.findTaskContext(taskId)` (skipping sprint-only
    flags where `taskId == null`) and derives a deterministic `eventId` via the `legacyEventId` pattern already in
    `NotificationEventListeners.java:179, 299-319`.
- `gitci-impl/src/main/java/io/devflow/gitci/internal/GitWebhookIngestion.java:238-256` publishes only `opened`
  (first-time) and `closed+merged` into the Git outbox; every other PR action falls into `nonTransitionPrTasks` and
  emits only `TaskGitActivityChangedEvent(ActivityKind.PR_UPDATED)`. There is no `git.pr_updated` event.
- `notification-impl/build.gradle.kts:2, 5-8` already inherits `spring-boot-dependencies:3.4.5`, depends on `:board-api`
  and `:auth-api`, and carries `io.github.resilience4j:resilience4j-circuitbreaker:2.2.0` (line 8). `gitci-impl/build.gradle.kts:20`
  already uses BOM-managed `implementation("org.apache.httpcomponents.client5:httpclient5")`.
- `gitci-impl/src/main/java/io/devflow/gitci/internal/GitHubActionsReadClient.java:100-113, 309-363` provides the
  hardened `httpclient5` + `PublicDns` DNS-pinning pattern (`PoolingHttpClientConnectionManagerBuilder.setDnsResolver`,
  bounded `ThreadPoolExecutor`, `publicAddress`, `.disableRedirectHandling()`, `.disableAutomaticRetries()`,
  `.disableCookieManagement()`).
- `ai-impl/src/main/java/io/devflow/ai/internal/ci/CiLogFetcher.java:142-164, 190-239` provides the validate-then-call
  sanitization and non-public IP checks (including catching `URI.create`'s `IllegalArgumentException` so URLs are never
  echoed in logs or exceptions).
- `gitci-impl/src/main/java/io/devflow/gitci/internal/RepositorySecretCipher.java` implements the AES-GCM envelope
  `v1:<keyVersion>:<base64url(nonce||ct)>` with entity-id AAD, fed by `application.yml:214-218`. It lives in
  `io.devflow.gitci.internal`, so `notification-impl` mirrors it locally without cross-importing.
- `notification-impl/.../NotificationEmailWorker.java:32-33, 94-110, 166-170`, `NotificationEmailStore.java:22`,
  `NotificationEmailSender.java:83-92`, and `NotificationEmailScheduler.java:16` provide the lease + claim token +
  `next_attempt_at` + `FOR UPDATE SKIP LOCKED` + Resilience4j breaker + `@ConditionalOnProperty` worker pattern.
- `notification-impl/.../NotificationEmailCleanup.java:43-49` handles `WorkspaceDeletedEvent` with
  `@EventListener` + `@Transactional(propagation = MANDATORY)`.
- `notification-impl/.../NotificationExceptionHandler.java:20, 62-76` is explicitly scoped via
  `@RestControllerAdvice(assignableTypes = {NotificationController.class, NotificationSettingsController.class})` and
  currently derives `ProblemDetail` `code` from HTTP status only, while `NotificationException.java` carries `status`,
  `message`, and optional `retryAfter`. T-063 adds `ChatWebhookController.class` to `assignableTypes` and adds an
  optional explicit `code` on `NotificationException` so webhook error codes stay stable and distinct.
- `auth-api/src/main/java/io/devflow/auth/api/AuthApi.java:46` exposes `findWorkspacesForUser(UUID userId)` returning
  `List<WorkspaceSummary>` (carrying `role` — `WorkspaceSummary.java:9-15`). `BoardCustomFieldService.java:780-797`,
  `GitHubRepositoryOnboardingService.java:248-261`, `GitOutboxOpsService.java:196-211`, and five other services resolve
  `OWNER`/`ADMIN` by scanning that list, returning `404 WORKSPACE_NOT_FOUND` for non-members and
  `403 WORKSPACE_ADMIN_REQUIRED` for `MEMBER` (`GitCiReadException.java:36-44`).
- `V39__notification_delivery.sql:40, 51, 67-89` shows `notification_email_outbox` is keyed on
  `(event_id, recipient_id)` with composite FKs to `notification_receipts(event_id, recipient_id)` and
  `notification_digest_runs(id, recipient_id)` — both of which carry `recipient_id UUID NOT NULL REFERENCES users(id)`.
- Frontend: `frontend/src/App.tsx:92` routes `/workspaces/:workspaceId/repositories` to
  `pages/RepositoryConnectionsPage.tsx` (`MANAGER_ROLES` guard at `:18, 229`, `WORKSPACE_ADMIN_REQUIRED` handling at
  `:36-38`); `frontend/src/components/layout/BoardTopBar.tsx:363` links to it. T-062's `NotificationSettingsSection`
  lives under `pages/AccountPage.tsx` as a user-level setting.

## Goals / Non-Goals

**Goals:**

- A parallel, workspace-owned delivery channel that reuses T-062's durable outbox mechanics on dedicated tables.
- A credential store whose plaintext never leaves the process and whose ciphertext is bound via AAD to
  `workspaceId:webhookId`.
- SSRF defence strong enough that a workspace admin cannot turn DevFlow into an internal/metadata proxy, including
  DNS rebinding defense via `httpclient5` + `PublicDns`, with a strict configuration-driven host allow-list on by
  default.
- Per-destination failure containment and bounded-cardinality observability without exposing URLs.

**Non-Goals:**

- No change to `:common`, `auth-api`/`auth-impl`, `gitci-impl`, or `board-api`/`board-impl`.
- No per-user chat subscription and no interaction with `notification_preferences`, `notification_channels` or
  `notification_mutes`.
- No inbound chat bot, custom payload templating, request signing, or arbitrary HTTP verbs.
- No backfill of historical events and no replay of deliveries cancelled while a destination was disabled.

## Decisions

All decisions below are **closed and approved by the owner**.

---

### D5 — APPROVED: URL is the credential, AES-GCM module-local cipher, server-derived mask

- **Model:** Slack, Discord and Teams incoming webhooks authenticate via the unguessable path inside the URL. The URL
  is treated strictly like a secret: encrypted at rest, never returned in plaintext, never logged, never placed in
  metrics or `ProblemDetail`. Rotation means pasting a replacement URL.
- **Cipher (`ChatWebhookCipher` in `notification-impl`):** Mirrors `gitci-impl/.../RepositorySecretCipher.java`
  (no cross-module import; documented pointer between both classes for a future cleanup ticket). Uses AES-256-GCM,
  96-bit random nonce, 128-bit tag, envelope `v1:<keyVersion>:<base64url(nonce||ct)>`, AAD `workspaceId:webhookId`.
  Configured via `devflow.notification.webhooks.key` / `current-key-version`
  (`NOTIFICATION_WEBHOOK_SECRET_KEY` / `NOTIFICATION_WEBHOOK_SECRET_KEY_VERSION`).
- **Storage & masking:** `chat_webhook_destinations` stores `url_ciphertext` plus write-derived `masked_url`
  (`scheme://host/<first-path-segment>/…/****<last4>`) and `host`. Read paths NEVER select `url_ciphertext`.
- **Update & missing-key semantics:** `PUT` with URL omitted or `null` preserves the existing ciphertext and mask; if
  `platform` changes, the stored URL must also satisfy the new platform's host rule (or the request must supply a new
  valid URL). When no valid encryption key is configured (`available() == false`), creates and URL updates fail closed
  with `503 WEBHOOK_SECRET_STORAGE_UNAVAILABLE`, deliveries do not decrypt/send, and list reads still return
  `masked_url`.

---

### D6 — APPROVED: Option 1, Apache `httpclient5` with `PublicDns` DNS pinning

- **Build dependency (coordinator-owned):** Add one BOM-managed line to `backend/notification-impl/build.gradle.kts`:
  `implementation("org.apache.httpcomponents.client5:httpclient5")` (same pattern as `gitci-impl/build.gradle.kts:20`,
  managed by Spring Boot 3.4.5 BOM). **Ownership rule:** applied exclusively by the coordinator, never assigned to a
  coder worker. Do **not** re-add Resilience4j (`notification-impl/build.gradle.kts:8` already carries
  `resilience4j-circuitbreaker:2.2.0`).
- **Transport & DNS pinning:** Mirror `GitHubActionsReadClient.java:100-113, 309-363` — `PublicDns` resolves on a
  bounded `ThreadPoolExecutor` with an explicit deadline, validates EVERY returned `InetAddress`, and returns the
  validated addresses directly to `PoolingHttpClientConnectionManagerBuilder.setDnsResolver(...)` so the connection
  manager never performs a second lookup (eliminating DNS rebinding / TOCTOU). Configure `.disableRedirectHandling()`,
  `.disableAutomaticRetries()`, `.disableCookieManagement()`, connect timeout 5 s, response timeout 10 s.
- **Admission & connect-time URL rules:**
  - HTTPS scheme only; port absent or `443` only; no user-info; no fragment; length ≤ 2048; no path traversal
    segments; no `%0d`/`%0a` or control characters. Catch `URI.create`'s `IllegalArgumentException` and replace the
    message so the URL is never echoed.
  - Reject if DNS resolution fails, times out, returns zero addresses, or returns ANY non-public address: IPv4
    any-local, `0.0.0.0/8`, loopback `127/8`, RFC1918 (`10/8`, `172.16/12`, `192.168/16`), link-local `169.254/16`
    (AWS/GCP/Azure metadata `169.254.169.254`), CGNAT `100.64/10`, `192.0.0.0/24` (Alibaba/OCI metadata
    `192.0.0.170`/`.171`), `198.18/15`, `198.51.100/24`, `203.0.113/24`, multicast `224/4`; IPv6 loopback `::1`,
    unspecified `::`, ULA `fc00::/7`, link-local `fe80::/10`, site-local `fec0::/10`, multicast, and IPv4-mapped IPv6
    whose embedded IPv4 fails any rule above.
  - **Redirects:** Never followed. Any 3xx response is recorded as failed with `WEBHOOK_REDIRECT_BLOCKED` and is
    **never** retried.

---

### D6a — APPROVED: Strict configurable host allow-list, default ON (Teams resolved by policy)

- **Toggle:** `devflow.notification.webhooks.host-allow-list-enabled` defaults to `true`. Setting it to `false` falls
  back to the IP/DNS matrix alone and MUST be documented in `docs/NOTIFICATION_DELIVERY.md` as a security downgrade.
- **Configuration, NEVER Java constants:** All platform host patterns live in deployment configuration
  (`application.yml` bound to `NotificationWebhookProperties`), NEVER hard-coded as constants in Java classes:
  ```yaml
  devflow:
    notification:
      webhooks:
        host-allow-list-enabled: ${NOTIFICATION_WEBHOOKS_HOST_ALLOW_LIST_ENABLED:true}
        allowed-hosts:
          slack:
            - hooks.slack.com
          discord:
            - discord.com
            - discordapp.com
            - ptb.discord.com
            - canary.discord.com
          teams:
            - "*.webhook.office.com"
            - "*.logic.azure.com"
            - "*.environment.api.powerplatform.com"
  ```
- **Teams policy:** All three Teams host families (`*.webhook.office.com`, `*.logic.azure.com`,
  `*.environment.api.powerplatform.com`) ship as configurable defaults so both legacy connectors and Power Automate
  Workflows work out of the box, and operators can extend `allowed-hosts.*` via configuration/env overrides without a
  code release. Document this operator extension path in `docs/NOTIFICATION_DELIVERY.md`. Do NOT hard-code these
  patterns in Java and do NOT block implementation waiting for tenant confirmation.
- **Anti-reconnaissance error:** A host-allow-list rejection returns HTTP 400 naming only the selected platform (e.g.
  "Webhook URL host is not allowed for TEAMS."), NEVER echoing the configured allow-list patterns.

---

### D7 — APPROVED: Reuse `AuthApi.findWorkspacesForUser`

- Resolve caller's role in `workspaceId` by scanning `authApi.findWorkspacesForUser(actorId)` for `OWNER` or `ADMIN`
  (identical to `BoardCustomFieldService.java:780-797`, `GitHubRepositoryOnboardingService.java:248-261`, and
  `GitOutboxOpsService.java:196-211`). Zero changes to `auth-api` or `auth-impl`.
- Missing workspace membership → `404 WORKSPACE_NOT_FOUND` (prevents workspace enumeration).
- `MEMBER` role → `403 WORKSPACE_ADMIN_REQUIRED` (matches `GitCiReadException.java:41-44` and
  `RepositoryConnectionsPage.tsx:36-38`).
- Auth lookup failure → fail closed with `503`.
- Structural IDOR guard: every read/update/delete/test query filters by BOTH `workspace_id` AND `webhook_id`.

---

### D8 — APPROVED: Option 2, dedicated outbox + per-destination circuit breaker

- **Do NOT reuse `notification_email_outbox`:** `V39__notification_delivery.sql:40, 51, 67-88` keys it on
  `(event_id, recipient_id)` with composite FKs to `notification_receipts` and `notification_digest_runs` (both
  referencing `users(id)`), whereas chat webhooks are workspace-scoped with no user recipient.
- **Dedicated tables + worker:** `chat_webhook_destinations`, `chat_webhook_destination_events`,
  `chat_webhook_deliveries`, and `ChatWebhookDeliveryWorker` copying `NotificationEmailWorker`'s proven mechanics:
  - Claim with `FOR UPDATE SKIP LOCKED`, UUID `claim_token`, 2-minute lease (`lease_until`), `next_attempt_at`.
  - Five attempts max, jittered exponential backoff capped at 1 hour (`NotificationEmailWorker.java:166-170`).
  - `CallNotPermittedException` → `breaker_open` outcome that leaves status `PENDING`, defers `next_attempt_at`, and
    **refunds the attempt** (`attempts` not consumed).
  - Permanent 4xx (e.g. 400/401/403/404/410) or 3xx (`WEBHOOK_REDIRECT_BLOCKED`) or exhausted attempts → terminal
    `FAILED`.
- **Execution isolation:** Enqueue runs inside the listener's own after-commit transaction (`@TransactionalEventListener(
  phase = AFTER_COMMIT, fallbackExecution = true)`) with payloads rendered at enqueue so the worker performs zero
  cross-module calls and retries are byte-identical. Delivery runs via `@Scheduled` on a dedicated bounded platform
  executor (`notification-webhook-`, 2 threads, queue 0) gated by `devflow.notification.webhooks.worker-enabled`
  (default `true` in `application.yml`, `false` in `backend/app/src/test/resources/application.yml`), NEVER on a request
  thread and NEVER inside a business transaction.
- **Per-destination circuit breaker:** LRU-bounded `ConcurrentHashMap<UUID, CircuitBreaker>` (same tuning as
  `NotificationEmailSender.java:83-92`: `slidingWindowSize 10`, `minimumNumberOfCalls 3`, `failureRateThreshold 50`,
  `waitDurationInOpenState 1m`, `permittedNumberOfCallsInHalfOpenState 1`; `ignoreExceptions` excludes permanent 4xx
  while timeouts/5xx count as failures). Evicted on destination delete or disable.
- **Bounded-cardinality metrics (zero destination UUID tags):**
  - Counter `devflow.notification.webhook.delivery` (`platform`, `eventType`, `outcome` ∈
    `sent|retry|failed|breaker_open|cancelled|skipped`)
  - Timer `devflow.notification.webhook.latency` (`platform`, `outcome`)
  - Gauge `devflow.notification.webhook.breaker.open` (count of currently open/half-open breakers)
  - Counter `devflow.notification.webhook.admission.rejected` (`reason`)
  Per-destination `circuitBreakerState` (`CLOSED`/`OPEN`/`HALF_OPEN`) is surfaced on admin read/test API responses
  and structured logs (`destinationId`, `workspaceId`, `outcome`, `attempt`, `eventType`, `correlationId` — never URL,
  host, path, payload, or task title).

---

### D9 — APPROVED: Option A — "PR update" = `git.pr_opened` + `git.pr_merged` only

- Consumes four existing events in `:common`: `CiTaskFailedEvent` (`ci.task_failed`), `GitPrOpenedEvent`
  (`git.pr_opened`), `GitPrMergedEvent` (`git.pr_merged`), and `RiskDeadlineFlaggedEvent` (`risk.deadline_flagged`).
- Zero new `DevFlowEvent`, zero `:common` change, zero `gitci-impl` change. Non-transition PR actions (`edited`,
  `reopened`, `closed` unmerged, `synchronize`) emit only `TaskGitActivityChangedEvent` and produce no chat webhook.
- Event normalization at enqueue:
  - `CiTaskFailedEvent`: uses `event.workspaceId()`, `event.eventId()`, `event.correlationId()`, `event.taskId()`.
  - `GitPrOpenedEvent` / `GitPrMergedEvent`: uses `event.workspaceId()` / `event.eventId()` when present, falling back
    to `BoardApi.findTaskContext(event.taskId())` and deterministic `legacyEventId(event)` when null (legacy
    constructors).
  - `RiskDeadlineFlaggedEvent`: skips sprint-only flags (`taskId == null`); resolves `workspaceId` via
    `BoardApi.findTaskContext(event.taskId())` and derives deterministic `eventId` via `legacyEventId(event)` so
    `(destination_id, event_id)` deduplication holds.

---

### D10 — APPROVED: Next free Flyway migration (`V<next free>__chat_webhook_alerts.sql`)

One new additive migration in `backend/app/src/main/resources/db/migration/` using the **next free number** (`V39` is
the highest migration on base `757eac7d`, reserving `V40` today — re-verified after `git fetch origin` right before
integration; never edit any shipped migration).

Mandatory portability and PostgreSQL correctness rules:

1. Use an explicit functional unique index
   `CREATE UNIQUE INDEX uq_chat_webhook_destinations_ws_label ON chat_webhook_destinations(workspace_id, lower(label))`
   (NOT an inline `UNIQUE(workspace_id, lower(label))` constraint, which is invalid PostgreSQL).
2. Store subscribed event families in normalized child table `chat_webhook_destination_events` and delivery bodies in
   `payload TEXT NOT NULL CHECK (char_length(payload) <= 16384)` (NOT `TEXT[]` or `JSONB`) so PostgreSQL 17 and H2
   behave identically.

Tables (all owned by Notification; `workspace_id` and `created_by` are soft references with zero cross-module FKs):

- **`chat_webhook_destinations`**: `id UUID PK DEFAULT gen_random_uuid()`, `workspace_id UUID NOT NULL`,
  `label VARCHAR(80) NOT NULL CHECK (char_length(trim(label)) BETWEEN 1 AND 80)`,
  `platform TEXT NOT NULL CHECK (platform IN ('SLACK','DISCORD','TEAMS'))`, `url_ciphertext TEXT NOT NULL`,
  `masked_url VARCHAR(255) NOT NULL`, `host VARCHAR(253) NOT NULL`, `url_key_version INTEGER NOT NULL DEFAULT 1`,
  `enabled BOOLEAN NOT NULL DEFAULT TRUE`, `created_by UUID NOT NULL`, `created_at` / `updated_at TIMESTAMPTZ NOT NULL
  DEFAULT CURRENT_TIMESTAMP`, `version BIGINT NOT NULL DEFAULT 0`.
  Indexes: `uq_chat_webhook_destinations_ws_label`, `idx_chat_webhook_destinations_ws_enabled ON (workspace_id) WHERE enabled`.
  Per-workspace destination cap (max 10) enforced in service transaction so violation returns `400`, not `500`.
- **`chat_webhook_destination_events`**: `destination_id UUID NOT NULL REFERENCES chat_webhook_destinations(id) ON DELETE CASCADE`,
  `event_type TEXT NOT NULL CHECK (event_type IN ('CI_FAILURE','PR_OPENED','PR_MERGED','DEADLINE_RISK'))`,
  `PRIMARY KEY (destination_id, event_type)`. Service enforces at least 1 event.
- **`chat_webhook_deliveries`**: `id UUID PK DEFAULT gen_random_uuid()`,
  `destination_id UUID NOT NULL REFERENCES chat_webhook_destinations(id) ON DELETE CASCADE`,
  `workspace_id UUID NOT NULL`, `event_id UUID NOT NULL`,
  `event_type TEXT NOT NULL CHECK (event_type IN ('ci.task_failed','git.pr_opened','git.pr_merged','risk.deadline_flagged','test'))`,
  `task_id UUID`, `correlation_id UUID NOT NULL`,
  `payload TEXT NOT NULL CHECK (char_length(payload) <= 16384)`,
  `status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','PROCESSING','SENT','FAILED','CANCELLED'))`,
  `attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0)`,
  `next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP`, `claim_token UUID`, `lease_until TIMESTAMPTZ`,
  `last_outcome TEXT`, `created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP`, `finished_at TIMESTAMPTZ`,
  `UNIQUE (destination_id, event_id)`.
  Partial indexes: `(next_attempt_at, id) WHERE status = 'PENDING'`, `(lease_until, id) WHERE status = 'PROCESSING'`,
  plus `(workspace_id)`.
- **Lifecycle:** `ChatWebhookCleanup` consumes `WorkspaceDeletedEvent` with `@EventListener` +
  `@Transactional(propagation = MANDATORY)` deleting deliveries then destinations by `workspace_id`. Scheduled batch
  retention sweep purges terminal rows older than `devflow.notification.webhooks.retention-days` (default 30). User
  account erasure touches nothing (`created_by` is a soft reference; destinations belong to the workspace).

---

### D11 — Message content and `board-api` task-key boundary

`BoardApi.findTask` returns `TaskSummary(taskId, projectId, title, status, assigneeId, dueDate)` and `findTaskContext`
returns `TaskContext(workspaceId, boardId, assigneeId, active)` — neither carries `taskKey` (`T-001`). Messages render
the workspace name/context, event family, sanitized/truncated task title (with `@channel`/`@here`/`<!everyone>`
neutralised), stable `taskId`, repo/PR link when present, reason/summary, and DevFlow deep link
(`${devflow.verification.frontend-base-url}/boards/{boardId}?task={taskId}`, mirroring `NotificationEmailSender.java:152`).
No `board-api` change is needed.

---

### D12 — APPROVED: Dedicated workspace settings screen

- New `frontend/src/pages/WorkspaceWebhookSettingsPage.tsx` mounted at `/workspaces/:workspaceId/webhooks` in
  `frontend/src/App.tsx` next to `/workspaces/:workspaceId/repositories` (`:92`), linked from `BoardTopBar.tsx` account
  menu (`:363`).
- Reuses `RepositoryConnectionsPage.tsx`'s `MANAGER_ROLES` guard (`:18, 229`) and `WORKSPACE_ADMIN_REQUIRED` handling
  (`:36-38`), resetting local form state on `workspaceId` route change (`:233-240`).
- T-062's `NotificationSettingsSection` (`AccountPage.tsx`) stays untouched (user-level preference vs workspace-level
  secret).
- API client in `frontend/src/api/workspaceWebhookApi.ts` + types in `frontend/src/types/notification.ts` (or sibling
  `webhook.ts`). Masked URL is display-only; URL input is password-style with `autoComplete="off"` and never prefilled
  from server responses.

## Security, Observability, Resilience Summary

- **AuthN/AuthZ/IDOR:** JWT via `AuthenticatedActor`; D7 role gate (`404` non-member, `403` `MEMBER`, `503` lookup
  failure); every DB query scoped by `(workspace_id, webhook_id)`; dedicated `WEBHOOK_MANAGE` and `WEBHOOK_TEST` quotas
  in `NotificationRateLimiter`.
- **Input validation & error codes:** Jakarta Bean Validation + `@JsonAnySetter` unknown-field rejection (pattern of
  `NotificationSettingsController`). Register `ChatWebhookController.class` on `NotificationExceptionHandler` (`:20`)
  and add optional explicit `code` on `NotificationException` for stable codes (`INVALID_WEBHOOK_REQUEST`,
  `WEBHOOK_TARGET_BLOCKED`, `WEBHOOK_SECRET_STORAGE_UNAVAILABLE`, `WORKSPACE_NOT_FOUND`, `WORKSPACE_ADMIN_REQUIRED`,
  `WEBHOOK_NOT_FOUND`).
- **SSRF & Secrets:** D5 + D6 + D6a enforced at write AND connect time; URLs never appear in logs, metrics,
  `ProblemDetail`, or exception messages.
- **No outbound call inside a transaction:** Render-at-enqueue keeps DB transactions strictly local; `httpclient5` calls
  run outside any transaction on the dedicated bounded executor.

## Risks / Trade-offs

- **New Teams host pattern on an operator's tenant** → mitigated by D6a policy: all three families ship in
  `application.yml` configuration (never Java constants), operator-extensible without a release and documented in
  `docs/NOTIFICATION_DELIVERY.md`.
- **Cipher duplication with `gitci-impl`** → intentional to preserve zero cross-module edits; documented in both
  classes and `docs/NOTIFICATION_DELIVERY.md` for future extraction.
- **At-least-once webhook delivery** → `(destination_id, event_id)` dedupe prevents common duplicates; a crash between
  upstream 2xx and DB `SENT` write can still duplicate (inherent to non-idempotent incoming webhooks; documented).
- **Slow-but-hanging endpoints** → connect 5 s / response 10 s timeouts count as breaker failures (only permanent 4xx
  excluded from breaker), so hanging endpoints open their destination's breaker without affecting other destinations.

## Migration Plan

Additive only:

1. Coordinator applies the 1-line `implementation("org.apache.httpcomponents.client5:httpclient5")` edit in
   `backend/notification-impl/build.gradle.kts` and verifies `:verifyModuleBoundaries`.
2. Ship the next-free Flyway migration, cipher, URL validator + `PublicDns`/`httpclient5` transport, outbox worker +
   per-destination breaker behind `devflow.notification.webhooks.worker-enabled` (`true` in `application.yml`, `false`
   in `backend/app/src/test/resources/application.yml`), REST API, and `WorkspaceWebhookSettingsPage`.
3. Rollback: set `NOTIFICATION_WEBHOOKS_WORKER_ENABLED=false` to pause delivery immediately without losing queued rows,
   or revert the release cleanly (additive tables are inert to earlier builds).

## Open Questions

None. All decisions (D5–D12) are closed by the owner; Teams host patterns are resolved by configuration policy (D6a).
