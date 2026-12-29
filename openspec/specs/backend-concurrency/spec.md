# backend-concurrency Specification

## Purpose

Defines how the DevFlow backend runs concurrent work: which work may wait on slow upstream calls without starving other requests, which limits stay deliberately bounded, how scheduled jobs and realtime frames execute, and how saturation is reported to clients and operators.

## Requirements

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

#### Scenario: Token refresh during exhaustion
- **WHEN** the SPA posts a valid refresh token to `/api/v1/auth/refresh` while the pool is exhausted
- **THEN** the response is 503 `DATABASE_BUSY` with `Retry-After`, never 401 or 500, and the SPA keeps its session

#### Scenario: Invalid token is still rejected
- **WHEN** a request presents an expired or badly signed JWT while the database is healthy or exhausted
- **THEN** the response to a protected endpoint is 401

#### Scenario: Password reset while a revocation lookup is in flight
- **WHEN** a request's revocation lookup has read a user's old token version, and a password reset on the same instance evicts that user's cached version before the lookup stores its result
- **THEN** the old version is not cached, and the next request with a token carrying the old version gets 401

### Requirement: No pooled connection is held across an outbound call on a request path
A request SHALL NOT hold a pooled database connection while it waits on an outbound network call, such as bot-challenge verification, a DNS lookup, an OAuth exchange or an AI provider call. The outbound call SHALL complete before the request's transaction opens, or run in no transaction.

#### Scenario: Slow bot-challenge verification on forgot-password
- **WHEN** a forgot-password request waits on Turnstile verification
- **THEN** no transaction is active during the verification, and the reset token is issued in a transaction that opens afterwards

### Requirement: Clients back off under overload
When an automatic retry follows a 503 or 429, the web client SHALL wait at least the server's `Retry-After`. Consecutive failures SHALL grow the wait exponentially up to a cap, and every wait SHALL add random jitter so that clients that failed together do not retry together. Only idempotent reads SHALL be retried automatically; a failed mutation is reported to the user instead.

#### Scenario: Many open board tabs hit DATABASE_BUSY
- **WHEN** several open board tabs get 503 `DATABASE_BUSY` with `Retry-After: 2` on the same sync request
- **THEN** each tab waits at least 2 seconds, the tabs retry at different moments, and each further failure waits longer, up to the cap

#### Scenario: Retry-After longer than the back-off
- **WHEN** the server answers 503 with a `Retry-After` longer than the current back-off step
- **THEN** the client waits at least the full `Retry-After`

#### Scenario: Mutation during overload
- **WHEN** a task move or other mutation gets 503
- **THEN** the client does not resend it automatically and reports the failure to the user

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

#### Scenario: Container stop while a job runs
- **WHEN** the backend container is stopped while a scheduled run is in progress
- **THEN** the run gets the configured await period to finish before the process is killed

#### Scenario: Container stop with open MCP streams
- **WHEN** the backend is stopped while MCP clients hold open SSE streams
- **THEN** the streams are completed before the HTTP drain starts, so the stop is not held for the drain timeout

### Requirement: Realtime frames are processed apart from heartbeats
STOMP frames received from and sent to clients SHALL be processed on their own bounded pools, separate from the heartbeat scheduler and from scheduled jobs. A burst of frames SHALL NOT delay heartbeats. Frame order per session is not guaranteed; clients reassemble ordered streams by sequence number, as they do today. Subscriptions are identified by session and subscription id, so reordered frames for different subscriptions cannot remove one another.

#### Scenario: Burst of inbound frames
- **WHEN** a client sends a burst of frames while other sessions are idle
- **THEN** heartbeats to the idle sessions continue on schedule, and no session is closed for missing heartbeats

#### Scenario: Quick resubscribe
- **WHEN** a client unsubscribes from a board topic and immediately subscribes again with a new subscription id
- **THEN** the new subscription receives the board's frames, whichever of the two frames the server handles first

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
The backend SHALL expose, through `/actuator/prometheus`, the live thread count, the database pool's active, idle and pending connections, the HTTP request latency, and a count of database-busy rejections. Actuator endpoints SHALL be served only on an internal management port that is not published or proxied; the public API port SHALL serve none of them. On the management port, endpoints other than health, info and prometheus SHALL stay unexposed.

#### Scenario: Operator inspects saturation
- **WHEN** Prometheus scrapes `/actuator/prometheus` during load
- **THEN** the scrape includes JVM thread gauges, Hikari active/idle/pending gauges, the `http.server.requests` timer and the database-busy counter

#### Scenario: Non-exposed actuator endpoint
- **WHEN** a client requests `/actuator/threaddump` or `/actuator/env`
- **THEN** the backend responds 404 and reveals no thread or configuration data

#### Scenario: Actuator through the public port
- **WHEN** a client requests `/actuator/health` or `/actuator/prometheus` on the public API port or through the web frontend
- **THEN** no metrics or health details are returned, while Prometheus and the container healthcheck still read them on the management port
