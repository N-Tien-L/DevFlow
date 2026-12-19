# Proposal

## Why

DevFlow's upcoming React Native / Expo mobile application (`DevFlow-mobile`, Phase 2 tickets `M-004`, `M-005`, `M-006`) needs native-safe authentication, session management, push notification delivery with Quiet Hours/DND, workspace-wide mute controls, inbox deletion, invitation previews, and WebSocket/Turnstile compatibility without weakening existing web SPA security guarantees.

On `origin/develop` (`258e106`), the backend currently has:
1. **Browser-cookie-only GitHub OAuth (`T-049`):** `POST /api/v1/auth/oauth/github/authorize` sets `HttpOnly` `SameSite=Lax` binding cookies and `GET /api/v1/auth/oauth/github/callback` sets `SameSite=Strict` handoff cookies and redirects exclusively to `FRONTEND_BASE_URL` fragments. Native mobile apps running inside `ASWebAuthenticationSession` / Chrome Custom Tabs cannot share those cookies with `fetch()` calls.
2. T-072 already lists and revokes individual browser sessions. Mobile needs logout, password and profile changes, and revocation of other families.
3. **Missing invitation preview (`SCR-08`):** `WorkspaceController` only has authenticated `POST /api/v1/auth/invitations/accept`. Unauthenticated or pre-acceptance users following a `devflow://` invitation deep-link have no read-only endpoint to display workspace name, invited role, inviter display name, and expiry.
4. **No mobile push delivery, Quiet Hours/DND, notification deletion, or workspace mute (`SCR-09..11`, `MOD-06`):** `notification` currently supports in-app, STOMP, email (immediate/daily digest), and workspace chat webhooks, with `BOARD`/`TASK` mutes only and no `DELETE /api/v1/notifications/{id}`.
5. **Unverified native STOMP handshake and Turnstile WebView hostname checks:** `WebSocketConfig` configures explicit browser `allowedOrigins` on `/ws`, and `TurnstileService` does not yet support validating an optional configured mobile WebView hostname (`DEVFLOW_MOBILE_TURNSTILE_HOSTNAME`).

## Related Ticket & Acceptance Criteria

- **Trello:** [M-003: [Backend Prereq] Mobile Auth PKCE, Push Device Tokens & Profile/Session APIs](https://trello.com/c/iOt0WEMg/101-m-003-backend-prereq-mobile-auth-pkce-push-device-tokens-profile-session-apis)
- **Mobile Plan:** `DevFlow-mobile/docs/plans/phase-02-auth-onboarding-and-inbox.md` (Section `### Ticket M-003`), supporting Figma screens `SCR-07`, `SCR-08`, `SCR-09..11`, `MOD-02`, `MOD-06`, `SCR-31`, `SCR-33`, and `MOD-42`.
- **Branch:** `feature/M-003-mobile-backend-prereqs` (from `origin/develop` `258e106`).

## What Changes

### Native GitHub OAuth PKCE (`auth-api`, `auth-impl`, mobile OAuth migration)
- Extend `oauth_flows` with `client_type` (`WEB | MOBILE`), `pkce_code_challenge`, `mobile_redirect_uri`, and `client_state`, and add `OAUTH_MOBILE_HANDOFF` to `verification_tokens` check constraint.
- Add `POST /api/v1/auth/oauth/mobile/authorize` (PKCE `S256` only, strict allowlist `devflow://oauth/github/callback`, no cookies).
- Update `GET /api/v1/auth/oauth/github/callback` to detect `client_type=MOBILE`, skip the SPA binding cookie, and redirect to `devflow://oauth/github/callback?code=<handoff>&state=<clientState>` (60s single-use `OAUTH_MOBILE_HANDOFF` bound to `codeChallenge`) or `?error=<OAuthFailureCode>&state=<clientState>` (preserving `GITHUB_ACCOUNT_LINK_REQUIRED` and leaking no token/email).
- Exchange the mobile handoff and verifier at `POST /api/v1/auth/oauth/mobile/exchange`. Require MFA before token issuance for enrolled users.

### Profile, Password Change, Logout, Sessions & Invitation Preview (`auth-api`, `auth-impl`, mobile OAuth migration)
- Reuse Auth’s `auth_session_families`, refresh rotation and coarse device labels via `BrowserSessionService`.
- Preserve the optional access-token `sid` claim and existing paginated list and single-session deletion routes.
- Add `PATCH /me`, `POST /change-password`, idempotent `POST /logout`, `DELETE /me/sessions` (all others) and read-only `GET /invitations/preview` under `/api/v1/auth`.

### Push Device Tokens, Quiet Hours/DND, Delete & Workspace Mutes (`notification-api`, `notification-impl`, notification migration)
- Add `notification_device_tokens` (Expo Push API tokens, `UNIQUE (user_id, token)`, `IOS | ANDROID`, `revoked_at`).
- Extend `notification_preferences` with `push_enabled` (`TRUE`), `quiet_hours_enabled` (`FALSE`), `quiet_hours_start` (`22:00`), `quiet_hours_end` (`07:00`), `critical_bypass_enabled` (`TRUE`), and `snooze_until` (`TIMESTAMPTZ NULL`).
- Extend `notification_mutes` check constraint to allow `WORKSPACE` alongside `BOARD` and `TASK`, plus index for user listing.
- Add `POST /api/v1/notifications/devices`, `GET /api/v1/notifications/devices`, `DELETE /api/v1/notifications/devices/{deviceId}`, `DELETE /api/v1/notifications/{id}` (hard delete with ownership check), `GET /api/v1/notifications/mutes`, and extend `GET/POST /api/v1/notifications/mute` for `scope=WORKSPACE`.
- Extend `GET/PUT /api/v1/notifications/preferences` backward-compatibly so existing web SPA payloads omitting push/DND fields continue to work unchanged.
- Add Expo Push API dispatcher (bounded platform executor after commit, zero outbound HTTP inside `@Transactional`, Resilience4j timeout/retry/circuit breaker, auto-revoke on `DeviceNotRegistered`, Quiet Hours + Snooze evaluated in user `zoneId` with critical bypass for `CI_FAILURE` and `HIGH` `DEADLINE_RISK`).

### Realtime Native Handshake & Mobile Turnstile (`app`, `auth-impl`)
- Verify `/ws` allows native React Native WebSocket handshakes without an `Origin` header while keeping strict `allowedOrigins` enforcement against browser CSWSH (including rejecting `Origin: null` and unknown origins).
- Support optional `devflow.auth.mobile-turnstile-hostname` (`DEVFLOW_MOBILE_TURNSTILE_HOSTNAME`) in `TurnstileService` for `/register` and `/forgot-password`.

## Capabilities

### New Capabilities
- `mobile-oauth-pkce`: Native mobile GitHub OAuth 2.0 authorization-code flow with client PKCE `S256`, shared GitHub callback URL, strict `devflow://` allowlist redirect, and single-use `OAUTH_MOBILE_HANDOFF` code exchange without SPA cookies.
- `profile-and-sessions`: Self-service profile update, password change with global revocation and fresh tokens, idempotent logout, active session listing/revocation built on `refresh_tokens.family_id`, and read-only invitation preview.
- `notification-push-and-dnd`: Expo push device registration/listing/removal, resilient after-commit push dispatcher with `DeviceNotRegistered` auto-revocation, Quiet Hours/Snooze with critical bypass, notification hard-delete, and workspace-scope mute management.

### Modified Capabilities
- `github-identity`: Clarifies that `GET /api/v1/auth/oauth/github/callback` routes `client_type=MOBILE` flows to the strict `devflow://` allowlist without requiring SPA cookies, leaving web flows unchanged.
- `session-tokens` extends family-based revocation to logout and mobile sign-in.
- `notification-email-delivery`: Adds `WORKSPACE` mute scope alongside `BOARD` and `TASK`, plus `GET /api/v1/notifications/mutes` and backward-compatible push/DND fields on `GET/PUT /api/v1/notifications/preferences`.
- `api-error-codes`: Adds stable RFC 7807 `code` values introduced by M-003 (`OAUTH_PKCE_INVALID`, `INVALID_CURRENT_PASSWORD`, `PASSWORD_NOT_SET`, `SESSION_NOT_FOUND`, `SESSION_REFRESH_REQUIRED`, `DEVICE_NOT_FOUND`).

## Impact

- **Modules modified:** `auth-api`, `auth-impl`, `notification-api`, `notification-impl`, `app` (Flyway migrations, `application.yml`, WebSocket verification/tests, integration tests), `.env.example`.
- **Unchanged modules:** `:common`, `:board-api`, `:board-impl`, `:gitci-api`, `:gitci-impl`, `:ai-api`, `:ai-impl`, `frontend/`. Zero new `impl -> impl` dependencies and zero new `DevFlowEvent` types.
- Auth extends OAuth flows and allowed token types. Notification adds push devices and DND preferences. The device-to-user cascade remains until the architecture split.
- **Backward compatibility:** Web SPA auth, OAuth, refresh rotation, notification preferences, and mute requests remain byte-compatible.
- **Deferred / out of scope:**
  - `SCR-09` Triage Inbox server aggregator `GET /api/v1/triage/inbox` — deferred in favor of client fan-out (rationale in `design.md`).
  - Mobile GitHub `LINK` / `REAUTH` flows — only `LOGIN` is in scope for M-003.
  - Redis-backed cross-instance push/session revocation pub/sub (stays single-instance per `ARCHITECTURE.md` Section 9.1).
