# Design

## Context & Ground Truth (`origin/develop` `258e106`)

- T-072 owns `auth_session_families` and the trigger that binds refresh tokens to their families.
- Auth rotates refresh tokens within a family, retaining the original start time, device label and session token version.
- Keep LOGIN, LINK, REAUTH and MFA_ENROLLMENT intents. Only LOGIN can use mobile PKCE.
- Extend the verification token constraint with `OAUTH_MOBILE_HANDOFF`, retaining all types including `OAUTH_MFA_ENROLLMENT` and its family binding.
- `notification_preferences` (`V39`) is accessed via `JdbcTemplate` (`NotificationPreferenceStore`), not JPA. Existing web SPA and `NotificationDeliveryPostgresIntegrationTest` send `PUT /api/v1/notifications/preferences` with exactly 4 JSON fields (`version`, `zoneId`, `digestTime`, `channels`).
- `notification_mutes` (`V39`) has an unnamed inline `CHECK (scope IN ('BOARD','TASK'))`, and `NotificationEmailCleanup.removeOrphanMutes()` assumes every non-`TASK` row is a `BOARD`.
- `notifications` (`V11`) is separate from `notification_receipts` (`V39`), which already holds `(event_id, recipient_id)` deduplication.
- `notification-api` depends only on `:common` (no `jakarta.validation` dependency). Request DTOs with `@Valid` + `@JsonAnySetter` live inside `notification-impl` controllers (`NotificationSettingsController`, `ChatWebhookController`).
- `auth-api` already depends on `jakarta.validation:jakarta.validation-api` and owns `io.devflow.auth.api.validation.MaxUtf8Bytes`.
- `notification-impl` already includes `resilience4j-circuitbreaker:2.2.0` (see `ChatWebhookCircuitBreakerRegistry`).

## Decisions

### D1. Mobile GitHub OAuth PKCE S256 & Channel-Separated Handoff Code
- **Reuse existing GitHub OAuth App callback URL** (`GET /api/v1/auth/oauth/github/callback`) so operators do not need a second GitHub OAuth App.
- **Columns on `oauth_flows`:** `client_type VARCHAR(16) NOT NULL DEFAULT 'WEB'`, `pkce_code_challenge VARCHAR(128)`, `mobile_redirect_uri VARCHAR(255)`, `client_state VARCHAR(128)` with check constraints ensuring `WEB` rows keep nulls and `MOBILE` rows are `LOGIN`-only with all three mobile fields populated.
- **Keep `binding_hash NOT NULL`:** For `MOBILE` flows, store `SHA-256(pkce_code_challenge)` in `binding_hash` so existing JPA/schema expectations remain untouched; callback skips the `devflow_oauth_binding` cookie check only when `client_type = 'MOBILE'`.
- **Separate token type `OAUTH_MOBILE_HANDOFF` in `verification_tokens`:** Prevents cross-channel token confusion (an attacker intercepting a mobile handoff code cannot exchange it at the web `/oauth/exchange` endpoint by forging a cookie containing the public challenge).
  - Callback (mobile success) computes `tokenHash = SHA-256(rawCode + "." + pkceCodeChallenge)` and saves `type = OAUTH_MOBILE_HANDOFF` (TTL `devflow.oauth.github.handoff-ttl`, default `60s`).
  - `POST /api/v1/auth/oauth/mobile/exchange` validates `codeVerifier` regex `^[A-Za-z0-9\-._~]{43,128}$` (else `400 OAUTH_PKCE_INVALID`), computes `challenge = BASE64URL(SHA-256(codeVerifier))`, consumes `OAUTH_MOBILE_HANDOFF` atomically using `SHA-256(code + "." + challenge)` (else `400 OAUTH_HANDOFF_INVALID` — single coarse error for unknown/expired/reused/wrong-verifier), checks `user.isActive()`, and runs T-072 first-factor completion (202 challenge for MFA or 200 AuthResponse) with `Cache-Control: no-store` and no `Set-Cookie`.
- **Strict open-redirect defense:** `redirectUri` must exact-match an entry in `devflow.oauth.mobile.allowed-redirect-uris` (default `["devflow://oauth/github/callback"]`), checked both at `/authorize` and again at `/callback` (failing closed to SPA `/login?error=OAUTH_STATE_INVALID` if somehow tampered).
- **Client state verification:** `clientState` matches `^[A-Za-z0-9._~-]{16,128}$` and is returned verbatim via query string (`?code=...&state=...` or `?error=...&state=...`) for reliable iOS/Android parsing. Unknown/malformed server `state` redirects omit `state`.
- **Password reset & cleanup:** `PasswordResetService.resetPassword` must also invalidate `OAUTH_MOBILE_HANDOFF` tokens alongside `OAUTH_HANDOFF`. `VerificationCleanupJob` purges expired/used tokens regardless of type.

### D2. Shared browser and mobile sessions
- BrowserSessionService lists active families as `{sessions, nextCursor}` with sessionId, startedAt, lastIssuedAt, deviceLabel and current. Device labels come from fixed browser and platform names.
- Revoke-others locks the owner and validates the caller’s family and version before updating other refresh tokens. Rotation and cleanup follow T-072.
- Newly minted access JWTs include optional claim `sid` = `family_id`. `JwtAuthenticationFilter` populates `UserPrincipal.sessionId` (nullable for legacy tokens and PATs).
- **Hot-path trade-off (`T-050`):** `JwtAuthenticationFilter` continues to check only `token_version` via `SessionRevocationService` (no extra per-request DB query for `sid`). Per-session revocation (`DELETE /me/sessions/{id}`, `DELETE /me/sessions`, `POST /logout`) immediately revokes `refresh_tokens` families (stopping token refresh), while access tokens expire naturally within `JWT_ACCESS_EXPIRATION_MS`. Global revocations (`change-password`, `reset-password`, GitHub unlink) bump `token_version`, evict `SessionRevocationService`, revoke all sessions/families/PATs/handoffs, and close open STOMP sockets.
- **`POST /api/v1/auth/logout`:** Public (permitAll, rate-limited per IP `logout: 30/1m`) so mobile can log out even when its access token is expired; accepts optional `{ refreshToken }`, revokes its family when validly signed and matching `refresh_tokens`, and always returns idempotent `204 No Content`.
- **`POST /api/v1/auth/change-password`:** Authenticated, rate-limited per user (`change-password: 5/15m`). Requires a live family and verifies `currentPassword` (returns `409 PASSWORD_NOT_SET` if password-less GitHub account; `403 INVALID_CURRENT_PASSWORD` if wrong), applies `8..72` chars + `@MaxUtf8Bytes(72)` + upper/lower/digit, bumps `token_version`, revokes all prior `refresh_tokens` families, PATs, `OAUTH_HANDOFF`, `OAUTH_MOBILE_HANDOFF`, closes STOMP sockets after commit, sends `PasswordChangedEmailRequestedEvent`, and returns `200 OK` with a fresh `AuthResponse` for a newly created session family so the caller stays signed in on the active device.
- **`PATCH /api/v1/auth/me`:** Authenticated, rate-limited per user (`profile-update: 20/1m`). Accepts optional `fullName` (sanitized via `InputSanitizer.sanitizeDisplayName`, 1..255 chars after sanitize) and optional `avatarUrl` (`null` = unchanged, `""` = clear to `null`, non-blank = `https://` URL with host, no userinfo/fragment/whitespace, max 512, matching `devflow.auth.allowed-avatar-hosts` when configured). Rejects empty patch (both `null`) with `400 VALIDATION_FAILED`.
- **`DELETE /api/v1/auth/me/sessions/{sessionId}`:** Anti-IDOR — unknown, revoked, or foreign `sessionId` all return `404 SESSION_NOT_FOUND`.
- **`DELETE /api/v1/auth/me/sessions`:** Revokes all other active sessions (`family_id != principal.sessionId`). Returns `409 SESSION_REFRESH_REQUIRED` if the access token lacks `sid`.

### D3. `SCR-08` Invitation Preview (`GET /api/v1/auth/invitations/preview?token=...`)
- **Decision: Add it in M-003.** Low risk, read-only, auth-owned, unauthenticated.
- Returns `WorkspaceInvitationPreviewResponse(workspaceName, role, inviterName, expiresAt)` — zero invited email, zero inviter email, zero workspace ID/slug, zero UUIDs.
- Errors match `POST /invitations/accept` exactly (`400 INVITATION_INVALID` for unknown/revoked/accepted, `410 INVITATION_EXPIRED` for expired) to avoid creating an extra oracle.
- Must be permitted in `SecurityConfig` explicitly **before** `/api/v1/auth/invitations/**` `.authenticated()`.
- Sets `Cache-Control: no-store` and `Referrer-Policy: no-referrer`; rate-limited per IP (`invitation-preview: 20/1m`). Operators must exclude query strings on this route from access logs.

### D4. `SCR-09` Triage Inbox Decision (`GET /api/v1/triage/inbox` vs Client Fan-Out)
- **Decision: Client fan-out** in M-003 (no new `/api/v1/triage/inbox` endpoint).
- **Rationale:** All underlying read APIs already exist with independent authorization and rate limits (`/api/v1/notifications`, board task discovery / my-tasks, `/api/v1/gitci/failures/clusters`, `/api/v1/gitci/workspaces/{workspaceId}/task-summaries`). There is no `triage` module in DevFlow's Modular Monolith; adding a cross-module aggregator inside `app` would introduce synchronous coupling across `notification`, `board`, and `gitci` and duplicate pagination/filtering semantics. Mobile `M-006` composes these with parallel TanStack Query calls. Revisit if production telemetry later justifies server-side aggregation.

### D5. Notification Push Devices, Expo Push Dispatcher & Quiet Hours/DND
- **Device tokens (`notification_device_tokens`):**
  - `POST /api/v1/notifications/devices` upserts by `(user_id, token)` and revokes any active row for the exact same `token` owned by a different user (prevents cross-account notification leakage on shared devices). If the user exceeds `maxDevicesPerUser` (default `10`), evicts the oldest active row by `last_seen_at`. Validates Expo push token format (`^(ExponentPushToken|ExpoPushToken)\[[A-Za-z0-9\-_]{8,128}\]$`, max 255).
  - `GET /api/v1/notifications/devices` lists active devices with masked `tokenPreview` (never full raw token).
  - `DELETE /api/v1/notifications/devices/{deviceId}` checks ownership (`user_id = caller`), marks `revoked_at = now` (or deletes row — marking `revoked_at = now` keeps short audit visibility until cleanup), and returns `204` or `404 DEVICE_NOT_FOUND` (anti-IDOR).
- **Backward-compatible `GET/PUT /api/v1/notifications/preferences`:**
  - `NotificationPreferences` keeps its 4-arg delegating constructor and adds nullable `pushEnabled`, `quietHoursEnabled`, `quietHoursStart`, `quietHoursEnd`, `criticalBypassEnabled`, `snoozeUntil`.
  - Responses always populate concrete non-null values for the booleans and `HH:mm` times (`snoozeUntil` is ISO-8601 Instant or `null`).
  - On `PUT`, omitting any of the 6 new fields (`null`) preserves the user's existing DB value (or default on first row insert). If `quietHoursEnabled == true` and `start.equals(end)`, return `400 INVALID_NOTIFICATION_REQUEST`. Optional `clearSnooze: true` explicitly clears `snooze_until` to `NULL` (a past `snoozeUntil` also clears it; a future `snoozeUntil` beyond 30 days is rejected with `400`).
- **Quiet Hours & Critical Bypass evaluation:**
  - If `pushEnabled == false`: suppress all pushes (`suppressed_disabled`).
  - Compute `inQuietWindow` in `zoneId` (overnight when `start > end`: `local >= start || local < end`; same-day when `start < end`: `local >= start && local < end`).
  - Compute `snoozed = snoozeUntil != null && now.isBefore(snoozeUntil)`.
  - `isCritical = (category == CI_FAILURE && type is ci.task_failed) || (category == DEADLINE_RISK && severity == HIGH)`.
  - Suppress when `(inQuietWindow || snoozed) && !(criticalBypassEnabled && isCritical)` (`suppressed_quiet_hours`).
- **Expo Push Dispatcher (`ExpoPushDispatcher`):**
  - Disabled by default (`devflow.notification.push.enabled: false`).
  - Never executes outbound HTTP inside `@Transactional` — dispatched after commit on a bounded platform-thread executor (`notif-push-`, core 1, max 2, bounded queue, discard-oldest/drop-with-metric on saturation).
  - Uses `RestClient` with `JdkClientHttpRequestFactory` explicit `connect-timeout` (`2s`) and `read-timeout` (`5s`), optional `Authorization: Bearer <EXPO_PUSH_ACCESS_TOKEN>`, exponential retry (`max-attempts: 3`, `initial-backoff: 500ms`) on transient errors (I/O, timeout, 408, 429, 5xx), and programmatic Resilience4j `CircuitBreaker` (reusing `resilience4j-circuitbreaker:2.2.0` pattern from `ChatWebhookCircuitBreakerRegistry` — zero new Gradle dependency needed).
  - Parses Expo ticket array; on `status == "error"` and `details.error == "DeviceNotRegistered"`, revokes that device token (`revoked_at = now`) in its own short transaction.
  - Emits Micrometer counter `devflow.notification.push{outcome=...}` and never logs raw push tokens, titles, or notification bodies.
  - Cleanup: daily purge of revoked device tokens older than 30 days.

### D6. Notification Hard-Delete & Workspace Mute Scope
- **Hard delete** for `DELETE /api/v1/notifications/{id}`:
  - `DELETE FROM notifications WHERE recipient_id = ? AND id = ?`.
  - Returns `204` if 1 row deleted, `404 NOTIFICATION_NOT_FOUND` if 0 rows (anti-IDOR).
  - Event deduplication stays intact because `notification_receipts` (`V39`) is a separate table; no `deleted_at` column or query drift across `list`/`unreadCount`/`markRead`/`markAllRead`.
- **Workspace mute (`scope = WORKSPACE`):**
  - The notification migration safely drops the unnamed inline `CHECK` on `notification_mutes.scope` via `pg_constraint` lookup and adds `ck_notification_mutes_scope CHECK (scope IN ('WORKSPACE','BOARD','TASK'))`, plus `idx_notification_mutes_user_created`.
  - When `scope == WORKSPACE`, `targetId` MUST equal `workspaceId` (else `400 INVALID_NOTIFICATION_REQUEST`), and caller must be a workspace member (else `404 NOTIFICATION_NOT_FOUND`).
  - `muted(user, workspace, board, task)` matches `WORKSPACE`, `BOARD`, or `TASK`. `NotificationEmailEligibility.currentBoards` includes `workspaceId` in `targets` so digest/preview honor workspace mutes too.
  - `muteStatus` inheritance: `BOARD` inherits `WORKSPACE`; `TASK` inherits `BOARD` and `WORKSPACE`.
  - `NotificationEmailCleanup.removeOrphanMutes()` must handle `WORKSPACE` by verifying `auth.isWorkspaceMember(mute.user(), mute.workspace())` (or workspace existence via `AuthApi` — note: checking `isWorkspaceMember` safely removes mutes for departed users too, and `WorkspaceErasureRequestedEvent` already deletes all mutes for erased workspaces).
  - `GET /api/v1/notifications/mutes` returns `List<NotificationMuteEntry>` scoped to `caller` (optional `workspaceId` query filter), ordered by `created_at DESC`.

### D7. WebSocket/STOMP Native Origin & Mobile Turnstile Hostname
- **STOMP `/ws`:** Verify via integration test whether Spring's `OriginHandshakeInterceptor` allows absent `Origin` header (native React Native WebSocket) while still returning `403` for disallowed origins and literal `Origin: null`. Do NOT add `"*"` or `"null"` to `allowedOrigins`. Only adjust `WebSocketConfig` if the test demonstrates Spring blocks an absent `Origin`.
- **Turnstile (`DEVFLOW_MOBILE_TURNSTILE_HOSTNAME`):** Bind `devflow.auth.mobile-turnstile-hostname` (default empty). When blank, `TurnstileService` keeps existing behavior untouched. When non-blank, after `success == true`, verify Siteverify's `hostname` equals either the host of `devflow.verification.frontend-base-url` or `devflow.auth.mobile-turnstile-hostname` (case-insensitive exact match); otherwise reject with `BotChallengeFailedException` (`BOT_CHALLENGE_FAILED`). Login retains T-072 Turnstile verification.

## Risks / Trade-offs

- **Access token latency after single-session revoke:** Revoking one session stops `/refresh` immediately, while its existing access token stays valid up to `JWT_ACCESS_EXPIRATION_MS` (default 1h) to avoid adding a DB lookup per HTTP request. Acceptable and consistent with `T-050`; password change/reset still bumps `token_version` globally.
- **`GET /invitations/preview?token=` query param:** Could appear in proxy logs if misconfigured; mitigated by `no-store`, `no-referrer`, strict rate limit, and explicit logging guidance in deployment docs.
- **No durable push outbox:** Push dispatch is best-effort after commit (like STOMP realtime); durable inbox persistence remains authoritative. If push delivery fails or the process restarts, users still see the alert in `GET /api/v1/notifications`.

## Verification Strategy

- `./gradlew :verifyModuleBoundaries`
- `./gradlew check` (H2 + Testcontainers PostgreSQL 17, or `docker compose -f docker-compose.test.yml run --rm backend-check` when host JDK 21 is absent; Gradle foojay toolchain is also configured in `settings.gradle.kts`).
- Targeted integration tests covering:
  - Mobile PKCE happy path, `plain` rejected (`OAUTH_PKCE_INVALID`), invalid `redirectUri`, wrong `codeVerifier` (`OAUTH_HANDOFF_INVALID`), reused/expired code, cross-channel web-vs-mobile handoff rejection, `GITHUB_ACCOUNT_LINK_REQUIRED` redirect, no `Set-Cookie`.
  - `PATCH /me` (valid, sanitized name, bad avatar URL, empty patch), `change-password` (valid -> old tokens revoked + fresh `AuthResponse`, wrong password `403 INVALID_CURRENT_PASSWORD`, password-less `409 PASSWORD_NOT_SET`, >72 UTF-8 bytes), `logout` (idempotent 204), sessions list (`current: true`), revoke single (IDOR 404), revoke others (`409 SESSION_REFRESH_REQUIRED` without `sid`), `invitations/preview` (unauthenticated 200, no email leaked, invalid/revoked 400, expired 410).
  - Push devices (upsert, shared-device reassign revokes prior owner, max-device eviction, list masked, delete IDOR 404), Expo Push dispatcher stub (happy path, retry on 5xx, circuit breaker open, `DeviceNotRegistered` auto-revoke, no DB tx held during HTTP call), Quiet Hours overnight & same-day & Snooze & critical bypass (`CI_FAILURE`, `HIGH` `DEADLINE_RISK`, non-bypass for `LOW`/`COMMENT`), backward-compat 4-field `PUT /preferences`, `DELETE /notifications/{id}` (204 & IDOR 404), `WORKSPACE` mute + inheritance + orphan cleanup + `GET /mutes`.
  - STOMP `/ws` handshake with absent `Origin` (allowed), allowed browser `Origin` (allowed), disallowed `Origin` (403), literal `Origin: null` (403).
  - `TurnstileService` hostname verification with `DEVFLOW_MOBILE_TURNSTILE_HOSTNAME` set vs blank.
- `openspec validate m-003-mobile-backend-prereqs`.
