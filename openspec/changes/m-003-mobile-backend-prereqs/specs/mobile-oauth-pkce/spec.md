## ADDED Requirements

### Requirement: Native mobile GitHub sign-in uses PKCE S256 without SPA cookies
When GitHub sign-in is enabled, `POST /api/v1/auth/oauth/mobile/authorize` SHALL accept codeChallenge, codeChallengeMethod, redirectUri and state. Require S256 and exact allowlist matching (default devflow://oauth/github/callback), reject invalid input with 400 OAUTH_PKCE_INVALID and return 200 with authorizationUrl without setting cookies on success.

#### Scenario: Valid mobile authorize request
- **WHEN** a mobile client posts a 43-character base64url S256 `codeChallenge`, `codeChallengeMethod="S256"`, `redirectUri="devflow://oauth/github/callback"`, and a valid random `state`
- **THEN** the response is 200 with a GitHub `authorizationUrl` using the shared backend callback path, `Cache-Control: no-store`, and no `Set-Cookie` header

#### Scenario: Plain PKCE or disallowed redirect URI
- **WHEN** a client sends `codeChallengeMethod="plain"`, a malformed `codeChallenge` or `state`, or a `redirectUri` not in the exact allowlist
- **THEN** the response is 400 with code `OAUTH_PKCE_INVALID` and no flow row is persisted

#### Scenario: Feature disabled
- **WHEN** GitHub sign-in is disabled (`devflow.oauth.github.enabled=false`)
- **THEN** `POST /api/v1/auth/oauth/mobile/authorize` and `POST /api/v1/auth/oauth/mobile/exchange` respond with 404

### Requirement: Shared callback redirects mobile flows to strict app deep-link
The shared callback SHALL recheck the stored mobile redirect URI, skip browser binding for mobile flows and redirect with 302, no-referrer, no-store and no cookies. Return code or error with client state when available. Never include credentials or email.

#### Scenario: Successful mobile callback
- **WHEN** GitHub redirects back with a valid code and server `state` belonging to a live `MOBILE` flow
- **THEN** the server issues a 60-second single-use `OAUTH_MOBILE_HANDOFF` token bound to `pkce_code_challenge` and responds `302` to `devflow://oauth/github/callback?code=<handoff>&state=<clientState>` with no `Set-Cookie` header

#### Scenario: Email collision with an existing password account
- **WHEN** an unlinked GitHub account's verified email matches an active password account during a `MOBILE` flow
- **THEN** nobody is signed in and the server responds `302` to `devflow://oauth/github/callback?error=GITHUB_ACCOUNT_LINK_REQUIRED&state=<clientState>`

### Requirement: Mobile handoff exchange validates PKCE verifier and is isolated from web handoffs
`POST /api/v1/auth/oauth/mobile/exchange` SHALL reject malformed verifiers with 400 OAUTH_PKCE_INVALID and consume the mobile-only handoff once under the owner lock using BASE64URL(SHA-256(codeVerifier)). Web and mobile grants SHALL remain isolated.

#### Scenario: Enrolled user
- **WHEN** a valid mobile exchange resolves to an MFA-enabled account
- **THEN** return 202 with a challenge and no tokens until MFA succeeds

#### Scenario: Valid mobile exchange
- **WHEN** a client supplies a fresh code and matching verifier for an account without MFA
- **THEN** the response is 200 with `AuthResponse`, `Cache-Control: no-store`, and no cookies

#### Scenario: Wrong verifier, reused code, or expired code
- **WHEN** a client posts a wrong `codeVerifier`, replays an already consumed `code`, or waits past the 60-second TTL
- **THEN** the response is 400 with code `OAUTH_HANDOFF_INVALID` and no tokens are issued

#### Scenario: Cross-channel handoff replay
- **WHEN** a mobile handoff code is submitted to web `POST /api/v1/auth/oauth/exchange` (even with a forged cookie matching the public challenge)
- **THEN** the response is 400 with code `OAUTH_HANDOFF_INVALID`
