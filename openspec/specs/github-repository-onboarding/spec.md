# github-repository-onboarding Specification

## Purpose

Allows workspace administrators to connect GitHub webhook delivery to a selected board without installing a GitHub App or granting DevFlow access to repository contents.

## Requirements

### Requirement: Owners and admins can register a GitHub repository for a workspace board
An authenticated workspace owner or admin SHALL be able to register one GitHub repository using `owner/name` and map it to a board in that same workspace. Registration SHALL reject malformed names, duplicate mappings, and boards outside the selected workspace.

#### Scenario: Repository registration succeeds
- **WHEN** an owner or admin submits a valid GitHub `owner/name`, workspace, and board belonging to that workspace
- **THEN** the system creates a pending connection and returns its callback URL and one-time webhook secret

#### Scenario: Caller, name, or board is invalid
- **WHEN** a non-manager submits the request, the name is malformed, the board belongs to another workspace, or the mapping already exists
- **THEN** the server rejects the request without creating or disclosing a connection secret

### Requirement: Registration and rotation secrets are high entropy and one-time
The system SHALL generate an independent high-entropy secret for each connection, store only authenticated-encrypted secret material at rest, and return a raw secret only in the successful create or rotate response.

#### Scenario: Secret is created or rotated
- **WHEN** a manager registers a connection or requests rotation
- **THEN** the response contains the new secret once, while later list and health responses contain no secret or ciphertext

#### Scenario: Encryption key is missing or invalid
- **WHEN** secret encryption cannot be performed safely
- **THEN** onboarding and rotation fail with a safe unavailable problem, and no plaintext secret is persisted or returned as a successful response

### Requirement: Secret rotation supports a bounded verification overlap
After rotation, the current secret SHALL be accepted immediately and the previous secret SHALL be accepted only during the documented short overlap, after which only the current secret verifies deliveries.

#### Scenario: GitHub is updated during rotation
- **WHEN** GitHub sends a signed delivery using either secret during the overlap
- **THEN** the signature is accepted and the connection remains verifiable

#### Scenario: Previous secret is used after overlap
- **WHEN** a delivery is signed with the previous secret after its overlap expires
- **THEN** the request is rejected without processing its payload or exposing which secret was expected

### Requirement: GitHub webhooks resolve secrets from connection storage
Webhook verification SHALL resolve each self-serve connection's secret from protected persistence and verify the HMAC over the exact request bytes. A properties-backed binding MAY be used only as a safe compatibility fallback for a legacy connection without a database-managed secret.

#### Scenario: Valid signed delivery
- **WHEN** an enabled connection receives a correctly signed supported GitHub delivery
- **THEN** the delivery is verified and processed for that repository's workspace and board mapping

#### Scenario: Invalid signature or unavailable secret storage
- **WHEN** the signature is invalid or connection secret storage cannot be read
- **THEN** the request is rejected without ingestion, and no secret or repository data is disclosed

### Requirement: A signed GitHub ping verifies the registered repository identity
For a connection whose numeric GitHub repository ID is not yet known, the system SHALL bind that ID only after a valid signed `ping` whose canonical `owner/name` matches the registration.

#### Scenario: Matching ping verifies the connection
- **WHEN** GitHub sends a valid signed ping for the registered repository
- **THEN** the connection records its numeric repository ID and becomes verified

#### Scenario: Ping identity does not match
- **WHEN** a valid signature accompanies a ping for a different `owner/name`
- **THEN** the connection remains unverified and the repository ID is not bound

### Requirement: Managers can inspect connection health without seeing secrets
An owner or admin SHALL be able to view the connection's callback URL, setup status, last verified delivery time, verification state, and count of verified processing failures within the recent 24-hour window.

#### Scenario: Manager views connection health
- **WHEN** an authorized manager opens a repository connection
- **THEN** the UI shows setup instructions, a verified or pending state, last verified delivery time, and the recent failure count without showing any stored secret

#### Scenario: Health is requested without permission or while unavailable
- **WHEN** a non-manager requests connection health or the health store is unavailable
- **THEN** the server returns a safe authorization or unavailable problem without returning connection secrets or data from another workspace

### Requirement: The connection setup flow explains GitHub webhook configuration
The UI SHALL show the exact callback URL and instructions to configure a GitHub webhook using JSON content, the one-time secret, and the supported event set.

#### Scenario: Manager completes webhook setup
- **WHEN** a manager opens a newly registered connection
- **THEN** the UI identifies the URL, secret, JSON content type, and supported ping, push, pull-request, and workflow-run events

#### Scenario: Callback URL cannot be configured
- **WHEN** the server has no valid externally configured callback base URL
- **THEN** registration is unavailable and the UI does not present an unusable or locally guessed public URL

### Requirement: Webhook health excludes unverified traffic
The recent failure count SHALL include only processing failures for deliveries whose signatures were verified, and SHALL NOT count invalid signatures or malformed unauthenticated selectors as connection failures.

#### Scenario: Verified delivery processing fails
- **WHEN** a correctly signed delivery fails validation or processing
- **THEN** the connection's recent verified-failure count increases and the webhook returns a safe failure response

#### Scenario: Forged delivery is rejected
- **WHEN** an unauthenticated request uses an invalid signature
- **THEN** it is rejected and does not change the connection's reported health

### Requirement: An owner can disconnect a repository without losing history
`DELETE /api/v1/gitci/workspaces/{workspaceId}/repositories/{repositoryId}` SHALL be available to a workspace OWNER only. It SHALL erase the stored secrets, refuse later deliveries, stop pending GitHub reads and remove the connection from the list. Commits, pull requests and CI runs already on tasks SHALL remain.

#### Scenario: Owner disconnects
- **WHEN** an OWNER disconnects a connection of their workspace
- **THEN** the response is 204, no webhook secret remains stored, and a delivery signed with the old secret gets 401

#### Scenario: Not the owner
- **WHEN** an ADMIN or MEMBER tries to disconnect or check a connection
- **THEN** the response is 403 with code `WORKSPACE_OWNER_REQUIRED` and nothing changes

#### Scenario: Unknown, foreign or already disconnected
- **WHEN** the connection does not exist in that workspace or is already disconnected
- **THEN** the response is 404 with code `REPOSITORY_NOT_FOUND`

#### Scenario: Reconnected in the same workspace
- **WHEN** a manager registers the same `owner/name` again
- **THEN** the connection returns with its history, a new secret and status `PENDING` until GitHub sends a signed ping

#### Scenario: Connected by another workspace
- **WHEN** another workspace registers a disconnected repository
- **THEN** it gets a new connection without any of the earlier history

### Requirement: An owner can check whether a connection is ready
`POST /api/v1/gitci/workspaces/{workspaceId}/repositories/{repositoryId}/test` SHALL report the first problem that stops deliveries, using only server configuration, a sign-and-verify round trip with the stored secret and the recorded deliveries. It SHALL NOT call GitHub, change the connection or return a secret.

#### Scenario: Ready
- **WHEN** GitHub has verified the repository and its latest delivery was processed
- **THEN** the result is `READY` with the time and event name of that delivery

#### Scenario: Something needs fixing
- **WHEN** the receiver is off, no public callback URL is configured, the secret cannot be read, no signed ping has arrived, or the latest delivery failed
- **THEN** the result is `RECEIVER_DISABLED`, `CALLBACK_URL_MISSING`, `SECRET_UNREADABLE`, `WAITING_FOR_PING` or `LAST_DELIVERY_FAILED`, in that order of precedence
