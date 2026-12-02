# T-049 Differential Security Review

- **Scope:** working tree vs `origin/develop` (27d766a). Covers backend `auth-api`, `auth-impl`, `gitci-impl`, the `board-impl` fingerprint, migrations V21 and V22, the frontend auth/OAuth files and `frontend/nginx.conf`.
- **Strategy:** FOCUSED (medium change, about 60 files). Every auth and OAuth path got a deep read. Docs and the UI got a surface scan.
- **Inputs:** a fresh-context `devflow-reviewer` pass (findings W1–W5, N1–N6), then this differential pass on the same diff.

## Risk classification

| Area | Risk | Why |
|---|---|---|
| `oauth/*`, `GitHubOAuthController`, `SecurityConfig` | HIGH | New public authentication entry point and token issuance |
| `AccountDeletionService`, `DeleteAccountRequest` | HIGH | Re-authentication for an irreversible action was changed |
| `UserEntity.password_hash` nullable, `AuthService.login` | HIGH | Removes the "every account has a password" invariant |
| `WorkspaceInvitationService` | MEDIUM | Email matching for authorization was broadened |
| `GitDomainEventOutbox`, `GitActorResolver`, `GitWebhookIngestion` | MEDIUM | Cross-module read, event payload value changes |
| Frontend callback, account and delete pages | MEDIUM | Secrets travel in URL fragments |
| Docs, Postman, config | LOW | |

## Removed or relaxed security code (baseline check)

| Change | Verdict |
|---|---|
| `password_hash NOT NULL` dropped | Safe. `login` matches a dummy BCrypt hash then gives the generic error. `UserPrincipal` tolerates null. Deletion never calls `matches(…, null)`. Reset sets a hash. |
| `DeleteAccountRequest.password @NotBlank` removed | Replaced by the class-level `@AssertTrue` "exactly one". Blank counts as absent. |
| Invitation `email.equalsIgnoreCase` | Extended, not removed. The extra match is limited to GitHub-**verified** emails of the caller's own identity. |
| `SecurityConfig` | Tightened only: new authenticated matchers come before `permitAll`. |
| Board `fingerprint(...)` dropped `actorId` | See F1. The fingerprint is byte-identical to the pre-T-049 shape. |

## Findings and resolution

| ID | Severity | Finding | Status |
|---|---|---|---|
| F1 | HIGH (availability) | Board's Git receipt fingerprint included `actorId`. Git & CI now resolves the actor on every publish attempt. A retried outbox row whose actor resolves differently (an earlier lookup error, or a link made in between) hit `EVENT_CONFLICT` again and again, and the row dead-lettered. | **Fixed.** The fingerprint now uses a constant null, matching receipts written before T-049. Regression test: `GitTaskTransitionIntegrationTest.redeliveryWithANewlyResolvedActorIsADuplicateNotAConflict`. |
| W2 | MEDIUM | The handoff code was not bound to the browser, so login CSRF (session swap) was possible by sending someone `…/oauth/github/callback#code=`. | **Fixed.** The handoff is stored as `SHA-256(code.binding)`. The binding lives in an HttpOnly `SameSite=Strict` cookie scoped to `/api/v1/auth/oauth/exchange`. Test: `handoffSetsAStrictCookieAndCannotBeExchangedInAnotherBrowser`. |
| W3 | MEDIUM | Unlinking did not revoke personal access tokens. | **Fixed.** `revokeAllForUser` is called on unlink. Test: `unlinkRevokesPersonalAccessTokens`. |
| W4 | MEDIUM | GitHub re-auth was accepted for accounts that have a password (design D3 limits it to GitHub-only accounts). | **Fixed.** `startReauth` returns 409 `PASSWORD_REAUTH_REQUIRED`, and deletion refuses `reauthToken` while a password is set. Test: `accountsWithAPasswordCannotUseGitHubReauth`. |
| W5 | LOW | nginx access log recorded the callback `code`/`state`. | **Fixed.** `access_log off` for that location. |
| W1 | MEDIUM | Linking GitHub needs only a session. A stolen session can attach the attacker's GitHub, and that link survives a password reset. | **Accepted as is** (owner decision, option 3; see below). |
| N1–N4, N6 | NIT | Flag-off 401 vs 404 on link/reauth; a second tab overwrites the binding cookie; a link race maps to `IDENTITY_IN_USE`; `redirectToProvider` accepts http; README wording. | Accepted as is. |
| N5 | NIT | Metric javadoc was incomplete. | Fixed. |

## Adversarial notes on the final code

- **Login CSRF:** the flow cookie is checked at the callback, and the handoff cookie is checked at the exchange. Both are HttpOnly. The state is consumed before the cookie check, so a leaked state is spent.
- **Replay:** the flow, handoff and re-auth grant are all single use through atomic `UPDATE … WHERE consumed/used IS NULL`, and all have short TTLs.
- **Account takeover by email:** an unlinked GitHub account whose verified email matches an ACTIVE account gets `GITHUB_ACCOUNT_LINK_REQUIRED`. A PENDING collision is replaced only for the *primary* email, after the disposable check.
- **IDOR:** no endpoint takes a user or identity id. LINK and REAUTH take the user from the server-side flow row.
- **Open redirect:** every redirect is `FRONTEND_BASE_URL` plus a fixed path. `returnTo` stays client-side and is sanitized.
- **Secrets in logs:** a log-capture test asserts that no code, state, binding, handoff, JWT, email or GitHub login appears in logs. Git & CI logs only the exception class.
- **GitHub as a dependency:** the client has 2 s/5 s timeouts, a 64 KiB cap, no redirects and a circuit breaker. Nothing is retried, and every failure fails closed.

## Decision (W1): accepted as is

The owner chose option 3. Options considered:
1. Require the current password, or a re-auth grant for password-less users, on `POST /oauth/github/link` (spec and contract change, plus a frontend prompt).
2. Remove GitHub identities when a password is reset, and/or email the user when GitHub is linked.
3. **Chosen.** Accept as is: the same exposure exists today for PAT creation with a stolen session.

## Coverage and limits

- All changed backend files were read. The frontend got a targeted read of the callback page, the URL helpers and the API client.
- No live GitHub round trip was made (task 10.3 is manual).
- Multi-instance behaviour was not analysed beyond the existing T-008 single-instance note.
