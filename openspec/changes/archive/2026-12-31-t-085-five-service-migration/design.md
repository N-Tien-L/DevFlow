# Design

## Context

See `proposal.md` for motivation and the approved decision log for scope. Baseline is
`origin/develop` `f8c7b41c` (UI integration merged): 49 migrations V1–V49, 77 tables (Auth 19, Board 29,
GitCI 15, AI 3, Notification 11), 85 FKs (79 local + 6 Notification-to-Auth user cascades),
281 indexes without vector, 4 user triggers, 194 HTTP mappings, 23 event types, 10 directed module API dependency
edges with two cycles (Auth ↔ Board, GitCI ↔ AI), and 357 backend test files (141 under `app`).
Current runtime is one Spring Boot process (`app` imports all five `*-impl` modules), one
PostgreSQL database, in-process Spring events, in-memory STOMP simple broker, and
`frontend/nginx.conf` listening on port 80 and proxying to `backend:8080`.

## Goals / Non-Goals

**Goals:**
- Five independently buildable/restartable business services with five owned
  databases and separate runtime/migration credentials, plus a gateway without business storage.
- Real end-to-end flow across all five services with durable RabbitMQ events, recovery evidence
  and web + mobile demo compatibility.
- Feature parity with the monolith on the split stack, delivered in verified waves (§9,
  owner decision of 27 December 2026).
- Explicit, testable default-deny route profile and seed/bootstrap for synthetic demo data.
- Single-host Docker Compose deployment with TLS edge and rehearsed backup/restore/rollback.

**Non-Goals:**
- Identical in-process transaction guarantees across services. Cross-service effects are
  eventually consistent through the outbox and are documented where users can notice them.
- A guarantee that the deferrable group (§9 W6) ships: workspace erasure, account deletion,
  permanent board, column and task deletion, and cross-database audit snapshots.
- Kubernetes/service mesh, multi-region, autoscaling, general public production opening.
- New business features or mobile UI scope beyond M-003 integration.

## Decisions

### 1. Build and process topology
- Keep Gradle multi-project monorepo. Create five thin Boot entry points (for example
  `service-auth`, `service-board`, `service-gitci`, `service-ai`, `service-notification`) that
  depend on `common`, their own `*-api`/`*-impl`, and approved foreign `*-api` modules, plus a
  `gateway` module that depends only on transport/security infrastructure (no domain API, implementation, driver or DB credentials).
- Keep `app` buildable as the isolated comparison harness. Give it separate networks, a separate database and credentials. Refuse split DSNs at startup and deny its role CONNECT on every split database.
- Extend `verifyModuleBoundaries` to inspect runtime classpaths of each service and the gateway.
- Produce five distinct service images plus gateway image (shared multi-stage Dockerfile with
  per-service target or separate Dockerfiles), each with its own health/readiness and management
  port kept internal. JVM memory caps set explicitly (for example `-XX:MaxRAMPercentage` inside
  container limits).
- Alternative rejected: deploying five copies of the monolith with routing rules — leaves domain
  and database coupling and fails the isolation requirement.

### 2. Synchronous cross-service contracts

Keep typed read interfaces in `*-api` (depends only on `common`) and typed events in
`common`. Add owner-local adapters behind these ports. No foreign implementation access.
The split runtime replaces in-process decisions with private HTTP and distributed events
with RabbitMQ. Update the boundary rules and checks together before enabling this mode.
The monolith keeps local adapters. Appendix A distinguishes existing calls from grants.

- Private mutual TLS binds a distinct identity to each caller. Check issuer, audience,
  expiry and destination on short-lived actor assertions bound to caller, request and
  workspace. Strip incoming identity/forwarding headers and derive actor from Auth.
  Bind jobs to a trusted producer, event and workspace. Never accept arbitrary user IDs
  as delegation. Reject replayed assertions. Rotate service keys independently.
- Permit only the listed caller, operation and purpose. Derive resource ownership locally,
  restrict fields, cap batches at 100 IDs and excerpts at 16 KiB after sanitization. Fail
  incomplete batches as a unit. Distinguish 400 malformed, 401 invalid identity, 403
  forbidden, 404 absent or masked, 409 stale, 429 throttled and 503 unavailable. Propagate
  correlation ID and a shared deadline (2 s internal budget, 300 ms connect maximum).
  Retry a safe read at most once within budget. No retry of ambiguous mutations.
- Preflight Auth, membership and bounded reads before a write. Reject expired decisions,
  lock/check local versions in the transaction and restart preflight on conflict. Never
  wait for HTTP, broker or provider inside a business write transaction. Recheck jobs
  before effects. No claim of global serialization against concurrent revocation.
  W3 opened membership changes with tests that a removal or a role change applies to the
  next protected request, socket action and delivery in every service. Keep destructive
  lifecycle operations closed until fenced contracts exist (W6).
- Auth never calls Board for login or membership. One of its two Board calls is the signed
  `default-board` read, which checks and shows the default board in workspace settings. It runs
  outside any transaction and waits at most one second. When Board gives no answer, settings
  load without the default board and saving one returns 503 with nothing written.
  The other is the `audit-slice` read of the combined audit log (W6.4).
  Persist authenticated webhook receipt and work before acknowledging. Resolve task links
  off the request path. GitCI owns V38/V44 failure clustering. Optional embeddings run
  only in its worker with deterministic fallback. AI fetches only a bounded verified log
  by failure ID, never via a nested GitCI → AI → GitCI call.

### 3. Database ownership and migration baselines
- One PostgreSQL 17 instance with five databases: `devflow_auth`, `devflow_board`,
  `devflow_gitci`, `devflow_ai`, `devflow_notification`. One migration role and one runtime role
  per database. Runtime role gets CONNECT on own DB, schema usage and DML/sequence grants only.
  Revoke public CONNECT and cross-database/foreign-table access. Separate admin provisioning runs
  offline.
- Preserve V1–V49 byte-for-byte on `origin/develop`. Create five isolated Flyway locations and
  histories, each with a reviewed owned baseline representing its final owned schema at `f8c7b41c`
  (partition V12, V18, V39 and V43 by owner, review V11 Notification, V15/V49 Board,
  V46/V47 Auth and V48 Notification individually, retain V15 and V46 trigger functions). Disable `baseline-on-migrate` for fresh databases. Do not mark empty schemas migrated.
  Allocate the **next free number** globally across the legacy and five new locations for
  each baseline and subsequent script. Recheck the merge base and current `origin/develop`
  before merge. CI compares existing paths and bytes, rejects duplicate versions across all
  locations and runs each history in isolation. The legacy local hook alone cannot guard this.
- Extensions: install `pgcrypto` in all, `pg_trgm` in Board, `vector` in GitCI when available
  (deterministic normalized-hash fallback otherwise). Install with admin role before runtime start.
- Cross-service references: remove all six Notification `users(id)` cascades (tables
  `notifications`, `notification_preferences`, `notification_mutes`, `notification_receipts`,
  `notification_digest_runs`, `notification_device_tokens`) and retain their UUID columns as soft
  references. Validate recipients before use. Deletion entry points stay denied. The
  acceptance report records the deferred protocol. No cross-database FK/join/dblink.
- Provision offline. Deny runtime DDL, schema creation, role escalation, history writes and
  extension installation. Migration secrets exist only in migration jobs. Prove 20/20
  foreign connection denials for runtime and separately 20/20 for migration roles, plus
  own-DB positives, trigger behavior, extension fallback and two clean starts and restart.
- Appendix B gives the final domain catalog. Track extra tables separately. Board, GitCI
  and AI own outgoing rows, per-destination dispatch state and sequence counters. Extend
  GitCI's existing outboxes in place. Board, AI and Notification own incoming receipts,
  cursors, parked messages and replay audit. Notification owns the scoped CI summary
  projection and task-link correlation records. AI owns pending provider jobs. Each fixture
  participant owns its local idempotency records where domain keys are insufficient.
  Broker retry/dead-letter queues belong to the corresponding consumer.

### 4. Asynchronous event transport

Appendix C covers all 23 existing names. No new domain event type is required.
The envelope includes stable event ID, type, schema version, UTC occurrence time,
correlation and causation IDs, workspace, aggregate ID, producer and minimal typed
payload. Exclude secrets, raw logs, full prompts and unrelated user data.

1. Commit domain state, event and required recipient records together. Allocate a
   monotonic sequence per (producer, workspace, aggregate, destination) transactionally
   for durable deliveries. Schema version is independent. Filtered destinations and
   lossy hints do not consume another stream's sequence.
2. Move all five Board `TaskEventPublisher` after-commit publications into this transaction.
   Retain leases on `git_domain_event_outbox` and `ci_failure_event_outbox`, replacing
   local publication. In `CiWorkflowIngestion`, persist one `ci.task_failed` intent per
   failed pipeline/task alongside the link, including late links. Remove the parallel
   after-commit send. Store AI summary/risk and their outgoing records together.
3. Use persistent RabbitMQ messages and durable queues with private publisher/consumer
   ACLs. Publish separately to each required queue using a unique mandatory route.
   Mark a destination complete only after positive confirm and no return for that
   attempt. A fanout confirm cannot prove every binding exists. An unroutable message,
   nack, timeout or expired lease leaves that destination pending. Retry with the same
   identity. Mark parent complete only after every required destination succeeds.
4. Validate producer, tenant, type and payload version. In one local transaction record
   unique (consumer, event ID), effect or durable job, outgoing events and cursor. ACK
   after commit. Suppress duplicates and stale positions. Park gaps durably, recover
   missing positions from retained outbox or controlled replay, then drain in sequence.
   Never silently skip a gap. Guard business transitions separately against stale PRs,
   backwards changes to manual state and events from different streams.
5. Retry transient failures with exponential backoff (five attempts), then quarantine
   with reason and alert. Invalid envelopes go directly to quarantine. Persist failed
   publish state at source or confirm DLQ routing before ACK. Replay only through
   authenticated operator tooling with audit, preserving original IDs, scope and sequence.
   Retain receipts and source records through the full replay/restore window. Reject
   older replay until reconciled. Monitor expired leases, lag, gaps, duplicate and DLQ counts.
6. AI durably queues work before ACK, checks excerpt expiry, uses stable attempt keys
   and reconciles uncertain paid requests before retry. For `ci.task_failed` and
   `ci.failure_summarized`, preserve `CiTaskFailedEvent.idFor(pipelineUUID, task)`
   as the logical cause. Uniqueness by recipient, notification kind and cause applies
   in either arrival order. Enrich the existing notification if needed. Recheck membership,
   channels and mutes. Keep push/email receipts independent and never resend on enrichment.
   Preserve the authoritative failure's independent email eligibility when a summary
   arrives first. If a task link is missing, store the summary and reconcile by pipeline
   before notifying. A missing recipient lookup or failed fanout cannot count as success.
   Replace catch-and-log-only listener paths with durable retry or per-recipient jobs.
   External delivery is best effort after commit. No exactly-once provider claim.
7. Carry the internal pipeline UUID for the specific run attempt and workspace in
   both CI envelopes. GitCI supplies authoritative task links via `ci.task_failed`.
   AI can emit a summary with a null `relatedTaskId`. Notification retains a sanitized
   summary projection keyed by workspace and pipeline and joins it to each eligible
   task link in either order. Serialize updates per key, including concurrent first
   arrivals. Recheck access before display. Never infer recipients from the summary.
   Enrich the existing inbox item in place, preserving its ID and read state. Refetch
   on update or reconnect. Never expose raw logs or require the optional task-summary API.
8. AI runs the monolith's hourly deadline-risk scan and its daily purge, with the same rules, times
   and settings (`AI_RISK_SCAN_ENABLED`, `AI_RISK_SCAN_CRON`). No other service has these timers.
   The scan uses fixed rules and no AI provider, so it costs nothing. The flag and its event are one
   transaction. The unique key of the flag (task, due date, assignee) with its severity decides
   between two containers, so each alert is sent once. The monolith publishes after its commit and
   can lose an alert in a crash. Before the first new flag of a workspace the scan asks Auth once
   per run whether that workspace exists. Without a usable page from Board the run ends, and without
   a clear yes from Auth that workspace gets no flag. The next run tries again.
   An alert can wait in the queue, so Notification asks Board before it stores one: the task must
   still be open and have the assignee and the due date that AI judged. Otherwise inbox, phone, email
   and chat get nothing. A new assignee or due date gets its own alert from a later scan. The purge
   deletes completions after 30 days and flags four days after their due date, 1,000 rows at a time.

### 5. Gateway, identity, realtime and edge

- Appendix D pins 220 controller mappings including M-003 and M-022. Match method and exact segments,
  literals before variables (including `/tasks/me`). Reject ambiguous encodings, method
  overrides and unknown routes without SPA fallback. Separate workspace settings (Auth),
  boards/search (Board) and webhooks (Notification). No wildcard workspace proxy.
  Narrow CORS preflight grants no business access.
- Nginx serves trusted HTTPS/WSS on 443 with HSTS and security headers. Redirect HTTP
  upstream only. Keep VPS port 80 closed. Match OAuth callback and signed
  `POST /api/v1/gitci/webhook/github` before generic API proxying to `gateway:8080`.
  Preserve query, body bytes and delivery/signature headers. Verify HMAC, event,
  repository and delivery ID before work. Never transform or log raw payloads.
- For the split issuer use an Auth-only signing key and verification-only public keys.
  Pin algorithm, issuer, audience and token type. Test rotation and reject unknown keys.
  Keep the monolith's symmetric secret isolated. Select authentication by route and
  transport before inspecting credentials. For session-protected REST and STOMP,
  the gateway checks the bearer shape and calls Auth, which verifies signature, type and
  time claims before it reads any store, so the gateway holds no verification key. Each
  service enforces the live Auth decision and resource permissions independently.
  Auth checks account state, `token_version` and owned `sid` on every JWT action. Reuse
  `BrowserSessionService` semantics and live `refresh_tokens` family checks including
  rotation grace. `auth_session_families` metadata alone cannot establish liveness.
  No duplicate session store or 30-second positive cache. Redis (192 MiB) is ephemeral. A required Auth or Redis check failure
  returns 503 without granting access. Require reauthentication for legacy sid-less
  tokens on JWT routes in the split demo only. PATs cannot authenticate REST or STOMP.
  Login, OAuth, refresh, logout, signed webhooks and private calls retain their own
  credential contracts. Never retry a failed check under another credential type.
- Logout with a valid refresh token invalidates its family. Invalid/missing tokens still
  return 204. DELETE by session ID revokes that owned family. Collection DELETE keeps
  the caller and revokes others. Password change invalidates prior families, PATs and
  handoffs. Enforce both account and family revocation on the next protected request,
  socket action or delivery including existing sessions.
- Preserve [M-003 contracts](../../m-003-mobile-backend-prereqs/specs/) except explicit
  demo restrictions. GET `/api/v1/auth/oauth/github/callback` serves both channels.
  Require browser binding for web, PKCE S256 and exact `devflow://oauth/github/callback`
  for mobile. Bind state, redirect and channel, use single-use 60-second mobile handoffs
  without cookies. Guard both paths in `GitHubSignInService` before provisioning.
  GitHub sign-in, sign-up, link and unlink follow the main `github-identity` spec on both
  channels: never link by email, and create an account only for a verified primary address.
  A mobile LINK also needs the account email among the verified GitHub addresses.
  Preserve MFA challenges and password safeguards.
- Gateway terminates STOMP `/ws` with Upgrade. Accept absent Origin at handshake only,
  deny null, empty and unapproved browser origins with 403. Authenticate CONNECT and
  authorize each SUBSCRIBE, SEND and delivery via Auth and the destination owner.
  Board's `BoardRealtimeBroadcaster` and `BoardPresenceService`, Notification's
  `NotificationService` and optional AI `ChatStreamService` use a bounded authenticated
  private relay with per-stream order. Evict on access loss. Board presence is ephemeral,
  single replica with disconnect/expiry cleanup. Refetch board and inbox on reconnect
  or gaps. Cancel optional chat on disconnect and isolate sessions.
- Chat opens `SEND /app/chat`, `SEND /app/chat/cancel` and `SUBSCRIBE /user/queue/chat`
  with the monolith's payloads. For each question the gateway makes a random stream ID and
  holds one signed `POST /internal/ai/chat/{streamId}` open at AI for at most two minutes.
  That response carries only signs of life. The frames come back over the same `/relay`,
  one per call, numbered from 1 within the stream and addressed to the asking user.
  - Order: AI sends the next frame only after the gateway took the previous one. The gateway
    refuses a repeated number (409), and a gap ends the stream with an ERROR frame. A frame
    of a cancelled, replaced or finished stream finds no stream (410).
  - Access: AI asks Auth about session and membership before the provider call and before
    every frame, and the gateway asks about the session again before it delivers one. A
    refusal or an unavailable Auth replaces the frame with an ERROR and ends the stream.
  - Ends: a cancel, an unsubscribe or a closed socket makes the gateway hang up, and AI then
    interrupts the provider call. A cancel finds only the caller's own streams. When AI
    breaks off, is silent for five seconds or exceeds the two minutes, the gateway sends one
    ERROR. Nothing asks again, because the first provider call may be paid for.
  - Limits: 2 streams per user and 32 in all at the gateway, 4 and 40 at AI so that a stream
    that is still stopping blocks nobody, 2000 characters per question, the shared AI rate
    limit, and at most the provider calls of one REST request. A question also uses the
    user's SUBSCRIBE budget. A slow reader is closed at 64 pending frames.
  - Without a provider key the END frame carries `metadata.offline = true`.
- MCP is open since W5.5, and lets nobody in until Auth has a list of approved accounts (see below). Proxy GET `/sse` and POST `/mcp/message?sessionId=…`
  to AI with buffering disabled at both hops for SSE and MCP. GET streams incremental
  events, POST carries JSON-RPC. Only `/sse`, `/sse/**`, `/mcp/**` permit PATs and
  only explicit routes open. MCP requires the PAT alone without JWT or browser `sid`.
  Auth checks the active approved account, `dfp_` SHA-256 lookup, expiry, revocation
  and `mcp` scope. Bind the AI session to owner and token, authorize tools
  individually, throttle per token and terminate on revocation or verification failure.
  Users manage their own PATs through the Auth token routes opened in W3. Show a token once.

#### MCP as built (W5.5)

**Sign-in.** The gateway takes one `Authorization: Bearer dfp_…` header and nothing else. A session JWT, a refresh token,
a token in the address and no token get the same 401. The gateway asks Auth on every request with
`GET /internal/auth/mcp-token`, which only the gateway may call. Auth runs the monolith's check (hash, revocation, expiry,
active account, both rate limits) and then the approved list. The secret stays in the gateway and Auth: AI
gets the user, the token ID and the scope in signed headers. A token has no scope column, so Auth answers the fixed scope
`mcp`, and both the gateway and AI require it. When Auth is down or needs more than 2 s, the answer is 503 and nothing opens.

**Approved accounts.** `MCP_APPROVED_USERS` belongs to Auth: user IDs separated by commas, or `*` for every active account.
Empty is the default and lets nobody in. An unapproved account gets the 401 of a wrong token. A value that cannot be read
stops the start.

**Sessions.** AI binds a session to the user and the token that opened it. A message from another person or another token
gets the 404 of a session that does not exist. A session that was replaced or cut disappears in AI at the next
heartbeat, at most 10 s later. Until then only its own token can still post to it.

**When access ends.**

| Event | Next request or tool call | Open stream |
|---|---|---|
| Token revoked or expired, account disabled or no longer approved | Refused at once with 401, as in the monolith | Ends within about 5 s, or 7 s when Auth is slow. With many streams and a slow Auth it can take about 20 s, because 32 are checked at once. The monolith leaves it open |
| Member leaves the workspace | Refused at once. An answer older than 2 s is checked again before it leaves | Stays open, because it belongs to the person and not to a workspace |
| Auth down | 503, no tool runs | Carries heartbeats only and ends after 30 s |
| Gateway or AI restarts | New sign-in and a new session | Ends |

**Limits.** Times and counts of the gateway are settings below `devflow.split.mcp`.

| Limit | Value | Beyond it |
|---|---|---|
| Streams of one user | 20 (`max-streams-per-user`), as in the monolith | The oldest one ends |
| Streams at once | 256 in the gateway (`max-streams`), 320 in AI (`devflow.ai.mcp.max-sessions`), 64 from one address in Nginx | 503 in the gateway and AI, 429 in Nginx |
| Messages at once | 8 of one user, 32 in the gateway (`max-messages-per-user`, `max-messages`) | 429, 503 |
| Requests | 300 a minute for one token and 20 failed sign-ins a minute for one address (Auth), 10 a second with a burst of 50 for one address (Nginx) | 429 |
| Message size | 64 KiB in Nginx and in the gateway | 413 |
| Time for one message | 60 s (`message-budget`) | 503 |
| Provider calls of one `queryProject` | 2 | "No information" answer or `UNAVAILABLE` |
| Heartbeat | Every 10 s from AI (`heartbeat`). The gateway ends a stream after 45 s without a byte (`silence`), Nginx after 60 s | Stream ends |
| Client that stops reading | 30 s in Nginx once a write is blocked. Heartbeats alone rarely block, so an idle stream ends at the idle limit | Stream ends |
| Session without a message, longest stream | 2 h (`devflow.ai.mcp.session-idle-ttl`), 12 h (`lifetime`). The monolith allows 7 idle days | Stream ends |

An encoded path such as `/mcp/%6Dessage` gets 403 from the route filter. The monolith answers 404.

### 6. Default-deny route profile and seed

- Default-deny at gateway (route absent, 404) and each service (403/404, RFC 7807).
  Missing or inconsistent policy blocks readiness. Cover direct calls, alternate
  handlers, bulk operations, consumers and scheduled jobs. No resource disclosure,
  domain writes, grants or outgoing effects on denial. Keep task/board hard deletes
  off because they invoke reference cleanup. Forbid equivalent actions in allowed edits.
  Bulk edits, automation and scheduled jobs open with their wave in §9, not before.
  Erasure (P0-1), lifecycle fencing (P0-2), account cleanup (P0-3) and the combined audit log
  (P0-5) belong to W6 (§9). Require P0-4 authorization,
  P1-1 gateway smoke and process tests, P1-2 signed scope and denial evidence.
- Offline, short-lived, audited operator job for isolated staging or restricted demo.
  Check environment and target allowlist before writes. Refuse unknown and general
  production targets. No public endpoint, SQL password inserts or imported data.
  Use owner-local commands with normal hashing and validation, vault inputs, least
  privilege and a protected ID-only manifest. Key each step by environment, fixture
  version and logical identity. Resolve partial commits against local unique keys
  on restart. Fail on drift or ownership conflict without overwriting.
- Bootstrap owner and member in workspace A, outsider in B and approved disposable
  GitHub IDs via verified mapping. Never seed MFA, refresh tokens or sessions.
  Create TODO/IN_PROGRESS/IN_REVIEW/DONE columns and an assigned TODO task. Capture
  Board's generated key (e.g. `T-001`, parser `T-\d{3,4}`) and UUID. Use the actual key
  in branch, commit, PR and signed fixture. Bind via GitCI onboarding, verify board and
  remote IDs, encrypt the matching webhook secret. Enable only the in-app CI failure
  channel in the baseline fixture. Exercise other channels in separate tests.
  Keep the disposable repository webhook inactive during fixture preparation. Issue
  signed deliveries only after bootstrap and binding verification. AI starts empty.
  No synthetic device tokens, preloaded inbox, receipts or queue records.
- Use dedicated owner-local fixture commands available only to the offline job.
  Preserve validation, database constraints, key allocation and operator audit.
  The commands create initial state without invoking normal mutation publishers,
  automation, outbound mail, AI work or realtime delivery. Never accept a suppression
  flag from requests or broker messages. Keep normal outboxes and routing enabled
  for all business actions, including the signed demo immediately after bootstrap.
  Compare fixture-scoped counts before and after each run, including retries with
  Notification stopped and restarted. Only fixture IDs and operator audit may
  accompany the intended domain rows. Reject unexpected effects before opening ingress.
- Expo registers devices live. Keep `NOTIFICATION_PUSH_ENABLED=false` by default.
  Exercise delivery against a stub after commit, with bounded retries, DND checks and
  DeviceNotRegistered cleanup. Record real delivery only with credentials and a device.
  Mobile login, inbox, preferences, session controls and WSS remain mandatory.

### 7. Security, observability and resilience

- Each owner validates input and resource scope before processing. Require Turnstile
  on login, per-actor and per-source limits on sensitive actions, and RFC 7807 errors
  without stack traces. Preserve browser binding and CSRF protections wherever cookies
  carry authority. Store secrets outside images and repositories. Redact PII, tokens,
  signatures, callback queries, raw prompts, excerpts and payloads in logs and traces.
- Propagate correlation IDs through HTTP, jobs and broker records. Provide structured
  logs and bounded-cardinality Micrometer metrics for latency, auth denials, outbox age,
  gaps, DLQs, duplicates, provider failures and push suppression. Keep health checks,
  Prometheus and Grafana private with bounded retention. Every service and the gateway serve
  `/actuator/prometheus` on 8081 only. The opt-in `compose.split.metrics.yml` publishes Prometheus
  (24 h or 256 MB) and Grafana on loopback, within 512 MiB.
- Bound pools and queues. Drain dispatchers on shutdown. Require explicit connect/read
  timeouts and circuit breakers for GitHub, LLM, SMTP and Expo. Use backoff only for
  safe retries. Treat log text as untrusted data. Reject arbitrary log URLs and
  unscoped references. Test broker, Redis, database and provider failure independently.

**AI over REST (board drafts, task breakdown).** The longest answer adds up as follows. Each
layer waits longer than the one inside it.

| Step | Limit |
|---|---:|
| Gateway and AI session checks, membership check, optional Board titles | 4 × 2 s |
| Provider attempts, at most 2 per request across retry, repair and format fallback | 2 × 20 s |
| Backoff between transport attempts | 0.5 s |
| Session and membership checked again before the answer leaves | 2 × 2 s |
| Worst case in total | 52.5 s |
| Gateway budget for an AI write, never repeated | 60 s |
| Edge (`proxy_read_timeout` of `/api/v1/ai/`) | 65 s |

AI starts no attempt that could end later than 4 s before the gateway's deadline. A second
attempt follows only a connection that never opened, an error status other than 504 or an unusable
answer, never a timeout or a broken connection. The web app waits 65 s. A servlet cannot see that a client left while it waits, so the cap of
two attempts is what bounds the cost of an abandoned request. The provider key is read only from
the `ai_provider_key` secret file. The `ai-egress` network is internal unless the operator sets
`DEVFLOW_AI_OFFLINE=false`.

Notification posts chat messages to addresses that workspace admins enter, so its way out is
`chat-egress`, apart from `mail` and internal by default. It opens only together with the
encryption key file `chat_webhook_key`. The host list, the address check and the pinned
connection of the monolith apply to every attempt.

### 8. Operations and verification
- Docker Compose on a single VPS (4 vCPU, 8 GiB RAM, 100 GB NVMe):
  Nginx, gateway, 5 services, PostgreSQL 17, RabbitMQ, Redis, metrics, optional object storage.
  Publish only 443 (and restricted admin access). No 5432/8080/8081/9090/3000/9000/9001/5672/6379
  public. Connection pools 4/6/4/3/3 = 20 total. Override per-service `DB_POOL_SIZE` (current
  default 20 per service would total 100). Memory caps per approved budget (total 8192 MiB) and
  cold-boot/2-5-10-user measurements.
- Memory in MiB follows Auth 576, Board 640, GitCI 512, AI 640, Notification 448,
  gateway 448, Nginx 64, PostgreSQL 1280, RabbitMQ 512, Redis 192, metrics 512,
  OS/cache/headroom 2368. Measure cgroup peak, JVM overhead, OOM, disk growth, connections,
  queue lag, duplicates, p50/p95 and 5xx with signed deliveries, sockets, slow AI and
  stopped Notification. Rebudget optional storage before enabling it.
- Attachment storage (W2B.4) is MinIO in `compose.split.web.yml` only, 384 MiB out of the headroom
  line, on a network that only Board and web join. Web publishes it on a second loopback port and
  passes signed requests for the one bucket with six reviewed headers. MinIO itself is unpublished,
  because no open-source release fixes CVE-2026-40344 and CVE-2026-41145: whoever has seen one signed
  URL could write any object with forged headers. The local monolith Compose file still publishes the
  same MinIO on loopback and keeps that risk. Its console is off, and
  Board and MinIO read one generated key pair from secret files. The browser uses signed URLs for
  `http://storage.localhost:9000`, a host name apart from the application: an uploaded file cannot
  run as the application, and the application's HSTS header does not force this port to HTTPS. The
  edge policy allows that origin in `connect-src` and `img-src`, and MinIO allows CORS from the web
  origin only. On a public host (`compose.split.hosted.yml`) the files have
  their own name on port 443 with TLS, and web passes them through the same rules. Board starts without storage and attachment routes then answer 503 with nothing written.
  Readiness does not depend on storage.
- Signing a URL needs no call to storage, so split Board first asks storage for the bucket, after the
  membership check and outside any transaction. All five routes, list and delete included, answer 503
  while that fails; the monolith still lists and deletes then. The two jobs run on a two-thread
  scheduler: only deletion calls storage and it never overlaps itself, so a slow storage delays no
  recurring task. A confirm copies to a new key each time and writes that key
  to the deletion outbox before the copy starts. The transaction that makes the row ready takes the key
  out again, so a copy that outlives its request never changes a confirmed file and is removed once it
  can no longer be running. If the deletion took the key first, the confirm answers 503 and can be
  repeated. Deleting a task
  stays closed until W6, so its attachment cascade is not reachable in the split yet.
- `scripts/split/hosted.sh` backs up the bucket of a public host. `recovery.py` then checks the hosted files with
  `verify_stack.py --hosted`, stops web and storage together with the services, adds the `miniodata` volume to the
  encrypted set and its manifest, reports ready `task_attachments` rows without an object, and fills an empty volume
  before any service starts. The demo stack still backs up the five databases only, so back up its volume by hand.
- Pin image digests and config. Quiesce ingress, writers and dispatchers. Inventory
  in-flight work, broker positions and retained outbox records. Encrypt the consistent
  five-DB, config and object recovery set off-host. Restore with outbound disabled.
  Reconcile jobs, queues and receipts before resuming. Preserve writes.
- Stop on auth leak, failed login or enabled auth flow, migration failure, lost event,
  duplicate irreversible effect, unreadable backup, realtime outage, health failure over
  2 min, 5xx above 1% over 5 min or p95 above 1 s for 10 min. Close ingress. Restore
  compatible images/config, or recover the first candidate offline if there is no
  previous release. Never downgrade destructively or connect the monolith.
- Run JDK 21 checks via `docker-compose.test.yml` backend-check or CI. Include path
  filters, migration guard, multi-process and process-kill jobs. Adapt writable
  `scripts/smoke/smoke-test.sh` for isolated staging only. Current
  `scripts/smoke/postdeploy-check.sh` POSTs login and creates session state. Replace
  this mode with a preissued short-lived credential and audited GET allowlist.
  Prove no login, refresh or business/session mutation. Observe at least 30 minutes.

### 9. Feature parity waves

A closed route is work not yet moved, not a product decision. Appendix D shows the profile
that is enforced now. Each wave changes its Appendix D rows, `AppendixDRouteMatrix` and the
expected counts in the same PR as the code, so the matrix never claims an unserved route.

| Wave | Content | Routes to open |
|---|---|---|
| W1 | Web UI in the split stack behind the same edge. STOMP subscribe, board refresh hints, presence and inbox push through the gateway relay | 0 |
| W2A | Board-local features: sprints, backlog, labels, custom fields, reports, templates, checklists, filters, links, archive, schedule, export | 51 |
| W2B | Board features with cross-service effects: comments, reactions, watchers, automation, recurring tasks, bulk edits, plus attachments and saving an AI draft | 18 + 6 optional |
| W3 | Accounts and workspaces: registration, verification, password recovery, workspace create and update, invitations, members, ownership transfer, PATs, web GitHub link and unlink | 20 |
| W4 | A real AI provider, the AI routes and chat streaming | 6 optional |
| W5 | Public signed GitHub webhook, GitCI clusters, outbox operations and secret rotation, notification email, digests, chat webhooks, MCP, deadline-risk scan and cleanup jobs | 8 GitCI + 6 Notification |
| W6 | Planned as W6.1 to W6.6 below, deferrable: delete workspace, account, board, column and task. Combined audit log and export | 7 |

W1 to W5 open 115 of the 126 rows that are Closed or Optional. The four closed owner `health`
rows stay closed because probes are private. W6 covers the other seven.

- A wave is done when its routes work through the gateway from the web UI, its events and
  jobs run in the owning service, and denial, outage and replay checks pass. Opening a route
  whose event has no consumer, or whose job does not run, does not count as parity.
- A closed Board route can publish an event the split transport does not accept yet. Add the
  producer, the binding and the consumer before opening the route.
- Deploy a new Board event in this order: Auth, Board, Notification, gateway. Auth and Board
  answer the new private reads, and Board emits nothing while the gateway still refuses the
  routes. Then Notification can handle the event, and the gateway opens the routes last. Roll
  back in reverse. A
  Notification that meets an unknown event keeps it in quarantine. Later events of the same task
  wait behind it and an audited replay delivers all of them.
- Each scheduled job runs in one owner only. The comparison `app` never runs against split
  databases.
- W3 keeps bot verification, rate limits, email verification and generic error responses.
  Opening registration on a hosted target still needs owner approval.
- W4 and W5 call paid or external providers only with owner-supplied credentials. A
  deterministic or stub provider is labelled in the UI evidence and never reported as live.
- W1 comes first because every later wave is demonstrated through it. W2A, W3 and W4 can then
  run in parallel if one session at a time edits the route matrix, gateway and Compose files.
- If time runs out, cut from the end of the order: W6 first, then the least visible W5 items.
  Record each cut as a known limitation. Never cut authorization, durability or restore checks.

#### W6.1 Column deletion

`DELETE /api/v1/columns/{columnId}` changes Board data only. Board, GitCI, AI and Notification
exchange no event for it, and it needs no migration.

- Reuse `ColumnController` and `BoardManagementService.deleteColumn` unchanged. Both runners
  execute the same code: lock the board, check access again, refuse an archived board
  (`BOARD_ARCHIVED`) or a column that holds any card, archived ones included
  (`COLUMN_NOT_EMPTY`), delete its recurring tasks, close the position gap and write the audit row.
- `BoardOwnerAccess` already resolves the workspace from `columnId`. Auth decides before the
  transaction opens. A missing or expired decision answers 503 and rolls back everything.
- The board row lock is what protects cards. `tasks.column_id` is `ON DELETE CASCADE`, so a writer
  that puts a card into a column without that lock could lose the card. Every such writer,
  including `BoardGitEventConsumer`, must take the lock first.
- `COLUMN_DELETED` leaves through the realtime relay after the commit. A lost hint does not undo
  the deletion; the reconnect refetch corrects the view.
- An automation rule that targets the deleted column stays and records
  `FAILED / COLUMN_NOT_FOUND`, as in the monolith.
- The web UI counts active cards and the server counts archived cards too. The
  `COLUMN_NOT_EMPTY` message must therefore mention archived cards, which have to be restored and
  moved first. This applies to both runners.

Roll back by closing the route and hiding the control. No data needs repair.

#### W6.2 Task deletion

`DELETE /api/v1/tasks/{taskId}` deletes the card in Board at once. GitCI and AI clean up later
through `task.references_removed`. The monolith does all of it in one transaction and can roll it
back; the split cannot, so a committed deletion is final and cleanup follows. An outage of the consumer
or of the broker only delays it. A cleanup that fails five times, over about 15 s, goes to quarantine
like every other event and waits for an operator to replay it. Until then GitCI or AI keeps the
references, and later batches of the same board stay parked. The operator sees it in
`split_transport_quarantine` (`CONSUMER_RETRY_EXHAUSTED`), in the log and on the Grafana panel for
quarantined events; no alert rule fires.

- **Board.** Reuse `TaskManagementService.deleteTask`. Register `TaskReferenceLifecycle`, whose
  absence makes the method answer 404 today, and route its event to `BoardTaskOutbox`. The
  deletion, audit row, attachment deletion records and outbox rows share one transaction. The
  existing worker removes the files later. An archived card still answers 409 `TASK_ARCHIVED`.
- **Event.** Classify `task.references_removed` as a distributed outbox event from Board to GitCI
  and AI. The payload is `taskIds` only, with 1 to 100 IDs. For one card the aggregate is that
  card, so the event follows every earlier event of the card in the AI stream.
- **AI.** The existing consumer deletes the deadline-risk flags and completion rows of the IDs. A
  scan that read the card just before finds the tombstone (W6.3) and stores no flag.
- **GitCI.** This is its first broker consumer. It needs the receipt, cursor, parked and retry
  tables that the other consumers have, and a bound queue. It removes commit, pull request and
  failed-run links and recomputes the single-task mirrors, as `GitTaskReferenceCleanup` does.
- **Pending Git events stay.** `GitTaskReferenceCleanup` also deletes `git_domain_event_outbox`
  rows. The split must not: `split_transport_deliveries` would keep a delivery without its source,
  and `GitCiOutboxRelayWorker` would claim that row again and again and block every later Git
  event. Board already ignores events of a missing card, and Notification drops them.
- **Late links.** A webhook resolves cards at Board before its own transaction, so it can hold the
  ID of a card that is deleted meanwhile. GitCI stores each removed ID in a tombstone table in the
  cleanup transaction, and every writer of a task link skips the IDs it finds there. Two kinds of
  transaction-scoped locks order them (`RemovedTasks`):
  - A fence per workspace. Writers share it, the cleanup holds it alone. Everyone takes it before
    any card, commit, pull request or link row, also for a push that names no card. One transaction
    can apply all parked batches of a board, so locks per card in the cleanup would be taken in
    rounds and could deadlock with a push, which GitHub does not send again. The fence is also a
    single lock however large the board is.
    A completion event in AI takes it alone too, because the parked removal of the same card can
    follow in its transaction.
  - Behind the fence, writers lock their cards in key order. Two repositories that name the same
    cards also share the event sequence row of each card.
  A webhook waits at most 2 s for the fence, and other workspaces do not wait. One drain of twenty
  batches (2,000 cards, each with a commit link) took 0.2 to 0.3 s with 20,000 stored commits, 0.8 s
  with 200,000 and 3.4 s with a million. In the last case a webhook of that workspace answers 503.
- **Inbox.** Existing notifications about the card stay, as in the monolith.

Deploy the GitCI and AI consumers first, then Board, then the gateway. Roll back in reverse: close
the route first and keep the consumers until Board has no pending delivery, the `gitci` and `ai`
queues are empty, and neither has a parked or quarantined removal left.

#### W6.3 Board deletion

`DELETE /api/v1/boards/{boardId}` reuses `BoardManagementService.deleteBoard` and the event and
consumers of W6.2. An archived board can be deleted, and archived cards go with it.

- **Batches.** `TaskReferenceLifecycle.removeBoard` already reads the card IDs in batches of 100.
  Each batch is one `task.references_removed` event whose aggregate is the board. One event per
  card would need about five statements per card inside the request budget. A board without
  cards sends no event.
- **Order.** These events are not ordered with the earlier events of each card. AI therefore stores
  removed IDs in a tombstone table too, in the cleanup transaction, and ignores later card events
  for them. This also covers an old event that an operator replays.
- **Budget.** Measure a board with 2,000 cards and attachments before opening the route. If it does
  not fit the normal 2 s budget with margin, give this route a longer budget, as exports have. The
  Auth decision must still be valid at the commit. Past the budget everything rolls back.
  Measured on 29 December 2026 with 2,000 cards: 0.90 to 0.95 s in three runs through the complete demo
  stack with a file on each card, and 0.55 to 0.89 s in the integration test with a comment and a
  transition too. The route keeps the normal budget.
- **Board IDs elsewhere.** The default board of a workspace in Auth and the board of a repository
  in GitCI are soft references that the monolith does not clear either. They can name a deleted
  board. The UI must cope with it; clearing them would need a new event and is out of scope.

#### W6.4 Combined audit log

`GET /api/v1/audit-logs` and `/export` stay in Auth and reuse `WorkspaceAuditController` and
`WorkspaceAuditService`. They need no event and no migration.

- **Board read.** Add a private signed `audit-slice` read that only Auth may call. It wraps
  `findWorkspaceAuditSlice` with the same filters, keyset and limit of 500, and validates every
  argument. The response has the projected fields only. Split Auth has no `BoardApi` at all:
  `BoardAuditSource` offers this one read, so no other Board method can be called by mistake.
- **No network in a transaction.** The service reads Board through its cursor inside one
  `REPEATABLE_READ` transaction today. In the split, Auth first reads the Board rows it needs, then
  opens its own `REPEATABLE_READ` transaction and merges. The monolith keeps its single
  transaction, so the order sits behind a small seam in `auth-impl`.
- **Consistency.** Two databases have no common snapshot. The `cutoff` of Auth keeps newer rows
  out, but a row that commits while the sources are read can be present or missing. This
  replaces the single-transaction rule of `workspace-settings-and-audit-log` for the split only.
- **Outage.** A failed, late or badly signed Board answer is 503 `AUDIT_SOURCE_UNAVAILABLE`, never
  a partial list. The filter for workspace administration does not read Board and keeps
  working, so the UI offers it. An access check comes before any Board read, and an export
  checks access again before it sends a byte.
- **Budget.** Page 199 and an export read up to 10,000 Board rows in about 21 sequential calls.
  The export route gets the 10 s budget of other exports. The list route keeps the normal 2 s.
  Measured on 29 December 2026 on the complete demo stack, on a busy development machine: page 0 in
  0.02 to 0.08 s, page 199 with 10,000 Board rows in 0.16 to 0.73 s, with 10,000 rows on each side in
  0.24 to 0.51 s, and four of those at once in at most 0.93 s. An export of 10,000 Board rows took
  0.20 to 0.49 s as CSV and 0.22 to 0.66 s as JSON. A Board that does not answer gives 503 after
  1.5 s for the list and 2.0 s for the export.
- **Memory.** Auth holds the Board rows before it takes a database connection, so the pool does not
  limit them. Exports and list pages beyond the first nine share four slots for reads that need
  Board rows, at most two per user. A further read waits 0.5 s and then answers 503, a page with
  `AUDIT_LOG_BUSY`. The monolith needs no such limit.
  Measured on 29 December 2026 on the demo stack with four users who export and open page 199 of
  9,900 rows on each side for a minute, plus ordinary reads: Auth peaked at 482 of its 512 MiB,
  without an OOM event. 474 MiB of that is memory of the JVM and 1 MiB page cache. The heap had
  committed 180 of its 247 MiB, the rest needs about 290 MiB. So a full heap would not fit. Before the
  slots were shared the peak was the same (480 MiB), because a healthy Board answers before many reads
  overlap. The slots limit what a slow Board can pile up, not the size of the heap.
  Auth therefore has 576 MiB and 35 instead of 50 percent of it for the heap, about 201 MiB. The other
  services keep the default of the image. With the same load Auth peaked at 484 MiB, which leaves 92, and
  the heap had committed 178 MiB. A full heap would leave about 69. With 512 MiB and 40 percent the peak
  was 471 and left 41. Neither run had an OOM event or a restart.
#### W6.5 Workspace deletion

The monolith erases a workspace in one transaction over all modules. The split uses a saga that
Auth coordinates. A committed deletion is final; there is no cancel.

- **Auth first.** After the checks of `WorkspaceDeletionService` (owner, exact name, rate limit),
  one Auth transaction deletes the workspace, members, invitations and Auth audit rows and stores an
  erasure job. The answer is 202. Every access decision reads those tables, so access ends with
  that commit. A "being deleted" flag would have to be added to each of these queries.
- **Job.** `split_erasure_jobs` holds the workspace ID and `split_erasure_steps` one row per
  participant (Board, GitCI, AI, Notification) with its confirmed passes, attempts and next attempt.
  One worker thread per participant in Auth claims a step with a lease, so a restart continues it, two
  containers do not run it at once, and a stopped service holds up none of the others.
- **Seam.** `DeferredErasure` in `auth-impl` stores the jobs. Only the split has that bean. Without it
  the services publish their events as before and the controllers answer 204.
- **Participant call.** A private signed `POST`, only for Auth, names the workspace. Each owner
  erases its rows in its own transactions, may be called any number of times and answers success
  only when nothing is left. Auth keeps no transaction open during a call. The call needs its own
  budget, because it is not a user request.
- **Second pass.** A request that was allowed just before the deletion can still write after the
  first pass. Auth calls every participant again three minutes after that participant confirmed the first
  pass, which is longer than any request budget. Counting from the deletion would be too early for a
  service that hung meanwhile. The job is complete when all four confirm the second pass. Auth then
  writes the 90-day receipt, which names nobody, and deletes the job.
- **Late events.** All four store the workspace ID in `split_erased_workspaces` before they erase.
  The shared event store acknowledges a later event of that workspace without effect. Board and GitCI
  would ignore most of them anyway, but one rule in one place is easier to check. The ID stays without
  a time limit, because an operator can replay an old event.
- **Beyond the monolith code.** AI also deletes `split_ai_ci_summary_jobs`, Notification
  `split_ci_summary_projection`, and GitCI `split_ci_task_failed_intents`. Deleting `repositories`
  cascades to the GitCI outboxes, so the same transaction must delete their pending
  `split_transport_deliveries`. Otherwise the relay blocks as described in W6.2.
- **Files.** Board queues them for deletion in its erasure transaction, as in the monolith. It answers
  `PENDING` until storage has confirmed all of them. That is enough for the first pass, not for the
  second, so there is no receipt while a file is left. A new file waits until its upload link has
  expired, so that the link cannot create it again.
- **Size.** A statement may take 20 s and a Board transaction 25 s. Past that nothing is deleted, however
  often Auth calls, so large data goes in batches with a transaction each: 10,000 commits, 2,000
  pipelines, 2,000 files. A call that ends early leaves less for the next one.
  Measured on 29 December 2026 on PostgreSQL with two processors. A repository with 200,000 commits,
  50,000 pipelines and 50,000 failures in 2,000 clusters needed one statement of 14.4 s before. Now
  the longest transaction takes 1.8 s, about 18 s in all. Every foreign key of GitCI has an index,
  `ci_failures.cluster_id` included. A workspace has at most 9,999 cards. With 100,000 comments, 400,000
  audit rows and 50,000 files Board needs 14 to 15 s in all, and its longest transaction 4.1 s.
- **Failure.** Retry without end, with a growing delay of at most 5 minutes. Expose the number of
  open jobs and the age of the oldest, and log a warning with the participant, never the
  workspace name.

Deploy the participants first, then Auth, then the gateway. To roll back, stop the gateway, because no
switch closes only this route, and keep Auth and the participants until no job is open.

#### W6.6 Account deletion

`DELETE /api/v1/auth/me` reuses `AccountDeletionService` and the saga of W6.5. The checks stay:
password or GitHub reauthentication, rate limit, and 409 while the user owns a workspace with
other members.

- **Auth.** One transaction deletes the account, its sessions, tokens, identities, memberships and
  sole-owned workspaces, and anonymizes the Auth audit rows. The service already publishes
  `workspace.deleted` and `user.account_deleted` inside it. In the split it calls `DeferredErasure`
  instead, which stores one workspace job per sole-owned workspace and one user job. The answer is 202.
- **Participants of a user job.** Board and Notification. A private signed call names the user, with
  the rules of the workspace call, including the second pass for requests that were in flight.
- **Board.** Reuse the user cleanup of `AccountCleanupProcessor`: unassign, delete personal rows and
  replace the user by `DeletedUser.ID` elsewhere, audit rows included. Until it has run, comments and
  audit rows still hold the user ID, but Auth no longer gives a name for it.
- **Notification.** The monolith relies on six foreign keys to `users`, which the split does not
  have. Delete explicitly from `notifications`, `notification_preferences` (its channels
  cascade), `notification_mutes`, `notification_receipts`, `notification_digest_runs` and
  `notification_device_tokens`. Also delete the unsent `notification_email_outbox` rows of the
  user and replace `chat_webhook_destinations.created_by` by `DeletedUser.ID`. A test must compare
  this list with every user column of the schema, because a forgotten table causes no error.
- **Late events.** No tombstone is needed. Notification asks Auth for membership before it stores
  an alert, and a deleted user is a member of nothing.
- **Kept, as in the monolith.** GitCI keeps the author names and emails that Git commits carry. AI
  keeps a deadline-risk flag with the user ID until its purge, four days after the due date.
  `docs/SPLIT_STACK_LIMITATIONS.md` names both as privacy limitations, and the user IDs in stored events.

### Migration sequence

Use the existing worktree. Gate A requires isolated boot, early deny rules, bootstrap
and Auth/Board through the device-trusted edge described below. Gate B requires a
signed flow, successful Expo build and one CI item per eligible recipient showing
the stored AI summary on web and Expo. Compare the visible text against the approved
sanitized excerpt for the same run attempt. A generic failure alert alone fails.
Gate C requires isolation, outage recovery, restore and the staged mobile checks.
See [tasks](tasks.md) for dated stops. General production is separately gated.

## Risks / Trade-offs

- Six JVMs can exceed the 8 GiB host. Measure cold and loaded memory. Move metrics,
  reduce concurrency or resize the host before reducing security or durability.
- Run one full environment per small host. Separate staging and hosted DNS, credentials,
  volumes and webhook destinations. A self-signed fixture cannot prove device trust.
- The proposed private mTLS, split signing keys, request limits and retry budgets are
  implementation choices for review. Benchmark Auth checks on socket fanout before
  promotion. Never relax live authorization to meet latency targets.
- Verify the Expo build with Xuan. Test the SPA and app with closed routes unavailable.
  Hide unavailable controls, avoid mandatory startup calls to closed routes and keep
  supported screens usable. Track any required client compatibility fixes explicitly.

## Release dependencies

- D1–D2 prepare a temporary hostname under the owner's domain, a publicly trusted
  certificate via DNS validation and a private DNS record resolving to the isolated
  test host for the phone and browsers. Limit access to the test network and expose
  only Nginx 443. This path supports D3–D6 without early VPS access.
- D3 require DNS, certificate chain and hostname checks on the demo device, the
  registered GitHub callback and a real HTTPS request plus WSS upgrade and authenticated
  STOMP CONNECT. Record endpoint and results. Missing inputs, self-signed
  substitutes or disabled certificate verification fail Gate A.
- D7 require VPS access, staging DNS, TLS and vault inputs. Repoint Expo and register
  the staging OAuth callback. Repeat the device checks and real OAuth before retiring
  the temporary endpoint and callback. Real push credentials are needed only for a
  live push claim.
- D10 freeze the Expo revision, SDK, redacted environment configuration, build ID,
  artifact digest and device/OS alongside service image digests. Install that build
  and repeat cold start, login, inbox, AI summary and authenticated WSS against the
  candidate with excluded routes closed. A build failure, retry loop, missing proof
  or failed smoke blocks promotion. Repeat after any relevant change.
- Parity adds work beyond the 78 h planned for the restricted profile. The parity plan sets
  a feature freeze that leaves time for rehearsal. Measure the host
  before promotion and use the last verified isolated flow or a labeled recording
  if mandatory evidence is missing.

## Appendix A. Existing reads at `f8c7b41c`

Delta from the planning snapshot at `065ccdf`: preserve ordered Board
`assigneeIds` on task projections. AI My Tasks must include secondary assignees.
Notification must recheck membership in the current assignment list, fan out to
distinct recipients and ignore removed assignees. The assignment publisher emits
one event per added user. No event type or controller mapping was added. Include
secondary assignment, removal and replay in the later consumer tests.

Static scan of 34 production files, 61 sites, 19 operations, 29 caller-operation
rows and 10 directed pairs. This is a migration inventory. Default deny closed, deferred
and unverified optional uses. Grant only the listed purpose for active uses. Apply §2 to
each row. Auth verification and destination checks are additional private decisions.
Confirm runtime coverage against traces and the assembled classpath.

| Caller | Owner | Operation | Sites | Split disposition |
|---|---|---|---:|---|
| ai | auth | `findUser` | 1 | Optional project query |
| ai | auth | `findWorkspacesForUser` | 2 | MCP, `mcp-workspaces` read. Role for the analysis settings, asked live |
| ai | board | `findOpenAssignedTasksDueBetween` | 1 | Deadline-risk scan, `due-tasks` read |
| ai | board | `findTask` | 3 | Completion tracking only |
| ai | board | `findTaskCommentThread` | 1 | Optional summary |
| ai | board | `findTaskContext` | 3 | Optional summary |
| ai | board | `findTasksByProject` | 3 | Optional query |
| ai | gitci | `findLatestFailedAttemptForTask` | 1 | Optional task summary |
| ai | gitci | `findLinkedFailedAttemptForTask` | 1 | Optional task summary |
| ai | gitci | `findTaskGitSummaries` | 1 | Optional task summary |
| auth | board | `findBoard` | 1 | Default board check, `default-board` read |
| auth | board | `findWorkspaceAuditSlice` | 1 | Combined audit log, `audit-slice` read |
| board | auth | `findUsers` | 3 | Scoped actor labels |
| board | auth | `findWorkspacesForUser` | 7 | Discovery and task permissions |
| board | auth | `isWorkspaceMember` | 1 | Member checks |
| gitci | ai | `embed` | 1 | Optional worker only |
| gitci | auth | `findUserIdByGitHubId` | 1 | Bound actor lookup |
| gitci | auth | `findWorkspacesForUser` | 2 | Onboarding |
| gitci | auth | `isWorkspaceMember` | 2 | Actor membership |
| gitci | board | `findBoard` | 1 | Validate board binding |
| gitci | board | `findTasksByProject` | 1 | Closed cleanup |
| notification | auth | `findVerifiedEmail` | 1 | Alert emails, `email` read |
| notification | auth | `findWorkspacesForUser` | 2 | Roles for chat webhooks, asked live |
| notification | auth | `isWorkspaceMember` | 7 | Eligibility and preferences |
| notification | board | `findBoard` | 2 | Mute scope |
| notification | board | `findTask` | 2 | Scoped recipient lookup |
| notification | board | `findTaskContext` | 5 | Scoped eligibility |
| notification | board | `findTaskContexts` | 2 | Batch mute resolution |
| notification | board | `findTaskWatcherIds` | 2 | Scoped recipients, `watchers` read |

W2B.1 adds two private reads for Notification that have no call site in the monolith: `comment-excerpt` from Board,
and `actor` from Auth, which GitCI already used, to skip the author of a pull request.

The recipients of an alert are checked with one `members` read from Auth for up to 100 users, open to
Notification only. Auth answers for every requested user; a missing or late answer is a failed read. The reads
of one event together take at most 10 seconds. After that its delivery is retried and alerts nobody. Each parked
event that a delivery releases has its own 10 seconds, so a long backlog can still be released.

W5.3 adds five private reads for Notification only. `email` from Auth returns the address of an active account with a
verified email, or nothing. Notification asks right before it sends and never stores, logs or returns the address.
`active-task-contexts` from Board decides which tasks may still be mentioned. `known-members` from Auth and
`known-boards` from Board, with the older `task-contexts`, serve the cleanup and include archived targets and inactive
accounts. All but `email` answer for every requested ID, and Notification treats a missing, extra or malformed answer
as a failed read. The reads of one email, one digest or one cleanup page end before its transaction opens and together
take at most 10 seconds. After a failed read nothing is sent or removed, and an email keeps its number of tries.

W4.2 adds seven private reads for AI only. Board answers `task-home`, `ai-task`, `ai-thread` and `ai-tasks`. GitCI
answers `task-git`, `task-attempt` and `linked-attempt`. All but `task-home` name one workspace, and AI refuses every
workspace except the one whose membership it has just checked. `task-home` finds that workspace from a task ID, because
the task routes carry none, and returns identifiers only. A thread holds the 200 newest comments, and texts come at the
full length that Board accepts, because AI removes markup before it cuts. A project with more than 2,000 active tasks
answers 503. AI is also a caller of the member names in Auth: at most 100 IDs of one workspace in the user's own
session, active members only, and no name with an `@`. When an earlier try used up the provider calls of a project
question, its grounding check cannot run, and the user gets the "no information" answer.

W5.5 adds two private reads for AI and one for the gateway, all in Auth. A tool call has no session JWT, so they name the
token by its ID, never by its secret, and answer only while it is live, belongs to that user and the account is active
and approved. `mcp-token` tells the gateway whether an open stream may continue. `mcp-workspaces` lists the
workspaces of the user for `getMyTasks` without a workspace: at most 100, and more is 503. AI still asks for the membership of
each workspace that a tool reads. `member-names` returns the names of at most 100 members of one workspace.

W5.6 adds two private reads in Board and one caller in Auth. `due-tasks` is open to AI only and names no workspace: a
timer has no user, and AI cannot know which workspaces have tasks that are due. So the answer is narrow instead. It
holds the task, workspace and assignee IDs, the due date and the status category of open, assigned, active tasks in a
range of dates, earliest first, and never a title or another text. A page holds at most 1,001 rows, one more than the
largest run evaluates, so that AI can tell a full run from a cut one. AI refuses the whole page when a row is
incomplete, finished, repeated, out of order or outside the range. `task-deadline` is open to Notification only. It
returns the assignee and the due date of one open task in one workspace, or nothing. AI may now also ask Auth the
existing `workspace` read, which says only whether a workspace ID exists. Notification was its only caller before.

## Appendix B. Owned catalog

PostgreSQL 17 rehearsal from V1–V49, counting constraint-backed indexes too.
Six cross-owner FKs excluded from local counts. Extra transport and Flyway metadata
are outside this baseline. The rehearsal used test owner roles and catalog comparisons.
Board owns the ordered assignment table, composite key, task cascade and user
index. The existing monolith migration retains its own backfill. Split databases
start empty. The optional GitCI HNSW index adds one to the plain catalog.

| Owner | Tables | Local FKs | Indexes | User triggers |
|---|---:|---:|---:|---:|
| auth | 19 | 23 | 65 | 1 |
| board | 29 | 35 | 106 | 3 |
| gitci | 15 | 16 | 61 | 0 |
| ai | 3 | 0 | 7 | 0 |
| notification | 11 | 5 | 42 | 0 |
| Total | 77 | 79 | 281 | 4 |

- **auth** — `account_deletion_audit`, `auth_mfa_challenges`, `auth_mfa_enrollments`, `auth_mfa_factors`, `auth_mfa_recovery_codes`, `auth_mfa_verification_attempts`, `auth_session_families`, `oauth_flows`, `personal_access_tokens`, `refresh_tokens`, `user_identities`, `user_identity_emails`, `users`, `verification_tokens`, `workspace_erasure_receipts`, `workspace_invitations`, `workspace_members`, `workspace_security_audit_events`, `workspaces`
- **board** — `attachment_deletion_outbox`, `board_account_cleanup_jobs`, `board_audit_events`, `board_automation_executions`, `board_automation_rules`, `board_custom_fields`, `board_draft_save_receipts`, `board_filter_presets`, `board_git_event_receipts`, `board_recurring_task_runs`, `board_recurring_tasks`, `board_task_key_counters`, `board_task_templates`, `boards`, `columns`, `sprints`, `task_assignees`, `task_attachments`, `task_checklist_items`, `task_comment_mentions`, `task_comment_reactions`, `task_comments`, `task_custom_field_values`, `task_links`, `task_status_transitions`, `task_tag_mappings`, `task_tags`, `task_watchers`, `tasks`
- **gitci** — `ci_failed_task_links`, `ci_failure_cluster_jobs`, `ci_failure_clusters`, `ci_failure_event_outbox`, `ci_failures`, `ci_log_fetch_jobs`, `ci_pipelines`, `git_commit_task_links`, `git_commits`, `git_domain_event_outbox`, `git_pull_request_task_links`, `github_webhook_delivery_attempts`, `github_webhook_receipts`, `pull_requests`, `repositories`
- **ai** — `ai_ci_summaries`, `ai_deadline_risk_flags`, `ai_task_completions`
- **notification** — `chat_webhook_deliveries`, `chat_webhook_destination_events`, `chat_webhook_destinations`, `notification_channels`, `notification_device_tokens`, `notification_digest_runs`, `notification_email_outbox`, `notification_mutes`, `notification_preferences`, `notification_receipts`, `notifications`

## Appendix C. Event contracts

Five private decisions, three deferred lifecycle events, one local event and fourteen
distributed types. Source and target describe contract participants, including future
cleanup responsibilities. Deferred operations cannot emit, consume or replay until W6 (§9).
For optional features require all corresponding consumers before opening the producer.

| Name | Producer | Consumer or responder | Pattern and guard |
|---|---|---|---|
| `workspace.membership_check_requested` | Board + GitCI + AI | Auth | Synchronous request/decision — One scoped decision or deny on timeout |
| `workspace.write_access_requested` | Board + GitCI + AI + Notification | Auth | Synchronous request/decision — Admission only while lifecycle operations stay frozen |
| `task.references_resolve_requested` | GitCI | Board | Synchronous request/decision — One complete workspace and board scoped result before linking |
| `task.workspace_check_requested` | GitCI | Board | Synchronous request/decision — Validate workspace and archive policy |
| `ci.failure_log_read_requested` | AI | GitCI | Synchronous request/decision — Verify user access or event provenance and expiry before returning sanitized text |
| `task.references_removed` | Board | GitCI + AI | Distributed outbox — 1 to 100 task IDs and nothing else, recorded in the deleting transaction. GitCI and AI remember the IDs, so no late or replayed input links a deleted task again |
| `workspace.erasure_requested` | Auth | Board + GitCI + AI + Notification | Deferred — Requires fencing and coordinated rollback |
| `workspace.deleted` | Auth | Board + GitCI + AI + Notification | Deferred — Requires verified cleanup and replay fences |
| `user.account_deleted` | Auth | Board + new Notification handler plus verified cleanup participants | Deferred — Replace six cascades and prevent late delivery |
| `task.created` | Board | AI + Notification | Distributed outbox — One event per committed creation. AI only advances the order of the task |
| `task.assigned` | Board | Notification | Distributed outbox — Avoid duplicate assignment notification |
| `task.status_changed` | Board | AI + Notification | Distributed outbox — Use aggregate order for completion tracking: carry the old and new status category, and AI never asks Board again. A move without categories counts nothing. Name the acting user so that nobody is alerted about their own move |
| `task.commented` | Board | Notification | Distributed outbox — Carry the comment ID, task key, author and mentioned IDs, never the text. Notification refuses any other field and reads a cleaned excerpt of at most 160 characters from Board |
| `task.watcher_subscribed` | Board | Notification | Distributed outbox — Name one watcher and never the others. Subscribing yourself alerts nobody |
| `git.commit_linked` | GitCI | Board | Distributed outbox — Do not regress manual status |
| `git.pr_opened` | GitCI | Board + Notification | Distributed outbox — Preserve actor and deduplicate per consumer |
| `git.pr_merged` | GitCI | Board + Notification | Distributed outbox — Ignore stale open after merge |
| `git.task_activity_changed` | GitCI | Board | Distributed after-commit hint — Authoritative refetch on reconnect |
| `ci.failure_recorded` | GitCI | GitCI | Local after-commit hint with durable job recovery — Keep clustering jobs and fallback in GitCI |
| `ci.task_failed` | GitCI | Notification | Distributed outbox — Route only to eligible recipients |
| `ci.failure_detected` | GitCI | AI | Distributed outbox — Persist job once before acknowledgement and check excerpt expiry. One run pays for one bounded provider attempt. An unknown result waits for an operator and is never paid again by itself |
| `ci.failure_summarized` | AI | Notification | Distributed outbox — Publish after summary storage and correlate with original failure. AI checks with GitCI after the provider call that the excerpt is still released |
| `risk.deadline_flagged` | AI | Notification | Distributed outbox — One event per task, assignee, due date and higher severity, stored with the flag. It carries these four and a fixed reason, never a title. Notification drops it when the task is finished or has another assignee or due date |

## Appendix D. Restricted HTTP matrix v1

The 194 controller mappings at `f8c7b41c` include the 12 M-003 additions. V49 and the UI changes added no routes.
M-022 added three more, all Required for the full mobile demo (decided 27 December 2026). `oauth/mobile/complete` only
confirms a LINK or REAUTH for the live session that started it and never creates an account. A new mobile
link also needs a GitHub verified email equal to the account email. The web link has no such rule, as in the monolith.
Sign-up by email and by GitHub is open, so any verified user may link. Repository `test` and
disconnect keep their OWNER check. A test in `app` compares these rows with the running controllers. **Required**
means open only after verification, with existing authentication, roles, limits and
scope checks. **Closed** means absent at the gateway and denied by the owner.
**Optional** stays closed until separately verified and included in the signed release
matrix. Health probes outside the public matrix stay private. STOMP and
MCP follow §5 separately: `GET /sse` and `POST /mcp/message` are no controller mappings, so `McpRoutes` lists them and the
counts below do not change. Diff against discovered runtime mappings in CI.
Unlisted verbs, paths and newly discovered handlers default closed. Closed and Optional rows
open by wave (§9), and this table changes with each wave. The current profile has 214 required, 0 optional and 6 closed entries. CI summary processing
is an internal event path. The optional task-summary API is a separate feature.

| Owner | Method | Path | Demo |
|---|---|---|---|
| ai | GET | `/api/v1/ai/deadline-risks` | Required |
| ai | GET | `/api/v1/ai/features` | Required |
| ai | GET | `/api/v1/ai/health` | Required |
| ai | POST | `/api/v1/ai/plans` | Required |
| ai | GET | `/api/v1/ai/project-home` | Required |
| ai | GET | `/api/v1/ai/tasks/{taskId}/blockers` | Required |
| ai | GET | `/api/v1/ai/tasks/{taskId}/ci-analysis` | Required |
| ai | GET | `/api/v1/ai/tasks/{taskId}/saved-summary` | Required |
| ai | GET | `/api/v1/ai/workspaces/{workspaceId}/ci-analysis-settings` | Required |
| ai | GET | `/api/v1/ai/workspaces/{workspaceId}/ci-analysis-states` | Required |
| ai | POST | `/api/v1/ai/board-drafts` | Required |
| ai | POST | `/api/v1/ai/project-query` | Required |
| ai | POST | `/api/v1/ai/project-questions` | Required |
| ai | POST | `/api/v1/ai/project-questions/explanation` | Required |
| ai | POST | `/api/v1/ai/task-breakdown` | Required |
| ai | POST | `/api/v1/ai/tasks/{taskId}/assistant-actions` | Required |
| ai | POST | `/api/v1/ai/tasks/{taskId}/checklist` | Required |
| ai | POST | `/api/v1/ai/tasks/{taskId}/ci-analysis` | Required |
| ai | POST | `/api/v1/ai/tasks/{taskId}/saved-summary` | Required |
| ai | POST | `/api/v1/ai/tasks/{taskId}/suggested-fix` | Required |
| ai | POST | `/api/v1/ai/tasks/{taskId}/summary` | Required |
| ai | PUT | `/api/v1/ai/workspaces/{workspaceId}/answers/{answerId}/outcome` | Required |
| ai | PUT | `/api/v1/ai/workspaces/{workspaceId}/ci-analysis-settings` | Required |
| auth | DELETE | `/api/v1/auth/identities/github` | Required |
| auth | DELETE | `/api/v1/auth/me` | Required |
| auth | DELETE | `/api/v1/auth/me/sessions` | Required |
| auth | DELETE | `/api/v1/auth/me/sessions/{sessionId}` | Required |
| auth | DELETE | `/api/v1/auth/tokens/{tokenId}` | Required |
| auth | DELETE | `/api/v1/auth/workspaces/{workspaceId}/invitations/{invitationId}` | Required |
| auth | DELETE | `/api/v1/auth/workspaces/{workspaceId}/members/{memberId}` | Required |
| auth | DELETE | `/api/v1/workspaces/{workspaceId}` | Required |
| auth | GET | `/api/v1/audit-logs` | Required |
| auth | GET | `/api/v1/audit-logs/export` | Required |
| auth | GET | `/api/v1/auth/health` | Closed |
| auth | GET | `/api/v1/auth/invitations/preview` | Required |
| auth | GET | `/api/v1/auth/me` | Required |
| auth | GET | `/api/v1/auth/me/mfa` | Required |
| auth | GET | `/api/v1/auth/me/sessions` | Required |
| auth | GET | `/api/v1/auth/me/sign-in-methods` | Required |
| auth | GET | `/api/v1/auth/oauth/github/callback` | Required |
| auth | GET | `/api/v1/auth/providers` | Required |
| auth | GET | `/api/v1/auth/tokens` | Required |
| auth | GET | `/api/v1/auth/workspaces` | Required |
| auth | GET | `/api/v1/auth/workspaces/{workspaceId}/invitations` | Required |
| auth | GET | `/api/v1/auth/workspaces/{workspaceId}/members` | Required |
| auth | GET | `/api/v1/workspaces/{workspaceId}/settings` | Required |
| auth | PATCH | `/api/v1/auth/me` | Required |
| auth | PATCH | `/api/v1/auth/workspaces/{workspaceId}/members/{memberId}/role` | Required |
| auth | PATCH | `/api/v1/workspaces/{workspaceId}` | Required |
| auth | POST | `/api/v1/auth/change-password` | Required |
| auth | POST | `/api/v1/auth/forgot-password` | Required |
| auth | POST | `/api/v1/auth/invitations/accept` | Required |
| auth | POST | `/api/v1/auth/login` | Required |
| auth | POST | `/api/v1/auth/logout` | Required |
| auth | POST | `/api/v1/auth/me/mfa/enrollment` | Required |
| auth | POST | `/api/v1/auth/me/mfa/enrollment/confirm` | Required |
| auth | POST | `/api/v1/auth/me/mfa/enrollment/github/authorize` | Required |
| auth | POST | `/api/v1/auth/me/mfa/recovery-codes/replace` | Required |
| auth | POST | `/api/v1/auth/mfa/challenge/verify` | Required |
| auth | POST | `/api/v1/auth/oauth/exchange` | Required |
| auth | POST | `/api/v1/auth/oauth/github/authorize` | Required |
| auth | POST | `/api/v1/auth/oauth/github/link` | Required |
| auth | POST | `/api/v1/auth/oauth/github/reauth` | Required |
| auth | POST | `/api/v1/auth/oauth/mobile/authorize` | Required |
| auth | POST | `/api/v1/auth/oauth/mobile/complete` | Required |
| auth | POST | `/api/v1/auth/oauth/mobile/exchange` | Required |
| auth | POST | `/api/v1/auth/refresh` | Required |
| auth | POST | `/api/v1/auth/register` | Required |
| auth | POST | `/api/v1/auth/resend-verification` | Required |
| auth | POST | `/api/v1/auth/reset-password` | Required |
| auth | POST | `/api/v1/auth/tokens` | Required |
| auth | POST | `/api/v1/auth/verify-email` | Required |
| auth | POST | `/api/v1/auth/workspaces` | Required |
| auth | POST | `/api/v1/auth/workspaces/{workspaceId}/invitations` | Required |
| auth | POST | `/api/v1/auth/workspaces/{workspaceId}/transfer-ownership` | Required |
| board | DELETE | `/api/v1/attachments/{id}` | Required |
| board | DELETE | `/api/v1/boards/{boardId}` | Required |
| board | DELETE | `/api/v1/boards/{boardId}/automation-rules/{ruleId}` | Required |
| board | DELETE | `/api/v1/boards/{boardId}/custom-fields/{fieldId}` | Required |
| board | DELETE | `/api/v1/boards/{boardId}/filter-presets/{presetId}` | Required |
| board | DELETE | `/api/v1/boards/{boardId}/labels/{labelId}` | Required |
| board | DELETE | `/api/v1/boards/{boardId}/recurring-tasks/{recurringTaskId}` | Required |
| board | DELETE | `/api/v1/boards/{boardId}/task-templates/{templateId}` | Required |
| board | DELETE | `/api/v1/columns/{columnId}` | Required |
| board | DELETE | `/api/v1/sprints/{sprintId}/tasks` | Required |
| board | DELETE | `/api/v1/sprints/{sprintId}/tasks/{taskId}` | Required |
| board | DELETE | `/api/v1/tasks/{taskId}` | Required |
| board | DELETE | `/api/v1/tasks/{taskId}/archive` | Required |
| board | DELETE | `/api/v1/tasks/{taskId}/checklist-items/{itemId}` | Required |
| board | DELETE | `/api/v1/tasks/{taskId}/comments/{commentId}` | Required |
| board | DELETE | `/api/v1/tasks/{taskId}/comments/{commentId}/reactions/{emoji}` | Required |
| board | DELETE | `/api/v1/tasks/{taskId}/labels/{labelId}` | Required |
| board | DELETE | `/api/v1/tasks/{taskId}/links/{linkId}` | Required |
| board | DELETE | `/api/v1/tasks/{taskId}/watchers` | Required |
| board | GET | `/api/v1/attachments/{id}/download` | Required |
| board | GET | `/api/v1/boards/health` | Closed |
| board | GET | `/api/v1/boards/{boardId}` | Required |
| board | GET | `/api/v1/boards/{boardId}/activity` | Required |
| board | GET | `/api/v1/boards/{boardId}/automation-rules` | Required |
| board | GET | `/api/v1/boards/{boardId}/automation-rules/executions` | Required |
| board | GET | `/api/v1/boards/{boardId}/backlog` | Required |
| board | GET | `/api/v1/boards/{boardId}/columns` | Required |
| board | GET | `/api/v1/boards/{boardId}/custom-fields` | Required |
| board | GET | `/api/v1/boards/{boardId}/export/csv` | Required |
| board | GET | `/api/v1/boards/{boardId}/export/pdf` | Required |
| board | GET | `/api/v1/boards/{boardId}/filter-presets` | Required |
| board | GET | `/api/v1/boards/{boardId}/filters` | Required |
| board | GET | `/api/v1/boards/{boardId}/labels` | Required |
| board | GET | `/api/v1/boards/{boardId}/presence` | Required |
| board | GET | `/api/v1/boards/{boardId}/progress` | Required |
| board | GET | `/api/v1/boards/{boardId}/recurring-tasks` | Required |
| board | GET | `/api/v1/boards/{boardId}/reports/burndown` | Required |
| board | GET | `/api/v1/boards/{boardId}/reports/cfd` | Required |
| board | GET | `/api/v1/boards/{boardId}/reports/cycle-time` | Required |
| board | GET | `/api/v1/boards/{boardId}/reports/lead-time` | Required |
| board | GET | `/api/v1/boards/{boardId}/reports/workload` | Required |
| board | GET | `/api/v1/boards/{boardId}/schedule` | Required |
| board | GET | `/api/v1/boards/{boardId}/sprints` | Required |
| board | GET | `/api/v1/boards/{boardId}/task-templates` | Required |
| board | GET | `/api/v1/boards/{boardId}/tasks/archived` | Required |
| board | GET | `/api/v1/columns/{columnId}` | Required |
| board | GET | `/api/v1/columns/{columnId}/tasks` | Required |
| board | GET | `/api/v1/tasks/me` | Required |
| board | GET | `/api/v1/tasks/{taskId}` | Required |
| board | GET | `/api/v1/tasks/{taskId}/activity` | Required |
| board | GET | `/api/v1/tasks/{taskId}/attachments` | Required |
| board | GET | `/api/v1/tasks/{taskId}/checklist-items` | Required |
| board | GET | `/api/v1/tasks/{taskId}/comments` | Required |
| board | GET | `/api/v1/tasks/{taskId}/custom-fields` | Required |
| board | GET | `/api/v1/tasks/{taskId}/links` | Required |
| board | GET | `/api/v1/tasks/{taskId}/watchers` | Required |
| board | GET | `/api/v1/workspaces/{workspaceId}/boards` | Required |
| board | GET | `/api/v1/workspaces/{workspaceId}/tasks/search` | Required |
| board | PATCH | `/api/v1/boards/{boardId}` | Required |
| board | PATCH | `/api/v1/boards/{boardId}/automation-rules/{ruleId}` | Required |
| board | PATCH | `/api/v1/boards/{boardId}/backlog/rank` | Required |
| board | PATCH | `/api/v1/boards/{boardId}/custom-fields/{fieldId}` | Required |
| board | PATCH | `/api/v1/boards/{boardId}/labels/{labelId}` | Required |
| board | PATCH | `/api/v1/boards/{boardId}/recurring-tasks/{recurringTaskId}` | Required |
| board | PATCH | `/api/v1/boards/{boardId}/task-templates/{templateId}` | Required |
| board | PATCH | `/api/v1/columns/{columnId}` | Required |
| board | PATCH | `/api/v1/columns/{columnId}/reorder` | Required |
| board | PATCH | `/api/v1/sprints/{sprintId}` | Required |
| board | PATCH | `/api/v1/tasks/{taskId}` | Required |
| board | PATCH | `/api/v1/tasks/{taskId}/checklist-items/{itemId}` | Required |
| board | PATCH | `/api/v1/tasks/{taskId}/comments/{commentId}` | Required |
| board | PATCH | `/api/v1/tasks/{taskId}/move` | Required |
| board | PATCH | `/api/v1/tasks/{taskId}/schedule` | Required |
| board | POST | `/api/v1/boards` | Required |
| board | POST | `/api/v1/boards/{boardId}/automation-rules` | Required |
| board | POST | `/api/v1/boards/{boardId}/bulk-actions` | Required |
| board | POST | `/api/v1/boards/{boardId}/columns` | Required |
| board | POST | `/api/v1/boards/{boardId}/custom-fields` | Required |
| board | POST | `/api/v1/boards/{boardId}/filter-presets` | Required |
| board | POST | `/api/v1/boards/{boardId}/labels` | Required |
| board | POST | `/api/v1/boards/{boardId}/planned-tasks` | Required |
| board | POST | `/api/v1/boards/{boardId}/recurring-tasks` | Required |
| board | POST | `/api/v1/boards/{boardId}/sprints` | Required |
| board | POST | `/api/v1/boards/{boardId}/task-templates` | Required |
| board | POST | `/api/v1/columns/{columnId}/tasks` | Required |
| board | POST | `/api/v1/columns/{columnId}/tasks/from-template` | Required |
| board | POST | `/api/v1/sprints/{sprintId}/complete` | Required |
| board | POST | `/api/v1/sprints/{sprintId}/start` | Required |
| board | POST | `/api/v1/sprints/{sprintId}/tasks` | Required |
| board | POST | `/api/v1/tasks/{taskId}/attachments` | Required |
| board | POST | `/api/v1/tasks/{taskId}/attachments/presign` | Required |
| board | POST | `/api/v1/tasks/{taskId}/checklist-items` | Required |
| board | POST | `/api/v1/tasks/{taskId}/comments` | Required |
| board | POST | `/api/v1/tasks/{taskId}/comments/{commentId}/reactions` | Required |
| board | POST | `/api/v1/tasks/{taskId}/links` | Required |
| board | POST | `/api/v1/tasks/{taskId}/watchers` | Required |
| board | POST | `/api/v1/workspaces/{workspaceId}/boards/from-draft` | Required |
| board | PUT | `/api/v1/tasks/{taskId}` | Required |
| board | PUT | `/api/v1/tasks/{taskId}/archive` | Required |
| board | PUT | `/api/v1/tasks/{taskId}/custom-fields` | Required |
| board | PUT | `/api/v1/tasks/{taskId}/labels/{labelId}` | Required |
| gitci | DELETE | `/api/v1/gitci/workspaces/{workspaceId}/failures/{failureId}/resolution` | Required |
| gitci | DELETE | `/api/v1/gitci/workspaces/{workspaceId}/repositories/{repositoryId}` | Required |
| gitci | GET | `/api/v1/gitci/failures/clusters` | Required |
| gitci | GET | `/api/v1/gitci/health` | Closed |
| gitci | GET | `/api/v1/gitci/workspaces/{workspaceId}/boards/{boardId}/failure-groups` | Required |
| gitci | GET | `/api/v1/gitci/workspaces/{workspaceId}/failures/{failureId}/resolution` | Required |
| gitci | GET | `/api/v1/gitci/workspaces/{workspaceId}/outbox/failed` | Required |
| gitci | GET | `/api/v1/gitci/workspaces/{workspaceId}/repositories` | Required |
| gitci | GET | `/api/v1/gitci/workspaces/{workspaceId}/task-summaries` | Required |
| gitci | GET | `/api/v1/gitci/workspaces/{workspaceId}/tasks/{taskId}/activity` | Required |
| gitci | GET | `/api/v1/gitci/workspaces/{workspaceId}/tasks/{taskId}/ci-status` | Required |
| gitci | GET | `/api/v1/gitci/workspaces/{workspaceId}/tasks/{taskId}/pull-request` | Required |
| gitci | GET | `/api/v1/gitci/workspaces/{workspaceId}/tasks/{taskId}/pull-requests/{prId}/checks` | Required |
| gitci | POST | `/api/v1/gitci/failures/cluster` | Required |
| gitci | POST | `/api/v1/gitci/webhook/github` | Required |
| gitci | POST | `/api/v1/gitci/webhooks/ci` | Closed |
| gitci | POST | `/api/v1/gitci/webhooks/git` | Closed |
| gitci | POST | `/api/v1/gitci/workspaces/{workspaceId}/failures/{failureId}/fix-prompt/dismissal` | Required |
| gitci | POST | `/api/v1/gitci/workspaces/{workspaceId}/outbox/failed/requeue` | Required |
| gitci | POST | `/api/v1/gitci/workspaces/{workspaceId}/outbox/failed/{eventId}/requeue` | Required |
| gitci | POST | `/api/v1/gitci/workspaces/{workspaceId}/repositories` | Required |
| gitci | POST | `/api/v1/gitci/workspaces/{workspaceId}/repositories/{repositoryId}/rotate-secret` | Required |
| gitci | POST | `/api/v1/gitci/workspaces/{workspaceId}/repositories/{repositoryId}/test` | Required |
| gitci | PUT | `/api/v1/gitci/workspaces/{workspaceId}/failures/{failureId}/resolution` | Required |
| notification | DELETE | `/api/v1/notifications/devices/{deviceId}` | Required |
| notification | DELETE | `/api/v1/notifications/{id}` | Required |
| notification | DELETE | `/api/v1/workspaces/{workspaceId}/webhooks/{webhookId}` | Required |
| notification | GET | `/api/v1/notifications` | Required |
| notification | GET | `/api/v1/notifications/devices` | Required |
| notification | GET | `/api/v1/notifications/digest/preview` | Required |
| notification | GET | `/api/v1/notifications/health` | Closed |
| notification | GET | `/api/v1/notifications/mute` | Required |
| notification | GET | `/api/v1/notifications/mutes` | Required |
| notification | GET | `/api/v1/notifications/preferences` | Required |
| notification | GET | `/api/v1/notifications/unread-count` | Required |
| notification | GET | `/api/v1/workspaces/{workspaceId}/webhooks` | Required |
| notification | PATCH | `/api/v1/notifications/{id}/read` | Required |
| notification | POST | `/api/v1/notifications/devices` | Required |
| notification | POST | `/api/v1/notifications/mute` | Required |
| notification | POST | `/api/v1/notifications/read-all` | Required |
| notification | POST | `/api/v1/workspaces/{workspaceId}/webhooks` | Required |
| notification | POST | `/api/v1/workspaces/{workspaceId}/webhooks/{webhookId}/test` | Required |
| notification | PUT | `/api/v1/notifications/preferences` | Required |
| notification | PUT | `/api/v1/workspaces/{workspaceId}/webhooks/{webhookId}` | Required |
