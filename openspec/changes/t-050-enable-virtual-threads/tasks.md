# Tasks

Ticket: [T-050](https://trello.com/c/VCS1zg1U). Branch: `feature/T-050-enable-virtual-threads`. Move the card to In Progress when 1.1 starts and to In Review when each PR opens (comment the PR URL).

The work ships as **PR 1 (core, groups 1–5)** and **PR 2 (measurement, groups 6–7)**. PR 2 compares the flag off and on, on top of PR 1.

## 1. Explicit job scheduler and STOMP channel wiring (D2)

- [x] 1.1 Write an `app` integration test asserting:
  - A `@Scheduled` job runs on a non-virtual thread named `devflow-scheduling-*`.
  - The STOMP heartbeat runs on `devflow-stomp-heartbeat-*`.
  - `clientInboundChannel` and `clientOutboundChannel` frames are handled on their configured pools (`clientInboundChannel-*` / `clientOutboundChannel-*`), not on the heartbeat thread.
  - A test fixed-delay job that sleeps longer than its interval never has two runs in flight.
  - A job that throws still runs at its next trigger.

  Verify it fails on `origin/develop` (jobs on `pool-N-thread-1`, STOMP on `devflow-stomp-heartbeat-1`).
- [x] 1.2 Add `SchedulingConfiguration` in `app`: a `taskScheduler` bean on platform threads with prefix `devflow-scheduling-`, `devflow.scheduling.pool-size` (default 1), graceful shutdown with `devflow.scheduling.await-termination-seconds` (default 30), and a logging error handler. Add `@Qualifier("webSocketHeartbeatScheduler")` to `WebSocketConfig`. Set the await to 0 in `app/src/test/resources/application.yml`. Verify:
  - 1.1 passes.
  - The STOMP integration tests (`ChatStompIntegrationTest`, the board sync and notification STOMP tests) pass.
  - The full suite's wall time stays close to the 7.5-minute baseline.
- [x] 1.3 Document `devflow.scheduling.*` in `application.yml` comments and `.env.example`, including why the pool stays at 1. Update the `WebSocketConfig` class comment to state that the channel pools now take effect. Verify the property names match the bindings.
- [x] 1.4 Decide the inbound channel pool size (D2 amendment): keep 4–8 threads, since inbound authorization does database work and one thread would queue every frame behind it. Add a `board-impl` test showing a late UNSUBSCRIBE of `sub-0` keeps a newer `sub-1`. Make every `BoardSubscriptionRegistry` mutation `synchronized`, with a concurrency test that races the last UNSUBSCRIBE against the next SUBSCRIBE. Set `stop_grace_period: 65s` on the compose backend so Docker does not kill the HTTP drain or the scheduler's 30 s await. Verify the test passes and `docker compose config` accepts the file.

## 2. Authentication under database outage (D5, D6, auth)

- [x] 2.1 Write `auth-impl` tests for `SessionRevocationService`:
  - A miss loads through the repository and caches the result.
  - A hit does not touch the repository.
  - A repository failure propagates and caches nothing.
  - `evict` still forces a reload.

  Verify the behavioural assertions pass on the current code. Then add a test, run on a virtual thread, asserting that the loader is not invoked inside the cache's compute: the repository stub checks `Thread.holdsLock` and records a JFR event, or a test-only pinning probe is used. Verify that test fails on the current code.
- [x] 2.2 Replace `tokenVersions.get(userId, loader)` with `getIfPresent`, then a repository lookup outside the lock, then cache via `asMap().compute(...)` (no I/O in the lambda) guarded by an eviction counter incremented in `evict`. Verify 2.1 passes, including an eviction-during-load test.
- [x] 2.3 Write `auth-impl` `MockMvc` tests for `JwtAuthenticationFilter`:
  - A valid JWT whose revocation lookup throws `CannotGetJdbcConnectionException` gets 503 `AUTHENTICATION_UNAVAILABLE`, `Retry-After: 30`, `application/problem+json`, no internal detail, and the controller is not invoked.
  - A malformed, expired or badly signed JWT still gets 401 on a protected endpoint.
  - A revoked token version still gets 401.

  Verify the first case fails on the current code (401).
- [x] 2.4 Wrap the `isRevoked` call in its own `try` and write the 503 with the same `ProblemDetail` shape as `PersonalAccessTokenAuthenticationFilter`, logging through `LogMasking.describeFailure`. Verify 2.3 passes and the existing auth filter tests are unchanged.

## 3. Database pool limit and 503 (D3, D4)

- [x] 3.1 Write an `app` integration test against Testcontainers PostgreSQL, with pool size 1 and a 500 ms connection timeout, that holds the only connection and asserts:
  - A board endpoint and a notification endpoint return 503 `DATABASE_BUSY` with `Retry-After`, `application/problem+json`, `correlationId` and `retryAfterSeconds`, and no SQL, pool name or exception class.
  - An AI task-breakdown request returns 503 `MEMBERSHIP_CHECK_UNAVAILABLE` (an existing code, kept).
  - A GitHub webhook delivery returns 503 `WEBHOOK_UNAVAILABLE` (kept).
  - A JWT request with a cold revocation cache returns 503 `AUTHENTICATION_UNAVAILABLE`.
  - A PAT request returns 503 `AUTHENTICATION_UNAVAILABLE`.
  - None of these returns 500 or 401.
  - Releasing the connection within the timeout lets the request succeed.

  Verify the board and notification cases fail today (500).
- [x] 3.2 Add `DatabaseBusyExceptionResolver` in `app`, registered at index 0 via `extendHandlerExceptionResolvers`. Implement the D4 mechanics: check `isCommitted`, write the `ProblemDetail` with the injected `ObjectMapper`, increment `devflow.http.database_busy`, log at WARN with the correlation id only, and return `new ModelAndView()`. Verify 3.1 passes and the existing module-advice tests are unchanged.
- [x] 3.3 Set `spring.datasource.hikari.maximum-pool-size: ${DB_POOL_SIZE:20}` and `connection-timeout: ${DB_CONNECTION_TIMEOUT_MS:5000}`. Add both to `.env.example` and the compose backend environment, and add the small-managed-tier guidance (`DB_POOL_SIZE` 5–10) to `docs/ARCHITECTURE.md` §7. Verify an `app` test reads the effective values from the `HikariDataSource` bean.
- [x] 3.4 Extend the 3.1 test: `POST /api/v1/auth/refresh` with a valid refresh token while the pool is held returns 503 `DATABASE_BUSY`, never 401 or 500. `AuthProvider.refreshSession` keeps the session on a 5xx. Verify the test passes.

## 3b. Overload back-pressure (D9)

- [x] 3b.1 Audit every outbound call site (Siteverify, MX DNS, GitHub OAuth/API, the LLM calls, CI log fetch, SMTP) for a pooled connection held across the call. Confirm `spring.jpa.open-in-view: false`. Record the result in design D9.
- [x] 3b.2 Write an `auth-impl` test asserting no transaction is active while forgot-password calls Turnstile. Verify it fails on the current code. Then verify first and open the transaction through `TransactionOperations`, as registration does. Verify the test and the existing password-reset tests pass.
- [x] 3b.3 Add `frontend/src/api/retryDelay.ts`: `max(Retry-After, min(30 s, 2 s · 2^attempt))` plus up to 50 % jitter, with vitest coverage of the floor, the growth, the cap and the jitter. Use it for the `BoardPage` sync retry. Verify lint, tests and build pass.
- [x] 3b.4 Add the connection-budget guidance to `docs/ARCHITECTURE.md` §7: instances × pool + reserve ≤ `max_connections`, Little's law sizing, PgBouncer in transaction mode with its Flyway and prepared-statement caveats, a database per extracted service. Verify it matches design D9.

## 4. Turn on virtual threads (D1, D7)

- [x] 4.1 Add the JFR pinning extension to the `app` integration tests. It uses `jdk.jfr.Recording` (start in `beforeAll`; `stop`, `dump`, `RecordingFile.readAllEvents` and delete in `afterAll`), with `jdk.VirtualThreadPinned` and a 20 ms threshold. It fails on `io.devflow` frames and reports library-only events. Verify it catches a deliberately pinning fixture (`synchronized` plus sleep on a virtual thread), then remove the fixture.
- [x] 4.2 Write `app` `RANDOM_PORT` tests:
  - A request handler runs on a virtual thread.
  - Users A and B interleave many concurrent `/api/v1/auth/me` calls, and each response describes its own caller.
  - An authenticated AI request (which sets MDC `userId`) followed by an unauthenticated protected request gets 401, and the second request's MDC has its own correlation id and no `userId`.
  - `/actuator/threaddump` and `/actuator/env` return 404, and `/actuator/prometheus` includes the JVM thread gauges, Hikari gauges, `http.server.requests` and `devflow.http.database_busy`.

  Verify the virtual-thread assertion fails before 4.3.
- [x] 4.3 Set `spring.threads.virtual.enabled: ${SPRING_THREADS_VIRTUAL_ENABLED:true}` in the main and the `app` test `application.yml`, and add the variable to `.env.example` and the compose backend environment. Verify:
  - 4.1 and 4.2 pass.
  - The existing `mcp-server` identity tests pass.
  - The full suite shows no `io.devflow` pinning.
- [x] 4.4 Document the flag, the rollback (`SPRING_THREADS_VIRTUAL_ENABLED=false`), the bounded pools that stay on platform threads, and why `applicationTaskExecutor` is absent. Put this in `.agents/skills/backend-dev/SKILL.md` and `docs/ARCHITECTURE.md` §7. Verify the rollback by starting the app with the flag off and checking that the request handler thread is not virtual.

## 5. PR 1 verification

- [x] 5.1 Run `./gradlew check :verifyModuleBoundaries` in `backend/` and confirm all tests pass and the boundaries are green.
- [x] 5.2 Run `npm run lint`, `npm test` and `npm run build` in `frontend/` and confirm they pass. This covers the 3b.3 retry change and checks that `ProblemDetail` parsing still handles the new 503 bodies.
- [x] 5.3 Run `docker compose build backend` and `docker compose up`, then smoke-test: login, board load with realtime sync across two browser sessions, AI chat, a scheduled-job log line on `devflow-scheduling-1`, and the STOMP heartbeat.
- [ ] 5.4 Run `openspec validate t-050-enable-virtual-threads --strict`, then open PR 1 against `develop` (`gh pr create --base develop`), with Xuan Le reviewing the scheduler/STOMP/board part. Verify CI is green.

## 5b. Follow-ups folded into PR 1 (D2, D9, D10)

- [x] 5b.1 Move actuator to `management.server.port: ${MANAGEMENT_PORT:8081}`. Point the Prometheus target and the Dockerfile and compose healthchecks at 8081, and make nginx answer `/actuator` with 404. Add `ManagementPortIntegrationTest`. Verify the test passes, and on the compose stack verify that `:3000/actuator/prometheus` and `:8080/actuator/health` return no data while Prometheus shows the target up.
- [x] 5b.2 Add `McpSseShutdown`, which closes MCP SSE streams one lifecycle phase before Boot's graceful shutdown, with a unit test. Verify on the compose stack that `docker compose stop backend` with an open `/sse` stream takes seconds, not 30 s.
- [x] 5b.3 Add `StompSessionCloser` and use it from password reset, account deletion and GitHub unlink, so sockets close after the connection is released. Make the API tests wait for the close. Verify the auth API tests pass.
- [x] 5b.4 Add tests for the spec scenarios that had none: a 503 mutation is not resent (`AuthProvider.test.tsx`), and a running job finishes before the scheduler shuts down (`SchedulingShutdownTest`).
- [x] 5b.5 Add `docker-compose.test.yml` with `backend-check` (JDK 21, Testcontainers through the Docker socket) and `frontend-check` (Node 22), and document both commands in the backend-dev and frontend-dev skills. Verify both run green.

## 6. Measurement tooling (D8, PR 2)

- [ ] 6.1 Add `infra/grafana/provisioning/dashboards/devflow-jvm.json` plus its provider file, with panels for live threads, Hikari active/idle/pending, `http.server.requests` p95, 5xx rate and `devflow.http.database_busy`. Add Prometheus alert rules for Hikari pending above zero for 1 minute and for a rising `devflow.http.database_busy` rate (D9). Verify `docker compose up` shows the dashboard with live data and Prometheus loads the rules.
- [ ] 6.2 Add `application-loadtest.yml` (`devflow.ai.provider: openai`, `require-provider: true`, the stub key, a model id, the WireMock base URL, `devflow.ai.rate-limit.capacity: 10000`). Add `loadtest/docker-compose.loadtest.yml` with WireMock (`--async-response-enabled=true --async-response-threads=400 --container-threads=400`) and a chat-completions stub with a 2 s delay whose content passes `TaskBreakdownValidator`. Verify:
  - An H2 test confirms the profile is not active by default and the default rate limit is unchanged.
  - One manual `task-breakdown` call under the profile takes about 2 s and returns provider `openai`.
- [ ] 6.3 Write `loadtest/k6/virtual-threads.js`:
  - (a) Constant-arrival `GET /api/v1/workspaces/{WORKSPACE_ID}/boards`.
  - (b) 300 VUs calling `POST /api/v1/ai/task-breakdown`, with parallel probes of `/actuator/health` and the board listing.
  - Env vars: `BASE_URL`, tokens, `WORKSPACE_ID`.

  Add `loadtest/README.md` with the one-line `docker run grafana/k6` command and the seed steps for users and workspace. Verify the script runs to completion locally.

## 7. Measure and record (PR 2)

- [ ] 7.1 Run the k6 script with `SPRING_THREADS_VIRTUAL_ENABLED=false`, then `true`, on the same machine and build, with `-Djdk.tracePinnedThreads=short` on the second run. Save the summaries and dashboard screenshots to `evidence/flag-off/` and `evidence/flag-on/`. Verify each summary lists p95, error rate, peak live threads, peak Hikari pending and health-probe latency, and that the pinning trace has no `io.devflow` frames.
- [ ] 7.2 Write `evidence/RESULTS.md` comparing the two runs, with an honest conclusion. Adjust the `DB_POOL_SIZE` / `DB_CONNECTION_TIMEOUT_MS` defaults only if the data supports it. Verify the defaults in `application.yml` match the conclusion.
- [ ] 7.3 Run `openspec validate t-050-enable-virtual-threads --strict` and `./gradlew check`, then open PR 2 against `develop`. Verify CI is green.

## Workflow follow-up

- Archive the change only after both PRs are merged into `develop`.
- Follow-ups not in this change: raising `devflow.scheduling.pool-size` above 1 after a cross-job audit; MVC async / MCP SSE on virtual threads; adding `Retry-After` to existing module 503 codes; Spring Boot 3.5 / Gradle 9 / Java 25; the D9 scale-out steps (PgBouncer, a pool or database per extracted service, read replicas); per-session STOMP inbound ordering, if an ordering need appears; the auth hardening found by the e2e run (registration revealing existing emails, refresh-token rotation, ProblemDetail errors without `code`), which ships as its own change and PR.
