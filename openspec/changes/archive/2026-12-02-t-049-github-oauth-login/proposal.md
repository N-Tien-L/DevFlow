# Proposal

- **Author:** Tien Lam (@tienlam15)
- **Trello:** [T-049: GitHub OAuth login (GitHub-first, keep email+password) and verified GitHub identity linking](https://trello.com/c/XhfGZqQB)

## Why

DevFlow's primary users are developers, and every one of them already has a GitHub account, yet the only way in is email + password with OTP verification. GitHub sign-in removes that friction for developers. It also gives DevFlow a **verified GitHub identity per user**, which Git & CI needs today. Every `git.pr_opened` / `git.pr_merged` event still carries `actorId = null` "until verified GitHub identity mapping exists" (ARCHITECTURE.md section 4). Because of that, Notification cannot skip notifying the person who merged their own PR.

Email + password stays. PMs, designers and invited stakeholders often have no GitHub account. The registration hardening required by PRODUCT_SPEC section 3 (verification, Turnstile, MX checks) remains in place for them. This is option C from the team discussion: GitHub first, password kept.

Acceptance criteria from the card:
- The login page has a "Continue with GitHub" button; email + password sign-in works as before.
- The first GitHub sign-in with a verified email creates an ACTIVE account without OTP; the backend issues DevFlow's own JWTs, and no JWT appears in a URL.
- A GitHub email that matches an existing password account is not linked automatically; the user must sign in with the password and then use Link GitHub in Settings.
- Link and unlink GitHub in Settings; the last sign-in method cannot be unlinked; unlinking increments `token_version`.
- Accepting a workspace invitation matches any verified GitHub email of the user.
- A GitHub-only user can delete their account after re-authenticating through GitHub.
- AuthApi returns the DevFlow userId for a GitHub user id; Git & CI sets `actorId` on `git.pr_opened` / `git.pr_merged` when a link exists.
- Backend and frontend tests, `./gradlew check`, `npm run build/lint/test` and `openspec validate` pass.

## What Changes

- **GitHub sign-in.** A new OAuth 2.0 authorization-code flow (with PKCE and single-use state) against GitHub. The backend exchanges the code, reads the GitHub profile and verified emails, then discards the GitHub access token. The SPA receives a short-lived, single-use handoff code and exchanges it for the usual DevFlow access/refresh JWTs. JWT, refresh, STOMP and PAT handling are unchanged.
- **Account creation from GitHub.** A first sign-in creates an `ACTIVE` user from GitHub's primary verified email, display name and avatar. No password, no OTP and no Turnstile are involved, since GitHub already verified the email. The sign-in is refused if GitHub reports no verified email.
- **No silent linking.** If a verified GitHub email belongs to an existing active account, the sign-in is refused with `GITHUB_ACCOUNT_LINK_REQUIRED`. Linking only happens from an authenticated session.
- **Connected accounts in Settings.** Authenticated users can link and unlink one GitHub account. Unlinking the last sign-in method is refused. Unlinking bumps `token_version` and closes STOMP sessions, reusing T-008's revocation path.
- **Password-less accounts.** `users.password_hash` becomes nullable. Password login for such a user fails with the usual generic error. "Forgot password" lets them add a password.
- **Invitation acceptance.** An invitation can be accepted when its email equals the account email **or** any verified email of the linked GitHub identity.
- **Re-authentication without a password.** Account deletion accepts either the current password or a single-use re-authentication grant obtained by a fresh GitHub round trip with the linked account. `DeleteAccountRequest` gains an optional `reauthToken`. **Not breaking:** `password`-only requests keep working.
- **Discoverability.** `GET /api/v1/auth/providers` tells the SPA whether GitHub sign-in is enabled. When disabled (the default for local, CI and tests), the button is hidden and every OAuth endpoint answers 404.
- **Git actor attribution.** Git & CI records the webhook `sender.id` on PR outbox rows and resolves it to a DevFlow user through `AuthApi` when it publishes `git.pr_opened` / `git.pr_merged`. Bots and unlinked GitHub users keep `actorId = null`.

## Capabilities

### New Capabilities
- `github-identity`: signing in and registering with GitHub, linking and unlinking a GitHub identity, password-less accounts, invitation email matching against verified GitHub emails, GitHub re-authentication for sensitive actions, and the provider-discovery endpoint.
- `git-actor-attribution`: how Git & CI maps the GitHub actor of a PR event to a DevFlow user and fills `actorId` on `git.pr_opened` / `git.pr_merged`.

### Modified Capabilities
_None._ `openspec/specs/` only holds `mcp-server`, which this change does not touch. Password login, registration and T-009 account deletion have no spec files yet; their existing behaviour is preserved and the new behaviour is specified under `github-identity`.

## Impact

**Modules and owners** (AGENTS.md 1.1):
- `auth` (Tien): OAuth flow, `user_identities`, linking, re-auth grants, `AuthApi.findUserIdByGitHubId`, invitation matching, deletion re-auth. This is the bulk of the work.
- `frontend` (Tien): GitHub button on Login/Register, `/oauth/github/callback` page, Connected accounts section on `/account`, GitHub re-auth in the delete-account dialog.
- `gitci` (Xuan, coordinated): `sender.id` captured on the PR outbox row, resolution through `AuthApi` at publish time, a new `auth-api` dependency in `gitci-impl` (allowed: impl → other api). Xuan reviews this part.
- `common`: no new events; `GitPrOpenedEvent` / `GitPrMergedEvent` already carry `actorId`.

**APIs:** new `/api/v1/auth/providers`, `/api/v1/auth/oauth/github/{authorize,callback,exchange,link,reauth}`, `GET /api/v1/auth/me/sign-in-methods`, `DELETE /api/v1/auth/identities/github`. `DELETE /api/v1/auth/me` accepts `reauthToken`. `UserSummary` (shared with other modules through `AuthApi`) is not changed.

**Schema:** one auth-owned migration (identities, identity emails, OAuth flow state, nullable `password_hash`) and one gitci-owned migration (`actor_github_id` on `git_domain_event_outbox`).

**Configuration:** `GITHUB_OAUTH_ENABLED` (default `false`), `GITHUB_OAUTH_CLIENT_ID`, `GITHUB_OAUTH_CLIENT_SECRET`. The redirect URI is derived from the existing `FRONTEND_BASE_URL`, because `/api` is proxied on the same origin by Vite and nginx. Enabling OAuth without credentials fails startup, the same as Turnstile. A GitHub OAuth App must be registered per environment.

**Docs:** ARCHITECTURE.md (security table, Git notification attribution note), DATABASE_DESIGN.md (new tables, `password_hash`), `.env.example`, PRODUCT_SPEC section 3 accounts line.

**Out of scope:**
- Google or other OAuth providers. The identity table is provider-generic, so adding one later is additive.
- GitHub App installation, repository picker, or any repository-level GitHub permission. Sign-in requests only `read:user user:email`.
- Removing password sign-in or the existing registration hardening.
- Mapping `git.commit_linked` authors (a commit author is not a verified GitHub account).
- Linking more than one GitHub account per user, or one GitHub account to several users.
