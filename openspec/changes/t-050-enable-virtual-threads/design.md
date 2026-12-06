# Design: Enable virtual threads

## Context

See proposal.md (Why) for motivation and specs/backend-concurrency/spec.md for the required behaviour. Facts below were observed on `origin/develop` (65c2349). Where marked *(probe)*, they come from the runtime probe in the independent review (`personal/reviews/enable-virtual-threads-plan-review.md` §5). Versions: Boot 3.4.5, Spring 6.2.6, Tomcat 10.1.40, pgjdbc 42.7.5, HikariCP 5.1.0, httpclient5 5.4.3, Caffeine 3.1.8, JDK 21.0.12.

### Threads today

- **Tomcat:** defaults (200 platform threads, `max-connections` 8192).
- **Hikari:** defaults (10 connections, 30 s connection timeout). There are no `spring.threads.*` or `spring.datasource.hikari.*` settings.
- **`applicationTaskExecutor` does not exist** *(probe)*. `@EnableWebSocketMessageBroker` registers `Executor` beans, so Boot's `TaskExecutorConfiguration` (`@ConditionalOnMissingBean(Executor.class)`) backs off. MVC async and MCP SSE therefore do not use it, and setting the virtual-thread flag will not change them.
- **Scheduled jobs.** There are 11 `@Scheduled` methods; row claims use `FOR UPDATE SKIP LOCKED`.
  - Boot's scheduler backs off because `TaskScheduler` beans exist. Spring's `TaskSchedulerRouter` tries a unique bean by type, then a bean named `taskScheduler`, then falls back to `Executors.newSingleThreadScheduledExecutor()`. Jobs run on `pool-N-thread-1` *(probe and test logs)*.
  - `DeadlineRiskScanJob` (`ai-risk-scan`, 1 thread, `SynchronousQueue`) and `CiLogFetchWorker` (`ci-log-fetch`, fixed pool plus `Semaphore`) hand their work off to their own bounded pools.
- **STOMP channels.** Boot's `WebSocketMessageConverterConfiguration` takes `Map<String, AsyncTaskExecutor>`. When it holds exactly one entry, Boot routes the inbound and outbound channels to it. Today that single entry is `webSocketHeartbeatScheduler`, so all STOMP frames run on `devflow-stomp-heartbeat-1` *(probe)*. `WebSocketConfig`'s 4–8 thread channel pools are not used. `WebSocketConfig` deliberately does not force frame order (chat chunks carry `seq`; see its class comment).
- **Other bounded pools:** `ChatStreamService` (no queue, `AI_CHAT_BUSY`), `AiCiExecutor`, `AuthMailExecutor`, and the GitHub DNS and deadline pools in `GitHubActionsReadClient`.

### Pinning hazards

- **`SessionRevocationService.isRevoked`** calls `Cache.get(userId, userRepository::findTokenVersion)`. Caffeine runs the loader inside `ConcurrentHashMap.compute`, which takes a `synchronized` bin lock, so JDBC runs while the lock is held. That pins a virtual carrier *(probe: JFR event recorded)*.
- **Libraries:** the pgjdbc, HikariCP, httpclient5 5.4 and Spring AI versions in use do not hold monitors across I/O *(review: bytecode scan)*.
- **Other `synchronized` sites** do no I/O: `McpSessionRegistry`, `BoardSubscriptionRegistry`, `McpSessionOwnershipFilter`, `GitHubIntegrationQuota`, `WebhookQuota`, `NotificationRateLimiter`, and the synchronous request/decision events in `:common`. `ChatStreamService.emit` holds its monitor during a STOMP send, but it is only reached from platform threads.

### How database exhaustion surfaces today

- **Advice catch-alls.** Module advices (`AiExceptionHandler`, `AiApiControllerAdvice`, `BoardApiControllerAdvice`, `NotificationExceptionHandler`) are ordered at or near `HIGHEST_PRECEDENCE` and catch `Exception` for their own controllers. `GlobalExceptionHandler` catches the rest. Uncaught exhaustion becomes a 500.
- **Wrapped into module 503s, without the cause:**
  - ai `WorkspaceMembershipChecker` / `ProjectQueryService` / `MyTasksService` throw `MEMBERSHIP_CHECK_UNAVAILABLE` or `PROJECT_DATA_UNAVAILABLE`.
  - board `WorkspaceMembershipPermissionService` throws `PERMISSION_CHECK_UNAVAILABLE`.
  - gitci `GitHubWebhookService` returns `WEBHOOK_UNAVAILABLE` from inside the controller.
- **Before `DispatcherServlet`:**
  - `PersonalAccessTokenAuthenticationFilter` returns 503 `AUTHENTICATION_UNAVAILABLE` with `Retry-After`.
  - `JwtAuthenticationFilter` catches `Exception` around the revocation lookup, logs it and continues unauthenticated, so the request gets 401 under exhaustion.

### Tests and observability

- **Test config:** test `application.yml` files exist in `app`, `ai-impl` and `auth-impl`. The `app` one shadows the main file. `ai-impl` and `auth-impl` tests are `MockMvc` only (no Tomcat).
- **Monitoring:** Prometheus scrapes `/actuator/prometheus` (exposure `health,info,prometheus`). Grafana has no dashboards yet. There is no load-test tooling.

## Goals / Non-Goals

**Goals:**
- Tomcat request handling on virtual threads with no `io.devflow` pinning.
- The Hikari pool as the explicit, documented concurrency limit.
- Database exhaustion never reaches clients as 500 or 401.
- Scheduler and STOMP channel wiring made explicit and tested.
- A before/after measurement anyone can repeat with one command.

**Non-Goals:**
- MVC async / MCP SSE on virtual threads (no `applicationTaskExecutor`).
- Unifying the existing module 503 codes.
- Tuning Tomcat `max-connections` / `accept-count`.

## Decisions

### D1. The virtual-thread flag; nothing else switches implicitly
Set `spring.threads.virtual.enabled: ${SPRING_THREADS_VIRTUAL_ENABLED:true}` in the main `application.yml` and in `app/src/test/resources/application.yml`, which shadows it. Add the variable to `.env.example` and to the compose backend environment. In `:app`, the flag switches Tomcat's handler executor (`tomcat-handler-*`) and nothing else.
- *Alternative:* also declare an `applicationTaskExecutor` so MVC async and MCP SSE become virtual. Rejected: the bean would also become the STOMP channel executor through `WebSocketMessageConverterConfiguration`, and SSE gains little.
- *`spring.main.keep-alive`:* not needed. Tomcat's await thread is non-daemon.

### D2. Explicit `taskScheduler` on platform threads, pool size 1
Add `SchedulingConfiguration` in `app`, declaring a `ThreadPoolTaskScheduler` bean named `taskScheduler`:
- thread prefix `devflow-scheduling-`, pool size `devflow.scheduling.pool-size` (default 1)
- `waitForTasksToCompleteOnShutdown=true`, with await `devflow.scheduling.await-termination-seconds` (default 30; set to 0 in the `app` test yml)
- an error handler that logs and keeps the schedule

Add `@Qualifier("webSocketHeartbeatScheduler")` to `WebSocketConfig`'s constructor parameter. Otherwise two `ThreadPoolTaskScheduler` beans make the injection ambiguous.

- *Why platform threads and size 1:* the jobs are short JDBC polls, so virtual threads gain nothing. Size 1 reproduces today's effective behaviour. Raising it later needs a cross-job audit.
- *Self-overlap:* `ThreadPoolTaskScheduler` schedules the next fixed-delay or cron run only after the current one finishes *(review: verified in source)*.
- *Side effect, which we want:* with two `AsyncTaskExecutor` beans, Boot no longer routes the STOMP channels to the heartbeat thread, so `WebSocketConfig`'s 4–8 thread channel pools take effect. Frame order was already deliberately not guaranteed, and chat reassembles by `seq`. The board sync and notification STOMP tests have to stay green, and Xuan reviews board realtime.
- *Alternative:* leave the fallback alone. Rejected: it is invisible, it is interrupted at shutdown ("Interrupted during connection acquisition" in test logs), and it leaves STOMP on one thread.
- *Amended during implementation (review): the inbound channel keeps 4–8 threads; capping it at 1 was considered and rejected.*
  - Capping it at 1 would restore develop's accidental one-frame-at-a-time order. But inbound frames do database work: CONNECT runs the revocation lookup, and SUBSCRIBE to a board runs `findWorkspaceIdByBoardId` plus the membership check. On one thread, every frame on the instance would queue behind any one of them, for up to the 5 s connection timeout when the pool is busy.
  - The feared reorder (a late UNSUBSCRIBE removing a newer SUBSCRIBE) cannot happen. `@stomp/stompjs` gives every subscription a fresh id (`sub-N`), and Spring's broker registry and `BoardSubscriptionRegistry` both key on (session, subscription id).
  - Concurrent frames need a thread-safe registry, which develop's single thread had hidden. `BoardSubscriptionRegistry.register` was `synchronized` but `unregister` and `onDisconnect` were not. Removing a session's last subscription could therefore drop the session entry a racing `register` had just added `sub-1` to: the broker kept delivering, but the outbound interceptor found no registration and dropped every board frame. All mutations now share the lock, and `BoardSubscriptionRegistryConcurrencyTest` races the two.
  - Three harmless reorders remain:
    - `/app/chat/cancel` can overtake its `/app/chat`. The cancel is then a no-op, and the user can cancel again.
    - A SUBSCRIBE can be overtaken by the UNSUBSCRIBE of the same id. That subscription then lives until the session closes; the client ignores its frames.
    - A SUBSCRIBE can overtake the UNSUBSCRIBE that frees a slot. At the cap (10 per session, 25 per user) it is then rejected with `RATE_LIMITED`. A board page holds one board subscription per session, so the cap is far away.
  - If ordering ever matters, the scalable fix is per-session ordering (an executor keyed by session id), not one global thread. Spring's `setPreserveReceiveOrder` is that, but it breaks multi-session user destinations in 6.2 (see `WebSocketConfig`).
- *Container stop:* the compose backend sets `stop_grace_period: 65s`. Docker's default of 10 s would kill the JVM during Boot's graceful HTTP drain (up to 30 s per lifecycle phase) or during the scheduler's 30 s await, which run one after the other.
  - *Measured on the compose stack:* with two MCP `/sse` streams open, `docker compose stop backend` took 33 s. The HTTP drain waited the full 30 s for the streams and then gave up; the JVM exited on SIGTERM (143), not SIGKILL. Under the 10 s default it would have been killed mid-drain. Open SSE streams made every stop wait out the phase timeout, so `McpSseShutdown` (a `SmartLifecycle` one phase above Boot's graceful-shutdown phase) now completes them first through the transport's `closeGracefully()`; MCP clients reconnect after the restart.

### D3. Explicit Hikari pool
Set `spring.datasource.hikari.maximum-pool-size: ${DB_POOL_SIZE:20}` and `connection-timeout: ${DB_CONNECTION_TIMEOUT_MS:5000}`.
- 20 × 2 staging instances = 40 connections, well within PostgreSQL's default `max_connections` of 100.
- Document in `docs/ARCHITECTURE.md` §7 and `.env.example` that small managed tiers (`max_connections` ≤ 25–50) need `DB_POOL_SIZE` 5–10.
- Final values come from the measurement PR.

### D4. One app-level resolver for uncaught pool exhaustion
`DatabaseBusyExceptionResolver` lives in `app` and is registered at index 0 through `WebMvcConfigurer.extendHandlerExceptionResolvers`, ahead of `ExceptionHandlerExceptionResolver`.

When the cause chain contains `CannotGetJdbcConnectionException` or `SQLTransientConnectionException` (this covers `CannotCreateTransactionException`, `JpaSystemException` and `DataAccessResourceFailureException` wrappers), it:
1. Returns `null` if the response is already committed.
2. Writes status 503, `Content-Type: application/problem+json` and `Retry-After: 2`.
3. Serializes a `ProblemDetail` with `title`, `status`, `detail` (generic), `instance`, `code=DATABASE_BUSY`, `correlationId`, `timestamp` and `retryAfterSeconds`, using the injected `ObjectMapper`. The shape matches `frontend/src/api/problemDetail.ts`.
4. Increments `devflow.http.database_busy`, logs at WARN with the correlation id only, and returns `new ModelAndView()`.

Otherwise it returns `null`.

- *Module 503s stay:* exceptions the modules already wrap into their own 503 (they carry no cause) are not touched. That keeps their codes, which the frontend may already display. Webhook failures are handled inside the controller and never reach the resolver. The spec allows both.
- *Alternative:* add causes to `AiApiException` / `BoardApiException` so the resolver overrides them with `DATABASE_BUSY`. Rejected: it changes existing API codes and touches two modules for no client benefit.
- *Alternative:* one `@ExceptionHandler` per module advice. Rejected: duplication across two owners, and modules added later would be missed.

### D5. JWT filter: database failure is 503, not anonymous
In `JwtAuthenticationFilter`, call `sessionRevocationService.isRevoked(...)` inside its own `try`:
- A `RuntimeException` from it means the user's revocation state cannot be known. Fail closed: write 503 `AUTHENTICATION_UNAVAILABLE` with `Retry-After: 30`, using the same `ProblemDetail` writer shape as `PersonalAccessTokenAuthenticationFilter`, then return.
- Token parsing and signature errors keep the existing behaviour (unauthenticated → 401).
- Log with `LogMasking.describeFailure` only, with no token data.

### D6. `SessionRevocationService` loads outside the map lock
Replace `tokenVersions.get(userId, loader)` with the pattern already used in `EmailDomainValidator`: `getIfPresent(userId)`; on a miss, `userRepository.findTokenVersion(userId)` outside the lock; then cache the result. Concurrent cold misses for the same user may run duplicate lookups, which is harmless and bounded by request concurrency.
- *Amended during implementation (review finding):* a plain `put` lets a lookup that read the old version re-cache it after a password reset's `evict` on the same instance, which `Cache.get(loader)` prevented by holding the bin lock. So `evict` increments an eviction counter before it invalidates, and the miss path caches through `asMap().compute(...)` (no I/O inside) only when the counter has not changed since before the lookup. A test evicts during a load and asserts the next check sees the new version.

### D7. Pinning detection with `jdk.jfr.Recording`
Add a JUnit 5 extension in the `app` integration tests:
1. `beforeAll`: start a `jdk.jfr.Recording` with `jdk.VirtualThreadPinned` enabled and a 20 ms threshold.
2. `afterAll`: `stop()`, `dump(tempFile)`, read the events with `RecordingFile.readAllEvents`, then delete the file.
3. Fail on events whose stack has an `io.devflow` frame; report library-only events.

`RecordingStream` was rejected because closing it before the 1 s flush drops events *(review: probe)*. For the load test, start the backend with `-Djdk.tracePinnedThreads=short`.

### D8. Repeatable measurement (PR 2)

**`application-loadtest.yml`** (selected explicitly):
- `devflow.ai.provider: openai`, `devflow.ai.require-provider: true`
- `devflow.ai.openai.api-key: loadtest-stub-key`, a model id, and `devflow.ai.openai.base-url` pointing at WireMock
- `devflow.ai.rate-limit.capacity: 10000` (the limit is global; the profile is never used outside local load tests)

**WireMock** runs in `loadtest/docker-compose.loadtest.yml` with `--async-response-enabled=true --async-response-threads=400 --container-threads=400`. The stub returns a valid OpenAI chat-completions body that passes `TaskBreakdownValidator`, with a 2 s fixed delay, well below the 20 s read timeout and with no circuit-breaker slow-call rule.

**`loadtest/k6/virtual-threads.js`**:
- (a) Constant-arrival `GET /api/v1/workspaces/{WORKSPACE_ID}/boards`.
- (b) 300 VUs calling `POST /api/v1/ai/task-breakdown`, with parallel probes of `/actuator/health` and the board listing.
- Env vars: `BASE_URL`, `TOKEN_*`, `WORKSPACE_ID`. No secrets are committed.

**Dashboard:** `infra/grafana/provisioning/dashboards/devflow-jvm.json` (threads, Hikari, `http.server.requests` p95, 5xx rate, database-busy counter).

**Runs:** on the same machine and build, run with `SPRING_THREADS_VIRTUAL_ENABLED=false` and then `true`. Evidence goes to `openspec/changes/t-050-enable-virtual-threads/evidence/`. The flag is the only variable: the scheduler and STOMP changes from PR 1 are present in both runs.

### D9. Overload back-pressure, designed for more instances and services
Virtual threads remove the 200-thread ceiling, so the Hikari pool becomes the real limit on concurrent work. The design therefore treats overload as a contract between server and clients that keeps working as instances and, later, extracted services multiply. Three tiers, in order:

**Now (PR 1):**
1. *Fail fast, then shed load* (D3, D4). A request waits at most `DB_CONNECTION_TIMEOUT_MS` for a connection, then gets 503 `DATABASE_BUSY`. A bounded wait is better than an unbounded queue: the request ends, and the client knows the failure is temporary.
2. *`Retry-After` is a floor, never the whole answer.* Every automatic client retry waits `max(Retry-After, min(30 s, 2 s · 2^attempt))`, plus up to 50 % random jitter on top (`frontend/src/api/retryDelay.ts`).
   - Before this change, `BoardPage` replaced its exponential back-off with the server's value. Under `DATABASE_BUSY` every open board tab would then retry every 2 s, in step, against an already saturated pool: a self-inflicted thundering herd.
   - Only idempotent reads retry automatically. `AuthProvider.request` never retries a mutation, and a 5xx from `/auth/refresh` keeps the session.
   - STOMP reconnects already back off exponentially, up to 30 s, from a jittered 0.8–1.2 s start. Each client keeps its own phase, so a backend restart does not bring every socket back at once.
3. *Hold connections only for database work.* An outbound call made inside a transaction holds a pooled connection for the whole upstream wait, so a few slow upstream answers can starve every endpoint.
   - `spring.jpa.open-in-view` is already `false`.
   - The audit of every outbound call site (Siteverify, MX DNS, GitHub OAuth and API, the LLM calls, CI log fetch, SMTP) found one violation. Forgot-password called Turnstile Siteverify (2 s connect plus 3 s read timeout) inside its `@Transactional` method. It now verifies first and then opens the transaction through `TransactionOperations`, the pattern registration already uses.
   - The same audit found a smaller case: password reset, account deletion and GitHub unlink closed the user's STOMP sockets inside an after-commit callback, which runs before the connection is released, so a stalled client could hold it. `StompSessionCloser` now does the close on a small bounded platform pool (caller-runs when saturated). The revocation entry is still evicted synchronously, so frames on a socket that is still closing are refused.

**PR 2 (measurement):** tune `DB_POOL_SIZE` and `DB_CONNECTION_TIMEOUT_MS` from the load-test data. Alert when Hikari pending stays above zero, or when `devflow.http.database_busy` rises; that is the early signal that a tier-3 step is due.

**Later, when instances or services multiply (documented in `docs/ARCHITECTURE.md` §7, not built here):**
- *Connection budget.* Sum over every instance of every service: `instances × DB_POOL_SIZE + reserve ≤ max_connections`. The reserve covers Flyway, admin sessions and replication. Size each pool from Little's law: connections ≈ peak throughput × mean connection hold time.
- *PgBouncer in transaction mode* when that sum stops fitting, for example under autoscaling or after extracting services. Flyway must keep a direct connection, because it uses session advisory locks. Prepared statements need PgBouncer 1.21+ with `max_prepared_statements`, or `prepareThreshold=0`.
- *A database per extracted service* (ARCHITECTURE §8), so one service's saturation cannot spill into another's pool.
- *Read replicas or caching* for the read-heavy board listing.
- *Adaptive concurrency limits and circuit breakers* on service-to-service calls once those calls cross the network.

*Alternatives considered:*
- A global in-flight request limiter in front of all endpoints. Rejected: it reinstates the thread cap that virtual threads remove, and slow AI calls would hold permits that board reads need. Per-resource bulkheads (the Hikari pool, the chat stream limit, the bounded executors) protect each resource instead.
- Server-side jitter in `Retry-After`. Rejected: a header with a random value is harder to test and to reason about. Jitter belongs in the client, which knows its own attempt count.
- Adding PgBouncer to compose now. Rejected for PR 1: at 2 instances × 20 connections against `max_connections` 100 it solves no current problem, and it changes Flyway and prepared-statement behaviour.

### D10. Actuator on an internal management port
`management.server.port: ${MANAGEMENT_PORT:8081}`. The public API port serves no `/actuator` path, nginx answers `/actuator` with 404, and Prometheus and the container healthchecks (Dockerfile and compose) use 8081 inside the private network.
- *Why:* the live outage test showed two exposures on the public side. nginx proxied all of `/actuator/`, so `/actuator/prometheus` was readable without login. And with `show-details: always`, health named the failing component and exception class (`CannotGetJdbcConnectionException`) during the database outage. A separate port fixes both and keeps full health details for operators.
- *Tests:* the `app` test yml keeps actuator on the server port, so the existing actuator assertions are unchanged. `ManagementPortIntegrationTest` starts with `management.server.port=0` and asserts that the server port serves no actuator path while the management port serves health and metrics only.
- *Alternative:* `show-details: when-authorized` plus an nginx allow-list. Rejected: the backend's own public port would still serve metrics wherever it is deployed, and every new actuator path would need another rule.

### Events, schema, security, resilience

- **Events:** no new or changed `DevFlowEvent`. The outbox and after-commit patterns are unchanged.
- **Schema:** no migration.
- **Security:**
  - D5 closes a fail-open path, so a database outage no longer silently de-authenticates users.
  - The 503 bodies carry no internal detail.
  - The identity-isolation tests (spec) cover thread reuse; MCP identity is covered by the existing `mcp-server` tests running with Tomcat on virtual threads.
  - Actuator exposure is unchanged and asserted.
  - The `loadtest` profile uses a fake key against a local stub and is never activated by default.
- **Observability:** Micrometer binds Hikari and JVM thread metrics automatically. D4 adds the `devflow.http.database_busy` counter. The dashboard is described in D8.
- **Resilience:**
  - Upstream timeouts, retries and circuit breakers are unchanged.
  - The 503 with `Retry-After` is a defined back-off signal. Hikari's 5 s timeout makes overload fail fast.
  - The scheduler shuts down gracefully.

## Risks / Trade-offs

- **[Risk] Another library or DevFlow code path pins under load.** → The D7 gate in CI and the load-test trace catch it. Rollback is `SPRING_THREADS_VIRTUAL_ENABLED=false`.
- **[Risk] Moving STOMP from 1 to 4–8 threads exposes ordering assumptions in board sync or notifications.** → Run the existing STOMP integration tests (`ChatStompIntegrationTest`, board sync and notification tests) in PR 1, and get Xuan's review. Subscription ids make the SUBSCRIBE/UNSUBSCRIBE case safe (D2 amendment). If another ordering assumption breaks, add per-session ordering rather than one global inbound thread, which would queue every frame behind database-backed authorization.
- **[Risk] Overload moves from "slow" to "503 after 5 s".** → This is intended. The frontend already parses `ProblemDetail`, client retries back off with jitter (D9), and the values are tuned from the measurements.
- **[Risk] D5 makes a database outage visible as 503 on every JWT request with a cold cache.** → This is correct behaviour (fail closed without logging users out). The 30 s cache TTL keeps warm users working through short blips.
- **[Risk] Graceful scheduler shutdown slows test context teardown.** → The await is 0 in the test yml. Compare suite time to the 7.5-minute baseline.
- **[Trade-off] The measured gain may be small at DevFlow's traffic.** → The evidence reports it honestly. The explicit limits, the 503/401 fixes and the STOMP pool fix are worth having on their own.

## Migration Plan

1. PR 1 (core) merges with the flag on. The Docker image already runs Java 21.
2. **Rollback:** set `SPRING_THREADS_VIRTUAL_ENABLED=false` and restart. The scheduler, STOMP, 503 and JWT changes stay correct with the flag off.
3. PR 2 (measurement) adds tooling and evidence only. It does not change production behaviour.
4. Watch the dashboard (threads, Hikari pending, 5xx, database-busy) on staging for the first days.
