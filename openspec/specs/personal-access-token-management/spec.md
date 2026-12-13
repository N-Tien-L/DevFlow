# personal-access-token-management Specification

## Purpose

Lets users manage the personal access tokens used by MCP clients while keeping each raw credential visible only at creation time.

## Requirements

### Requirement: A user can create a named personal access token
An authenticated user SHALL be able to create a personal access token with a name and a selected lifetime of 1–365 days or no expiry, and the token SHALL be scoped to that user.

#### Scenario: Token creation succeeds
- **WHEN** a user submits a valid token name and lifetime
- **THEN** the server creates the token and returns its raw value only in that no-store creation response

#### Scenario: Invalid request or expired session
- **WHEN** the name is blank or too long, the lifetime is outside the allowed range, or the caller is unauthenticated
- **THEN** the request fails with the existing validation or authentication problem and no token is created

### Requirement: The raw token and MCP snippet are displayed once
After creation, the UI SHALL show the raw token and a ready-to-copy MCP configuration snippet only in transient page memory, and SHALL NOT persist either value in browser storage, logs, or analytics.

#### Scenario: User copies the new token
- **WHEN** the creation response is received
- **THEN** the raw token and an MCP snippet containing it are shown once with copy controls, and the token is not included in subsequent list responses

#### Scenario: Clipboard access is unavailable
- **WHEN** the user selects copy but the browser denies clipboard access
- **THEN** the UI reports that copying failed and keeps the token visible for manual copying without claiming success

#### Scenario: Creation view is closed or reloaded
- **WHEN** the user dismisses the one-time view or reloads the page
- **THEN** the UI no longer shows the raw token or snippet and cannot retrieve them again

### Requirement: Users can inspect their non-revoked token metadata
The authenticated user SHALL be able to list only their own non-revoked token summaries, including name, public prefix, creation time, last-used time, expiry, and whether the token is expired.

#### Scenario: Token list loads
- **WHEN** an authenticated user opens token settings
- **THEN** the list shows metadata only, marks expired credentials as expired, and never shows a raw token

#### Scenario: Token list cannot load
- **WHEN** the request is unauthenticated or the token service is unavailable
- **THEN** the UI shows a safe error state and does not display another user's token metadata

### Requirement: Users can revoke only their own tokens
An authenticated user SHALL be able to revoke one of their own tokens, and the UI SHALL require confirmation before sending the revocation.

#### Scenario: User confirms revocation
- **WHEN** the user confirms revocation of a listed token
- **THEN** the token is revoked and is no longer accepted for MCP authentication

#### Scenario: Revocation is cancelled or token is foreign
- **WHEN** the user cancels the confirmation or submits an unknown/foreign token ID
- **THEN** cancellation sends no request, while a foreign or unknown ID returns the existing non-disclosing error and does not revoke another user's token

### Requirement: Token management errors remain safe and actionable
The UI SHALL display validation, rate-limit, authentication, and server failures without rendering credentials or internal exception details.

#### Scenario: Token operation is rate limited or unavailable
- **WHEN** an operation receives a rate-limit or server error
- **THEN** the UI shows a safe ProblemDetail message, preserves the user's form/list state, and exposes a retry only when the operation can be safely repeated
