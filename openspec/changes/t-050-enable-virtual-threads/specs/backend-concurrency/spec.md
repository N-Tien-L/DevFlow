# Spec Delta

## Purpose

Defines how the DevFlow backend runs concurrent work: which work may wait on slow upstream calls without starving other requests, which limits stay deliberately bounded, how scheduled jobs and realtime frames execute, and how saturation is reported to clients and operators.

## ADDED Requirements

### Requirement: Slow upstream calls do not starve unrelated requests
The backend SHALL keep serving unrelated HTTP requests while many in-flight requests wait on slow upstream services such as the AI provider. A fixed request-thread pool SHALL NOT cap how many requests can wait on upstream calls. Each upstream call SHALL still end at its configured timeout.

#### Scenario: Burst of slow upstream calls
- **WHEN** 300 concurrent authenticated requests each wait on an AI provider that takes 2 seconds to respond
- **THEN** `/actuator/health` and an authenticated board listing for a workspace still complete within their normal latency, without waiting for the provider calls

#### Scenario: Upstream exceeds its timeout
- **WHEN** an upstream call does not answer within its configured read timeout
- **THEN** the request ends with the endpoint's existing upstream-unavailable `ProblemDetail` (for example 503 `AI_PROVIDER_UNAVAILABLE`), and its resources are released

### Requirement: Database pool exhaustion at an endpoint yields 503, never 500
When an endpoint cannot get a database connection within the configured connection timeout, the backend SHALL answer with HTTP 503 and an RFC 7807 `ProblemDetail` (`application/problem+json`) that carries a correlation id and no SQL, pool name, stack trace or exception class. If the module already reports the failed dependency with its own 503 code, that code SHALL be kept. Otherwise the code SHALL be `DATABASE_BUSY` with a `Retry-After` header.

#### Scenario: Unhandled exhaustion in an endpoint
- **WHEN** every database connection is held and a board or notification endpoint needs one for longer than the connection timeout
- **THEN** the response is 503 with `code` `DATABASE_BUSY`, a `Retry-After` header, `retryAfterSeconds` and `correlationId` in the body, and no internal detail

#### Scenario: Module already reports the outage
- **WHEN** the pool is exhausted during an AI endpoint's workspace membership check, or during a GitHub webhook delivery
- **THEN** the response keeps its existing 503 code (`MEMBERSHIP_CHECK_UNAVAILABLE` or `WEBHOOK_UNAVAILABLE`) and is never 500

#### Scenario: Connection frees up in time
- **WHEN** every connection is busy but one is released before the connection timeout
- **THEN** the waiting request completes normally with its usual status

### Requirement: Authentication never turns a database outage into 401
When verifying a valid access token or personal access token requires the database and the database is unavailable, the backend SHALL answer 503 `AUTHENTICATION_UNAVAILABLE` with `Retry-After`. It SHALL NOT treat the request as unauthenticated, so clients do not discard valid sessions. Tokens that are malformed, expired, revoked or badly signed SHALL still get 401.

#### Scenario: JWT whose revocation status is not cached
- **WHEN** a request presents a valid JWT for a user whose token version is not cached, and no database connection is available within the timeout
- **THEN** the response is 503 `AUTHENTICATION_UNAVAILABLE` with `Retry-After`, no endpoint logic runs, and the SPA keeps its session

#### Scenario: Personal access token during exhaustion
- **WHEN** an MCP or API client presents a PAT while the pool is exhausted
- **THEN** the response is 503 `AUTHENTICATION_UNAVAILABLE` with `Retry-After`

#### Scenario: Invalid token is still rejected
- **WHEN** a request presents an expired or badly signed JWT while the database is healthy or exhausted
- **THEN** the response to a protected endpoint is 401

### Requirement: Deliberately bounded work stays bounded
Work that DevFlow bounds on purpose SHALL keep its limits however requests are served. This covers concurrent AI chat streams, CI-failure summarisation, CI log fetching, deadline-risk scans, transactional email and outbound GitHub DNS lookups. When a bound is reached, the backend SHALL refuse or drop the work exactly as it does today, never queueing it without limit.

#### Scenario: Chat streams at capacity
- **WHEN** the number of active AI chat streams equals the configured maximum and another user sends a chat message
- **THEN** that user receives the `AI_CHAT_BUSY` error frame, and no additional stream starts

#### Scenario: Mail pool saturated
- **WHEN** the transactional mail pool and its queue are full and another email is submitted
- **THEN** the submission is rejected immediately instead of waiting for a free worker, and the request that triggered it still completes with its existing response

### Requirement: Scheduled job triggers fire serially on a dedicated scheduler
Scheduled background jobs SHALL be triggered by one dedicated scheduler that is separate from request handling and realtime messaging. By default it runs one trigger at a time. No job SHALL run concurrently with itself on the same instance. A job that hands its work to its own bounded worker pool keeps that pool's limits.

#### Scenario: Two jobs due at the same moment
- **WHEN** the outbox poll and a retention purge are due at the same time
- **THEN** their triggers run one after the other, and neither runs on a request-handling thread

#### Scenario: A job fails
- **WHEN** a scheduled run throws an exception
- **THEN** the failure is logged, the job runs again at its next scheduled time, and other jobs keep their schedules

#### Scenario: A run outlasts its interval
- **WHEN** a fixed-delay job is still running when its next interval would begin
- **THEN** the next run starts only after the current run finishes

### Requirement: Realtime frames are processed apart from heartbeats
STOMP frames received from and sent to clients SHALL be processed on their own bounded pools, separate from the heartbeat scheduler and from scheduled jobs. A burst of frames SHALL NOT delay heartbeats. Frame order per session is not guaranteed; clients reassemble ordered streams by sequence number, as they do today.

#### Scenario: Burst of inbound frames
- **WHEN** a client sends a burst of frames while other sessions are idle
- **THEN** heartbeats to the idle sessions continue on schedule, and no session is closed for missing heartbeats

#### Scenario: Slow subscriber
- **WHEN** a subscriber cannot accept frames within the configured send time limit
- **THEN** that session is closed as it is today, and other sessions keep receiving frames

### Requirement: Request identity never leaks between requests
Each request SHALL see only its own authenticated identity and correlation id, however requests are scheduled onto threads. A request without valid credentials SHALL be rejected even if the thread that runs it previously served an authenticated request.

#### Scenario: Unauthenticated request after an authenticated one
- **WHEN** an authenticated AI request (which records the user id in its log context) completes and an unauthenticated request to a protected endpoint is handled next
- **THEN** the unauthenticated request receives 401, and its log context has its own correlation id and no user id

#### Scenario: Concurrent requests from different users
- **WHEN** users A and B call `/api/v1/auth/me` concurrently many times
- **THEN** every response to A describes A and every response to B describes B

### Requirement: Concurrency health is observable
The backend SHALL expose, through `/actuator/prometheus`, the live thread count, the database pool's active, idle and pending connections, the HTTP request latency, and a count of database-busy rejections. Actuator endpoints other than health, info and prometheus SHALL stay unexposed.

#### Scenario: Operator inspects saturation
- **WHEN** Prometheus scrapes `/actuator/prometheus` during load
- **THEN** the scrape includes JVM thread gauges, Hikari active/idle/pending gauges, the `http.server.requests` timer and the database-busy counter

#### Scenario: Non-exposed actuator endpoint
- **WHEN** a client requests `/actuator/threaddump` or `/actuator/env`
- **THEN** the backend responds 404 and reveals no thread or configuration data
