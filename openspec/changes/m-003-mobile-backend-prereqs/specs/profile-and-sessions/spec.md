## ADDED Requirements

### Requirement: Authenticated users can update their profile safely
Authenticated `PATCH /api/v1/auth/me` SHALL sanitize and trim fullName (1–255 characters), clear avatarUrl on an empty string and require HTTPS for nonempty avatars (valid host, configured allowlist, maximum 512 characters, no userinfo, fragment or whitespace). Empty patches SHALL return 400 VALIDATION_FAILED.

#### Scenario: Valid profile update
- **WHEN** an authenticated user sends `PATCH /api/v1/auth/me` with `{"fullName":"  <b>Lan Nguyen</b>  ","avatarUrl":"https://avatars.githubusercontent.com/u/1?v=4"}`
- **THEN** the response is 200 with the sanitized `UserSummary`

#### Scenario: Insecure avatar URL
- **WHEN** an authenticated user sends `avatarUrl="javascript:alert(1)"` or `"http://example.com/a.png"`
- **THEN** the response is 400 with code `VALIDATION_FAILED` and field error on `avatarUrl`

### Requirement: Password change verifies current password and rotates sessions
Authenticated `POST /api/v1/auth/change-password` SHALL require a live session, rate-limit per user, verify the current password and enforce 8–72 characters, at most 72 UTF-8 bytes, mixed case and a digit. Success SHALL bump token_version, revoke previous families, PATs and web/mobile handoffs, close STOMP sockets after commit, queue a password-changed email and return fresh tokens.

#### Scenario: Valid password change
- **WHEN** a password user submits the correct `currentPassword` and a compliant `newPassword`
- **THEN** the response is 200 with a new `AuthResponse`, and tokens from other devices fail refresh and REST validation

#### Scenario: Wrong current password or oversized UTF-8 password
- **WHEN** `currentPassword` is wrong
- **THEN** the response is 403 with code `INVALID_CURRENT_PASSWORD`
- **WHEN** `newPassword` exceeds 72 UTF-8 bytes
- **THEN** the response is 400 with code `VALIDATION_FAILED`

### Requirement: Users can list and revoke active sessions without duplicating refresh tokens
BrowserSessionService SHALL serve GET /api/v1/auth/me/sessions as a page of active families with sessionId, deviceLabel, current and timestamps. DELETE on a session ID SHALL revoke only the owned family. DELETE on the collection SHALL verify the live caller and revoke all other families under the owner lock.

#### Scenario: Revoke other devices
- **WHEN** a caller deletes the collection with a live sid
- **THEN** only that family can still refresh

#### Scenario: Sign out another device
- **WHEN** a user deletes another device's `sessionId`
- **THEN** the response is 204, that device's refresh tokens are revoked, and the caller's own session stays active

#### Scenario: Foreign session ID
- **WHEN** a user calls `DELETE /api/v1/auth/me/sessions/{otherUsersSessionId}`
- **THEN** the response is 404 with code `SESSION_NOT_FOUND` and the foreign session stays active

### Requirement: Read-only invitation preview reveals no PII
`GET /api/v1/auth/invitations/preview?token=...` SHALL be accessible without authentication, rate-limited per IP, respond with `Cache-Control: no-store` and `Referrer-Policy: no-referrer`, and return only `workspaceName`, `role`, `inviterName`, and `expiresAt` for a pending unexpired invitation without consuming it. Unknown, revoked, or accepted tokens SHALL return `400 INVITATION_INVALID`; expired tokens SHALL return `410 INVITATION_EXPIRED`.

#### Scenario: Valid pending invitation preview
- **WHEN** an unauthenticated caller submits a valid pending invitation token
- **THEN** the response is 200 with `workspaceName`, `role`, `inviterName`, and `expiresAt` only (no invited email, no inviter email, no IDs), and the invitation stays pending
