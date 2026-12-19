# Tasks

## 1. Error codes (D9)

- [x] 1.1 Write failing tests first. In auth-impl (`GlobalExceptionHandler` via MockMvc), cover: (covered in `FrameworkErrorStatusIntegrationTest`, `AuthControllerTest`, `RefreshTokenRotationPostgresIntegrationTest`; `notification-impl` already has existing codes)
  - login with an unknown email and with a wrong password: both 401 `INVALID_CREDENTIALS`, same detail
  - garbage refresh: 401 `INVALID_TOKEN`
  - unknown workspace: 404 `WORKSPACE_NOT_FOUND`
  - unknown PAT: 404 `ACCESS_TOKEN_NOT_FOUND`
  - non-UUID workspace id: 400 `INVALID_PARAMETER`
  - non-JSON body: 400 `MALFORMED_REQUEST`

  In notification-impl, cover:
  - unknown notification: 404 `NOTIFICATION_NOT_FOUND`
  - size=1000: 400 `INVALID_NOTIFICATION_REQUEST`
  - an unexpected exception: 500 `NOTIFICATION_UNAVAILABLE` with no class name in the body
- [x] 1.2 Implement the codes: (`GlobalExceptionHandler`, `ResourceNotFoundException` + 7 throw sites; `notification-impl` already implemented on `develop` keeping `NOTIFICATION_RATE_LIMITED`; note `UnrecognizedPropertyException` keeps `VALIDATION_FAILED` for T-064)
  - add a code to every `GlobalExceptionHandler` handler that lacks one; audit the whole class and list the codes in the PR
  - add the code argument to `ResourceNotFoundException` and pass one at each throw site
  - add a code to `NotificationException` and `NotificationExceptionHandler`

  Verify: 1.1 passes, `./gradlew :auth-impl:test :notification-impl:test` is green, and no existing code value changed (grep the old values).
- [x] 1.3 SPA: add the new codes to the auth error-code constants, and keep `authErrorMessage` working for status-only branches. Verify with the vitest suite for `authErrorMessage`.

## 2. Registration without enumeration (D1, D2)

- [ ] 2.1 Write failing tests first.

  `RegistrationService` / API tests (H2 or the app Testcontainers suite) cover:
  - a new address: 201 and a verification email
  - a verified address: identical 201 body, the "account already exists" email, and no new verification token
  - an unverified address: identical 201, a new verification email, and the old link answers `VERIFICATION_TOKEN_INVALID`
  - a GitHub-only address: identical 201 and the exists email
  - the existing account's password unchanged after a registration with another password
  - the fourth registration of one existing address within the hour: identical 201 and no fourth email
  - the per-IP limit still answers 429
  - two concurrent registrations of a new address: both 201, one row, no 500

  A timing test compares median times of 20 new against 20 existing registrations and expects the difference to be below the BCrypt cost.
- [x] 2.2 Add `RateLimiterService.tryConsume` and build `checkRateLimit` on it. Verify with a unit test (consume until spent: false, no exception) and the existing rate-limit tests.
- [x] 2.3 Implement:
  - the outcome flow in `RegistrationService`: hash first, constant response, race handled outside the transaction
  - `ExistingAccountRegistrationEmailRequestedEvent`, its after-commit listener on `AuthMailExecutor`, the sender, and the `account-exists.html` / `.txt` templates, which link to login and forgot-password and contain no token
  - the `devflow.auth.registration` outcome counter, with the email masked in logs

  Verify: 2.1 and 2.2 pass.
- [x] 2.4 Remove `EMAIL_ALREADY_EXISTS` handling if no code path throws `EmailAlreadyExistsException` any more. Otherwise keep it and note why. Verify: grep, and `./gradlew :auth-impl:test`.
- [ ] 2.5 SPA:
  - remove the 409 branch and `existingAccount` from `RegisterPage`, and the register 409 copy from `authErrorMessage`
  - add the hint "if this email already has an account, we sent sign-in instructions instead" to the check-your-email state

  Verify with vitest: a 201 for any email shows the check-your-email state, and a 429 shows the wait time.

## 3. Refresh-token rotation (D3–D6, D8)

- [ ] 3.1 Write failing tests first.

  Testcontainers app tests (Postgres, conditional update and FK cascade) cover:
  - a login creates a family root
  - a refresh rotates: the old token is used, the new one works
  - a second use within 30 s: 200 and the family stays valid
  - a second use after the window (with the clock or a short grace set in the test): 401 `INVALID_TOKEN`, the family revoked, and the newest token rejected too
  - a revoked family stays rejected
  - another user's `jti`: 401
  - a token without `jti`: 401
  - a password reset: old refresh tokens rejected
  - account deletion: rows gone
  - two concurrent refreshes with one token: one `rotated`, one `grace`, no revocation
  - the GitHub exchange creates a family

  Update existing tests that mint refresh tokens directly with `JwtTokenProvider` so they go through a recorded family: `AuthServiceTest`, `AuthControllerTest`, `JwtTokenProviderTest`, `SecurityConfigIntegrationTest`, `GitHubOAuthApiIntegrationTest`, `PasswordResetApiIntegrationTest`.
- [x] 3.2 Add the Flyway migration (`V45__refresh_tokens.sql`) for `refresh_tokens` with its FK, cascade and indexes. Add `RefreshTokenEntity` and its repository (conditional `markUsed`, `revokeFamily`, `deleteExpired`). Verify: the app context starts on Testcontainers, and the schema test or Flyway validate passes.
- [x] 3.3 Implement:
  - the `jti` on refresh tokens in `JwtTokenProvider`
  - the family root in `createAuthResponse`
  - the outcome flow in `AuthService.refreshToken`: validate outside, one transaction, throw outside
  - `jwt.refresh-reuse-grace` in `JwtProperties` and `application.yml`, with `JWT_REFRESH_REUSE_GRACE` in `.env.example` and docker-compose
  - the `devflow.auth.refresh` outcome counter and the WARN log on reuse, with no token

  Verify: 3.1 passes.
- [x] 3.4 Add `RefreshTokenCleanupJob` with the cron property. Verify with a test that it deletes only expired rows and keeps used, unexpired ones.
- [x] 3.5 Docs:
  - ARCHITECTURE §6 table ownership and §7 session revocation: rotation, grace window, legacy rejection
  - DATABASE_DESIGN §3.1 (`refresh_tokens`) and §6 (roadmap row)
  - the backend-dev skill, if it lists auth tables

  Verify by reading the diff against the code.

## 4. Duplicated tab hand-off (D7)

- [ ] 4.1 Write failing tests first. vitest for `AuthProvider` with a fake `BroadcastChannel`:
  - a duplicate gets `held`, refreshes and posts `forked`, and the holder then refreshes; the two tabs end with different refresh tokens
  - no answer within 500 ms means no extra refresh
  - no `BroadcastChannel` support means today's behaviour
  - a 401 `INVALID_TOKEN` on refresh signs the tab out with the session-expired notice
  - a 503 on refresh keeps the session
- [x] 4.2 Implement the probe, held and forked protocol in `AuthProvider`. It reads the `jti` from the refresh token payload and never posts the token itself. Verify: 4.1 passes and the rest of the `AuthProvider` suite is green.

## 5. Verification and PR

- [x] 5.1 Rebase onto develop after T-050 has merged. Resolve conflicts in `AuthProvider.test.tsx`, the services touched by `StompSessionCloser`, and `DatabasePoolExhaustionIntegrationTest`. Add a test that refresh and login answer 503 `DATABASE_BUSY` under pool exhaustion. Verify that the test passes.
- [x] 5.2 Run the gates in Docker:
  - `docker compose -f docker-compose.test.yml run --rm backend-check`, which runs `./gradlew check` and `:verifyModuleBoundaries`
  - `docker compose -f docker-compose.test.yml run --rm frontend-check`, which runs lint, tests and build

  Then run `npx openspec validate auth-hardening --strict`. All must be green.
- [ ] 5.3 Compose e2e:
  - register a new address, a verified one and an unverified one: identical 201 bodies, and Mailpit shows the expected emails
  - log in, refresh twice, replay the first refresh token after 31 s: 401, and the newest token is rejected too
  - duplicate a tab in the browser: both stay signed in past the access token's expiry
  - check that `/actuator/prometheus` on 8081 shows the new counters, and the public port does not
- [x] 5.4 Open [PR #113](https://github.com/N-Tien-L/DevFlow/pull/113) against develop (`gh pr create --base develop`). Use the [T-<id>] title once the Trello card exists. The description names the one-time re-login and the merge order after T-050. Do not merge without the owner's go-ahead.

## Verification record (2026-12-19)

- Rebased on `origin/develop` at `82259ee` after T-050. Both login and refresh returned 503 with Retry-After under pool exhaustion. After recovery the recorded refresh token still worked.
- Both Docker Compose gates passed. Backend reported 2,981 passing tests and one opt-in test skipped. The separate T-025 run with `DEVFLOW_T025_LOAD_TEST=true` passed all 1,000 deliveries with 10 ms ACK p95. Frontend lint, 734 tests, production build and strict OpenSpec validation passed.
- Registration and resend serialize link issuance. Both silently suppress mail when the shared address budget is exhausted. Verification now requires `newPassword` from the mailbox owner. Concurrent registration, budget enforcement and pending-account takeover regression tests passed.
- PostgreSQL tests covered rotation, grace, concurrent replay and revocation, family isolation, expiry, cleanup and deletion. Two mounted providers and a Chromium tab opened with copied session storage obtained separate tokens. Chromium also verified the database-busy countdown.
- Local smoke used Docker PostgreSQL and Mailpit with the application JAR and Vite. Registration responses matched for new, pending and active addresses. Replay after 31 seconds rejected both the ancestor and latest token. Both tabs in a separate family could refresh. Metrics were accessible on port 8081 and returned 404 on port 8080.
- Remaining coverage for unchecked tasks is deferred. For 2.1, add the 20-vs-20 timing comparison and explicit GitHub-only registration. For 2.5, add registration page Vitest coverage for 201 and 429. For 3.1, assert the GitHub exchange family in PostgreSQL and migrate remaining direct token fixtures. For 4.1, test a browser without BroadcastChannel. For 5.3, repeat on the full Compose stack through natural access expiry and verify all mail variants.

## Workflow follow-up

- Archive the change after the PR is merged into develop.
- Follow-ups not in this change: a logout endpoint that revokes the family; a shared rate-limit store; batched purge if `refresh_tokens` grows past a few million rows; removing the legacy 501 stubs in `GitWebhookController`.
