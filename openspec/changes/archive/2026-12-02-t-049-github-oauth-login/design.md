# Design

## Context

See proposal.md (Why) and the two specs for required behaviour. The current state that shapes the approach:

- **Auth is stateless.** `SecurityConfig` sets `SessionCreationPolicy.STATELESS` with CSRF disabled. `AuthService.createAuthResponse` mints access and refresh JWTs carrying `tv` (`token_version`). The SPA keeps them in `sessionStorage` (`AuthProvider.tsx`), and STOMP and PAT authentication build on the same user row.
- **Route protection.** `SecurityConfig` lists only `/api/v1/auth/me`, `workspaces/**`, `invitations/**` and `tokens/**` as authenticated. Everything else under `/api/v1/auth/**` is `permitAll`, so any new authenticated auth endpoint **must be added to that list**, otherwise it silently runs without a principal.
- **Patterns to copy.** `verification_tokens` already stores single-use, expiring SHA-256-digested tokens (types `EMAIL_VERIFICATION`, `PASSWORD_RESET`) with a purge job. `TurnstileService` shows how outbound HTTP is done here: a `RestClient` with connect and read timeouts and a Resilience4j `@CircuitBreaker`, with no retry for single-use inputs, tested against a local stub server.
- **Account deletion** (`AccountDeletionService.deleteAccount`) checks `passwordEncoder.matches(request.password(), user.getPasswordHash())`. `DeleteAccountRequest.password` is `@NotBlank`.
- **Invitation acceptance** (`WorkspaceInvitationService`, line 205) requires `user.getEmail().equalsIgnoreCase(invitation.getEmail())`.
- **Git & CI.** `GitWebhookIngestion.pullRequest` parses the PR payload but ignores `sender`. `GitDomainEventOutbox.Entry.event()` hard-codes `actorId = null` for PR events. Publication runs in a `REQUIRES_NEW` transaction with a 6 s timeout, and `gitci-impl` depends only on `common` and `gitci-api` today.
- **`/api` is same-origin.** The browser reaches the API through the same origin in every environment (Vite proxy locally, nginx in production). The GitHub redirect URI can therefore be `${FRONTEND_BASE_URL}/api/v1/auth/oauth/github/callback`.

## Goals / Non-Goals

**Goals:**
- Add GitHub sign-in without touching JWT format, refresh, STOMP, PAT or password flows.
- Keep the identity model provider-generic, so a later Google provider is a new enum value plus a client, not a schema redesign.
- Keep every GitHub call bounded and fail closed.
- Fill `actorId` with no change to event classes and no new events.

**Non-Goals:**
- Spring Security's `oauth2Login()` session-based machinery (see D1).
- Storing GitHub access or refresh tokens for later API use.
- Any change to `UserSummary` or to how other modules see users.

## Decisions

### D1. Hand-rolled authorization-code flow with PKCE instead of `spring-boot-starter-oauth2-client` `oauth2Login()`
`oauth2Login()` keeps the authorization request in the `HttpSession` and finishes with a session-based authentication success handler. Both conflict with the stateless chain, would need a second filter chain, and would still need custom code to mint our JWTs. The flow itself is small: build an authorize URL, exchange a code, then make two GET calls. Writing it as an `auth-impl` service (`GitHubOAuthClient` plus `GitHubSignInService`) matches the existing `TurnstileService` style, keeps tests simple (a stub server, no Spring Security OAuth test harness) and keeps the single filter chain.
*Alternative:* `oauth2-client` with a custom cookie-based `AuthorizationRequestRepository` and success handler. This works, but it means more framework surface to override than code to write.

### D2. Flow state in a DB table plus a browser-binding cookie
`POST /api/v1/auth/oauth/github/{authorize|link|reauth}` creates an `oauth_flows` row with the following fields:
- `state_hash`: the SHA-256 of the random 32-byte `state`.
- `intent`: `LOGIN`, `LINK` or `REAUTH`.
- `user_id`: null for `LOGIN`.
- `code_verifier`: the PKCE verifier. It is stored because GitHub needs it at exchange time. It lives for 10 minutes and is deleted when the flow is consumed.
- `binding_hash` and `expires_at`.

The response sets an `HttpOnly; Secure; SameSite=Lax; Path=/api/v1/auth/oauth/github` cookie holding a random binding nonce, and returns `{ authorizationUrl }`. The callback (`GET .../callback`) consumes the row atomically (`UPDATE ... SET consumed_at = now WHERE state_hash = ? AND consumed_at IS NULL AND expires_at > now`) and requires the cookie's hash to equal `binding_hash`. This prevents login CSRF, where a victim is made to finish an attacker's flow.
The start endpoints are POST and return JSON (not a 302) because `LINK` and `REAUTH` need the bearer token, which a browser redirect cannot carry. `LOGIN` uses the same shape for consistency.
`LINK` and `REAUTH` add `prompt=select_account`, so the user sees which GitHub account is being used.
*Alternative:* a stateless signed `state` (JWT). It cannot be made single-use without a store, and it would put the PKCE verifier in the URL.

### D3. Handoff code and re-auth grant reuse `verification_tokens`
Two new token types are added: `OAUTH_HANDOFF` (60 s) and `OAUTH_REAUTH` (5 min). Both are single use (`used_at`) and digested. They get the same purge job, repository and `ON DELETE CASCADE` as the existing types.
- **Handoff.** The callback sets an `HttpOnly; SameSite=Strict; Path=/api/v1/auth/oauth/exchange` cookie (`Secure` controlled by `GITHUB_OAUTH_SECURE_COOKIE`, default `true`) holding a random binding nonce, stores the `OAUTH_HANDOFF` digest as `SHA-256(code + "." + binding)`, and redirects to `${FRONTEND_BASE_URL}/oauth/github/callback#code=<raw>`. A fragment never reaches servers or `Referer`. The SPA clears it with `history.replaceState`, then calls `POST /api/v1/auth/oauth/exchange`, which requires the matching cookie, clears it, and returns `AuthResponse` from the same `createAuthResponse`. This prevents login CSRF (session swap) if a handoff URL is sent to another browser.
- **Re-auth.** Only accounts without a password (`password_hash IS NULL`) may use GitHub re-auth; `POST /api/v1/auth/oauth/github/reauth` rejects accounts with a password with `409 PASSWORD_REAUTH_REQUIRED`. The `REAUTH` callback checks that the GitHub user id equals the caller's linked identity, issues the grant and redirects to `/account#reauth=<raw>`. `DeleteAccountRequest` becomes `(password, reauthToken)` with a class-level "exactly one" constraint. Its `toString` masks both fields.
*Alternative:* return JWTs directly in the redirect. That is rejected by the spec (no JWT in any URL).

### D4. Account resolution order in the `LOGIN` callback
1. Identity `(GITHUB, githubUserId)` exists → sign in its user, then refresh `provider_login` and the verified-email set.
2. Otherwise compute verified emails from `GET /user/emails` (`verified = true`) and the primary verified email. If there are none → `GITHUB_EMAIL_UNVERIFIED`.
3. If any verified email equals an `ACTIVE` user's email → `GITHUB_ACCOUNT_LINK_REQUIRED`. Never link silently, because the existing account may belong to someone who registered that address with a password.
4. If the primary verified email equals a `PENDING_VERIFICATION` user → delete that user (cascade removes its verification tokens) in the same transaction. Nobody ever proved ownership, and keeping the row would let whoever set its password take the account over later.
5. Check the disposable-domain list (no MX lookup: GitHub has already proven the mailbox receives mail), then create an `ACTIVE` user with `email_verified_at = now`, `password_hash = NULL`, the name sanitised with `InputSanitizer` (falling back to the login) and `avatar_url` from GitHub. Insert the identity and its emails.

A unique violation on `users.email` or on the identity during step 5 (a concurrent first sign-in) is mapped to a retry of the resolution once, then to `OAUTH_STATE_INVALID`.

### D5. Schema (all tables owned by `auth`, except the outbox column)
Auth migration (next free number):
- `ALTER TABLE users ALTER COLUMN password_hash DROP NOT NULL`.
- `user_identities(id UUID PK, user_id UUID NOT NULL FK users ON DELETE CASCADE, provider VARCHAR(16) NOT NULL CHECK (provider IN ('GITHUB')), provider_user_id VARCHAR(64) NOT NULL, provider_login VARCHAR(64), linked_at, last_sign_in_at, UNIQUE(provider, provider_user_id), UNIQUE(user_id, provider))`.
- `user_identity_emails(identity_id UUID FK user_identities ON DELETE CASCADE, email VARCHAR(255), PRIMARY KEY(identity_id, email))`. These are normalised lower-case emails, replaced as a whole on every GitHub sign-in or link.
- `oauth_flows(...)` as in D2, plus an index on `expires_at` for purge.
- `verification_tokens` type check extended with `OAUTH_HANDOFF` and `OAUTH_REAUTH`.

Git & CI migration (next free number after the auth one, owned by `gitci`): `ALTER TABLE git_domain_event_outbox ADD COLUMN actor_github_id BIGINT NULL`.
Both are additive. No existing migration is edited.

### D6. Password-less users in existing code paths
- `AuthService.login`: if `password_hash` is null, throw the same `BadCredentialsException`. Still run a dummy BCrypt match first, so response time does not reveal whether the account has a password.
- `PasswordResetService`: unchanged. Resetting sets a hash, and the existing `tv` bump applies.
- `AccountDeletionService`: password path as today. Token path rejects requests when `password_hash` is non-null (`403 REAUTHENTICATION_FAILED`), and otherwise consumes the `OAUTH_REAUTH` grant (user match, unexpired, unused) inside the deletion transaction.
- Unlink (`DELETE /api/v1/auth/identities/github`): refused with `LAST_SIGN_IN_METHOD` while `password_hash IS NULL`. Otherwise it deletes the identity, revokes all personal access tokens for the user, increments `token_version` and, after commit, calls `SessionRevocationService` to close STOMP sessions (same path as T-008).
- Invitation acceptance: accept if the invited email equals `users.email` or exists in `user_identity_emails` for the user's identity.

### D7. Events and inter-module communication
- **No new or changed `DevFlowEvent`.** `GitPrOpenedEvent` and `GitPrMergedEvent` already carry `actorId` (producer Git & CI via the durable outbox; consumers Board activity, Board transitions and Notification, all after-commit). Only the value changes, from always null to sometimes set.
- **New `AuthApi` method (Pattern B, read-only):** `Optional<UUID> findUserIdByGitHubId(long githubUserId)`. `gitci-impl` gains `implementation(project(":auth-api"))`, which is allowed by the boundary matrix. Workspace membership uses the existing `AuthApi.isWorkspaceMember`.
  *Alternative:* a Pattern C request/decision event, as `CiFailureLogReader` uses for membership. That adds two event classes and a listener for a read-only lookup, and Pattern C is meant for write guards.
- **Account deletion:** `user.account_deleted` is unchanged. Identities cascade inside auth's own transaction.

### D8. Actor resolution in Git & CI
- **Ingest.** `GitWebhookIngestion.pullRequest` reads `sender.id` (a positive integer) and `sender.type`. For `type = "User"` it stores the id on the PR `Pending` row's `actor_github_id`. Bots, a missing sender or a malformed sender give null. The delivery is never rejected for this.
- **Publish.** The worker claims a batch, then resolves actors **outside** the publishing transaction (`outsideTransaction`, `NOT_SUPPORTED`). An exception inside auth's `@Transactional` read would otherwise mark the outbox transaction rollback-only and turn a lookup failure into a retry. It then builds the events with the resolved id (or null) and publishes as today. Resolution is per row, try/catch, with a short per-batch cache keyed by `(githubId, workspaceId)`.
- Resolving at publish time (not ingest) keeps the webhook transaction free of cross-module calls, and picks up links made while a row waited in the queue.
- **Board receipt idempotency.** Because `actorId` is resolved on every publish attempt and can change between retries (e.g., after a transient lookup error or a newly created link), Board's `GitTaskTransitionService.fingerprint(...)` omits `actorId` (using a constant null matching pre-T-049 receipts) so redelivery with a newly resolved actor is treated as an idempotent duplicate rather than `EVENT_CONFLICT`.

### D9. Frontend
- **`authApi.ts`:** `getProviders`, `startGitHub(intent)`, `exchangeHandoff`, `getSignInMethods`, `unlinkGitHub`. `accountApi.deleteAccount` accepts `{ password } | { reauthToken }`.
- **Pages.** `LoginPage` and `RegisterPage` show "Continue with GitHub" first, with the email form below, only when providers report it as enabled. A new `GitHubCallbackPage` at `/oauth/github/callback` reads the fragment, clears it, exchanges it through a new `AuthProvider.completeOAuthLogin` and navigates to the saved `returnTo` (stored before leaving, using the existing `returnTo.ts` validation).
- **`AccountPage`.** A "Connected accounts" section offers link and unlink, with unlink disabled and explained when there is no password. The delete dialog offers "Confirm with GitHub" when there is no password, and handles `#reauth=`.
- **Errors.** Errors arrive as `?error=<CODE>` on `/login` or `/account` and are mapped in `authErrorMessage.ts`. Unknown codes fall back to a generic message.

## Security

- **Authorization.** Add `/api/v1/auth/me/**`, `/api/v1/auth/identities/**`, `/api/v1/auth/oauth/github/link` and `/api/v1/auth/oauth/github/reauth` to the authenticated matcher list **before** the `/api/v1/auth/**` `permitAll`. An API test asserts 401 for each.
- **IDOR.** Every identity operation acts only on the principal's user id. There is no path parameter naming a user or identity.
- **Input validation.** The callback accepts only `code` (≤ 256 chars, `[A-Za-z0-9_-]`), `state` (base64url, 43 chars) and `error`. Anything else redirects with `OAUTH_STATE_INVALID` without contacting GitHub. GitHub responses are size-capped (64 KiB) and strictly parsed: id must be a positive long, emails go through `InputSanitizer.normalizeEmail` and are length-checked.
- **Open redirect.** Redirect targets are fixed paths on `FRONTEND_BASE_URL`. `returnTo` stays client-side and is validated by the existing helper.
- **Secrets.** The client secret comes from the environment only. GitHub tokens are held in memory for the duration of the callback. `toString` of DTOs masks codes and tokens.
- **Rate limits.** New `RateLimitProperties` entries: per-IP limits for `OAUTH_START` (authorize, link, reauth), `OAUTH_CALLBACK` and `OAUTH_EXCHANGE`. The existing per-user deletion limit covers the token path.
- **Re-auth strength.** GitHub has no `max_age` or forced-login parameter, so a GitHub re-auth proves control of the linked account in this browser right now, not a fresh password entry. See Risks.

## Observability

- **Metrics.** `devflow.auth.oauth{intent, outcome}`, where outcome is one of `signed_in`, `created`, `linked`, `link_required`, `email_unverified`, `state_invalid`, `cancelled`, `provider_unavailable`, `identity_in_use`. `devflow.auth.oauth.github.latency` is a timer around the GitHub calls. `devflow.gitci.actor_resolution{outcome = resolved | unlinked | not_member | bot | error}`.
- **Logs.** User id, intent and outcome, with emails masked by `LogMasking.maskEmail`. Never `code`, `state`, tokens, the GitHub login or the email list. In Git & CI, never the sender id.

## Resilience

- The `GitHubOAuthClient` `RestClient` uses a 2 s connect and 5 s read timeout and a `@CircuitBreaker(name = "github-oauth")` whose fallback raises `OAuthProviderUnavailableException`, which redirects with `OAUTH_PROVIDER_UNAVAILABLE`.
- The code exchange is **not retried**: the code is single use, the same reasoning as Turnstile. The two profile GETs are idempotent but are also not retried, to keep the callback under the user's patience budget. The user can simply click again.
- Password sign-in has no dependency on GitHub. Actor resolution failures degrade to `actorId = null` (D8).

## Risks / Trade-offs

- **GitHub re-auth is weaker than a password re-prompt** when the user has a live GitHub session. → The grant is single use, lasts 5 minutes, is bound to the linked GitHub id and goes through `prompt=select_account`. Deletion stays rate limited. This is accepted for a GitHub-only account, which has no other secret.
- **Deleting a pending account on collision (D4.4)** could surprise someone midway through email verification. → They never verified, so they cannot have data. If they own the mailbox they also own the GitHub-verified email, so it is the same person.
- **An email on GitHub changes after linking.** → The verified-email set is refreshed on every GitHub sign-in. Invitation matching uses the last snapshot, so an email removed from GitHub keeps matching until the next sign-in. This is acceptable because invitations still need the emailed token.
- **Hard dependency on one OAuth App per environment.** → The feature flag defaults to off, so local, CI and tests need no GitHub app. `docs/GITHUB_OAUTH_SETUP.md` and `.env.example` document the setup.
- **`gitci-impl` gains an `auth-api` dependency.** → The dependency is allowed by the matrix and read-only. `:verifyModuleBoundaries` keeps guarding against `-impl` coupling.

## Migration Plan

1. Merge with `GITHUB_OAUTH_ENABLED=false`. The migrations are additive and existing users are unaffected.
2. Register a GitHub OAuth App per environment. The callback is `https://<host>/api/v1/auth/oauth/github/callback`, plus `http://localhost:5173/...` for dev. Set the client id and secret, then flip the flag.
3. **Rollback.** Flip the flag off: the button disappears and endpoints answer 404. Already-created GitHub-only users cannot sign in until it is re-enabled, unless they set a password through forgot-password, which keeps working. Older code tolerates `password_hash = NULL`, because BCrypt matching a null hash returns false. Schema rollback is not needed.

## Open Questions

- Who owns the production GitHub OAuth App (personal account vs a DevFlow GitHub organization)? This changes only configuration.
