## ADDED Requirements

### Requirement: Access tokens carry the session family identifier
Newly issued access tokens from login, refresh, mobile/web OAuth exchange, and password change SHALL include the `sid` claim set to the refresh-token `family_id`. Legacy access tokens without `sid` SHALL remain accepted for existing endpoints.

#### Scenario: Session marked current
- **WHEN** a user logs in and calls `GET /api/v1/auth/me/sessions` with the returned access token
- **THEN** the entry matching that login's `family_id` reports `current: true`

### Requirement: Idempotent logout revokes the current refresh-token family
`POST /api/v1/auth/logout` SHALL accept an optional `refreshToken`, revoke its token family in `refresh_tokens` when validly signed and found, and always return `204 No Content` even if the token is missing, expired, invalid, or already revoked.

#### Scenario: Repeated logout
- **WHEN** a client calls `POST /api/v1/auth/logout` twice with the same refresh token
- **THEN** both calls return 204 and subsequent `POST /api/v1/auth/refresh` with that family returns 401 `INVALID_TOKEN`
