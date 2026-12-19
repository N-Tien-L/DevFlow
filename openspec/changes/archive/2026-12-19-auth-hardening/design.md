# Design: auth hardening

## Context

See proposal.md (Why). Current state that shapes the approach:

- **Registration:** `RegistrationService.register` runs Turnstile and the email-domain check before its transaction (no connection held during outbound calls). It then answers 409 `EMAIL_ALREADY_EXISTS` from `existsByEmail` or from the unique-constraint race. Verification mail goes through `VerificationEmailRequestedEvent`, an after-commit listener and the bounded `AuthMailExecutor`. `resendVerification` already answers identically for every address and uses the in-memory per-address bucket `resend-verification-per-email` (3 per hour). That bucket throws 429 when it is spent.
- **Tokens:** `JwtTokenProvider` signs HS256 access tokens (15 min) and refresh tokens (7 days). Both carry `sub`, `email`, `type` and `tv` (`users.token_version`), and neither has a `jti`. `AuthService.refreshToken` checks the signature, the type, that the user is active, and `tv`, then mints a new pair. Nothing is stored, so a refresh token can be used any number of times. `createAuthResponse` is shared by login and the GitHub handoff exchange.
- **SPA:** `AuthProvider` keeps the session in `sessionStorage`, so every tab has its own copy. Refreshes are de-duplicated within one tab (`refreshPromise`). A 4xx refresh signs the tab out. A 5xx or network failure keeps the session.
- **Deletion:** account deletion hard-deletes `users`. Verification tokens and personal access tokens cascade.
- **Errors:** auth errors come from `GlobalExceptionHandler`. Notification errors come from `NotificationExceptionHandler`, scoped to `NotificationController`. The e2e run listed the responses without `code`.

## Goals / Non-Goals

**Goals:**
- A registration request tells the caller nothing about the address, whether through status, body, timing or rate limits.
- A refresh token can be used once. A replay after the real client moved on ends the whole family. Retries caused by the network do not end it.
- The changes stay rollback-safe: the previous release can run against the new schema and accept tokens minted by this one.

**Non-Goals:**
- Server-side logout, cross-tab shared sessions, and access-token revocation lists. Access tokens stay stateless, and their revocation still relies on `tv` (T-008, T-050).
- Distributed rate limiting. The per-address bucket stays per instance; see Risks.

## Decisions

### Security revisions

Verification requires the mailbox owner to set a password with the single-use token. Registration alone cannot replace credentials. Resend silently skips exhausted address budgets with the same 202. Per-IP limits still return 429.
Refresh transactions lock the owner row before checking family state to serialize child issuance with replay revocation. Every mounted tab listens for probes, including after interactive login.

The refresh endpoint limits requests per IP (120 per minute by default) and successful child issuance per family (12 per minute). Family exhaustion returns 429 and rolls back rotation. Reuse outside grace still revokes the family. The client honors Retry-After for temporary hand-off failures within the default 30-second window.

### D1. One registration path, decided inside the transaction
`register` keeps its pre-transaction steps: Turnstile, normalization and domain check. Then it **always** runs `passwordEncoder.encode(password)` before opening the transaction, so every path pays the same BCrypt cost. Inside `transactionOperations.execute` it decides one outcome:

| Outcome | Work in the transaction | After commit |
|---|---|---|
| `CREATED` | insert user, issue verification token | verification email (existing event) |
| `EXISTING_PENDING` | if the per-address budget allows: invalidate active verification tokens, issue a new one | verification email |
| `EXISTING_ACTIVE` (verified or GitHub-only) | if the budget allows: publish `ExistingAccountRegistrationEmailRequestedEvent` | "account already exists" email |

- The response is built outside the transaction from constants: the normalized email, `PENDING_VERIFICATION` and `REGISTERED_MESSAGE`. It never comes from the entity.
- *Race:* a unique-constraint violation marks the transaction rollback-only, so the lambda must not swallow it. The lambda lets the exception propagate, and `register` catches `DataIntegrityViolationException` outside the transaction and returns the same 201 without mail. Another request just created that account and sent its mail.
- *Existing account untouched:* no path updates the password, name or status of an existing row. The hash computed for an existing address is discarded.
- *Alternative rejected:* updating the password of a pending account on re-registration. It would let anyone set the password of a victim's pending account that the victim then verifies.

### D2. Silent per-address budget
`RateLimiterService` gains `boolean tryConsume(policy, key)`, which does not throw. The existing `checkRateLimit` is built on it.

- Both existing-account outcomes consume from `resend-verification-per-email`, the bucket resend-verification uses. Anonymous requests can therefore send at most 3 emails per hour to one address, however they are triggered.
- When the bucket is spent, the mail is skipped and counted, and the response is unchanged.
- A `CREATED` registration does not consume the budget: the first verification email of a new account is the purpose of the request.
- The per-IP `register` limit, applied by the interceptor, still answers 429. It is the same for every address, so it reveals nothing.
- *Alternative rejected:* a 429 from the per-address bucket. Only an existing address can ever exhaust it, so the 429 itself would reveal the account.

### D3. `refresh_tokens` table (auth module)
A Flyway migration `V45__refresh_tokens.sql` (next free number after `V44`) creates the table:

| Column | Type | Notes |
|---|---|---|
| `id` | `UUID` PK | the token's `jti` |
| `family_id` | `UUID` NOT NULL | the first token's `id` for a new sign-in |
| `user_id` | `UUID` NOT NULL | FK `users(id)` ON DELETE CASCADE (same module) |
| `expires_at` | `TIMESTAMPTZ` NOT NULL | equals the JWT `exp` |
| `used_at` | `TIMESTAMPTZ` NULL | first successful use |
| `revoked_at` | `TIMESTAMPTZ` NULL | set on the whole family when reuse is detected |
| `created_at` | `TIMESTAMPTZ` NOT NULL DEFAULT now |

- Indexes: `(family_id)` for revocation, `(user_id)` for cascade, and `(expires_at)` for the purge.
- The raw token is never stored. The `jti` alone cannot be used without the signature.
- Ownership: auth. The table is added to DATABASE_DESIGN §3.1 and §6, and to ARCHITECTURE §6 (the data-layer ownership list).
- *Alternative rejected:* storing a hash of the whole token. The `jti` already identifies the token uniquely, and the signature proves the caller holds it.

### D4. Rotation algorithm
Refresh tokens get a `jti` (JJWT `id(...)`). Access tokens are unchanged and stay stateless, so the request path and the T-050 revocation cache are not touched.

`refreshToken` first validates outside any transaction: signature, expiry, `type=refresh`, and a `jti` must be present (D6). Then, in one `transactionOperations.execute`, it computes an outcome:

1. Load the user, and check that it is active and that `tv` matches.
2. `UPDATE refresh_tokens SET used_at = :now WHERE id = :jti AND user_id = :sub AND used_at IS NULL AND revoked_at IS NULL`.
3. If one row was updated, the outcome is `ROTATED`. Insert the child row (same family) and mint the pair.
4. If no row was updated, read the row:
   - no row, or a different user, or revoked: `REJECTED`
   - `used_at` within the grace window: `GRACE`. Insert a sibling row in the family and mint a pair.
   - otherwise: `REUSE`. `UPDATE … SET revoked_at = :now WHERE family_id = :family AND revoked_at IS NULL`.

- The transaction commits for every outcome. `refreshToken` then throws `InvalidTokenException` outside the transaction for `REJECTED` and `REUSE`. This is how the family revocation is committed even though the request fails, which an exception inside a `@Transactional` method would roll back.
- *Concurrency:* two simultaneous refreshes with the same token race on the conditional update. One gets `ROTATED`, the other finds `used_at` a few milliseconds old and gets `GRACE`. Neither is mistaken for theft.
- *Login and GitHub exchange:* `createAuthResponse` inserts a new family root (`family_id = id`) in its own short transaction.

### D5. Grace window: 30 s, configurable
`jwt.refresh-reuse-grace` (default `PT30S`, env `JWT_REFRESH_REUSE_GRACE`).

- 30 s covers the SPA's request timeout plus one retry, and a page reload while a refresh is in flight.
- Within the window, a stolen token replayed right after the real client's use yields one more pair in the family. That pair dies with the family at the next detected reuse. Auth0 ("reuse interval") and Okta ("grace period") accept the same trade.
- *Alternative rejected:* no grace window. A lost response would sign the user out on every device of that family, and `sessionStorage` makes reload-during-refresh a common case.

### D6. Pre-rotation tokens are rejected
A refresh token without a `jti` answers 401 `INVALID_TOKEN`, so every signed-in user signs in again once after the deploy.

- *Alternative rejected:* accepting such a token once and starting a family. With no row, "once" cannot be enforced, so the token would stay replayable until it expires. That is the gap this change closes.

### D7. Duplicated tab hand-off (SPA)
`sessionStorage` is copied when a tab is duplicated, so two tabs start with the same refresh token. On start-up with a restored session, `AuthProvider` opens `BroadcastChannel('devflow-session')` and posts `{type: 'probe', jti}`. The `jti` is read from the refresh token's payload; it is not a secret.

- A tab holding the same `jti` answers `held`.
- On `held`, the new tab refreshes at once and posts `forked`. The holder, on `forked` for its own `jti`, refreshes at once too. Both refreshes land within the grace window, one `ROTATED` and one `GRACE`, so the tabs end up with sibling tokens.
- No answer within 500 ms means no duplicate.
- The channel is feature-detected; without it the tab behaves as today.
- *Residual:* a frozen or discarded original tab cannot answer. When it wakes after the window, its refresh is detected as reuse and both tabs sign in again (spec scenario).
- *Alternative rejected:* moving the session to `localStorage` with Web Locks. That changes the session model (one session for all tabs, a longer exposure to XSS) and is a separate decision.

### D8. Purge job
`RefreshTokenCleanupJob`, modelled on `VerificationCleanupJob`, runs `@Scheduled(cron = "${devflow.auth.refresh-purge-cron:0 30 3 * * *}", zone = "UTC")` on the shared `devflow-scheduling` thread. It runs `DELETE FROM refresh_tokens WHERE expires_at < now()`.

- Used but unexpired rows are kept, because reuse detection needs them.
- Volume: about 96 rows per active tab per day (15-minute access tokens), kept for 7 days. A single DELETE suffices at this scale. A batched delete is the follow-up if the table grows past a few million rows.

### D9. Error codes
- `GlobalExceptionHandler` sets a code on every handler that lacks one:
  - `BadCredentialsException`: `INVALID_CREDENTIALS`
  - `InvalidTokenException`: `INVALID_TOKEN`
  - `MethodArgumentTypeMismatchException`: `INVALID_PARAMETER`
  - `HttpMessageNotReadableException`: `MALFORMED_REQUEST`
  - `AccessDeniedException`: `ACCESS_DENIED`
  - the remaining handlers, audited in the task
- `ResourceNotFoundException` gains a code argument (default `RESOURCE_NOT_FOUND`), and each throw site passes its own: `WORKSPACE_NOT_FOUND`, `ACCESS_TOKEN_NOT_FOUND`, `INVITATION_NOT_FOUND`, `USER_NOT_FOUND`.
- `NotificationExceptionHandler` on `develop` already maps parameter errors to `INVALID_NOTIFICATION_REQUEST`, 404 to `NOTIFICATION_NOT_FOUND`, 409 to `NOTIFICATION_PREFERENCES_CONFLICT`, 429 to `NOTIFICATION_RATE_LIMITED`, and fallback/500 to `NOTIFICATION_UNAVAILABLE` (preserve existing codes).
- Reuse and garbage tokens share the detail "Invalid or expired refresh token". The existing password-change detail stays, because it already follows a successful login on the user's side and helps the UX.
- The SPA adds the new codes to its error-code constants. Messages that branch on status keep working.

### Events, schema, security, observability, resilience
- **Events:** no new or changed `DevFlowEvent`. `ExistingAccountRegistrationEmailRequestedEvent` is an auth-internal application event, consumed after commit (`@TransactionalEventListener(AFTER_COMMIT)`) by a listener on `AuthMailExecutor`, like `VerificationEmailRequestedEvent`. No other module is involved.
- **Schema:** `refresh_tokens`, owned by auth (D3). The migration only adds a table, and its FK points inside the module.
- **Security:**
  - Registration: D1 and D2.
  - Refresh: the token is bound to its user by `user_id = sub` in the conditional update, so another user's `jti` gets `REJECTED`. Coarse codes per D9.
  - Validation: no new input fields.
  - The "account already exists" email links only to the SPA's login and forgot-password pages and contains no token.
- **Observability:**
  - `devflow.auth.refresh{outcome=rotated|grace|reuse_detected|rejected}`
  - `devflow.auth.registration{outcome=created|existing_pending|existing_active|budget_skipped|race}`
  - `REUSE` logs a WARN with the user id and family id. No token or email is ever logged; addresses are masked with `LogMasking`.
  - The registration counter reveals existing addresses through its counts if metrics are public. It ships only after T-050 has moved actuator to the internal port.
- **Resilience:**
  - Refresh and login now write to the database, so under pool exhaustion they answer 503 `DATABASE_BUSY` with `Retry-After` (T-050), and the SPA keeps the session on 5xx.
  - Mail stays asynchronous and bounded; a saturated pool drops the mail and counts it.
  - The purge job's failures are logged by the scheduler error handler and retried the next day.

## Risks / Trade-offs

- [Frozen original tab signs both tabs out after a duplicate] → The D7 hand-off covers live tabs. The residual is accepted and in the spec.
- [Everyone signs in again at deploy (D6)] → Announce it with the release. It happens once.
- [Per-address mail budget is per instance] → With N instances an address can get up to 3·N emails per hour. This is acceptable until the bucket moves to a shared store, the same follow-up as T-050 D9.
- [Insert versus no insert leaves a small timing difference on registration] → BCrypt dominates (about 100 ms against a few milliseconds of SQL). The spec bounds the difference by the hashing cost, and a test compares median timings.
- [One database write per refresh] → About one write per active tab every 15 minutes. That is negligible next to board traffic, and it uses the pool and 503 contract of T-050.
- [Refresh-token rows hold user ids] → They are deleted with the account (cascade) and purged at expiry.

## Migration Plan

1. Rebased onto `develop` (`82259ee`, T-050 already merged); migration number is `V45`.
2. Deploy. Flyway creates `refresh_tokens`. Existing refresh tokens fail with 401 `INVALID_TOKEN`, and the SPA shows the session-expired sign-in page.
3. Watch `devflow.auth.refresh{outcome=reuse_detected}`. A steady non-zero rate with no attack means the grace window is too short or the tab hand-off is failing.
4. Rollback: redeploy the previous release. It ignores the table and the `jti` claim, and accepts the tokens this release minted (same signature, `type` and `tv`), so nobody is signed out by the rollback. The table stays, because migrations are append-only.

## Open Questions

- Grace window length: start at 30 s and tune from the `grace` and `reuse_detected` counts after a week in production. The spec makes it configurable.
