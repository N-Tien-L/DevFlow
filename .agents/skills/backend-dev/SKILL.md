---
name: backend-dev
description: DevFlow backend rules and commands (Java 21, Spring Boot 3.4 modular monolith, Gradle multi-project, PostgreSQL 17, Flyway). Use before adding or changing anything under backend/ - REST endpoints, JPA entities, Flyway migrations, cross-module DevFlowEvents, listeners, tests - or when running Gradle tasks. Covers module boundaries, the event patterns this codebase actually uses, migration numbering and the fast test commands. Generic Spring knowledge is assumed; this skill holds only what is specific to DevFlow.
---

# DevFlow backend

Read `docs/ARCHITECTURE.md` Sections 4 (event catalog), 6 (table ownership) and 10 (boundaries) before changing a contract. Generic Spring Boot practice is not repeated here.

DevFlow has two runtimes that share the `*-impl` modules: the monolith `app` and the T-085 split services. Before changing `service-*`, `gateway`, `split/` or opening a route in the split, read [references/split-runtime.md](references/split-runtime.md). The rest of this file applies to both unless it names `app`.

## Commands (run in `backend/`)

| Goal | Command |
|---|---|
| Boundary check only (seconds) | `./gradlew :verifyModuleBoundaries` |
| One module's tests | `./gradlew :board-impl:test` |
| One test class / method | `./gradlew :app:test --tests 'io.devflow.auth.api.PersonalAccessTokenApiIntegrationTest'` (append `.methodName` for one method) |
| Full gate before a PR | `./gradlew check` (compile, all tests, boundaries; Testcontainers needs Docker running) |
| Run locally | `./gradlew :app:bootRun` (needs `docker compose up -d db`) |
| Full gate in a container (host JDK does not matter) | `docker compose -f docker-compose.test.yml run --rm backend-check` from the repo root |

Windows: if Gradle says `JAVA_HOME` is invalid, set `$env:JAVA_HOME = "<path to your JDK 21>"`.
Failed test reports: `backend/<module>/build/reports/tests/test/index.html`.

## Module layout

| Project | Package | May depend on |
|---|---|---|
| `:common` | `io.devflow.common.{event,entity,security,config}` | nothing |
| `:<m>-api` | `io.devflow.<m>.api` (DTO records, public contracts) | `:common` |
| `:<m>-impl` | `io.devflow.<m>.internal.*` (entities, repositories, services, controllers, listeners) | `:common`, own `-api`, other modules' `-api` |
| `:app` | `io.devflow.config`, `application.yml`, **all Flyway migrations**, cross-module integration tests | everything |

Modules: `auth`, `board`, `gitci`, `ai`, `notification`. `:verifyModuleBoundaries` only inspects Gradle dependencies; importing another module's `internal` package fails compilation because the dependency is not there. Never "fix" that by adding an `-impl` dependency.

## Cross-module communication: the patterns in use

All events implement the `DevFlowEvent` **interface** (`eventType()`, `occurredAt()`) in `io.devflow.common.event`. They are `final` classes with validated constructor fields; there is no `super(source, ...)`. Register the wire name in `EventTypes` (`domain.event_past_tense`) and add the event to ARCHITECTURE.md Section 4.

1. **Fire-and-forget after commit** - the default. Listeners use `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` (add `fallbackExecution = true` when the publisher may run outside a transaction). Side effects such as mail run on a dedicated executor (see `auth.internal.support.AuthMailExecutor`).
2. **Durable outbox** - Git and CI events must survive a crash between commit and delivery: `gitci.internal.GitDomainEventOutbox` and `CiFailureEventOutbox` write rows in the same transaction and a worker publishes them. Reuse this for any event whose loss would corrupt another module's state.
3. **Synchronous request/decision** - when the caller needs an answer before writing (e.g. `WorkspaceMembershipCheckRequestedEvent`, `TaskReferencesResolveRequestedEvent`): the owning module's plain `@EventListener` records exactly one decision on the event, and the caller **fails closed** on PENDING or multiple decisions. Never make these listeners async.
4. **Cleanup joining the deletion** - `task.references_removed` (Board) and `workspace.deleted` (Auth) are published inside the deleting transaction. Consumers that delete their own rows for the removed ids (gitci, ai) use a plain `@EventListener` with `@Transactional(propagation = MANDATORY)` and plain SQL, so the rows go or stay with the deletion.
5. **Read-only query through `-api`**: inject `AuthApi`, `BoardApi`, `GitCiApi`, `NotificationApi` or `AiServiceApi` from the provider's `-api` project, never its implementation class.

## Data and migrations

- Monolith migrations live in `backend/app/src/main/resources/db/migration/V<n>__<snake_case>.sql`. Each split service has its own history in `backend/service-<owner>/src/main/resources/db/migration/`. A schema change that both runtimes need goes in both places, each with its own number.
- **Never edit a migration that is on `origin/develop`**: Flyway checksums break every database. A PreToolUse hook blocks it.
- Number new migrations `max(origin/develop) + 1` after `git fetch`, counting all six locations (`scripts/split/history.py` rejects duplicates). With parallel branches the merge owner renumbers on collision, so keep the number out of code and docs.
- Each table belongs to one module (ARCHITECTURE.md Section 6). Reference foreign-module rows by plain `UUID` columns, never `@ManyToOne` across modules.
- Constraints (`NOT NULL`, unique, FK within the module) mirror business rules. A new `NOT NULL` column needs a default in SQL **and** in the entity: app tests run on H2 with `ddl-auto: create-drop`, so a missing entity default breaks raw-SQL tests (PR #25 incident).

## Tests: two databases

- `app/src/test/resources/application.yml` uses **H2 `MODE=PostgreSQL`, Flyway disabled**. API integration tests (`io.devflow.<m>.api.*IntegrationTest`) run here with MockMvc.
- Schema and migration tests (`io.devflow.<m>.schema.*`) use **Testcontainers PostgreSQL 17** with Flyway on. Anything Postgres-specific (partial indexes, `jsonb`, constraint behaviour) must be covered there.
- Tests never call real providers: the test config forces the deterministic fallback `ChatModel` and dummy keys.

## Web layer conventions

- Routes are under `/api/v1/<module>`.
- Errors are RFC 7807 `ProblemDetail` from a **per-module** `@RestControllerAdvice` (e.g. `BoardApiControllerAdvice`, `NotificationExceptionHandler`, auth's `GlobalExceptionHandler`). Add handlers to your module's advice; never leak exception messages or stack traces. The frontend reads `code` and field errors from the body (`frontend/src/api/problemDetail.ts`), so keep codes stable.
- Every mutation checks workspace membership or ownership (IDOR) and goes through the module's rate limiter (`BoardRateLimiter`, `NotificationRateLimiter`, `AiRateLimiter`).
- Metrics use Micrometer (`AiMetrics`, `BoardApiMetricsInterceptor`); each module exposes a health controller.
- External calls (GitHub, LLM, mail) need explicit timeouts, retries and a circuit breaker (Resilience4j); see `ai.internal.llm.AiResilience` and `gitci.internal.GitHubActionsReadClient`.

## Threads and concurrency (T-050)

- **Tomcat runs on virtual threads** (`spring.threads.virtual.enabled`, env `SPRING_THREADS_VIRTUAL_ENABLED`, default true). Rollback: set it to `false` and restart; nothing else depends on it.
- **The flag changes nothing else.** There is no `applicationTaskExecutor`: `@EnableWebSocketMessageBroker` registers `Executor` beans, so Boot's executor backs off and MVC async / MCP SSE keep their defaults. Do not declare one: it would also become the STOMP channel executor.
- **Bounded pools stay on platform threads on purpose** (their limits are back-pressure): `ChatStreamService`, `AiCiExecutor`, `AuthMailExecutor`, `ai-risk-scan`, `ci-log-fetch`, the GitHub DNS/deadline pools and the STOMP heartbeat scheduler. Give new slow work its own bounded pool, not an unbounded virtual executor.
- **No blocking I/O while holding a monitor** (`synchronized`, or a lock-holding callback such as Caffeine's `Cache.get(key, loader)` / `ConcurrentHashMap.compute`): on Java 21 it pins the carrier. Load outside the lock, then cache the result. If the cache is also invalidated (evict), a plain `put` can re-cache a stale load over the eviction: guard the write as `SessionRevocationService` does (an eviction counter checked inside `asMap().compute`, no I/O in the lambda). `VirtualThreadPinningExtension` fails any `app` test class whose run pins a carrier for 20 ms or more in `io.devflow` code; shorter pins (a fast local query) slip through, so cover a new lock-plus-I/O path with a unit test that blocks inside the load, like `SessionRevocationServiceTest`.
- **Scheduled jobs** fire from the `taskScheduler` bean (`devflow-scheduling-N`, platform threads, `devflow.scheduling.pool-size` default 1, so jobs run one at a time). Inject the STOMP heartbeat scheduler by `@Qualifier("webSocketHeartbeatScheduler")`; there are two `ThreadPoolTaskScheduler` beans.
- **Database pool** (`DB_POOL_SIZE` 20, `DB_CONNECTION_TIMEOUT_MS` 5000) is the concurrency limit. Pool exhaustion that reaches MVC becomes 503 `DATABASE_BUSY` with `Retry-After` (`DatabaseBusyExceptionResolver`, ahead of the module advices); keep a module's own 503 code by throwing it without the cause.
- **No outbound call inside a transaction.** A Turnstile, DNS, OAuth, GitHub or LLM call made inside `@Transactional` holds a pooled connection for the whole upstream wait, so a few slow answers starve every endpoint. Call out first, then open the transaction with `TransactionOperations` (see `RegistrationService.register`, `PasswordResetService.forgotPassword`). `spring.jpa.open-in-view` stays `false`.

## Done means

AGENTS.md Section 4 checklist passes, and `./gradlew check` is green locally.
