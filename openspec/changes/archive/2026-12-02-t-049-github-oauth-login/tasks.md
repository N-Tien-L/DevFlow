# Tasks

## 1. Schema (D3, D5)

- [x] 1.1 Write a Testcontainers test asserting that the auth migration does all of the following:
  - Makes `users.password_hash` nullable.
  - Creates `user_identities` with both unique constraints, the provider CHECK and the cascade from `users`.
  - Creates `user_identity_emails` (PK `(identity_id, email)`, cascade).
  - Creates `oauth_flows` with its `expires_at` index.
  - Extends the `verification_tokens` type CHECK with `OAUTH_HANDOFF` and `OAUTH_REAUTH`.

  Verify it fails before the migration exists.
- [x] 1.2 Add the auth migration as the next free number on `origin/develop`, plus `UserIdentityEntity`, `UserIdentityEmail` (element collection or entity), `OAuthFlowEntity`, the two new `VerificationTokenType` values and their repositories in `auth-impl`. Verify 1.1 passes and the app starts with `ddl-auto: validate`.
- [x] 1.3 Extend `VerificationCleanupJob` to purge expired or consumed `oauth_flows`. Verify with a unit test that expired rows are removed and live ones kept.
- [x] 1.4 Update `docs/DATABASE_DESIGN.md` and `DATABASE_DESIGN_VI.md`: the new tables, nullable `password_hash` and the new token types. Verify the table list matches the migration.

## 2. GitHub client and configuration (D1, Resilience)

- [x] 2.1 Write `GitHubOAuthClientTest` against a local stub server (same style as `TurnstileServiceTest`), covering:
  - Code exchange with the PKCE verifier.
  - `/user` and `/user/emails` parsing, verified emails only, primary selection.
  - Non-positive or oversized responses rejected.
  - Timeout and HTTP 5xx → `OAuthProviderUnavailableException`, with no retry on the exchange.
  - An open circuit fails fast.
- [x] 2.2 Implement `GitHubOAuthProperties` (`enabled` default false, client id and secret, URLs overridable for tests) and fail-closed startup validation. Implement `GitHubOAuthClient` with timeouts, a 64 KiB cap and the `github-oauth` circuit breaker. Verify 2.1 passes, plus a context test that `enabled=true` without credentials fails startup.
- [x] 2.3 Add the config to `application.yml`, `.env.example` and `docker-compose.yml` (flag off), with a short setup note covering OAuth App registration and callback URLs in `docs/GITHUB_OAUTH_SETUP.md` (the repo has no root README). Verify `docker compose config` renders.

## 3. Flow endpoints: start, callback, exchange (D2, D3, Security)

- [x] 3.1 Write H2 API tests with a stub GitHub, covering:
  - `GET /providers` enabled and disabled.
  - All OAuth endpoints return 404 when disabled.
  - `authorize` returns a URL with state, PKCE S256, scopes `read:user user:email`, and sets the binding cookie.
  - The callback rejects unknown, used or expired state, a missing or wrong binding cookie, malformed `code`/`state`, and `error=access_denied` (each redirects with the spec's code).
  - The handoff fragment redirect contains no JWT.
  - `exchange` succeeds once, then fails with 400 `OAUTH_HANDOFF_INVALID`, and fails again after 60 s.
  - Rate limits answer 429 with `Retry-After`.
- [x] 3.2 Implement `OAuthFlowService` (create and atomically consume flows, binding cookie) and `GitHubOAuthController` (`/providers`, `/oauth/github/authorize`, `/callback`, `/exchange`). Register the new rate-limit entries in `WebMvcConfig` and `RateLimitProperties`. Verify 3.1 passes.
- [x] 3.3 Add `/api/v1/auth/me/**`, `/api/v1/auth/identities/**`, `/oauth/github/link` and `/oauth/github/reauth` to the authenticated matchers in `SecurityConfig`. Add a test asserting 401 without a token for each. Verify the test fails before the matcher change.

## 4. Account resolution and password-less accounts (D4, D6)

- [x] 4.1 Write tests for `GitHubSignInService`, one per spec scenario:
  - A new user is created ACTIVE with null password, `email_verified_at` set and the identity plus emails stored.
  - A linked user signs in after an email change.
  - A linked user with no verified emails left still signs in and the email set is emptied.
  - No verified email → `GITHUB_EMAIL_UNVERIFIED`.
  - Disposable domain → `EMAIL_DOMAIN_REJECTED`.
  - Collision with an ACTIVE account → `GITHUB_ACCOUNT_LINK_REQUIRED`, with nothing linked.
  - Collision with a PENDING account → it is replaced.
  - Concurrent first sign-ins create a single user.
  - An HTML-only GitHub name falls back to the login.
- [x] 4.2 Implement `GitHubSignInService` and wire the `LOGIN` callback to it. Verify 4.1 passes.
- [x] 4.3 Write tests and then change `AuthService.login`: a null `password_hash` → generic invalid credentials, with the dummy BCrypt match kept. Verify that forgot/reset password lets a GitHub-only user add a password and keep the link.
- [x] 4.4 Add `devflow.auth.oauth{intent,outcome}` and the GitHub latency timer to `AuthMetrics`, with masked logging. Verify with a test that asserts counters per outcome, and that a log-capture test finds no code, state, token or raw email in logs.

## 5. Linking, unlinking and sign-in methods (D6)

- [x] 5.1 Write API tests covering:
  - `POST /oauth/github/link` → callback links, and redirects to `/account` with success.
  - GitHub account linked to another user → `GITHUB_IDENTITY_IN_USE`.
  - Already linked → 409 `GITHUB_ALREADY_LINKED`.
  - `DELETE /identities/github` → 204 with a password, and old access and refresh tokens rejected.
  - No password → 409 `LAST_SIGN_IN_METHOD`.
  - Nothing linked → 404.
  - `GET /me/sign-in-methods` returns only the caller's `hasPassword` and GitHub login (no emails).
- [x] 5.2 Implement link (the `LINK` intent in the callback) and unlink with the `token_version` bump and after-commit STOMP close through `SessionRevocationService`. Implement the sign-in-methods endpoint. Verify 5.1 passes.

## 6. Invitations and account deletion (D3, D6)

- [x] 6.1 Write tests:
  - Invitation acceptance succeeds for a verified GitHub email that differs from the account email.
  - An unverified or unrelated email still gets 403 email mismatch.
- [x] 6.2 Update `WorkspaceInvitationService` acceptance to also match `user_identity_emails`. Verify 6.1 passes and the existing invitation tests stay green.
- [x] 6.3 Write tests:
  - `REAUTH` with the linked GitHub account issues a grant.
  - A different GitHub account → `REAUTHENTICATION_FAILED`.
  - `DELETE /me` with `reauthToken` deletes the account.
  - An expired, reused or foreign token → 403.
  - Both or neither field → 400.
  - A password-only request still works.
  - Deletion removes the identity, and a re-sign-up with the same GitHub account creates a new user.
  - Refused deletion keeps the identity.
- [x] 6.4 Change `DeleteAccountRequest` to `(password, reauthToken)` with an exactly-one constraint and masked `toString`. Add the `/oauth/github/reauth` start endpoint and update `AccountDeletionService`. Verify 6.3 passes along with the existing T-009 tests.

## 7. Git actor attribution (D7, D8; owner: Xuan reviews)

- [x] 7.1 Write tests for `AuthApi.findUserIdByGitHubId`: a linked id returns the user, an unknown id returns empty. Then add the method to `AuthApi` and implement it in `AuthService`. Verify the tests pass.
- [x] 7.2 Write a Testcontainers test for the gitci migration (`git_domain_event_outbox.actor_github_id BIGINT NULL`). Add the migration as the next free number after the auth one. Verify the test passes.
- [x] 7.3 Write `GitWebhookIngestion` tests: a `sender.type=User` id is stored on PR outbox rows; Bot, missing or non-numeric sender → null, with the delivery still accepted; commit rows → null. Implement the parsing. Verify the tests pass.
- [x] 7.4 Write outbox publishing tests covering:
  - Linked member → `actorId` set on `git.pr_opened` / `git.pr_merged`.
  - Merger ≠ author → the merger is used.
  - Unlinked, non-member or bot → null.
  - A link created after ingest is picked up.
  - A lookup exception → published once with null and `actor_resolution{outcome=error}` incremented, with no rollback or duplicate.
  - The payload carries no GitHub id.
- [x] 7.5 Implement resolution outside the publishing transaction with a per-batch cache. Add `implementation(project(":auth-api"))` to `gitci-impl`. Verify 7.4 passes and `./gradlew :verifyModuleBoundaries` is green.
- [x] 7.6 Add an integration test: Notification does not notify a linked member about their own merge, but does notify other assignees. Update the "Git notification attribution" note in `docs/ARCHITECTURE.md` and `ARCHITECTURE_VI.md`. Verify the test passes.

## 8. Frontend (D9)

- [x] 8.1 Write vitest tests for the new `authApi.ts` functions (`getProviders`, `startGitHub`, `exchangeHandoff`, `getSignInMethods`, `unlinkGitHub`) and for `accountApi.deleteAccount` with `reauthToken`, including ProblemDetail error codes. Implement them. Verify the tests pass.
- [x] 8.2 Write tests, then implement the GitHub button on `LoginPage` and `RegisterPage`:
  - Shown first only when enabled, hidden when disabled.
  - Starting the flow stores `returnTo`.
  - `?error=` codes render messages through `authErrorMessage.ts`.

  Verify the tests pass.
- [x] 8.3 Write tests, then implement `GitHubCallbackPage` at `/oauth/github/callback` and `AuthProvider.completeOAuthLogin`:
  - The fragment is read and cleared.
  - A successful exchange navigates to `returnTo`.
  - A missing or failed code goes back to `/login` with a message.

  Verify the tests pass.
- [x] 8.4 Write tests, then implement the "Connected accounts" section on `AccountPage`:
  - Link, and unlink with confirmation.
  - Unlink disabled with an explanation when there is no password.
  - Error codes.

  Verify the tests pass.
- [x] 8.5 Write tests, then implement GitHub re-auth in the delete-account dialog for password-less users (`#reauth=` handling, then submitting `reauthToken`). Verify the tests pass.

## 9. Docs

- [x] 9.1 Update the security table in `docs/ARCHITECTURE.md` and `ARCHITECTURE_VI.md` (GitHub sign-in, the flow, re-auth limitation), the accounts line in `docs/PRODUCT_SPEC.md` and `PRODUCT_SPEC_VI.md`, and the Postman collection with the new endpoints. Verify every documented endpoint and config variable exists in code.

## 10. Verification and PR

- [x] 10.1 Run `./gradlew check` (including `:verifyModuleBoundaries`) in `backend/` and confirm it passes.
- [x] 10.2 Run `npm run lint`, `npm test` and `npm run build` in `frontend/` and confirm they pass with zero TypeScript errors.
- [x] 10.3 Manual end-to-end with a real GitHub OAuth App on localhost:
  - Sign up with GitHub.
  - Sign out and sign in again.
  - A collision with a password account shows the link-required message.
  - Link from `/account`, then unlink.
  - A GitHub-only account is deleted through re-auth.
  - A PR merged by a linked member produces no self-notification.

  Record the results in the PR.
- [x] 10.4 Run `openspec validate t-049-github-oauth-login --strict` and confirm it passes.
- [x] 10.5 Open a PR `[T-049] Add GitHub sign-in and verified GitHub identity linking` with `gh pr create --base develop`. Request Xuan's review for group 7, and move the Trello card to In Review with the PR link.

## Workflow follow-up

- Archive the change only after the PR is merged into develop.
