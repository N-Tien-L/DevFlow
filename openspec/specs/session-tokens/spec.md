# session-tokens Specification

## Purpose

Keeps a signed-in session alive through short-lived access tokens and single-use refresh tokens, and ends every session of a token family as soon as a refresh token is seen being used twice.

## Requirements

### Requirement: Every sign-in starts a refresh-token family
Password login and the GitHub sign-in exchange SHALL each issue a refresh token that starts a new token family for that user. Every refresh token SHALL carry a unique identifier, and the server SHALL record it with its family, owner and expiry.

#### Scenario: Two sign-ins
- **WHEN** a user signs in on a laptop and again on a phone
- **THEN** each device holds a refresh token of a different family, and revoking one family leaves the other signed in

#### Scenario: Sign-in while the database is unavailable
- **WHEN** login cannot record the new refresh token because no database connection is available
- **THEN** the response is 503 `DATABASE_BUSY` with `Retry-After`, and no tokens are returned

### Requirement: Refresh tokens rotate on every use
A successful `POST /api/v1/auth/refresh` SHALL mark the presented refresh token as used and return a new access token and a new refresh token in the same family. A refresh token SHALL be accepted only once outside the grace window.

#### Scenario: Normal refresh
- **WHEN** a client refreshes with its current refresh token
- **THEN** the response is 200 with a new access token and a different refresh token, and the new refresh token works for the next refresh

#### Scenario: Refresh during database exhaustion
- **WHEN** a refresh arrives while no database connection is available
- **THEN** the response is 503 `DATABASE_BUSY` with `Retry-After`, the presented token stays unused, and the SPA keeps the session

### Requirement: Reuse of a used refresh token revokes the family
When a refresh token that was already used is presented again after the grace window, the server SHALL revoke every refresh token of its family and answer 401 `INVALID_TOKEN`. The revocation SHALL be committed even though the request fails, and SHALL be logged with the user and family identifiers but no token.

#### Scenario: Stolen token replayed after the real client refreshed
- **WHEN** an attacker presents a refresh token that the real client already used more than 30 seconds earlier
- **THEN** the response is 401 `INVALID_TOKEN`, and the real client's current refresh token of that family is also rejected at its next refresh

#### Scenario: Real client refreshes after the attacker
- **WHEN** an attacker used a stolen refresh token first and the real client then presents the same token after the grace window
- **THEN** the real client gets 401 `INVALID_TOKEN`, the family is revoked, and the attacker's newer refresh token is rejected too

#### Scenario: Revoked family
- **WHEN** any refresh token of a revoked family is presented
- **THEN** the response is 401 `INVALID_TOKEN` and no tokens are issued

### Requirement: A used token gets a short grace window
A refresh token presented again within 30 seconds of its first use, while its family is not revoked, SHALL be treated as a retry: the server SHALL return a new token pair in the same family instead of revoking it. The window SHALL be configurable.

#### Scenario: Response lost during refresh
- **WHEN** the client's refresh request succeeds on the server but the response is lost (page reload, network drop), and the client retries with the same token within 30 seconds
- **THEN** the retry answers 200 with a new pair, and the family stays valid

#### Scenario: Retry after the window
- **WHEN** the same retry arrives 31 seconds after the first use
- **THEN** it is treated as reuse: 401 `INVALID_TOKEN` and the family is revoked

### Requirement: Refresh tokens from before rotation are rejected
A refresh token without an identifier, issued before rotation existed, SHALL be rejected with 401 `INVALID_TOKEN`, and the SPA SHALL send the user to sign in again.

#### Scenario: First refresh after the deploy
- **WHEN** a client presents a refresh token issued before this change
- **THEN** the response is 401 `INVALID_TOKEN` and the SPA shows the sign-in page with the session-expired notice

### Requirement: Password reset and account deletion still end every session
A password reset and an account deletion SHALL make every refresh token of the user unusable, whatever family it belongs to, as they do today.

#### Scenario: Refresh after a password reset
- **WHEN** a client refreshes with a token issued before the user reset their password
- **THEN** the response is 401 `INVALID_TOKEN`

#### Scenario: Deleted account
- **WHEN** a user deletes their account
- **THEN** their refresh-token records are removed with the account, and any of their refresh tokens answers 401 `INVALID_TOKEN`

### Requirement: Expired refresh-token records are purged
The server SHALL delete refresh-token records once their expiry has passed, on a daily schedule, so the table does not grow without bound.

#### Scenario: Daily purge
- **WHEN** the purge runs
- **THEN** records whose refresh token expired are deleted, and records of unexpired tokens, used or not, are kept so reuse can still be detected

#### Scenario: Purge failure
- **WHEN** the purge fails because the database is unavailable
- **THEN** the failure is logged, refreshes are unaffected, and the next run retries

### Requirement: A duplicated browser tab does not trip reuse detection
When the SPA starts with a session copied from another open tab (a duplicated tab), the two tabs SHALL coordinate so that each ends up with its own refresh token from the family, within the grace window. Neither tab SHALL present the shared token outside the window.

#### Scenario: Duplicate a signed-in tab
- **WHEN** a user duplicates a signed-in tab and keeps using both tabs past the access token's expiry
- **THEN** both tabs stay signed in, and the server records no reuse

#### Scenario: Original tab frozen by the browser
- **WHEN** the original tab is frozen and cannot answer the duplicate's hand-off, then wakes after the grace window and refreshes with the shared token
- **THEN** reuse is detected, both tabs are signed out, and the user signs in again
