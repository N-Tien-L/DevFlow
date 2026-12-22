# Tasks

Start with 1.1–1.3 and freeze schema, API, errors and locking order. Establish family identity and revocation in 4.1–4.3 before enforcing caller checks in 2.1–2.4. Integrate 3.1–3.4 under the same account lock. Keep activation disabled until both sign-in methods enforce MFA. Pair 5.1–5.3 with the frozen contracts and finish with 6.1–6.3.

## 1. Auth schema and legacy compatibility

- [x] 1.1 Add PostgreSQL upgrade tests starting from the existing refresh-token schema. Cover fresh schema setup, multiple surviving rotations, a purged family root, version-zero and ambiguous legacy cohorts, pre-revoked and expired records, same-owner constraints, and account-deletion cascades.
  - Force sweep failure and rollback. Assert a redacted failure signal without committed cleanup counts.
- [x] 1.2 Confirm the current migration history on `origin/develop` and add the next free append-only migration for T-072 ahead of T-070. Add MFA persistence and extend refresh-token metadata with ownership constraints and query indexes. Verify the PostgreSQL upgrade tests and confirm no baseline migration changed.
- [x] 1.3 Add expiry cleanup for abandoned MFA enrollment, challenge, and attempt state using an injected clock. Cover boundaries and failed sweeps through tests and verify the existing refresh expiry purge still preserves unexpired replay evidence.

## 2. TOTP enrollment and recovery codes

- [x] 2.1 Add H2 HTTP tests for owner-only settings, password and GitHub step-up, incorrect/foreign/expired proof, replaced enrollment, failed and duplicate confirmation, and recovery code replacement. Add clock-based TOTP interoperability and replay tests with published vectors and PostgreSQL tests for concurrent confirmation, code replacement, and rollback on persistence failure.
  - Test non-live caller rejection for MFA mutations on H2 and PostgreSQL. Assert exactly 10 codes at activation and replacement, one-time display and no MFA bypass after password reset or loss of all factors.
  - Test fresh 20-byte seed generation, entropy failure, Base32 and QR round trips, RFC vectors, retained keys, wrong owner and purpose, and no-store on setup and all code responses.
- [x] 2.2 Implement Auth-internal TOTP and recovery-code services with an injected clock, versioned authenticated encryption, hashed recovery verifiers, and single-transaction factor, replay and code state. Verify there is no plaintext in database state or error responses and that an invalid key configuration fails closed.
  - Generate an independent seed per setup with the platform CSPRNG and re-encrypt under the active purpose at confirmation.
- [x] 2.3 Implement MFA settings, password re-authentication, and the purpose-bound GitHub enrollment proof, keeping the current account-deletion proof isolated. Confirm the cookie, owner, provider identity, current account version and originating family checks in the H2 tests with the existing GitHub provider stub.
- [x] 2.4 Implement enrollment confirmation and recovery-code replacement. Verify successful activation revokes all prior browser families, setup and replacement responses expose codes once, retries cannot redisplay them, and old codes fail immediately after replacement.

## 3. Password and GitHub MFA sign-in

- [x] 3.1 Add backend API contracts for the unenrolled 200 and enrolled 202 outcomes, generic login and MFA errors, Turnstile and provider failure, challenge expiry and replay, account changes during a challenge, and rate limits. Add PostgreSQL concurrency cases for one challenge, one TOTP step across challenges, one recovery code across challenges, reset or unlink during exchange, and database failure during token issuance.
  - Exercise 5-minute expiry, attempts 5/6 and 10/11, rolling 15-minute recovery and concurrent last-slot claims across instances, methods and factors.
  - Assert no-store for challenges. Race activation against password login, GitHub exchange and refresh including grace in both lock orders on PostgreSQL. Assert challenge or rejection after activation and invalidation of earlier issuance.
- [x] 3.2 Route password login and GitHub handoff exchange through the same Auth-internal first-factor gate. Preserve existing non-MFA token payloads, GitHub handoff controls, and primary credential errors. Implement production Turnstile verification for password login, and verify the public routes cannot bypass the gate.
  - Recheck current MFA state and version under the activation lock at issuance.
- [x] 3.3 Implement challenge verification, shared account and per-challenge attempt accounting, and rollback-safe token issuance. Verify invalid signatures, inapplicable credential types, pre-reset grants, malformed input, spent factors and rate limits issue no session. Verify successful use spends the factor and challenge, and database-busy retries preserve rolled-back state.
  - Reserve both verification budgets atomically and reject over-limit requests before consuming any factor.
- [x] 3.4 Add correlation-aware, credential-redacted security audit logs, bounded metrics, and failure visibility for the MFA paths. Check output with fixed synthetic values and verify raw enrollment and authentication material does not appear in logs, traces or labels.
  - Distinguish committed cleanup counts from failed attempts.

## 4. Active family listing and revocation

- [x] 4.1 Add H2 API tests for owner-only pagination, malformed, unknown, inactive and foreign IDs, JWT-only authorization, legacy access JWT refresh, coarse metadata and self-revoke. Extend PostgreSQL rotation tests to cover revoke versus normal rotation, grace retry, replay revocation, reset, unlink and cleanup, including persistence failure before commit.
  - Verify immediate refresh and settings cutoff while ordinary access continues to JWT expiry. Missing device metadata alone must preserve eligible legacy sessions.
  - Test non-live signed caller families against session targets on H2 and PostgreSQL. Verify 401 before target lookup, legacy 409 and live-caller 404. Capture audit logs and metrics for remote revoke, self-revoke and rollback.
- [x] 4.2 Extend the shared token issuer and refresh paths to carry stable family metadata and issue the signed current-family claim. Implement owner-scoped bounded session listing and verify dated legacy and newly issued families stay identifiable after rotation and purge.
- [x] 4.3 Implement targeted revocation using the existing user lock and committed owner-scoped updates. Require a live current family for writes. Verify no target-family refresh succeeds after commit, even when a concurrent request issued a successor first. Verify unrelated families still refresh and all-account lifecycle operations remove affected rows from the list.
  - Check caller liveness before target lookup and publish success audit signals after commit only.

## 5. SPA login and account settings

- [x] 5.1 Add Vitest coverage for password and GitHub 200/202 handling, safe return, cancel/reload, TOTP and recovery modes, failed or expired challenge, and retained Tab/refresh behavior. Add account tests for setup and code display once, replacement after a lost confirmation, session listing and pagination, legacy refresh/retry, confirmation, remote revoke, self-revoke and database-busy states.
  - Assert zero refresh or replay on wrong and replayed confirmation or replacement codes and challenge 401s. Cover inactive caller sign-out, legacy upgrade and ordinary access expiry.
- [x] 5.2 Update the shared Auth API and password/GitHub pages to handle the typed challenge and preserve OAuth handoff cleanup. Wire existing Turnstile UI for password login when required. Verify login state and navigation change only after a token response and transient credentials stay in memory.
  - Preserve typed security errors before generic 401 handling and clear inactive sessions without retry.
- [x] 5.3 Add accessible MFA and active-session sections to Account. Render QR locally with manual setup, present recovery codes once, reconcile ambiguous changes, and show an explicit state for missing metadata. Verify the account flow with Vitest and a browser using password and GitHub test accounts.

## 6. Integration verification and review

- [x] 6.1 Run `./gradlew check` and `./gradlew :verifyModuleBoundaries` in `backend/`, including the PostgreSQL/Testcontainers auth suite. Run `npm run lint`, `npm test`, and `npm run build` in `frontend/`, and run `openspec validate t-072-mfa-and-session-management --strict`.
- [x] 6.2 Smoke-check upgraded and fresh local stacks for both sign-in methods, legacy rotation, cross-tab refresh, remote and self-revocation and key configuration failure. Check that the account UI and API deploy together and capture the rollout, rollback and T-072-before-T-070 evidence.
  - Verify a backup restore with retained keys before opening enrollment and check no-store headers through the serving proxy.
- [x] 6.3 Complete the auth differential security review and include evidence for authorization, rate budgets, concurrency, redaction, and key handling. In the separately authorized PR stage, open the PR against `develop` using the repository template and record the verification results and migration order.
