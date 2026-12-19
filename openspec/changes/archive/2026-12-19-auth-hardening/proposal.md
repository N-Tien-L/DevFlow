# Proposal: auth hardening (registration enumeration, refresh-token rotation, error codes)

## Why

The T-050 end-to-end run found three gaps in the auth surface:

- `POST /api/v1/auth/register` answers 409 `EMAIL_ALREADY_EXISTS` for a registered address, so anyone can test which emails have DevFlow accounts. Login, resend-verification and forgot-password already avoid this.
- A refresh token stays valid for its whole 7-day lifetime, however often it is used. A stolen token works in parallel with the real user, and the server cannot tell.
- 14 error responses (login 401, refresh 401, auth 404 and 400, notification 404 and 400) carry no `code`, so the SPA has to branch on status and English detail text.

DevFlow is heading towards separately deployed services. Auth is the one module every other service will trust, so these gaps are fixed now, while the surface is small.

**Trello:** skipped per owner instruction (no card yet). Acceptance criteria, as agreed with the owner:
- Registering an existing address returns the same 201 as a new one. The owner of a verified account receives an email ("someone tried to register with this email, sign in or reset your password"), and an unverified account gets its verification email again, both under a per-address limit. The server hashes the password in every case so response time does not reveal the account, and the UI always says "check your email".
- Refresh tokens rotate on every use. Reusing an already used token revokes the whole token family.
- Every ProblemDetail error from the auth and notification APIs carries a stable `code`.

## What Changes

- **Registration (BREAKING for API clients that read the 409):**
  - `POST /api/v1/auth/register` always answers 201 with the same body for a valid request: `status` `PENDING_VERIFICATION` and the "check your email" message.
  - A verified (or GitHub-only) account receives an "account already exists" email with sign-in and reset links. An unverified account receives a fresh verification link.
  - Both emails share the per-address budget of resend-verification and are skipped silently, without a 429, when it is spent.
  - The existing account's password is never changed by a registration attempt.
  - The register page drops its "this email already has an account" branch and always shows the check-your-inbox state.
- **Refresh-token rotation with reuse detection (BREAKING once, at deploy):**
  - Every refresh token carries a `jti` and is recorded in a new `refresh_tokens` table, grouped into a family that starts at login or GitHub sign-in.
  - `POST /api/v1/auth/refresh` marks the presented token used and returns a new pair in the same family.
  - Presenting a used token within a 30-second grace window (a lost response or a reload during refresh) returns another pair in the family. Presenting it after the window revokes the family and answers 401.
  - Refresh tokens issued before the deploy have no `jti` and are rejected, so every signed-in user signs in again once.
  - A daily job removes expired rows.
  - The SPA hands a duplicated tab its own token through a `BroadcastChannel`, so two tabs sharing one copied refresh token do not trip reuse detection.
- **Error codes:**
  - Invalid credentials: `INVALID_CREDENTIALS`.
  - Every refresh-token failure, including reuse: `INVALID_TOKEN`, with no finer code.
  - Auth 404s get a resource-specific code (`WORKSPACE_NOT_FOUND`, `ACCESS_TOKEN_NOT_FOUND`, `INVITATION_NOT_FOUND`, `USER_NOT_FOUND`).
  - Malformed parameters and bodies: `INVALID_PARAMETER` and `MALFORMED_REQUEST`. Access denied: `ACCESS_DENIED`.
  - Notification errors (already implemented on `develop`, existing codes kept): `NOTIFICATION_NOT_FOUND`, `INVALID_NOTIFICATION_REQUEST`, `NOTIFICATION_RATE_LIMITED`, `NOTIFICATION_PREFERENCES_CONFLICT`, `NOTIFICATION_UNAVAILABLE`, `AUTHENTICATION_REQUIRED`.

## Capabilities

### New Capabilities
- `account-registration`: registering an email and password account without revealing which addresses already have accounts, and the emails each case triggers.
- `session-tokens`: issuing, rotating and revoking refresh tokens, including reuse detection and the grace window.
- `api-error-codes`: the stable machine-readable `code` on ProblemDetail errors of the auth and notification APIs.

### Modified Capabilities
- `github-identity`: the requirement "Password sign-in is unchanged" froze registration and refresh behaviour as it was before GitHub sign-in. It now says that password sign-in behaves the same with or without a GitHub link, and defers registration and refresh rules to the two new capabilities.

## Impact

| Area | Change | Owner (AGENTS.md 1.1) |
|---|---|---|
| `auth-impl` | `RegistrationService`, `AuthService.refreshToken` / `createAuthResponse`, `JwtTokenProvider` (`jti`), new `RefreshTokenEntity` / repository / cleanup job, new "account exists" email, `RateLimiterService.tryConsume`, `GlobalExceptionHandler` codes, `ResourceNotFoundException` code | Tien |
| `notification-impl` | Already includes stable codes on `NotificationExceptionHandler` (keep `NOTIFICATION_RATE_LIMITED` and existing codes) | Tien |
| `app` | Flyway migration `V45__refresh_tokens.sql` for `refresh_tokens`, integration tests, `application.yml` keys | Tien |
| `frontend` | `RegisterPage`, `authErrorMessage`, `AuthProvider` duplicate-tab hand-off, error code constants | Tien (shared) |
| Docs | ARCHITECTURE §7 session revocation, DATABASE_DESIGN §3.1 and §6 | Tien |

- **Dependency on T-050:** satisfied (T-050 merged on `develop`: internal actuator port, `StompSessionCloser`, and `503 DATABASE_BUSY`).
- **Out of scope:**
  - a logout endpoint that revokes the family
  - sharing one session across tabs (`localStorage` with Web Locks)
  - error codes in board, gitci and ai, which the e2e run found complete
  - the MCP transport's own 404s
  - the legacy 501 stubs in `GitWebhookController`, which deserve their own cleanup
  - cross-instance revocation broadcast
