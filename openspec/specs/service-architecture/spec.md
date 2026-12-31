# service-architecture Specification

## Purpose

Define the five deployable services and the gateway, what each one owns, and how they call each other synchronously.

## Requirements

### Requirement: Five independent business services and one gateway
Auth, Board, GitCI, AI and Notification SHALL each have their own executable, image, readiness probe and logs. The separate gateway SHALL have no business dependencies or database.

#### Scenario: Independent startup and restart
- **WHEN** the stack starts and Board is restarted
- **THEN** six distinct processes report readiness and the other five retain their process identities

#### Scenario: Boundary violation
- **WHEN** the gateway includes a domain API, implementation or data source, or a service includes a foreign implementation
- **THEN** the build or startup check fails and the candidate cannot ship

#### Scenario: Service unavailable
- **WHEN** Board is stopped
- **THEN** board calls fail as unavailable while independent Auth requests still succeed

### Requirement: Authenticated internal contracts
Owners SHALL authenticate each caller and enforce purpose, actor, tenant, deadline, payload limits and local resource authorization for every decision and read in design §2 and Appendices A and C.

#### Scenario: Scoped reads
- **WHEN** an authorized caller requests an allowed workspace batch
- **THEN** only the requested permitted fields for that workspace return within budget

#### Scenario: Forged or replayed identity
- **WHEN** a caller spoofs headers, replays an assertion or uses the wrong audience
- **THEN** the owner rejects it before returning data or writing state

#### Scenario: Unauthorized scope
- **WHEN** a valid caller accesses a forbidden operation or another workspace
- **THEN** the owner returns 403 or a masked 404 without data or effects

#### Scenario: Bad input and abuse
- **WHEN** a batch exceeds 100 IDs or a caller exceeds its rate limit
- **THEN** the owner rejects the request with 400 or 429 respectively without doing partial work

#### Scenario: Stale write
- **WHEN** a preflight expires, a dependency times out or a local version changes
- **THEN** the write cannot commit on that decision and the client sees unavailability or conflict without an open write transaction waiting on the network

### Requirement: Live account and session checks
Session-protected REST and STOMP operations SHALL require an access JWT with a live account version and an owned, active session family. Each owner SHALL enforce this independently of the gateway. Approved MCP transports SHALL use the PAT-only contract in `realtime-gateway` without a JWT or browser session family.

#### Scenario: Wrong credential for a session route
- **WHEN** a user supplies an active MCP PAT instead of an access JWT to a session-protected REST endpoint or STOMP CONNECT
- **THEN** REST returns 401 and STOMP rejects CONNECT without attempting PAT fallback

#### Scenario: Revoke others
- **WHEN** a user with two active devices deletes the sessions collection
- **THEN** 204 is returned, the caller remains active and the second device immediately loses protected access and refresh

#### Scenario: Revoke one family
- **WHEN** a user deletes one owned session or logs out with its valid refresh token
- **THEN** only that family loses access even if its JWT has time left and the account version is unchanged

#### Scenario: Idempotent logout
- **WHEN** the refresh token is missing, invalid, expired or already revoked
- **THEN** logout returns 204 without affecting other sessions

#### Scenario: Invalid principal
- **WHEN** a session-protected request presents a JWT with missing sid, revoked family, stale version or expired JWT
- **THEN** it cannot read or write and requires fresh authentication

#### Scenario: Account rotation
- **WHEN** a valid password change succeeds
- **THEN** previous families, PATs, handoffs and sockets lose access and fresh tokens work

#### Scenario: No stale grant
- **WHEN** Auth or a required Redis check fails immediately after a successful decision
- **THEN** protected HTTP calls return 503 and protected socket delivery stops without a cached grant or partial effects

### Requirement: Isolated comparison harness
The monolith SHALL remain independently buildable and run only against an isolated comparison database.

#### Scenario: Regression comparison
- **WHEN** the reference stack runs its checks
- **THEN** it uses its own database and local adapters

#### Scenario: Split target supplied
- **WHEN** a comparison process is given a split database URL or attempts to connect with its credentials
- **THEN** startup or database access is denied before any migration or domain read
