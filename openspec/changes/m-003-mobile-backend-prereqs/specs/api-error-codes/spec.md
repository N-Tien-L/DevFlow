## ADDED Requirements

### Requirement: Mobile prerequisite error codes are stable
ProblemDetail SHALL report these codes and statuses.
- OAUTH_PKCE_INVALID (400) for invalid PKCE, state or redirect URI
- `INVALID_CURRENT_PASSWORD` (403): incorrect current password on password change
- `PASSWORD_NOT_SET` (409): password change attempted on a password-less account
- `SESSION_NOT_FOUND` (404): unknown, revoked, or foreign session ID
- SESSION_REFRESH_REQUIRED (409) for revoke-others without sid
- `DEVICE_NOT_FOUND` (404): unknown, revoked, or foreign notification device ID

#### Scenario: Wrong current password
- **WHEN** a user submits an incorrect `currentPassword` to `POST /api/v1/auth/change-password`
- **THEN** the response is 403 with `code="INVALID_CURRENT_PASSWORD"`

#### Scenario: Disallowed mobile OAuth redirect URI
- **WHEN** a client requests `redirectUri="https://evil.example/cb"` on `POST /api/v1/auth/oauth/mobile/authorize`
- **THEN** the response is 400 with `code="OAUTH_PKCE_INVALID"`
