# Tasks

## 1. Architect & Frozen Contracts (Architect)
- [x] 1.1 Move Trello card `M-003` (`6b219ee27f0ff99169613a3a`) to `In Progress` and create branch `feature/M-003-mobile-backend-prereqs` from `origin/develop`.
- [x] 1.2 Author OpenSpec change `m-003-mobile-backend-prereqs` (`proposal.md`, `design.md`, `tasks.md`, delta specs) and pass `openspec validate m-003-mobile-backend-prereqs`.
- [x] 1.3 Add consecutive Auth and Notification migrations after T-072, preserving all MFA types and constraints.
- [x] 1.4 Add frozen public DTO contracts in `backend/auth-api` and `backend/notification-api`.
- [x] 1.5 Add safe configuration defaults in `backend/app/src/main/resources/application.yml` and `.env.example` (and mirror test defaults in `backend/app/src/test/resources/application.yml` if needed).

## 2. Auth Mobile PKCE, Profile, Sessions & Turnstile (`auth-dev`)
- [x] 2.1 Extend `OAuthFlowEntity` (`@ColumnDefault("'WEB'")`, `OAuthClientType`, `pkceCodeChallenge`, `mobileRedirectUri`, `clientState`), `VerificationTokenType` (`OAUTH_MOBILE_HANDOFF`), `OAuthFlowRepository`, `GitHubOAuthProperties` / `MobileOAuthProperties`, `OAuthFlowService`, `OAuthGrantService`, `GitHubOAuthCallbackService`, and `GitHubOAuthController` for `POST /oauth/mobile/authorize`, callback `client_type=MOBILE` redirect, and `POST /oauth/mobile/exchange`.
- [x] 2.2 Invalidate `OAUTH_MOBILE_HANDOFF` in `PasswordResetService.resetPassword`.
- [x] 2.3 Reuse BrowserSessionService, device labels, family-bound access tokens and session version checks. Route mobile exchange through first-factor completion.
- [x] 2.4 Implement profile updates, password changes, logout, revoke-others and invitation preview alongside the existing list and single-family revoke routes.
- [x] 2.5 Support optional `devflow.auth.mobile-turnstile-hostname` in `TurnstileService` (`AuthProfileProperties`) for `/register` and `/forgot-password`.
- [x] 2.6 Add unit & integration tests covering mobile PKCE, profile/password/logout/sessions, invitation preview, and Turnstile hostname validation.

## 3. Notification Push Devices, Quiet Hours/DND, Delete & Workspace Mutes (`notif-dev`)
- [x] 3.1 Add device token store/repository, `NotificationDeviceService`, `NotificationDeviceController` (`POST/GET /devices`, `DELETE /devices/{deviceId}`), rate limits, `DEVICE_NOT_FOUND` handling, and daily cleanup of revoked tokens.
- [x] 3.2 Extend `NotificationPreferenceStore`, `NotificationSettingsService`, and `NotificationSettingsController` for optional push/quiet-hours/snooze fields (preserving backward compatibility for 4-field `PUT /preferences`).
- [x] 3.3 Implement `NotificationPushProperties`, `ExpoPushClient` / `ExpoPushDispatcher` (bounded platform executor after commit, zero outbound HTTP inside `@Transactional`, Resilience4j timeout/retry/circuit breaker, `DeviceNotRegistered` auto-revoke, Quiet Hours/Snooze/critical bypass evaluation, Micrometer counters).
- [x] 3.4 Wire push dispatch into `NotificationService` / `NotificationEventListeners` carrying `RiskDeadlineFlaggedEvent.Severity` for critical bypass.
- [x] 3.5 Add `DELETE /api/v1/notifications/{id}` (hard delete with ownership check, `204` / `404 NOTIFICATION_NOT_FOUND`) in `NotificationRepository`, `NotificationService`, and `NotificationController`.
- [x] 3.6 Extend `notification_mutes` support for `Scope.WORKSPACE` in `NotificationPreferenceStore`, `NotificationSettingsService`, `NotificationSettingsController`, `NotificationEmailEligibility`, and `NotificationEmailCleanup.removeOrphanMutes()`, plus `GET /api/v1/notifications/mutes`.
- [x] 3.7 Update `NotificationWorkspaceErasureTest` in-memory schema if needed and add comprehensive unit & Postgres/H2 integration tests for devices, push dispatcher, quiet hours/bypass, delete, and workspace mutes.

## 4. WebSocket Native Origin Verification (`ws-dev`)
- [x] 4.1 Add an integration test verifying `/ws` WebSocket handshake and STOMP `CONNECT` for: (a) absent `Origin` header (native client allowed), (b) allowed browser `Origin` (allowed), (c) disallowed browser `Origin` (403), (d) literal `Origin: null` (403).
- [x] 4.2 Modify `WebSocketConfig.java` only if needed to satisfy 4.1 without weakening CSWSH protection (never allowing `*` or literal `null`). *(Verified clean; no edits required — empty `Origin: ` also rejected `403`.)*

## 5. Verification Gates
- [x] 5.1 Run module boundary verification and the full JDK 21 backend check.
- [x] 5.2 Validate this change and all OpenSpec items in strict mode.
- [x] 5.3 Check the diff for secrets, migration drift and unrelated changes.
