# realtime-gateway Specification

## Purpose

Carry realtime connections from web and mobile clients through the gateway to their owning service, with the same access checks as REST, and serve MCP to personal access tokens under its own conditions.

## Requirements

### Requirement: HTTPS and WebSocket admission
The gateway SHALL serve web and native clients over trusted HTTPS and WSS. Missing Origin SHALL permit only the handshake and grant no identity.

#### Scenario: Approved clients
- **WHEN** an approved browser or native client without Origin upgrades on /ws and authenticates STOMP CONNECT
- **THEN** the client can request its permitted destinations

#### Scenario: Gate A device evidence
- **WHEN** the device cannot resolve the temporary hostname, rejects its certificate, or requires an override to connect
- **THEN** Gate A stays blocked until HTTPS and WSS with authenticated STOMP CONNECT succeed on the device with normal trust checks

#### Scenario: Rejected origin
- **WHEN** a browser sends an empty, null or unapproved Origin
- **THEN** the handshake fails with 403

#### Scenario: Missing identity
- **WHEN** a connection without Origin sends unauthenticated CONNECT or a PAT
- **THEN** the gateway rejects it before any protected subscription or delivery

### Requirement: Destination and session isolation
The gateway SHALL enforce live session, membership and destination ownership at CONNECT and as applicable for every SUBSCRIBE, SEND and protected delivery.

#### Scenario: Concurrent web and native users
- **WHEN** two authorized browsers and a mobile client observe a board update and one private notification
- **THEN** board changes reach authorized viewers in order and only the intended recipient receives inbox data

#### Scenario: Outsider or forged destination
- **WHEN** a user requests another user's inbox, unauthorized board or chat session
- **THEN** subscription and send are denied with no leaked data or side effects

#### Scenario: Access changes
- **WHEN** a family is revoked, Auth becomes unavailable or membership is lost mid-stream
- **THEN** protected delivery stops before any further payload and the affected session is evicted

#### Scenario: Relay interrupted
- **WHEN** a stream drops or the gateway restarts
- **THEN** presence expires, optional chat is cancelled and reconnect reauthenticates and refetches board and inbox

### Requirement: Conditional MCP transport and PAT scope
MCP SHALL stay closed until its parity wave is verified. When open, only explicitly approved routes under `/sse`, `/sse/**` and `/mcp/**` SHALL accept a live mcp-scoped PAT. Auth SHALL check the active approved account and token on each request. AI SHALL bind the session and each tool decision to the authenticated owner and PAT. JWT fallback is forbidden.

#### Scenario: Closed profile
- **WHEN** a client calls either transport before approval
- **THEN** both gateway and owner deny access without starting a session

#### Scenario: Incremental SSE
- **WHEN** an approved client uses only its valid PAT, without a JWT or browser sid, to open GET /sse and post JSON-RPC to the announced /mcp/message with its sessionId
- **THEN** events arrive on the original stream through both hops before close without response buffering

#### Scenario: Credential confusion
- **WHEN** a client uses a JWT for MCP, a PAT on a protected REST route, or an expired or wrongly scoped PAT
- **THEN** access fails without a fallback identity

#### Scenario: Stolen session or revoked token
- **WHEN** a second user or token posts to an existing session or the owner revokes its PAT
- **THEN** no tool runs for that request and revocation ends protected streaming

#### Scenario: Inactive account or unavailable verification
- **WHEN** the PAT owner becomes inactive or Auth cannot verify the token during an MCP session
- **THEN** the session stops delivering protected data and no further tool action runs

#### Scenario: Abuse
- **WHEN** the caller exceeds its PAT request limit
- **THEN** the transport returns 429 before any additional tool effect
