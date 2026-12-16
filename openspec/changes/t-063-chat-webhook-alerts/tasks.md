# Tasks

All design decisions (D5–D12) are closed and approved by the owner.

## 0. Coordinator-owned build prerequisite (Lead only — not worker-assignable)

- [x] 0.1 **[Coordinator-owned — do not assign to a coder worker]** Add the single BOM-managed line
  `implementation("org.apache.httpcomponents.client5:httpclient5")` to `backend/notification-impl/build.gradle.kts`
  (identical to `backend/gitci-impl/build.gradle.kts:20`; managed by Spring Boot 3.4.5 BOM). Do **not** re-add
  Resilience4j (`notification-impl/build.gradle.kts:8` already carries `resilience4j-circuitbreaker:2.2.0`). Run
  `cd backend && ./gradlew :verifyModuleBoundaries :notification-impl:compileJava` and confirm zero boundary
  violations.

## 1. Contracts, schema, cipher and SSRF transport foundation (Notification owner: Tien Lam)

- [x] 1.1 Add the Testcontainers schema test for the new tables first
  (`backend/app/src/test/java/io/devflow/notification/schema/ChatWebhookSchemaIntegrationTest.java`): functional unique
  index `(workspace_id, lower(label))`, `(destination_id, event_id)` dedupe, `chat_webhook_destination_events` primary
  key and `CHECK`, enum `CHECK`s on `platform`, `status` and `event_type`, the `TEXT` payload length cap
  (`char_length(payload) <= 16384`), partial indexes, and cascade from destination to events and deliveries. Verify
  with `./gradlew :app:test --tests '*ChatWebhookSchemaIntegrationTest'` against PostgreSQL 17.
- [x] 1.2 **[Coordinator-owned migration file]** Add the migration
  `backend/app/src/main/resources/db/migration/V<next free>__chat_webhook_alerts.sql` creating
  `chat_webhook_destinations`, `chat_webhook_destination_events` and `chat_webhook_deliveries` per D10 (`CREATE UNIQUE
  INDEX` on `(workspace_id, lower(label))`; child table + `TEXT` payload for PG17 + H2 parity). Re-verify the maximum
  migration number on `origin/develop` after `git fetch origin` right before integration (`V39__notification_delivery.sql`
  at base `757eac7d`, reserving `V40` today) and never edit any shipped migration. Verify 1.1 is green and Flyway
  reports no checksum change for earlier versions.
- [x] 1.3 Build `ChatWebhookCipher` and `NotificationWebhookProperties` in
  `backend/notification-impl/src/main/java/io/devflow/notification/internal/`, mirroring the envelope contract of
  `gitci-impl/.../RepositorySecretCipher.java` (`v1:<keyVersion>:<base64url(nonce||ct)>`, 96-bit random nonce, 128-bit
  tag) with AAD `workspaceId:webhookId`, and keys `devflow.notification.webhooks.key` / `current-key-version` in
  `backend/app/src/main/resources/application.yml` (env `NOTIFICATION_WEBHOOK_SECRET_KEY`,
  `NOTIFICATION_WEBHOOK_SECRET_KEY_VERSION`). Bind `host-allow-list-enabled` (default `true`) and
  `allowed-hosts.{slack,discord,teams}` from `application.yml` — shipping Slack, Discord, and all three Teams host
  families (`*.webhook.office.com`, `*.logic.azure.com`, `*.environment.api.powerplatform.com`) in configuration,
  **never** as hard-coded Java constants. Unit-test round-trip, wrong-AAD rejection, truncated/foreign-version envelope
  rejection, malformed key → `available()` false, zero plaintext in envelope, and property binding.
- [x] 1.4 Write the `ChatWebhookUrlValidator` unit tests first, then implement the validator: HTTPS only, no user-info,
  no fragment, port absent or 443, length ≤ 2048, control-character/traversal rejection, full IPv4/IPv6 non-public
  address matrix from D6 (including IPv4-mapped IPv6 and `192.0.0.170`/`.171`), and the configuration-driven host
  allow-list (default ON). Unit-test: allow-list ON rejects mismatched hosts with a 400 naming only the platform (never
  listing allowed patterns); operator-configured extra Teams host pattern in properties is accepted without code
  changes; allow-list OFF falls back to the IP/DNS matrix; malformed URI exception messages never echo the URL. Verify
  `./gradlew :notification-impl:test --tests '*ChatWebhookUrlValidator*'`.
- [x] 1.5 Implement the validating DNS resolver and pinned `httpclient5` client (bounded `ThreadPoolExecutor`,
  deadline-bounded resolve, all-addresses-must-pass, `PoolingHttpClientConnectionManagerBuilder.setDnsResolver`,
  `.disableRedirectHandling()`, `.disableAutomaticRetries()`, `.disableCookieManagement()`, connect 5 s / response
  10 s), mirroring `gitci-impl/.../GitHubActionsReadClient.java:100-113, 309-363`. Unit-test: mixed public/private DNS
  answer rejected; DNS answer changing after validation is NOT re-resolved (assert one resolution per attempt); 3xx
  response recorded as `WEBHOOK_REDIRECT_BLOCKED` and never followed or retried.

## 2. Backend REST slice (Notification owner: Tien Lam)

- [x] 2.1 Write the H2 API tests first
  (`backend/app/src/test/java/io/devflow/notification/api/ChatWebhookApiIntegrationTest.java`): create/list/update/
  delete happy path, `MEMBER` → `403 WORKSPACE_ADMIN_REQUIRED`, non-member → `404 WORKSPACE_NOT_FOUND`, webhook id from
  another workspace → `404` with no change, unknown JSON field → `400`, over-cap (>10) destination count → `400`,
  missing session → `401`, quota → `429` with `Retry-After`. Verify
  `./gradlew :app:test --tests '*ChatWebhookApiIntegrationTest'`.
- [x] 2.2 Implement `ChatWebhookController` + `ChatWebhookService` at `/api/v1/workspaces/{workspaceId}/webhooks`,
  with the D7 role gate via `AuthApi.findWorkspacesForUser` (matching `BoardCustomFieldService.java:780-797`),
  `@Valid` DTOs with `@JsonAnySetter` unknown-field rejection (`NotificationSettingsController` pattern), and every
  query filtered by BOTH `workspace_id` AND `webhook_id`. Register `WEBHOOK_MANAGE` and `WEBHOOK_TEST` quotas in
  `NotificationRateLimiter`.
- [x] 2.3 Implement masking and update semantics per D5: `masked_url` computed on write
  (`scheme://host/<segment>/…/****<last4>`), ciphertext never selected by read paths, `PUT` with URL omitted preserves
  stored credential, `PUT` with URL supplied runs full admission validation before re-encryption, platform change
  validates against the new platform's configured host rule, absent key → `503 WEBHOOK_SECRET_STORAGE_UNAVAILABLE` on
  write while reads still serve `masked_url`. Assert no response body, `ProblemDetail`, or log line from the API test
  run contains the raw URL or path.
- [x] 2.4 Register `ChatWebhookController.class` in `NotificationExceptionHandler`'s
  `@RestControllerAdvice(assignableTypes = ...)` (`NotificationExceptionHandler.java:20`) and extend
  `NotificationException` + `NotificationExceptionHandler` to carry explicit `ProblemDetail` `code` values
  (`INVALID_WEBHOOK_REQUEST`, `WEBHOOK_TARGET_BLOCKED`, `WEBHOOK_SECRET_STORAGE_UNAVAILABLE`, `WORKSPACE_NOT_FOUND`,
  `WORKSPACE_ADMIN_REQUIRED`, `WEBHOOK_NOT_FOUND`). Test each code and confirm zero URL or upstream status-text
  leakage.

## 3. Event mapping and rendering (Notification owner: Tien Lam)

- [x] 3.1 Write the renderer tests first: one golden-JSON case per provider per event family (Slack Block Kit, Discord
  embeds, Teams MessageCard) asserting required fields (workspace, family, task identifier, task title, repository/PR
  link when present, reason/summary, DevFlow link), neutralised `@channel`/`@here`/markup, bounded title truncation,
  valid provider JSON for hostile input, and zero secrets/emails/URLs/raw CI logs.
- [x] 3.2 Implement `ChatWebhookRenderer` with a closed provider enum and per-provider builders, escaping and
  truncating every interpolated string and building the task link from `devflow.verification.frontend-base-url` +
  `/boards/{boardId}?task={taskId}` (`NotificationEmailSender.java:152`).
- [x] 3.3 Add the enqueue listeners subscribing to `CiTaskFailedEvent`, `GitPrOpenedEvent`, `GitPrMergedEvent` and
  `RiskDeadlineFlaggedEvent` with `@TransactionalEventListener(phase = AFTER_COMMIT, fallbackExecution = true)`
  (`NotificationEventListeners.java:83-112`), resolving `workspaceId` via `BoardApi.findTaskContext` when absent
  (e.g. `RiskDeadlineFlaggedEvent` and legacy PR constructors; skip sprint-only `RiskDeadlineFlaggedEvent` with
  `taskId == null`), deriving deterministic `eventId` via `legacyEventId` when absent, skipping inaccessible/deleted
  tasks as `skipped`, respecting each destination's `chat_webhook_destination_events` subset, rendering `payload` at
  enqueue, and deduplicating via `UNIQUE (destination_id, event_id)`. Test: unsubscribed family → no row;
  non-transition PR update → no row; user mutes/email-off → row still created; duplicate event → one row.
- [x] 3.4 Implement `POST …/webhooks/{webhookId}/test` sending one clearly marked DevFlow sample message through the
  same validator, renderer and pinned `httpclient5` transport, returning attempt outcome + destination breaker state,
  rate limited by `WEBHOOK_TEST`. Test: success, failing endpoint reported cleanly without unhandled 500, 3xx →
  `WEBHOOK_REDIRECT_BLOCKED`, quota → `429`.

## 4. Durable delivery worker, breaker and lifecycle (Notification owner: Tien Lam)

- [x] 4.1 Write worker tests first with a fixed clock and stubbed transport: claim with `FOR UPDATE SKIP LOCKED` +
  claim token + 2-minute lease, expired-lease recovery, fenced stale completion, jittered exponential backoff capped at
  1 hour across 5 attempts, terminal `FAILED` on exhaustion, permanent 404/410 and 3xx → `FAILED` without retry,
  `breaker_open` refunding the attempt and deferring, disabled destination → `CANCELLED` with no replay on re-enable,
  and one failing destination isolated from healthy destinations for the same event.
- [x] 4.2 Implement `ChatWebhookDeliveryWorker` copying `NotificationEmailWorker.java:32-33, 94-110, 166-170` and
  `NotificationEmailStore.java:22`, running on a dedicated bounded platform executor (`notification-webhook-`, 2 threads,
  queue 0) driven by `@Scheduled` behind `devflow.notification.webhooks.worker-enabled` (`true` in `application.yml`,
  `false` in `backend/app/src/test/resources/application.yml`). Assert no outbound HTTP call executes inside a database
  transaction or on a request thread.
- [x] 4.3 Implement the per-destination breaker registry (LRU-bounded `ConcurrentHashMap<UUID, CircuitBreaker>` using
  `NotificationEmailSender.java:83-92` tuning), eviction on delete/disable, bounded
  `devflow.notification.webhook.breaker.open` gauge (no destination UUID tag), and `circuitBreakerState` on admin
  read/test DTOs. Test independent breaker states across two destinations and clean state after eviction/recreation.
- [x] 4.4 Add `ChatWebhookCleanup`: `@EventListener` + `@Transactional(propagation = MANDATORY)` on
  `WorkspaceDeletedEvent` deleting deliveries then destinations by `workspace_id` (`NotificationEmailCleanup.java:43-49`),
  plus scheduled bounded-batch retention sweep (`devflow.notification.webhooks.retention-days`, default 30). Verify
  with Testcontainers that workspace deletion removes all three tables' rows inside the deleting transaction, expired
  terminal rows are purged while pending rows survive, and account erasure leaves destinations intact.
- [x] 4.5 Record bounded-cardinality metrics (`devflow.notification.webhook.delivery`, `latency`, `breaker.open`,
  `admission.rejected`) and structured logs (`destinationId`, `workspaceId`, `outcome`, `attempt`, `eventType`,
  `correlationId`). Test that no metric tag carries a destination UUID and no metric/log carries URL, host, path, or
  payload text.

## 5. Frontend workspace webhook settings (Frontend owner: Tien Lam)

- [x] 5.1 Write Vitest tests first for the API client and page: list renders `maskedUrl` and never raw URL, create uses
  password-style URL input (`autoComplete="off"`), update omitting URL preserves credential, Test button renders
  success and failure outcomes + breaker state, `WORKSPACE_ADMIN_REQUIRED` shows manager-only copy, validation/429
  states, abort on unmount, and clean state reset on `workspaceId` switch.
- [x] 5.2 Add `frontend/src/api/workspaceWebhookApi.ts` and types in `frontend/src/types/notification.ts` (or sibling
  type module) using relative `/api/v1/...` paths, `readJsonResponse`/`parseProblemDetail`, `problemCode`/`fieldErrors`,
  `retryAfterSeconds` and `AbortSignal`.
- [x] 5.3 Add `frontend/src/pages/WorkspaceWebhookSettingsPage.tsx` at `/workspaces/:workspaceId/webhooks` reusing
  `RepositoryConnectionsPage.tsx:18, 229`'s `MANAGER_ROLES` guard, destination list with `maskedUrl`, event toggles,
  enable switch, Test and delete confirmations; add the route in `frontend/src/App.tsx` next to `:92` and link it from
  `frontend/src/components/layout/BoardTopBar.tsx:363` (leaving T-062's `NotificationSettingsSection` untouched).
  Verify `npx vitest run` for new files plus desktop and mobile rendering.

## 6. Documentation

- [x] 6.1 Extend `docs/NOTIFICATION_DELIVERY.md` with a "Workspace chat webhooks" section covering: endpoints, masked
  URL rule, SSRF policy, the **operator-extensible host allow-list configuration** (including all three Teams host
  families and how an operator adds a new host pattern without a release), `host-allow-list-enabled=false` documented
  explicitly as a security downgrade, new env keys (`NOTIFICATION_WEBHOOK_SECRET_KEY`, `_VERSION`,
  `NOTIFICATION_WEBHOOKS_WORKER_ENABLED`), independence from user preferences/mutes, and rollback via
  `NOTIFICATION_WEBHOOKS_WORKER_ENABLED=false`. Verify every key matches `application.yml`.
- [x] 6.2 Update `docs/ARCHITECTURE.md` §5 (Notification routes and owned tables), §6 table ownership, and §4 (no new
  event; consumes the four existing events). Verify against the migration and `openspec validate --strict`.

## 7. Verification and security review

- [x] 7.1 Run `cd backend && ./gradlew :verifyModuleBoundaries` and `./gradlew check` (Testcontainers with Docker
  running) and record results.
- [x] 7.2 Run `cd frontend && npm run lint && npm test && npm run build` and record results.
- [x] 7.3 Run `openspec validate t-063-chat-webhook-alerts --strict` and confirm zero errors.
- [x] 7.4 **Security review:** Check `differential-review` availability first; if unavailable in the local environment
  (absent at Phase 1 revision), perform the documented manual security pass over the SSRF admission and DNS-pinning
  path, the AES-GCM cipher AAD binding (`workspaceId:webhookId`), the D7 role gate and workspace/destination IDOR
  filtering, and every place a URL could reach a response, exception, metric, or log. Record the tool gap explicitly
  (never describe a manual pass as a tool-backed `differential-review`), resolve confirmed findings, and rerun affected
  gates.
- [x] 7.5 Run the local smoke path end to end with synthetic data: create a Slack-shaped destination against a local
  test receiver, receive one CI failure, one PR merge and one deadline-risk alert, click Test, then fail the receiver
  and confirm the breaker opens, metrics record `breaker_open` with bounded tags, and inbox/email flows stay unblocked.

## Workflow follow-up

- Open the PR against `develop` (`gh pr create --base develop`) using `.github/pull_request_template.md` with gate
  results and closed D5–D12 decisions (only after explicit owner authorization).
- Propose updating Trello card T-063 effort from `M (3d)` to `L (5–6d)` (do NOT edit Trello without owner
  authorization); move card to review and update checklist only after PR authorization.
- Archive the change with `/openspec-archive-change` only after the PR merges into `develop`, folding
  `chat-webhook-alerts` into `openspec/specs/`.
- Open a follow-up ticket if a shared AES-GCM helper in `:common` is wanted to unify `RepositorySecretCipher` and
  `ChatWebhookCipher`.
