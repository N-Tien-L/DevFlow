# Spec Delta

## MODIFIED Requirements

### Requirement: Every sign-in starts a refresh-token family

A completed password or GitHub sign-in SHALL issue a refresh token that starts a family for that user. For an MFA-enrolled account, completion requires successful challenge verification. Every refresh token SHALL carry a unique identifier, and the server SHALL record it with its family, owner and expiry.

#### Scenario: Two sign-ins

- **WHEN** a user completes sign-in on a laptop and again on a phone
- **THEN** each device holds a refresh token of a different family, and revoking one family leaves the other signed in

#### Scenario: Sign-in while the database is unavailable

- **WHEN** completed sign-in cannot record the new refresh token because no database connection is available
- **THEN** the response is 503 `DATABASE_BUSY` with `Retry-After`, and no tokens are returned

#### Scenario: Primary sign-in is still pending MFA

- **WHEN** either primary sign-in method succeeds for an MFA-enrolled account
- **THEN** no refresh-token family or authenticated session is created while the MFA challenge is pending

## ADDED Requirements

### Requirement: Users can list their own active browser sessions

`GET /api/v1/auth/me/sessions` SHALL list the signed-in user's active refresh-token families once each, with an opaque session ID, session start and most recent token issuance times, a coarse device label when available and a current-session indicator when known. An active family SHALL have an unexpired usable refresh token from the current account token version. The response SHALL exclude tokens, raw user-agent strings and IP addresses.

#### Scenario: Multiple rotations and duplicated tabs

- **WHEN** two distinct sign-ins exist and several tabs from one sign-in have refreshed
- **THEN** the owner sees two sessions, the family IDs remain stable, and the current family is marked when known

#### Scenario: Legacy session metadata is incomplete

- **WHEN** a pre-deployment session still has valid rotating credentials but lacks device metadata or the current request has an old access JWT
- **THEN** the family remains usable and is shown with available details, the UI labels missing device data as unknown, and no false current-session indicator is shown
- **AND** successful refresh equips the client to identify the current session

#### Scenario: Family is expired, revoked or superseded

- **WHEN** an owned family has no usable refresh token, including after a password reset or sign-in method unlink
- **THEN** that family is absent from the list

#### Scenario: No authenticated browser session

- **WHEN** a requester lists sessions with no valid access JWT or supplies only a PAT
- **THEN** it receives a 401 ProblemDetail and no session data

### Requirement: Users can revoke an owned refresh-token family

`DELETE /api/v1/auth/me/sessions/{sessionId}` SHALL let the owner revoke an active family. Success SHALL return 204 after revocation commits. Every refresh token in that family SHALL subsequently fail, including during the rotation grace window. Other families SHALL stay usable. Previously issued access JWTs retain their normal lifetime for ordinary routes. Refresh and sensitive settings mutations from the revoked family SHALL fail immediately after commit.

#### Scenario: Remote session is revoked

- **WHEN** the owner revokes an active family from another browser session
- **THEN** the family disappears from the next list response and subsequent refreshes for that family return 401 `INVALID_TOKEN`
- **AND** the owner can still refresh the browser session that performed the revocation

#### Scenario: Revocation overlaps rotation or a grace retry

- **WHEN** refresh and revocation of the same family overlap
- **THEN** once revocation commits, every refresh token in the family is unusable, including a successor issued by a concurrent refresh that committed first

#### Scenario: Foreign, missing or inactive session ID

- **WHEN** the owner sends a well-formed ID that belongs to another user, is unknown, or represents an already inactive family
- **THEN** the response is the same 404 `SESSION_NOT_FOUND` and no other family changes

#### Scenario: Revoking the current session

- **WHEN** the owner confirms revocation for the current session
- **THEN** the SPA clears the local sign-in after success and returns to sign-in without attempting to refresh that family

#### Scenario: Revocation cannot commit

- **WHEN** the API cannot persist revocation because the database is unavailable
- **THEN** it returns 503 `DATABASE_BUSY` with `Retry-After`
- **AND** the UI does not claim successful revocation

### Requirement: Deployment preserves proven rotating sessions

A pre-deployment family SHALL remain refreshable when it was issued under the current account token version and the version can be established from trusted legacy state. Legacy families with ambiguous issuance version SHALL require a new sign-in.

#### Scenario: Compatible rotating token after deployment

- **WHEN** an unexpired, unrevoked legacy rotating token from a family whose issuance version can be established is refreshed
- **THEN** it follows the normal rotation contract and retains its family ID

#### Scenario: Legacy issuance version cannot be established

- **WHEN** the SPA refreshes with a legacy token from a family whose issuance version cannot be established
- **THEN** it receives the standard 401 `INVALID_TOKEN` and shows the existing session-expired sign-in state

### Requirement: Sensitive mutations authenticate the caller family before checking the target

Auth SHALL require a live caller family for MFA settings changes and session revocation. Security logs and metrics SHALL distinguish committed changes from failed cleanup and rolled-back attempts.

#### Scenario: A legacy caller has no signed family claim
- **WHEN** a legacy access JWT without `sid` is used for a sensitive mutation
- **THEN** Auth returns 409 `SESSION_REFRESH_REQUIRED` without applying the mutation
- **AND** the SPA performs at most one coordinated refresh and retries only after obtaining a session-bound JWT for the same account

#### Scenario: A signed JWT outlives the caller family
- **WHEN** an otherwise valid caller with a non-live or foreign `sid` submits a sensitive mutation
- **THEN** Auth returns 401 `SESSION_INACTIVE` regardless of target identity without changing state
- **AND** the SPA clears local authentication and requests sign-in without replay

#### Scenario: A live caller requests an unavailable target
- **WHEN** an authenticated live caller requests revocation of an absent, inactive or foreign family
- **THEN** Auth returns 404 `SESSION_NOT_FOUND` without revealing ownership

#### Scenario: A revocation transaction completes
- **WHEN** a remote or self-revocation commits
- **THEN** a correlated success audit entry and success metric are emitted after commit only

#### Scenario: A transaction rolls back or cleanup fails
- **WHEN** revocation rolls back or a cleanup sweep fails
- **THEN** no success is recorded for the failed work and a cleanup failure produces a separate redacted failure signal
