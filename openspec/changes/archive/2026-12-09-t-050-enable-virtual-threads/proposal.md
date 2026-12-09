# Proposal: Run backend HTTP request handling on Java 21 virtual threads, and make scheduling and database limits explicit

## Why

The backend moved to Java 21 (PR #58) but still serves every HTTP request on Tomcat's fixed pool of 200 platform threads. Several request paths block on slow external calls (GitHub OAuth, Turnstile, the OpenAI chat model), and each one ties up a platform thread for its whole duration. Virtual threads release the carrier while a call waits, so a burst of slow upstream calls no longer starves unrelated requests.

Planning and an independent review (`personal/reviews/enable-virtual-threads-plan-review.md`) found that the flag alone is not safe. Several runtime facts today are accidental, and some failure paths would get worse:

- **Scheduled jobs.** The 11 `@Scheduled` jobs run on Spring's anonymous single-thread fallback (`pool-N-thread-1`), because the STOMP `TaskScheduler` beans make Boot's scheduler back off.
- **STOMP channels.** The STOMP inbound and outbound channels silently run on the one-thread heartbeat scheduler, not on the 4–8 thread pools that `WebSocketConfig` asks for.
- **JWT under database exhaustion.** When the database pool is exhausted, a JWT request whose user is not in the revocation cache is downgraded to 401, which logs the user out of the SPA.
- **Pinning.** The revocation-cache loader runs JDBC inside a `ConcurrentHashMap.compute` lock, which pins virtual-thread carriers on Java 21.

This change fixes those first, then turns the flag on, then measures the effect.

## Trello ticket

- Ticket: [T-050](https://trello.com/c/VCS1zg1U) (To Do, assigned to Tien Lam). Branch: `feature/T-050-enable-virtual-threads`.
- Acceptance criteria (same as the card's checklist):
  1. Tomcat request handlers run on virtual threads in every profile, and the full `./gradlew check` suite passes.
  2. The `@Scheduled` jobs fire from one explicit, named, bounded platform-thread scheduler. STOMP inbound and outbound frames are handled on their own configured pools, separate from heartbeats. Tests fail if either wiring regresses.
  3. Database pool exhaustion never produces a 500 or a 401. Requests get a 503 `ProblemDetail` with `Retry-After`: either `DATABASE_BUSY`, or the module's existing dependency-unavailable code where one already exists.
  4. No carrier pinning with `io.devflow` frames is recorded during the integration suite.
  5. Bounded executors keep their limits.
  6. A repeatable load test compares the flag off and on (p95 latency, error rate, live threads, Hikari pending), and the results are recorded in the change.

## What Changes

- **Virtual threads:** enable `spring.threads.virtual.enabled=true`. In `:app` this switches Tomcat request handling only. Boot's `applicationTaskExecutor` does not exist here (`@EnableWebSocketMessageBroker` registers `Executor` beans), so MVC async and MCP SSE stay as they are today, deliberately.
- **Job scheduler:** declare an explicit `taskScheduler` bean on platform threads, named `devflow-scheduling-`, with pool size 1 by default. Jobs keep today's serial execution.
  - Side effect: the STOMP channels stop borrowing the heartbeat thread and use the 4–8 thread pools `WebSocketConfig` already configures. That restores the intended design, which deliberately does not force frame order. Subscriptions are keyed by session and subscription id, so reordered SUBSCRIBE/UNSUBSCRIBE frames cannot drop a live subscription.
  - The compose backend gets a stop grace period long enough for the HTTP drain and the scheduler's shutdown wait.
  - `WebSocketConfig` gets an explicit `@Qualifier` for the heartbeat scheduler.
- **Database pool:** set the Hikari pool size and connection timeout explicitly, with deployment guidance for small managed PostgreSQL tiers.
- **503 mapping:** add an app-level exception resolver that maps uncaught pool exhaustion to 503 `DATABASE_BUSY` with `Retry-After`. Module-specific 503 codes that already exist stay as they are.
- **JWT authentication** (auth-impl):
  - When the session-revocation lookup cannot reach the database, `JwtAuthenticationFilter` answers 503 `AUTHENTICATION_UNAVAILABLE` with `Retry-After`, the same as the PAT filter, instead of silently leaving the request unauthenticated (401).
  - `SessionRevocationService` loads cache misses outside the cache's map lock, so a JDBC call never pins a carrier.
- **Overload back-pressure** (design D9), so the pool limit keeps working as instances and services multiply:
  - The web client treats `Retry-After` as a floor. Automatic board-sync retries add exponential back-off and random jitter, so open tabs do not retry in lockstep against a saturated pool.
  - Forgot-password verifies Turnstile before opening its transaction, so a slow Siteverify call no longer holds a pooled connection. An audit of every outbound call site found no other case.
  - `docs/ARCHITECTURE.md` §7 gets the connection-budget rules for more instances and extracted services: per-instance budget, PgBouncer, a database per service.
- **Operational exposure and shutdown** (design D10, D2):
  - Actuator moves to an internal management port (8081) that is never published or proxied. The public port and nginx serve no `/actuator` path, so metrics and outage health details stay private.
  - Open MCP SSE streams are completed before the HTTP drain, so a stop no longer waits 30 s for them.
  - Sign-out-everywhere closes STOMP sockets off the transaction's thread.
  - `docker-compose.test.yml` runs the CI gates in containers (JDK 21, Node 22), whatever the host has installed.
- **Pinning detection:** a JFR-based check in the `app` integration tests that fails on `jdk.VirtualThreadPinned` events with `io.devflow` frames.
- **Measurement (separate PR):** a Grafana dashboard, a `loadtest` profile with a WireMock AI-provider stub, a k6 script, and before/after evidence produced by toggling the flag.
- No changes to API contracts for successful responses, to events, or to the schema.

## Capabilities

### New Capabilities
- `backend-concurrency`: how the backend runs concurrent work. It covers which work runs on virtual threads, which limits stay bounded, how scheduled jobs and realtime frames are executed, how database exhaustion is reported to clients, and the metrics that expose all of it.

### Modified Capabilities
- None. `mcp-server` (session capacity, identity) and `deadline-risk-detection` (hourly scan) keep their requirements.

## Affected modules and owners

| Module | Owner (AGENTS.md §1.1) | Impact |
|---|---|---|
| `app` | shared (change led by Tien Lam) | Threading and Hikari settings, explicit `taskScheduler`, `@Qualifier` in `WebSocketConfig`, `DatabaseBusyExceptionResolver`, JFR pinning check, Grafana dashboard, `loadtest` profile |
| `auth` | Tien Lam | `JwtAuthenticationFilter` 503 on revocation-lookup failure; `SessionRevocationService` lock-free cache load; `PasswordResetService` verifies Turnstile outside its transaction |
| `gitci`, `board` | Xuan Le | `board-impl`: every `BoardSubscriptionRegistry` mutation is now `synchronized`, because concurrent inbound frames could lose a quick resubscribe (design D2 amendment). Otherwise no code change: their jobs move to the named scheduler, and STOMP board sync moves to the configured channel pools. Xuan reviews both, plus the registry fix and the board realtime tests. |
| `frontend` (board page) | Xuan Le (board) | `BoardPage` sync retry uses the shared `retryDelayMs` helper (Retry-After floor, back-off, jitter). Xuan reviews it with the board realtime part. |
| `ai`, `notification` | Tien Lam | No code change. Chat and notification STOMP frames move to the configured channel pools; the existing STOMP integration tests cover this. |

## Out of scope

- Moving the bounded executors to virtual threads. These are `AiCiExecutor`, `AuthMailExecutor`, the chat stream pool, `ai-risk-scan`, `ci-log-fetch`, the GitHub DNS/deadline pools and the STOMP heartbeat scheduler. Their bounds are deliberate back-pressure.
- Declaring an `applicationTaskExecutor`, or moving MVC async / MCP SSE to virtual threads. Declaring that bean would also redirect the STOMP channels onto it.
- Replacing the `synchronized` monitor in `ChatStreamService`. Its callers run on platform threads (chat workers and STOMP channel pools), so it never pins a carrier.
- Replacing `synchronized` blocks that do no I/O.
- Changing existing module-specific 503 codes (`MEMBERSHIP_CHECK_UNAVAILABLE`, `PROJECT_DATA_UNAVAILABLE`, `PERMISSION_CHECK_UNAVAILABLE`, `WEBHOOK_UNAVAILABLE`), or adding `Retry-After` to them.
- Spring Boot 3.5 / Gradle 9 / Java 25, language-feature refactors, GC tuning, and multi-instance job coordination.

## Impact

- **Code:**
  - `app`: `application.yml`, a new `SchedulingConfiguration`, `WebSocketConfig` (qualifier only), and a new `DatabaseBusyExceptionResolver`.
  - `auth-impl`: `JwtAuthenticationFilter`, `SessionRevocationService` and `PasswordResetService`.
  - `board-impl`: `BoardSubscriptionRegistry` (thread safety).
  - `frontend`: a new `src/api/retryDelay.ts` and its use in `BoardPage`.
  - Tests in `app`, `auth-impl`, `board-impl` and `frontend`.
- **Infra (measurement PR):** `infra/grafana/provisioning/dashboards/`, `loadtest/`, `application-loadtest.yml`, and WireMock in a compose override.
- **Runtime behaviour:**
  - HTTP concurrency is bounded by Hikari and Tomcat's connection limit rather than by 200 threads.
  - STOMP frames are processed by 4–8 threads instead of one.
  - Jobs still run one at a time, now on a named thread with graceful shutdown.
- **Delivery:** two PRs. PR 1 is the core concurrency and resilience work; PR 2 is measurement. Realistic effort is about 4 days in total.
- **Dependencies:** none added to the backend build.
