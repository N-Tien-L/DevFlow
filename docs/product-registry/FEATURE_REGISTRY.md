<!-- GENERATED FILE — do not edit tables by hand. Source: docs/product-registry/data/capabilities. Run: node docs/product-registry/scripts/generate.mjs -->
# Feature / Capability Registry

> **74 business capabilities** grouped by module, not by endpoint or component count. Each capability records separate implementation status per surface. `SPEC_ONLY` means a specification exists without implementation on that surface.

## Capability matrix

| ID | Module | Capability | Backend | Prod FE | Frontend demo | Gallery | Prototype | Screens | Interactions | Next | Verification |
|---|---|---|---|---|---|---|---|---|---|---|---|
| CAP-AUTH-001 | auth | Password authentication | IMPLEMENTED | IMPLEMENTED | PARTIAL | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | ALIGN | SOURCE_VERIFIED |
| CAP-AUTH-002 | auth | Registration and email verification | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | ALIGN | SOURCE_VERIFIED |
| CAP-AUTH-003 | auth | Password recovery | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 3 | 1 | ALIGN | SOURCE_VERIFIED |
| CAP-AUTH-004 | auth | GitHub OAuth sign-in | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | ALIGN | SOURCE_VERIFIED |
| CAP-AUTH-005 | auth | MFA challenge | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | PRESERVE | SOURCE_VERIFIED |
| CAP-AUTH-006 | auth | Session lifecycle and safe return-to | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 6 | 3 | ALIGN | TEST_PASSED |
| CAP-IDENT-001 | identity | Account profile overview | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 1 | 0 | ALIGN | SOURCE_VERIFIED |
| CAP-IDENT-002 | identity | Connected sign-in methods | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 3 | 1 | ALIGN | SOURCE_VERIFIED |
| CAP-IDENT-003 | identity | MFA enrollment and recovery codes | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 3 | 1 | ALIGN | SOURCE_VERIFIED |
| CAP-IDENT-004 | identity | Browser session management | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | ALIGN | SOURCE_VERIFIED |
| CAP-IDENT-005 | identity | Personal access tokens | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | PRESERVE | SOURCE_VERIFIED |
| CAP-IDENT-006 | identity | Account deletion | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | ALIGN | SOURCE_VERIFIED |
| CAP-WORK-001 | workspace | Workspace selection and creation | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 3 | 1 | PRESERVE | TEST_PASSED |
| CAP-WORK-002 | workspace | Workspace settings lifecycle | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | IMPLEMENTED | IMPLEMENTED | 1 | 1 | REUSE | STALE_EVIDENCE |
| CAP-WORK-003 | workspace | Membership and invitations management | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 1 | 1 | EXTEND | STALE_EVIDENCE |
| CAP-WORK-004 | workspace | Invitation acceptance | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 1 | 1 | PRESERVE | TEST_PASSED |
| CAP-WORK-005 | workspace | GitHub repository onboarding | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 1 | 1 | EXTEND | SOURCE_VERIFIED |
| CAP-WORK-006 | workspace | Workspace chat webhook destinations | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 1 | 0 | EXTEND | SOURCE_VERIFIED |
| CAP-WORK-007 | workspace | Workspace audit log and export | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | IMPLEMENTED | IMPLEMENTED | 1 | 1 | REUSE | STALE_EVIDENCE |
| CAP-WORK-008 | workspace | Role-based access control | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | VISUAL_ONLY | PARTIAL | 6 | 0 | EXTEND | SOURCE_VERIFIED |
| CAP-WORK-009 | workspace | Workspace and board navigation | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 3 | 1 | PRESERVE | SOURCE_VERIFIED |
| CAP-SHELL-001 | shell | Application shell and responsive navigation | NOT_APPLICABLE | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | ALIGN | SOURCE_VERIFIED |
| CAP-SHELL-002 | search | Global search and command palette | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 3 | 1 | CONNECT | SOURCE_VERIFIED |
| CAP-SHELL-003 | shell | Theme and language preferences | NOT_APPLICABLE | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | ALIGN | SOURCE_VERIFIED |
| CAP-SHELL-004 | shell | Keyboard shortcuts | NOT_APPLICABLE | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | ALIGN | SOURCE_VERIFIED |
| CAP-SHELL-005 | shell | Error handling and resilience | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL | 1 | 1 | EXTEND | SOURCE_VERIFIED |
| CAP-DASH-001 | dashboard | Workspace dashboard overview | PARTIAL | NOT_IMPLEMENTED | NOT_APPLICABLE | VISUAL_ONLY | IMPLEMENTED | 2 | 4 | DEFER | SOURCE_VERIFIED |
| CAP-DASH-002 | dashboard | My tasks | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | EXTEND | SOURCE_VERIFIED |
| CAP-DASH-003 | dashboard | Board progress and insights | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | CONNECT | SOURCE_VERIFIED |
| CAP-DASH-004 | realtime | Board presence and activity history | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL | 3 | 0 | EXTEND | SOURCE_VERIFIED |
| CAP-BOARD-001 | board | Board lifecycle and column management | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 5 | 3 | REUSE | TEST_PASSED |
| CAP-BOARD-002 | board | Kanban board and drag/move | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | VISUAL_ONLY | IMPLEMENTED | 1 | 1 | MERGE | TEST_PASSED |
| CAP-BOARD-003 | board | List view | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | VISUAL_ONLY | IMPLEMENTED | 2 | 1 | EXTEND | SOURCE_VERIFIED |
| CAP-BOARD-004 | board | Board filters and saved presets | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 1 | 1 | EXTEND | SOURCE_VERIFIED |
| CAP-BOARD-005 | board | Bulk actions and undo | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | EXTEND | SOURCE_VERIFIED |
| CAP-BOARD-006 | board | Backlog and sprint operations | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 1 | 1 | EXTEND | SOURCE_VERIFIED |
| CAP-BOARD-007 | board | Timeline and calendar scheduling | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 2 | EXTEND | SOURCE_VERIFIED |
| CAP-BOARD-008 | board | Board analytics reports | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | REUSE | TEST_EXISTS |
| CAP-BOARD-009 | board | Board automation, templates and recurring tasks | IMPLEMENTED | IMPLEMENTED | PARTIAL | NOT_APPLICABLE | IMPLEMENTED | 1 | 1 | REUSE | TEST_EXISTS |
| CAP-BOARD-010 | board | Labels | IMPLEMENTED | IMPLEMENTED | PARTIAL | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | EXTEND | TEST_EXISTS |
| CAP-BOARD-011 | board | Custom fields | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | REUSE | TEST_EXISTS |
| CAP-BOARD-012 | board | Board export | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 1 | 1 | REUSE | TEST_EXISTS |
| CAP-TASK-001 | task | Task create and edit fields | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | VISUAL_ONLY | IMPLEMENTED | 3 | 3 | EXTEND | TEST_PASSED |
| CAP-TASK-002 | task | Task detail modal | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | EXTEND | SOURCE_VERIFIED |
| CAP-TASK-003 | task | Comments, mentions and reactions | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | VISUAL_ONLY | IMPLEMENTED | 1 | 2 | EXTEND | SOURCE_VERIFIED |
| CAP-TASK-004 | task | Checklist and watchers | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 1 | 1 | EXTEND | TEST_EXISTS |
| CAP-TASK-005 | task | Task attachments | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 1 | 1 | REUSE | TEST_EXISTS |
| CAP-TASK-006 | task | Dependencies and estimation | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 1 | 1 | REUSE | TEST_EXISTS |
| CAP-TASK-007 | task | Task archive, restore and delete | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | REUSE | TEST_EXISTS |
| CAP-TASK-008 | task | Task activity history | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 1 | 1 | REUSE | TEST_EXISTS |
| CAP-GITCI-001 | gitci | Task Git/PR/CI read model | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 3 | 1 | EXTEND | SOURCE_VERIFIED |
| CAP-GITCI-002 | gitci | Pipeline evidence and PR checks | IMPLEMENTED | PARTIAL | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 3 | 1 | ALIGN | SOURCE_VERIFIED |
| CAP-GITCI-003 | gitci | CI failure clustering | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 3 | 1 | REUSE | SOURCE_VERIFIED |
| CAP-GITCI-004 | gitci | GitHub webhook ingestion | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | NOT_APPLICABLE | NOT_APPLICABLE | 1 | 0 | PRESERVE | SOURCE_VERIFIED |
| CAP-GITCI-005 | gitci | How a CI failure was solved | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL | 2 | 0 | PRESERVE | SOURCE_VERIFIED |
| CAP-FAIL-001 | gitci | CI failure ownership and handoff | PARTIAL | UNKNOWN | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | DEFER | SOURCE_VERIFIED |
| CAP-AI-001 | ai | AI chat and project Q&A | IMPLEMENTED | IMPLEMENTED | PARTIAL | PARTIAL | IMPLEMENTED | 1 | 2 | REUSE | TEST_EXISTS |
| CAP-AI-002 | ai | AI task breakdown and proposal creation | IMPLEMENTED | IMPLEMENTED | PARTIAL | NOT_APPLICABLE | IMPLEMENTED | 1 | 1 | REUSE | TEST_EXISTS |
| CAP-AI-003 | ai | AI task summary | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 1 | 1 | REUSE | TEST_EXISTS |
| CAP-AI-004 | ai | AI board draft and creation | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 1 | 1 | REUSE | TEST_EXISTS |
| CAP-AI-005 | ai | AI suggested fix and checklist proposal | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 3 | 2 | EXTEND | SOURCE_VERIFIED |
| CAP-MCP-001 | mcp | MCP server and PAT tools | IMPLEMENTED | PARTIAL | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL | 2 | 0 | PRESERVE | TEST_EXISTS |
| CAP-NOTIF-001 | notification | In-app notifications | IMPLEMENTED | IMPLEMENTED | PARTIAL | NOT_APPLICABLE | IMPLEMENTED | 2 | 5 | EXTEND | SOURCE_VERIFIED |
| CAP-NOTIF-002 | notification | Notification preferences and mute | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | VISUAL_ONLY | IMPLEMENTED | 3 | 3 | EXTEND | SOURCE_VERIFIED |
| CAP-NOTIF-003 | notification | Email notification delivery | IMPLEMENTED | PARTIAL | NOT_APPLICABLE | NOT_APPLICABLE | UNKNOWN | 1 | 0 | PRESERVE | SOURCE_VERIFIED |
| CAP-NOTIF-004 | notification | Chat webhook alerts | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 1 | 2 | EXTEND | SOURCE_VERIFIED |
| CAP-SEARCH-001 | search | Workspace task search | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED | 2 | 1 | CONNECT | STALE_EVIDENCE |
| CAP-RT-001 | realtime | Board realtime synchronization | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL | 1 | 0 | PRESERVE | TEST_EXISTS |
| CAP-RT-002 | realtime | Board presence | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL | 1 | 0 | EXTEND | TEST_EXISTS |
| CAP-RT-003 | realtime | Notification realtime sync | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL | 2 | 0 | PRESERVE | SOURCE_VERIFIED |
| CAP-RT-004 | realtime | Chat streaming realtime | IMPLEMENTED | IMPLEMENTED | PARTIAL | NOT_APPLICABLE | PARTIAL | 1 | 0 | PRESERVE | SOURCE_VERIFIED |
| CAP-A11Y-001 | accessibility | Accessibility baseline | NOT_APPLICABLE | PARTIAL | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL | 5 | 1 | EXTEND | SOURCE_VERIFIED |
| CAP-I18N-001 | internationalization | Internationalization (VI/EN) | NOT_APPLICABLE | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL | 1 | 1 | ALIGN | SOURCE_VERIFIED |
| CAP-PLAT-001 | platform | Five-service restricted release profile (T-085) | SPEC_ONLY | NOT_APPLICABLE | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL | 0 | 0 | INVESTIGATE | NOT_VERIFIED |

## Capability records

### CAP-AUTH-001 · Password authentication

- **Module:** auth
- **Description:** Email/password sign-in with Turnstile protection and RFC 7807 errors.
- **Roles:** GUEST
- **Permission rules:** Public endpoint protected by Turnstile and rate limit
- **Business rules:** Login requires verified email; Error responses do not reveal account existence
- **Screens:** SCR-AUTH-001, SCR-AUTH-002
- **Interactions:** INT-AUTH-001
- **API contracts:** `POST /api/v1/auth/login`, `POST /api/v1/auth/refresh`
- **Event contracts:** —
- **Specs:** openspec/specs/session-tokens/spec.md
- **Tests:** frontend/src/pages/LoginPage.test.tsx; backend/app/src/test/java/io/devflow/auth/api/AuthApiIntegrationTest.java
- **Known limitations:** Prototype mock does not verify password or Turnstile against server
- **Next action:** ALIGN · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/LoginPage.tsx; develop:frontend/src/components/auth/TurnstileField.tsx |
| frontendDemo | PARTIAL · UNKNOWN | develop:frontend/demo/README.md |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/auth/EmailForm.tsx |

**Evidence:** worktree:docs/component-gallery/audit/10-BATCH_1_REVIEW.md

### CAP-AUTH-002 · Registration and email verification

- **Module:** auth
- **Description:** Account registration, neutral duplicate response, email verification token lifecycle and resend.
- **Roles:** GUEST
- **Permission rules:** Anonymous endpoint rate-limited per address
- **Business rules:** Registration never changes an existing account; Response does not reveal existing accounts
- **Screens:** SCR-AUTH-002, SCR-AUTH-004
- **Interactions:** INT-AUTH-004
- **API contracts:** `POST /api/v1/auth/register`, `POST /api/v1/auth/verify-email`, `POST /api/v1/auth/resend-verification`
- **Event contracts:** —
- **Specs:** openspec/specs/account-registration/spec.md
- **Tests:** frontend/src/pages/LoginPage.test.tsx; backend/app/src/test/java/io/devflow/auth/api/AuthApiIntegrationTest.java
- **Known limitations:** Prototype does not send email or verify tokens server-side
- **Next action:** ALIGN · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/RegisterPage.tsx; develop:frontend/src/pages/EmailVerificationPage.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/auth/index.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### CAP-AUTH-003 · Password recovery

- **Module:** auth
- **Description:** Forgot-password request with neutral response and reset-password completion that revokes sessions.
- **Roles:** GUEST, USER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-AUTH-005, SCR-AUTH-006, SCR-AUTH-004
- **Interactions:** INT-AUTH-005
- **API contracts:** `POST /api/v1/auth/forgot-password`, `POST /api/v1/auth/reset-password`
- **Event contracts:** —
- **Specs:** —
- **Tests:** frontend/src/pages/ResetPasswordPage.test.tsx
- **Known limitations:** No email delivery in prototype
- **Next action:** ALIGN · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/ForgotPasswordPage.tsx; develop:frontend/src/pages/ResetPasswordPage.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/auth/PasswordFlow.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### CAP-AUTH-004 · GitHub OAuth sign-in

- **Module:** auth
- **Description:** Provider discovery, GitHub authorize redirect, callback handoff exchange and safe return-to.
- **Roles:** GUEST
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-AUTH-001, SCR-AUTH-003
- **Interactions:** INT-AUTH-002
- **API contracts:** `GET /api/v1/auth/providers`, `POST /api/v1/auth/oauth/github/authorize`, `GET /api/v1/auth/oauth/github/callback`, `POST /api/v1/auth/oauth/exchange`, `POST /api/v1/auth/oauth/mobile/authorize`, `POST /api/v1/auth/oauth/mobile/exchange`
- **Event contracts:** —
- **Specs:** openspec/changes/m-003-mobile-backend-prereqs/specs/github-identity/spec.md; openspec/changes/m-003-mobile-backend-prereqs/specs/mobile-oauth-pkce/spec.md
- **Tests:** frontend/src/pages/GitHubCallbackPage.test.tsx
- **Known limitations:** —
- **Next action:** ALIGN · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/GitHubOAuthController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/GitHubCallbackPage.tsx; develop:frontend/src/auth/oauthUrl.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/auth/index.tsx |

**Evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md#gap-002

### CAP-AUTH-005 · MFA challenge

- **Module:** auth
- **Description:** Second-factor challenge step for TOTP and one-time recovery codes with expiry, attempt limits and fail-closed behavior.
- **Roles:** GUEST
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-AUTH-007, SCR-AUTH-001
- **Interactions:** INT-AUTH-003
- **API contracts:** `POST /api/v1/auth/mfa/challenge/verify`
- **Event contracts:** —
- **Specs:** openspec/specs/account-mfa/spec.md
- **Tests:** backend/app/src/test/java/io/devflow/auth/api/MfaSignInApiIntegrationTest.java
- **Known limitations:** Prototype credentials and TOTP validation are fake
- **Next action:** PRESERVE · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/mfa/MfaChallengeController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/auth/MfaChallengeForm.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/auth/SecondFactor.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### CAP-AUTH-006 · Session lifecycle and safe return-to

- **Module:** auth
- **Description:** Bootstrap/me, refresh token rotation, pending/expired session handling, logout, returnTo sanitization and post-login navigation.
- **Roles:** GUEST, USER
- **Permission rules:** Expired session redirects to login with safe same-origin returnTo; fragments stripped
- **Business rules:** No fragments or secrets in returnTo; Logout clears sessions and sockets/caches
- **Screens:** SCR-AUTH-001, SCR-AUTH-003, SCR-AUTH-006, SCR-SHELL-003, SCR-WORK-008, SCR-SHELL-001
- **Interactions:** INT-AUTH-006, INT-AUTH-007, INT-A11Y-003
- **API contracts:** `GET /api/v1/auth/me`, `POST /api/v1/auth/refresh`, `POST /api/v1/auth/logout`, `GET /api/v1/auth/me/sessions`, `DELETE /api/v1/auth/me/sessions/{sessionId}`
- **Event contracts:** —
- **Specs:** openspec/specs/session-tokens/spec.md
- **Tests:** frontend/src/auth/returnTo.test.ts; backend/app/src/test/java/io/devflow/auth/api/RefreshTokenRotationPostgresIntegrationTest.java
- **Known limitations:** Prototype does not issue/rotate real tokens; reload may require re-login; no multi-tab/device sync
- **Next action:** ALIGN · **Verification:** TEST_PASSED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java; develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/BrowserSessionController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/auth/AuthProvider.tsx; develop:frontend/src/auth/returnTo.ts; develop:frontend/src/App.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/identity/session.tsx; worktree:docs/component-gallery/src/product/identity/views.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/entry.jsonl, runtime:docs/component-gallery/audit/evidence/batch-1-5/checks.json

### CAP-IDENT-001 · Account profile overview

- **Module:** identity
- **Description:** View signed-in account profile and navigation to security, sessions, tokens and notification settings.
- **Roles:** USER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-ACCT-001
- **Interactions:** —
- **API contracts:** `GET /api/v1/auth/me`
- **Event contracts:** —
- **Specs:** —
- **Tests:** frontend/src/pages/AccountPage.test.tsx
- **Known limitations:** Profile edit and password change API (M-003) have no web UI yet (GAP-056)
- **Next action:** ALIGN · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/AccountPage.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/account/index.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### CAP-IDENT-002 · Connected sign-in methods

- **Module:** identity
- **Description:** Link/unlink GitHub identity, prevent losing last sign-in method, reauthentication.
- **Roles:** USER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-ACCT-001, SCR-ACCT-002, SCR-AUTH-003
- **Interactions:** INT-ACCT-001
- **API contracts:** `GET /api/v1/auth/me/sign-in-methods`, `POST /api/v1/auth/oauth/github/link`, `POST /api/v1/auth/oauth/github/reauth`, `DELETE /api/v1/auth/identities/github`
- **Event contracts:** —
- **Specs:** —
- **Tests:** frontend/src/pages/AccountPage.test.tsx
- **Known limitations:** Prototype never opens real GitHub
- **Next action:** ALIGN · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/GitHubOAuthController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/account/ConnectedAccounts.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/account/AccountDialog.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### CAP-IDENT-003 · MFA enrollment and recovery codes

- **Module:** identity
- **Description:** Enable TOTP with verification, view/regenerate one-time recovery codes, GitHub enrollment authorization.
- **Roles:** USER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-ACCT-001, SCR-ACCT-002, SCR-AUTH-007
- **Interactions:** INT-ACCT-002
- **API contracts:** `POST /api/v1/auth/me/mfa/enrollment`, `POST /api/v1/auth/me/mfa/enrollment/confirm`, `POST /api/v1/auth/me/mfa/recovery-codes/replace`
- **Event contracts:** —
- **Specs:** openspec/specs/account-mfa/spec.md
- **Tests:** —
- **Known limitations:** —
- **Next action:** ALIGN · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/mfa/MfaController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/account/MfaSettingsSection.tsx; develop:frontend/src/components/account/RecoveryCodes.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/account/AccountDialog.tsx; worktree:docs/component-gallery/src/product/account/index.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### CAP-IDENT-004 · Browser session management

- **Module:** identity
- **Description:** List active browser sessions and revoke current/other sessions.
- **Roles:** USER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-ACCT-001, SCR-ACCT-002
- **Interactions:** INT-ACCT-003
- **API contracts:** `GET /api/v1/auth/me/sessions`, `DELETE /api/v1/auth/me/sessions/{sessionId}`
- **Event contracts:** —
- **Specs:** —
- **Tests:** —
- **Known limitations:** Bulk revoke others has API but no dedicated web control (GAP-056)
- **Next action:** ALIGN · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/BrowserSessionController.java; develop:openspec/changes/m-003-mobile-backend-prereqs/specs/profile-and-sessions/spec.md |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/account/BrowserSessionsSection.tsx; develop:frontend/src/components/account/SessionList.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/account/index.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### CAP-IDENT-005 · Personal access tokens

- **Module:** identity
- **Description:** Create named PAT with expiry, show once, copy/MCP snippet and revoke.
- **Roles:** USER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-ACCT-001, SCR-ACCT-002
- **Interactions:** INT-ACCT-004
- **API contracts:** `POST /api/v1/auth/tokens`, `GET /api/v1/auth/tokens`, `DELETE /api/v1/auth/tokens/{tokenId}`
- **Event contracts:** —
- **Specs:** openspec/specs/personal-access-token-management/spec.md
- **Tests:** backend/app/src/test/java/io/devflow/auth/api/PersonalAccessTokenApiIntegrationTest.java
- **Known limitations:** —
- **Next action:** PRESERVE · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/PersonalAccessTokenController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/account/PersonalAccessTokenSection.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/account/index.tsx; worktree:docs/component-gallery/src/product/account/AccountDialog.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### CAP-IDENT-006 · Account deletion

- **Module:** identity
- **Description:** Confirm account deletion with reauthentication, ownership guard and irreversible cleanup.
- **Roles:** USER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-ACCT-001, SCR-ACCT-002
- **Interactions:** INT-ACCT-006
- **API contracts:** `DELETE /api/v1/auth/me`
- **Event contracts:** —
- **Specs:** —
- **Tests:** frontend/src/auth/accountDeletion.test.ts; backend/app/src/test/java/io/devflow/auth/api/AccountDeletionApiIntegrationTest.java
- **Known limitations:** Prototype does not delete server data
- **Next action:** ALIGN · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java; develop:openspec/specs/account-registration/spec.md |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/account/DeleteAccountDialog.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/account/AccountDialog.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### CAP-WORK-001 · Workspace selection and creation

- **Module:** workspace
- **Description:** Select/search workspaces, create a workspace and continue onboarding.
- **Roles:** USER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-WORK-001, SCR-WORK-002, SCR-BOARD-001
- **Interactions:** INT-AUTH-009
- **API contracts:** `GET /api/v1/auth/workspaces`, `POST /api/v1/auth/workspaces`, `GET /api/v1/workspaces/{workspaceId}/boards`
- **Event contracts:** —
- **Specs:** openspec/specs/workspace-task-discovery/spec.md
- **Tests:** —
- **Known limitations:** Prototype scope list uses fixed DevFlow/Studio fixtures
- **Next action:** PRESERVE · **Verification:** TEST_PASSED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/WorkspaceController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/WorkspaceSelectionPage.tsx; develop:frontend/src/pages/WorkspaceCreatePage.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/onboarding/Workspaces.tsx; worktree:docs/component-gallery/src/product/onboarding/Boards.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### CAP-WORK-002 · Workspace settings lifecycle

- **Module:** workspace
- **Description:** Rename workspace, set default board, delete workspace with owner-only rules.
- **Roles:** ADMIN, OWNER
- **Permission rules:** GET/PATCH settings: OWNER/ADMIN; DELETE workspace: OWNER only
- **Business rules:** —
- **Screens:** SCR-WORK-004
- **Interactions:** INT-WORK-003
- **API contracts:** `GET /api/v1/workspaces/{workspaceId}/settings`, `PATCH /api/v1/workspaces/{workspaceId}`, `DELETE /api/v1/workspaces/{workspaceId}`
- **Event contracts:** —
- **Specs:** openspec/specs/workspace-settings-and-audit-log/spec.md
- **Tests:** frontend/src/pages/WorkspaceSettingsPage.test.tsx
- **Known limitations:** Prototype uses local workspace fixtures, including export and deletion error scenarios.
- **Next action:** REUSE · **Verification:** STALE_EVIDENCE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/workspace/WorkspaceSettingsController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/WorkspaceSettingsPage.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/workspace/ReviewSettings.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/workspace/ReviewSettings.tsx; runtime:docs/product-registry/evidence/batch-2/prototype-approval/results.json |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, runtime:docs/product-registry/evidence/batch-2/results.json, worktree:docs/product-registry/evidence/pr-0/frontend/MERGE.md, worktree:docs/product-registry/evidence/pr-1/REVIEW.md

### CAP-WORK-003 · Membership and invitations management

- **Module:** workspace
- **Description:** Roster, invite by email/role, revoke invitation, change role, remove member, transfer ownership.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** Invite ADMIN/change role/remove/transfer: OWNER; ADMIN can invite MEMBER and revoke pending invitations; Members read roster
- **Business rules:** —
- **Screens:** SCR-WORK-003
- **Interactions:** INT-WORK-002
- **API contracts:** `GET /api/v1/auth/workspaces/{id}/members`, `POST/GET/DELETE /api/v1/auth/workspaces/{id}/invitations`, `PATCH /api/v1/auth/workspaces/{id}/members/{memberId}/role`, `DELETE /api/v1/auth/workspaces/{id}/members/{memberId}`, `POST /api/v1/auth/workspaces/{id}/transfer-ownership`
- **Event contracts:** —
- **Specs:** openspec/specs/workspace-member-management/spec.md
- **Tests:** frontend/src/pages/WorkspaceManagementPage.test.tsx; backend/app/src/test/java/io/devflow/auth/api/WorkspaceInvitationAndTransferAuditIntegrationTest.java
- **Known limitations:** Fixture-only member and invitation mutations. No outbound delivery, backend connection or changes to the Batch 1.5 acceptance protocol.
- **Next action:** EXTEND · **Verification:** STALE_EVIDENCE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/WorkspaceController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/WorkspaceManagementPage.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/workspace/Members.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, runtime:docs/product-registry/evidence/batch-2/results.json

### CAP-WORK-004 · Invitation acceptance

- **Module:** workspace
- **Description:** Preview invitation and accept after authentication without leaking PII to unauthenticated callers; idempotent join.
- **Roles:** GUEST, USER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-WORK-008
- **Interactions:** INT-AUTH-008
- **API contracts:** `GET /api/v1/auth/invitations/preview`, `POST /api/v1/auth/invitations/accept`
- **Event contracts:** —
- **Specs:** openspec/specs/workspace-member-management/spec.md; openspec/changes/m-003-mobile-backend-prereqs/specs/profile-and-sessions/spec.md
- **Tests:** —
- **Known limitations:** Prototype never stores/sends invitation tokens
- **Next action:** PRESERVE · **Verification:** TEST_PASSED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/WorkspaceController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/InvitationAcceptPage.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/onboarding/Invitation.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### CAP-WORK-005 · GitHub repository onboarding

- **Module:** workspace
- **Description:** Connect/register GitHub repository to workspace/board, generate/rotate webhook secret with one-time panel.
- **Roles:** OWNER, ADMIN
- **Permission rules:** Repository config restricted to workspace managers
- **Business rules:** —
- **Screens:** SCR-WORK-006
- **Interactions:** INT-WORK-004
- **API contracts:** `GET/POST /api/v1/gitci/workspaces/{workspaceId}/repositories`, `POST /api/v1/gitci/workspaces/{workspaceId}/repositories/{repositoryId}/rotate-secret`
- **Event contracts:** —
- **Specs:** openspec/specs/github-repository-onboarding/spec.md
- **Tests:** frontend/src/pages/RepositoryConnectionsPage.test.tsx
- **Known limitations:** No GitHub calls. Backend-only test/disconnect APIs have no web UI in production either.
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/gitci-impl/src/main/java/io/devflow/gitci/internal/GitHubRepositoryOnboardingController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/RepositoryConnectionsPage.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/repository-review/RepositoryConnectionsPanel.tsx |

**Evidence:** worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md, worktree:docs/product-registry/evidence/pr-0/frontend/MERGE.md, worktree:docs/product-registry/evidence/pr-1/REVIEW.md

### CAP-WORK-006 · Workspace chat webhook destinations

- **Module:** workspace
- **Description:** Manage Slack/Discord/Teams webhooks with event selection, masked URL, test delivery, retry and breaker status.
- **Roles:** OWNER, ADMIN
- **Permission rules:** Webhook list and CRUD require manager role
- **Business rules:** —
- **Screens:** SCR-WORK-007
- **Interactions:** —
- **API contracts:** `GET/POST /api/v1/workspaces/{workspaceId}/webhooks`, `PUT/DELETE /api/v1/workspaces/{workspaceId}/webhooks/{webhookId}`, `POST /api/v1/workspaces/{workspaceId}/webhooks/{webhookId}/test`
- **Event contracts:** —
- **Specs:** openspec/specs/chat-webhook-alerts/spec.md
- **Tests:** frontend/src/pages/WorkspaceWebhookSettingsPage.test.tsx
- **Known limitations:** No HTTP delivery; history is local.
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/ChatWebhookController.java; develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/ChatWebhookService.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/WorkspaceWebhookSettingsPage.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/notifications-settings/WebhookSettingsPanel.tsx; worktree:docs/component-gallery/src/sections/WorkspaceSettings.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/09-UI_INTERACTION_REAUDIT.md, worktree:docs/product-registry/evidence/pr-0/frontend/MERGE.md, worktree:docs/product-registry/evidence/pr-1/REVIEW.md

### CAP-WORK-007 · Workspace audit log and export

- **Module:** workspace
- **Description:** Filter/inspect audit events and export CSV/JSON for admins/owners.
- **Roles:** ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-WORK-005
- **Interactions:** INT-WORK-006
- **API contracts:** `GET /api/v1/audit-logs`, `GET /api/v1/audit-logs/export`
- **Event contracts:** —
- **Specs:** openspec/specs/workspace-settings-and-audit-log/spec.md
- **Tests:** frontend/src/pages/WorkspaceAuditLogPage.test.tsx
- **Known limitations:** Prototype uses local workspace fixtures, including export and deletion error scenarios.
- **Next action:** REUSE · **Verification:** STALE_EVIDENCE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/workspace/WorkspaceAuditController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/WorkspaceAuditLogPage.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/workspace/ReviewSettings.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/workspace/ReviewSettings.tsx; runtime:docs/product-registry/evidence/batch-2/prototype-approval/results.json |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, runtime:docs/product-registry/evidence/batch-2/results.json, worktree:docs/product-registry/evidence/pr-0/frontend/MERGE.md, worktree:docs/product-registry/evidence/pr-1/REVIEW.md

### CAP-WORK-008 · Role-based access control

- **Module:** workspace
- **Description:** OWNER/ADMIN/MEMBER role checks on workspace administration, boards, comments and settings.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** OWNER: transfer/delete workspace/member role, ADMIN: settings/audit/webhooks/repos, MEMBER: board read/write per board rules
- **Business rules:** —
- **Screens:** SCR-WORK-003, SCR-WORK-004, SCR-WORK-005, SCR-WORK-006, SCR-WORK-007, SCR-BOARD-002
- **Interactions:** —
- **API contracts:** —
- **Event contracts:** —
- **Specs:** openspec/specs/workspace-member-management/spec.md
- **Tests:** —
- **Known limitations:** Demo role switch is not a real permission control
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/WorkspaceController.java; develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/ChatWebhookService.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/auth/workspaceRole.ts; develop:frontend/src/pages/WorkspaceManagementPage.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | VISUAL_ONLY · FIXTURE | worktree:docs/component-gallery/src/sections/WorkspaceSettings.tsx |
| prototype | PARTIAL · LOCAL_STATE | worktree:docs/component-gallery/src/product/Demo.tsx; worktree:docs/component-gallery/src/sections/WorkspaceSettings.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-WORK-009 · Workspace and board navigation

- **Module:** workspace
- **Description:** Switch workspace/board from shell, sidebar/breadcrumb and selection page.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-WORK-001, SCR-SHELL-001, SCR-SHELL-002
- **Interactions:** INT-WORK-001
- **API contracts:** —
- **Event contracts:** —
- **Specs:** —
- **Tests:** —
- **Known limitations:** Prototype switcher uses three fixed fixtures; no server membership state
- **Next action:** PRESERVE · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/WorkspaceController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/layout/WorkspaceShell.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/shell/navigation.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/entry.jsonl

### CAP-SHELL-001 · Application shell and responsive navigation

- **Module:** shell
- **Description:** Authenticated shell with sidebar desktop, drawer mobile, header utilities, breadcrumbs and focus-managed skip link.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-SHELL-001, SCR-SHELL-002
- **Interactions:** INT-SHELL-004
- **API contracts:** —
- **Event contracts:** —
- **Specs:** —
- **Tests:** —
- **Known limitations:** Production shell navigation does not show workspace settings/audit links directly; verify IA during migration
- **Next action:** ALIGN · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | NOT_APPLICABLE · NOT_APPLICABLE | — |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/layout/WorkspaceShell.tsx; develop:frontend/src/components/layout/BoardTopBar.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/shell/index.tsx; worktree:docs/component-gallery/src/product/shell/navigation.tsx |

**Evidence:** worktree:docs/component-gallery/audit/11-BATCH_1_5_REVIEW.md, runtime:docs/component-gallery/audit/evidence/batch-1-5/entry.jsonl, worktree:docs/product-registry/evidence/pr-0/frontend/MERGE.md, worktree:docs/product-registry/evidence/pr-1/REVIEW.md

### CAP-SHELL-002 · Global search and command palette

- **Module:** search
- **Description:** Ctrl/Cmd K palette for tasks and navigation, deep link handling and workspace-scoped search.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-AI-002, SCR-SHELL-003, SCR-SHELL-001
- **Interactions:** INT-SHELL-001
- **API contracts:** `GET /api/v1/workspaces/{workspaceId}/tasks/search`
- **Event contracts:** —
- **Specs:** openspec/specs/workspace-task-discovery/spec.md
- **Tests:** frontend/src/components/search/GlobalSearch.test.tsx
- **Known limitations:** Prototype search only fixture tasks and 8 pages; no permission recheck on stale result
- **Next action:** CONNECT · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskDiscoveryController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/search/GlobalSearch.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/shell/quick-actions.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/entry.jsonl

### CAP-SHELL-003 · Theme and language preferences

- **Module:** shell
- **Description:** VI/EN language switch with persistence and light/dark theme toggle with persistence/document language.
- **Roles:** USER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-SHELL-001, SCR-AUTH-001
- **Interactions:** INT-SHELL-003
- **API contracts:** —
- **Event contracts:** —
- **Specs:** openspec/changes/t-077-ux-polish-i18n-shortcuts-presence/specs/ux-polish-i18n-shortcuts-presence-reactions/spec.md
- **Tests:** frontend/src/i18n/I18nProvider.test.tsx; frontend/src/components/common/ThemeToggle.test.tsx
- **Known limitations:** Theme and language persist in local storage; translation coverage across production pages was not audited.
- **Next action:** ALIGN · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | NOT_APPLICABLE · NOT_APPLICABLE | — |
| productionFrontend | IMPLEMENTED · LOCAL_STATE | develop:frontend/src/i18n/I18nProvider.tsx; develop:frontend/src/components/common/ThemeToggle.tsx; develop:frontend/src/components/common/appearance.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/theme.tsx; worktree:docs/component-gallery/src/product/shell/index.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-matrix.json

### CAP-SHELL-004 · Keyboard shortcuts

- **Module:** shell
- **Description:** Board shortcuts N, /, 1-4, ?, Esc and global Ctrl/Cmd K with IME/input/modal guards.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-016, SCR-SHELL-001
- **Interactions:** INT-SHELL-005
- **API contracts:** —
- **Event contracts:** —
- **Specs:** openspec/changes/t-077-ux-polish-i18n-shortcuts-presence/specs/ux-polish-i18n-shortcuts-presence-reactions/spec.md
- **Tests:** frontend/src/hooks/useBoardShortcuts.test.tsx
- **Known limitations:** Shortcut behaviour was compared by source on 2026-12-28; 3 opens Timeline. Browser verification pending.
- **Next action:** ALIGN · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | NOT_APPLICABLE · NOT_APPLICABLE | — |
| productionFrontend | IMPLEMENTED · LOCAL_STATE | develop:frontend/src/hooks/useBoardShortcuts.ts; develop:frontend/src/components/board/KeyboardShortcutsHelpModal.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/Board.tsx; worktree:docs/component-gallery/src/product/shell/quick-actions.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### CAP-SHELL-005 · Error handling and resilience

- **Module:** shell
- **Description:** RFC 7807 ProblemDetail parsing, retry-after countdown, page boundary fallback, lazy loading states and route fallback.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-SHELL-003
- **Interactions:** INT-A11Y-004
- **API contracts:** `RFC 7807 ProblemDetail with code/fieldErrors/retryAfter`
- **Event contracts:** —
- **Specs:** openspec/specs/api-error-codes/spec.md
- **Tests:** frontend/src/api/problemDetail.test.ts; frontend/src/components/common/PageBoundary.test.tsx
- **Known limitations:** Prototype lacks 403/404 stale/permission fallback across routes
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/exception/GlobalExceptionHandler.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/api/problemDetail.ts; develop:frontend/src/api/retryDelay.ts; develop:frontend/src/components/common/PageBoundary.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | PARTIAL · LOCAL_STATE | worktree:docs/component-gallery/src/product/index.tsx; worktree:docs/component-gallery/src/product/Demo.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-DASH-001 · Workspace dashboard overview

- **Module:** dashboard
- **Description:** Direction C dashboard with persona, work queue, due today, sprint breakdown, CI incident, review queue, activity and pins.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-DASH-001, SCR-SHELL-003
- **Interactions:** INT-SHELL-006, INT-DASH-001, INT-DASH-002, INT-DASH-003
- **API contracts:** —
- **Event contracts:** —
- **Specs:** —
- **Tests:** —
- **Known limitations:** Requires owner decision on scope, freshness, review queue source and preference persistence before production
- **Next action:** DEFER · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | PARTIAL · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardAnalyticsController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskDiscoveryController.java |
| productionFrontend | NOT_IMPLEMENTED · NOT_APPLICABLE | develop:frontend/src/App.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | VISUAL_ONLY · FIXTURE | worktree:docs/component-gallery/src/sections/Dashboard.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/DashboardViews.tsx |

**Evidence:** worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-DASH-002 · My tasks

- **Module:** dashboard
- **Description:** Personal across-board task discovery with status/priority/due/search filters, sorting and pagination.
- **Roles:** USER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-006, SCR-DASH-001
- **Interactions:** INT-DASH-004
- **API contracts:** `GET /api/v1/tasks/me`
- **Event contracts:** —
- **Specs:** openspec/specs/workspace-task-discovery/spec.md
- **Tests:** frontend/src/pages/MyTasksPage.test.tsx
- **Known limitations:** Label and assignee filters are beyond the production API (owner decision pending).
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskDiscoveryController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/MyTasksPage.tsx |
| frontendDemo | IMPLEMENTED · FIXTURE | develop:frontend/demo/fixtures.mjs |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/ProductControls.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-DASH-003 · Board progress and insights

- **Module:** dashboard
- **Description:** Board progress (done/total/overdue) and paginated board activity feed.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-DASH-001, SCR-BOARD-002
- **Interactions:** INT-DASH-005
- **API contracts:** `GET /api/v1/boards/{boardId}/progress`, `GET /api/v1/boards/{boardId}/activity`, `GET /api/v1/tasks/{taskId}/activity`
- **Event contracts:** —
- **Specs:** —
- **Tests:** frontend/src/components/board/BoardInsightsPanel.test.tsx
- **Known limitations:** Fixture metrics.
- **Next action:** CONNECT · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardAnalyticsController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/layout/BoardProgress.tsx; develop:frontend/src/components/board/BoardInsightsPanel.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/Review.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-DASH-004 · Board presence and activity history

- **Module:** realtime
- **Description:** Realtime collaborator presence over STOMP and task activity history.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-002, SCR-BOARD-007, SCR-DASH-001
- **Interactions:** —
- **API contracts:** `GET /api/v1/boards/{boardId}/presence`, `GET /api/v1/tasks/{taskId}/activity`
- **Event contracts:** —
- **Specs:** openspec/changes/t-077-ux-polish-i18n-shortcuts-presence/specs/ux-polish-i18n-shortcuts-presence-reactions/spec.md
- **Tests:** frontend/src/components/board/BoardPresenceBar.test.tsx
- **Known limitations:** Prototype presence is static fixture avatars; not realtime
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardPresenceController.java |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop:frontend/src/components/board/BoardPresenceBar.tsx; develop:frontend/src/hooks/useBoardSync.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | PARTIAL · LOCAL_STATE | worktree:docs/component-gallery/src/Board.tsx; worktree:docs/component-gallery/src/sections/TaskDetail.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-BOARD-001 · Board lifecycle and column management

- **Module:** board
- **Description:** Create board, rename/archive/delete board, create/edit/reorder/delete columns with status category and WIP.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-001, SCR-BOARD-002, SCR-BOARD-009, SCR-BOARD-011, SCR-BOARD-012
- **Interactions:** INT-BOARD-001, INT-BOARD-002, INT-BOARD-003
- **API contracts:** `POST /api/v1/boards`, `GET/PATCH/DELETE /api/v1/boards/{boardId}`, `POST /api/v1/boards/{boardId}/columns`, `PATCH /api/v1/columns/{columnId}`, `PATCH /api/v1/columns/{columnId}/reorder`, `DELETE /api/v1/columns/{columnId}`
- **Event contracts:** —
- **Specs:** openspec/specs/board-crud-ui/spec.md; openspec/specs/board-timeline-calendar-and-wip/spec.md
- **Tests:** frontend/src/components/board/CreateBoardModal.test.tsx; frontend/src/pages/BoardPage.crud.test.tsx
- **Known limitations:** Local state only; the split build hides board and column deletion.
- **Next action:** REUSE · **Verification:** TEST_PASSED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/ColumnController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/BoardPage.tsx; develop:frontend/src/components/board/CreateBoardModal.tsx; develop:frontend/src/components/board/BoardSettingsModal.tsx; develop:frontend/src/components/board/ColumnModal.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/Review.tsx; worktree:docs/component-gallery/src/product/board-review/ProductControls.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### CAP-BOARD-002 · Kanban board and drag/move

- **Module:** board
- **Description:** Kanban columns/cards, pointer/touch/keyboard drag and move, WIP/version/conflict handling and realtime sync.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-002
- **Interactions:** INT-BOARD-006
- **API contracts:** `PATCH /api/v1/tasks/{taskId}/move`, `GET /ws STOMP /topic/boards/{boardId}`
- **Event contracts:** —
- **Specs:** openspec/specs/board-crud-ui/spec.md; openspec/specs/backend-concurrency/spec.md
- **Tests:** frontend/src/pages/BoardPage.crud.test.tsx; frontend/src/pages/BoardPage.timelineCalendarWip.test.tsx
- **Known limitations:** No server sync; drag library differs from production.
- **Next action:** MERGE · **Verification:** TEST_PASSED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java; develop:openspec/specs/backend-concurrency/spec.md |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop:frontend/src/pages/BoardPage.tsx; develop:frontend/src/components/board/BoardColumnView.tsx; develop:frontend/src/components/board/TaskCard.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | VISUAL_ONLY · FIXTURE | worktree:docs/component-gallery/src/Board.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/Board.tsx; worktree:docs/component-gallery/src/product/index.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/board.jsonl, runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### CAP-BOARD-003 · List view

- **Module:** board
- **Description:** Task table with sort, search, column visibility, row selection, paging, row preview, bulk toolbar actions and shared filters.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-002, SCR-BOARD-003
- **Interactions:** INT-BOARD-004
- **API contracts:** `POST /api/v1/boards/{boardId}/bulk-actions`
- **Event contracts:** —
- **Specs:** openspec/specs/board-list-view-and-bulk-operations/spec.md
- **Tests:** frontend/src/pages/BoardPage.listBulkUndo.test.tsx; frontend/src/components/board/BoardListView.test.tsx
- **Known limitations:** Local state only.
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardBulkActionController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/BoardListView.tsx; develop:frontend/src/components/board/BoardTaskPreview.tsx; develop:frontend/src/components/board/BulkActionToolbar.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | VISUAL_ONLY · FIXTURE | worktree:docs/component-gallery/src/sections/TableSection.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/ProductControls.tsx; worktree:docs/component-gallery/src/product/board-review/Review.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-matrix.json, worktree:docs/component-gallery/audit/09-UI_INTERACTION_REAUDIT.md

### CAP-BOARD-004 · Board filters and saved presets

- **Module:** board
- **Description:** Shared filter predicates across views, saved filter presets CRUD/apply and sticky status.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-002
- **Interactions:** INT-BOARD-007
- **API contracts:** `GET/POST/DELETE /api/v1/boards/{boardId}/filter-presets`
- **Event contracts:** —
- **Specs:** openspec/specs/board-labels-and-filters/spec.md
- **Tests:** frontend/src/board/boardFilters.test.ts
- **Known limitations:** Presets are local fixtures.
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardFilterPresetController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/FilterPresetsBar.tsx; develop:frontend/src/board/boardFilters.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/Review.tsx; worktree:docs/component-gallery/src/product/board-review/ProductControls.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-BOARD-005 · Bulk actions and undo

- **Module:** board
- **Description:** Select rows, preview task, execute bulk move/assign/priority/archive with partial failure handling and undo.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-002, SCR-BOARD-003
- **Interactions:** INT-BOARD-008
- **API contracts:** `POST /api/v1/boards/{boardId}/bulk-actions`
- **Event contracts:** —
- **Specs:** openspec/specs/board-list-view-and-bulk-operations/spec.md
- **Tests:** frontend/src/pages/BoardPage.listBulkUndo.test.tsx
- **Known limitations:** Local state only; server partial failures are not exercised.
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardBulkActionController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/BulkActionToolbar.tsx; develop:frontend/src/components/board/UndoToast.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/ProductControls.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-BOARD-006 · Backlog and sprint operations

- **Module:** board
- **Description:** Backlog ranking, sprint CRUD/assign/remove/start/complete with unfinished task handling.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-003
- **Interactions:** INT-BOARD-013
- **API contracts:** `GET/PATCH /api/v1/boards/{boardId}/backlog`, `GET/POST /api/v1/boards/{boardId}/sprints`, `POST /api/v1/sprints/{sprintId}/start`, `POST /api/v1/sprints/{sprintId}/complete`, `POST/DELETE /api/v1/sprints/{sprintId}/tasks`
- **Event contracts:** —
- **Specs:** openspec/specs/backlog-sprints-and-reports/spec.md
- **Tests:** frontend/src/pages/BacklogSprintPage.test.tsx
- **Known limitations:** Local state only.
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BacklogController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/SprintController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/BacklogSprintPage.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/SprintsPage.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-BOARD-007 · Timeline and calendar scheduling

- **Module:** board
- **Description:** Board Timeline (Gantt-like) and month/timeline calendar views with due/start dates, schedule edit and weekend/week mode.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-002, SCR-BOARD-003
- **Interactions:** INT-BOARD-014, INT-BOARD-015
- **API contracts:** `GET /api/v1/boards/{boardId}/schedule`, `PATCH /api/v1/tasks/{taskId}/schedule`
- **Event contracts:** —
- **Specs:** openspec/specs/board-timeline-calendar-and-wip/spec.md
- **Tests:** frontend/src/components/board/BoardCalendarView.test.tsx; frontend/src/components/board/BoardTimelineView.test.tsx
- **Known limitations:** Local state only.
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardScheduleController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/BoardCalendarView.tsx; develop:frontend/src/components/board/BoardTimelineView.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/TimelinePlan.tsx; worktree:docs/component-gallery/src/sections/KiboRoadmap.tsx; worktree:docs/component-gallery/src/sections/KiboCalendar.tsx |

**Evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md, runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### CAP-BOARD-008 · Board analytics reports

- **Module:** board
- **Description:** Cycle time, lead time, cumulative flow, burndown and workload against thresholds.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-004, SCR-DASH-001
- **Interactions:** INT-BOARD-016
- **API contracts:** `GET /api/v1/boards/{boardId}/reports/{cycle-time,lead-time,cfd,burndown,workload}`
- **Event contracts:** —
- **Specs:** openspec/specs/backlog-sprints-and-reports/spec.md
- **Tests:** frontend/src/pages/BoardReportsPage.test.tsx
- **Known limitations:** Report series are fixtures or derived from local state.
- **Next action:** REUSE · **Verification:** TEST_EXISTS

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardReportsController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/BoardReportsPage.tsx; develop:frontend/src/components/board/ReportCharts.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/ReportsPage.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-BOARD-009 · Board automation, templates and recurring tasks

- **Module:** board
- **Description:** Automation rule CRUD/toggle, execution history, task templates (create task from template) and recurring tasks.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** Read: member; write: ADMIN/OWNER per backend policy
- **Business rules:** —
- **Screens:** SCR-BOARD-005
- **Interactions:** INT-BOARD-017
- **API contracts:** `GET/POST/PATCH/DELETE /api/v1/boards/{boardId}/automation-rules`, `GET /api/v1/boards/{boardId}/automation-rules/executions`, `GET/POST/PATCH/DELETE /api/v1/boards/{boardId}/task-templates`, `POST /api/v1/columns/{columnId}/tasks/from-template`, `GET/POST/PATCH/DELETE /api/v1/boards/{boardId}/recurring-tasks`
- **Event contracts:** —
- **Specs:** openspec/specs/board-automation-and-templates/spec.md
- **Tests:** frontend/src/pages/BoardAutomationPage.test.tsx
- **Known limitations:** Rule simulation and tick replay are demo-only tools with no production API.
- **Next action:** REUSE · **Verification:** TEST_EXISTS

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardAutomationController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardTaskTemplateController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardRecurringTaskController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/BoardAutomationPage.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop:frontend/demo/fixtures.mjs |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/AutomationPage.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-BOARD-010 · Labels

- **Module:** board
- **Description:** Board label catalog CRUD and task label assignment/removal + filtering.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-014, SCR-BOARD-002
- **Interactions:** INT-BOARD-010
- **API contracts:** `GET/POST/PATCH/DELETE /api/v1/boards/{boardId}/labels`, `PUT/DELETE /api/v1/tasks/{taskId}/labels/{labelId}`
- **Event contracts:** —
- **Specs:** openspec/specs/board-labels-and-filters/spec.md
- **Tests:** frontend/src/components/board/BoardLabelsModal.test.tsx; frontend/src/pages/BoardPage.labels.test.tsx
- **Known limitations:** Local state only.
- **Next action:** EXTEND · **Verification:** TEST_EXISTS

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardLabelController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/BoardLabelsModal.tsx; develop:frontend/src/components/board/TaskLabelPicker.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop:frontend/demo/fixtures.mjs |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/TaskOpsUi.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-BOARD-011 · Custom fields

- **Module:** board
- **Description:** Per-board custom field definitions with types and per-task typed values.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-015, SCR-BOARD-002
- **Interactions:** INT-BOARD-011
- **API contracts:** `GET/POST/PATCH/DELETE /api/v1/boards/{boardId}/custom-fields`, `GET/PUT /api/v1/tasks/{taskId}/custom-fields`
- **Event contracts:** —
- **Specs:** openspec/specs/board-custom-fields-and-export/spec.md
- **Tests:** frontend/src/components/board/BoardCustomFieldsModal.test.tsx
- **Known limitations:** Local state only.
- **Next action:** REUSE · **Verification:** TEST_EXISTS

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardCustomFieldController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/BoardCustomFieldsModal.tsx; develop:frontend/src/components/board/TaskCustomFieldsSection.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/CustomFieldsUi.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-BOARD-012 · Board export

- **Module:** board
- **Description:** Export board CSV/PDF respecting permissions and filters.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-002
- **Interactions:** INT-BOARD-012
- **API contracts:** `GET /api/v1/boards/{boardId}/export/csv`, `GET /api/v1/boards/{boardId}/export/pdf`
- **Event contracts:** —
- **Specs:** openspec/specs/board-custom-fields-and-export/spec.md
- **Tests:** frontend/src/components/board/BoardExportMenu.test.tsx
- **Known limitations:** Production export is server generated.
- **Next action:** REUSE · **Verification:** TEST_EXISTS

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardExportController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/BoardExportMenu.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/ExportMenu.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-TASK-001 · Task create and edit fields

- **Module:** task
- **Description:** Create task in column; edit title, description, assignee, priority, type, story points, start/due dates, labels and custom fields.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-008, SCR-BOARD-007, SCR-BOARD-002
- **Interactions:** INT-BOARD-005, INT-TASK-002, INT-TASK-003
- **API contracts:** `POST /api/v1/columns/{columnId}/tasks`, `GET/PATCH/PUT /api/v1/tasks/{taskId}`
- **Event contracts:** —
- **Specs:** openspec/specs/board-crud-ui/spec.md; openspec/specs/task-dependencies-and-estimation/spec.md
- **Tests:** frontend/src/components/board/CreateTaskModal.test.tsx; frontend/src/pages/BoardPage.crud.test.tsx
- **Known limitations:** Local state only.
- **Next action:** EXTEND · **Verification:** TEST_PASSED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskLinkController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/CreateTaskModal.tsx; develop:frontend/src/components/board/TaskDetailModal.tsx; develop:frontend/src/board/boardValidation.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | VISUAL_ONLY · FIXTURE | worktree:docs/component-gallery/src/sections/TaskDetail.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/TaskOpsUi.tsx; worktree:docs/component-gallery/src/product/board-review/TaskOpsUi.tsx; worktree:docs/component-gallery/src/sections/TaskDetail.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-TASK-002 · Task detail modal

- **Module:** task
- **Description:** Open task detail from card/list/dashboard/search/deep link; sectioned modal with navigation, drafts, comments, checklist, Git/AI and metadata.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-007, SCR-BOARD-002
- **Interactions:** INT-TASK-001
- **API contracts:** `GET /api/v1/tasks/{taskId}`
- **Event contracts:** —
- **Specs:** openspec/specs/board-crud-ui/spec.md
- **Tests:** frontend/src/components/board/TaskDetailModal.test.tsx
- **Known limitations:** Local state only; no reconnect or socket sync.
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskDetailModal.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/TaskDetail.tsx; worktree:docs/component-gallery/src/product/board-review/TaskOpsUi.tsx; worktree:docs/component-gallery/src/product/task-collaboration/TaskCollaborationPanel.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/11-BATCH_1_5_REVIEW.md

### CAP-TASK-003 · Comments, mentions and reactions

- **Module:** task
- **Description:** Task comment thread: read/reply/edit/delete with role rules, mention metadata, emoji reactions toggle and counts.
- **Roles:** MEMBER, ADMIN, OWNER, AUTHOR
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-007
- **Interactions:** INT-TASK-004, INT-TASK-005
- **API contracts:** `GET/POST/PATCH/DELETE /api/v1/tasks/{taskId}/comments`, `POST/DELETE /api/v1/tasks/{taskId}/comments/{commentId}/reactions`
- **Event contracts:** —
- **Specs:** openspec/specs/card-archive-and-comments/spec.md; openspec/specs/task-comment-notifications/spec.md
- **Tests:** frontend/src/components/board/CommentReactionsBar.test.tsx; frontend/src/board/commentMentions.test.ts
- **Known limitations:** Nested replies were removed from the prototype on 2026-12-28 because the backend has no parent ID.
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskCommentReactionController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskDetailModal.tsx; develop:frontend/src/components/board/CommentReactionsBar.tsx; develop:frontend/src/board/commentMentions.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | VISUAL_ONLY · FIXTURE | worktree:docs/component-gallery/src/sections/TaskDetail.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/TaskOpsUi.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-TASK-004 · Checklist and watchers

- **Module:** task
- **Description:** Checklist items CRUD/tick/reorder and task watcher subscribe/unsubscribe with progress counts.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-007
- **Interactions:** INT-TASK-006
- **API contracts:** `GET/POST/PATCH/DELETE /api/v1/tasks/{taskId}/checklist-items`, `GET/POST/DELETE /api/v1/tasks/{taskId}/watchers`
- **Event contracts:** —
- **Specs:** openspec/specs/task-checklists-and-watchers/spec.md
- **Tests:** frontend/src/components/board/TaskChecklistSection.test.tsx; frontend/src/pages/BoardPage.checklist.test.tsx
- **Known limitations:** Session storage only.
- **Next action:** EXTEND · **Verification:** TEST_EXISTS

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskChecklistController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskWatcherController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskChecklistSection.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/task-collaboration/TaskCollaborationPanel.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-TASK-005 · Task attachments

- **Module:** task
- **Description:** Upload with presign/quota, list/preview/download and delete task attachments.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-007
- **Interactions:** INT-TASK-007
- **API contracts:** `POST /api/v1/tasks/{taskId}/attachments/presign`, `POST/GET /api/v1/tasks/{taskId}/attachments`, `GET /api/v1/attachments/{id}/download`, `DELETE /api/v1/attachments/{id}`
- **Event contracts:** —
- **Specs:** openspec/specs/task-file-attachments/spec.md
- **Tests:** frontend/src/components/board/TaskAttachmentsSection.test.tsx
- **Known limitations:** No real object storage.
- **Next action:** REUSE · **Verification:** TEST_EXISTS

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskAttachmentController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskAttachmentsSection.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/task-collaboration/TaskCollaborationPanel.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-TASK-006 · Dependencies and estimation

- **Module:** task
- **Description:** Task issue type, story points, blocks/blocked-by dependency links with navigation and concurrency checks.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-007
- **Interactions:** INT-TASK-008
- **API contracts:** `POST/DELETE /api/v1/tasks/{taskId}/links`
- **Event contracts:** —
- **Specs:** openspec/specs/task-dependencies-and-estimation/spec.md
- **Tests:** frontend/src/components/board/TaskDependenciesSection.test.tsx; frontend/src/pages/BoardPage.dependencies.test.tsx
- **Known limitations:** Local state only.
- **Next action:** REUSE · **Verification:** TEST_EXISTS

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskLinkController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskDependenciesSection.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/TaskOpsUi.tsx; worktree:docs/component-gallery/src/product/board-review/TaskOpsUi.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-TASK-007 · Task archive, restore and delete

- **Module:** task
- **Description:** Archive tasks, browse archived drawer, restore, permanent delete with confirmation and archived-link handling.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-013, SCR-BOARD-007
- **Interactions:** INT-BOARD-009
- **API contracts:** `GET /api/v1/boards/{boardId}/tasks/archived`, `PUT/DELETE /api/v1/tasks/{taskId}/archive`
- **Event contracts:** —
- **Specs:** openspec/specs/card-archive-and-comments/spec.md
- **Tests:** frontend/src/components/board/ArchivedCardsDrawer.test.tsx; frontend/src/pages/BoardPage.crud.test.tsx
- **Known limitations:** Local state only; the split build hides task deletion.
- **Next action:** REUSE · **Verification:** TEST_EXISTS

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/ArchivedCardsDrawer.tsx; develop:frontend/src/components/board/TaskDetailModal.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/TaskOpsUi.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-TASK-008 · Task activity history

- **Module:** task
- **Description:** Paginated task activity feed showing field/comment/system changes.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-007
- **Interactions:** INT-TASK-009
- **API contracts:** `GET /api/v1/tasks/{taskId}/activity`
- **Event contracts:** —
- **Specs:** —
- **Tests:** frontend/src/components/board/TaskActivityHistorySection.test.tsx
- **Known limitations:** Session storage fixture, not a server audit feed.
- **Next action:** REUSE · **Verification:** TEST_EXISTS

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardAnalyticsController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskActivityHistorySection.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/task-collaboration/TaskCollaborationPanel.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-GITCI-001 · Task Git/PR/CI read model

- **Module:** gitci
- **Description:** Show commit/PR/CI badges and task Git activity from provider-linked data, preserving attempt/head/stale semantics.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-007, SCR-WORK-006, SCR-GITCI-001
- **Interactions:** INT-GITCI-001
- **API contracts:** `GET /api/v1/gitci/workspaces/{workspaceId}/task-summaries`, `GET /api/v1/gitci/workspaces/{workspaceId}/tasks/{taskId}/activity`, `GET /api/v1/gitci/workspaces/{workspaceId}/tasks/{taskId}/pull-request`, `GET .../pull-requests/{prId}/checks`
- **Event contracts:** —
- **Specs:** openspec/specs/task-pull-request-details/spec.md; openspec/specs/git-actor-attribution/spec.md
- **Tests:** frontend/src/pages/BoardPage.gitci.test.tsx; frontend/src/components/board/TaskGitActivitySection.test.tsx
- **Known limitations:** Provider data is fixture only.
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/gitci-impl/src/main/java/io/devflow/gitci/internal/GitCiReadController.java; develop:backend/gitci-impl/src/main/java/io/devflow/gitci/internal/TaskPullRequestController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskGitBadges.tsx; develop:frontend/src/components/board/TaskGitActivitySection.tsx; develop:frontend/src/components/board/TaskPullRequestPanel.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/repository-review/TaskGitEvidencePanel.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-GITCI-002 · Pipeline evidence and PR checks

- **Module:** gitci
- **Description:** Provider check details per PR head, pipeline step evidence, log/check links and stale attempt detection.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-GITCI-001, SCR-GITCI-002, SCR-BOARD-007
- **Interactions:** INT-GITCI-003
- **API contracts:** `GET /api/v1/gitci/workspaces/{workspaceId}/tasks/{taskId}/pull-requests/{prId}/checks`
- **Event contracts:** —
- **Specs:** openspec/specs/task-pull-request-details/spec.md; openspec/changes/t-080-fix-ci-summary-and-clustering-p0/specs/ci-failure-summary/spec.md
- **Tests:** —
- **Known limitations:** STOMP timing log and per-step raw transcript are simulation only (GAP-042)
- **Next action:** ALIGN · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/gitci-impl/src/main/java/io/devflow/gitci/internal/TaskPullRequestController.java; develop:backend/gitci-impl/src/main/java/io/devflow/gitci/internal/GitHubWebhookController.java |
| productionFrontend | PARTIAL · API_CONNECTED | develop:frontend/src/components/board/TaskPullRequestPanel.tsx; develop:frontend/src/pages/BoardPage.gitci.test.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/workflows/Runs.tsx; worktree:docs/component-gallery/src/sections/PipelineEvidence.tsx |

**Evidence:** worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md

### CAP-GITCI-003 · CI failure clustering

- **Module:** gitci
- **Description:** Detect and group repeated CI failures with normalized signatures/similarity, view and request clustering.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-GITCI-003, SCR-GITCI-001, SCR-GITCI-002
- **Interactions:** INT-GITCI-006
- **API contracts:** `GET /api/v1/gitci/failures/clusters`, `POST /api/v1/gitci/failures/cluster`
- **Event contracts:** —
- **Specs:** openspec/specs/ci-failure-clustering/spec.md; openspec/changes/t-080-fix-ci-summary-and-clustering-p0/specs/ci-failure-clustering/spec.md
- **Tests:** —
- **Known limitations:** Fixture clusters; no real clustering service.
- **Next action:** REUSE · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/gitci-impl/src/main/java/io/devflow/gitci/internal/CiFailureClusterController.java; develop:openspec/specs/ci-failure-clustering/spec.md |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/CiFailureClustersPanel.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/repository-review/CiFailureClustersSection.tsx; worktree:docs/component-gallery/src/product/workflows/Runs.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-GITCI-004 · GitHub webhook ingestion

- **Module:** gitci
- **Description:** Signed GitHub webhook ingestion linking commits/PRs/CI events to tasks with idempotency and outbox.
- **Roles:** SYSTEM
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-WORK-006
- **Interactions:** —
- **API contracts:** `POST /api/v1/gitci/webhook/github`
- **Event contracts:** GitPrOpenedEvent, GitPrMergedEvent, GitCommitLinkedEvent, CiFailureDetectedEvent
- **Specs:** openspec/specs/github-repository-onboarding/spec.md
- **Tests:** —
- **Known limitations:** T-085 restricted release requires signed Git/CI demo evidence; not verified in this session
- **Next action:** PRESERVE · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/gitci-impl/src/main/java/io/devflow/gitci/internal/GitHubWebhookController.java; develop:backend/gitci-impl/src/main/java/io/devflow/gitci/internal/GitOutboxOpsController.java |
| productionFrontend | NOT_APPLICABLE · NOT_APPLICABLE | No direct UI beyond repository setup |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | NOT_APPLICABLE · NOT_APPLICABLE | — |

**Evidence:** develop:docs/ARCHITECTURE.md

### CAP-GITCI-005 · How a CI failure was solved

- **Module:** gitci
- **Description:** A member saves how a failed CI run was fixed, without approval. Later failures of the same group in the same repository show it first. It is marked verified when CI passed after the fix.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** Every member of the workspace may read and save a fix; The author, an owner or an admin may delete it
- **Business rules:** Behind devflow.gitci.resolutions.enabled, which is off by default; One current fix per repository and failure group; Verified only when a later run of the same workflow passed; Secrets and email addresses are replaced before a text is stored
- **Screens:** SCR-GITCI-001, SCR-BOARD-007
- **Interactions:** —
- **API contracts:** `GET /api/v1/gitci/workspaces/{workspaceId}/failures/{failureId}/resolution`, `PUT /api/v1/gitci/workspaces/{workspaceId}/failures/{failureId}/resolution`, `DELETE /api/v1/gitci/workspaces/{workspaceId}/failures/{failureId}/resolution`, `POST /api/v1/gitci/workspaces/{workspaceId}/failures/{failureId}/fix-prompt/dismissal`
- **Event contracts:** —
- **Specs:** openspec/changes/archive/2026-12-31-ci-ai-flow-redesign/specs/ci-team-fixes/spec.md
- **Tests:** backend/app/src/test/java/io/devflow/gitci/internal/CiFailureResolutionIntegrationTest.java; backend/app/src/test/java/io/devflow/gitci/internal/CiTeamIntegrationTest.java; frontend/src/components/board/TaskDetailModal.tabs.test.tsx
- **Known limitations:** Solved failures from before the flag was turned on have no text.
- **Next action:** PRESERVE · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | worktree:docs/product-registry/evidence/closed-loop-ci-memory/README.md |
| productionFrontend | IMPLEMENTED · API_CONNECTED | worktree:docs/product-registry/evidence/closed-loop-ci-memory/README.md |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | PARTIAL · LOCAL_STATE | worktree:docs/component-gallery/src/sections/Triage.tsx |

**Evidence:** —

### CAP-FAIL-001 · CI failure ownership and handoff

- **Module:** gitci
- **Description:** Claim/acknowledge/handoff/resolve CI failure ownership separately from task assignee, with history and approval.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-GITCI-001, SCR-GITCI-002
- **Interactions:** INT-GITCI-002
- **API contracts:** —
- **Event contracts:** CiFailureDetectedEvent
- **Specs:** docs/component-gallery/FAILURE_OWNERSHIP.md (proposal only)
- **Tests:** —
- **Known limitations:** Needs owner decision and OpenSpec before implementation; do not map to task assignee or CI status
- **Next action:** DEFER · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | PARTIAL · SERVER_MANAGED | develop:backend/gitci-impl/src/main/java/io/devflow/gitci/internal/GitCiReadController.java; develop:backend/gitci-impl/src/main/java/io/devflow/gitci/internal/TaskPullRequestController.java |
| productionFrontend | UNKNOWN · UNKNOWN | No failure ownership UI; only task assignee and CI evidence |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/FailureOwner.tsx; worktree:docs/component-gallery/src/sections/failure.ts; worktree:docs/component-gallery/FAILURE_OWNERSHIP.md |

**Evidence:** worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-AI-001 · AI chat and project Q&A

- **Module:** ai
- **Description:** Conversational assistant inside app for natural-language project questions with grounded answers and stream cancel.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** Dates, overdue and 'today' follow the time zone of the browser; clients that send none get the configured default; Answers use task keys, sprints, story points and completion dates of the workspace; Up to three finished previous turns go with a question; they are never evidence and are not stored on the server; Rules answer a question only when they understand all of it, without AI; AI fills a filter for the others and never sees the board; Every count is computed by code and every task in an answer opens the task; A judgement shows computed figures first; the AI explanation takes one turn and can be stopped; Only recent questions are kept, in the browser of the person; A question about a task uses its assignees, priority, points, sprint, checklist with ticked state and unfinished blockers; unreadable sources are named and the reader's time zone sets due dates and the current time; A free-question answer names only task keys and pull request numbers found in the data, the question or earlier turns; A greeting is answered in the panel without a model or reading project data; A message sent for the board or the workspace does not carry the task that was open before; A follow-up that only the model understands keeps the conditions of the previous answer; the model is told which conditions exist, never a name, label or text; After an AI turn was used to read a question, the explanation waits for the Explain button; An explanation with a number or task key outside the given figures is not shown
- **Screens:** SCR-AI-001
- **Interactions:** INT-AI-001, INT-AI-005
- **API contracts:** `POST /api/v1/ai/project-query`, `STOMP /app/chat, /app/chat/cancel, /user/queue/chat`, `GET /api/v1/ai/features`, `GET /api/v1/ai/project-home`, `POST /api/v1/ai/project-questions`, `POST /api/v1/ai/project-questions/explanation`
- **Event contracts:** —
- **Specs:** openspec/changes/t-082-qa-grounding-spotlighting-chat-routing/specs/project-qa/spec.md; openspec/changes/devflow-redesign-c/specs/workspace-interface/spec.md; openspec/changes/chat-sprint-and-follow-up-answers/specs/project-qa/spec.md; openspec/changes/ai-project-ask/specs/project-assistant/spec.md; openspec/changes/ai-task-context/specs/task-assistant/spec.md; openspec/changes/ai-planning-handoff/specs/project-assistant/spec.md; openspec/changes/ai-project-ask-follow-ups/specs/project-assistant/spec.md
- **Tests:** frontend/src/components/ChatPanel.test.tsx; frontend/src/components/chat/chatHistory.test.ts; frontend/src/components/ask/AskPanelBody.test.tsx; frontend/src/components/ChatPanel.ask.test.tsx; backend/ai-impl/src/test/java/io/devflow/ai/internal/ask/ProjectAskServiceTest.java; backend/ai-impl/src/test/java/io/devflow/ai/internal/assistant/TaskAiContextLoaderTest.java; backend/ai-impl/src/test/java/io/devflow/ai/internal/assistant/AssistantAnswersTest.java
- **Known limitations:** Scripted replies; no LLM or SSE.; Who was asked to review a pull request is not known. Projects with more than 2000 active tasks are refused.
- **Next action:** REUSE · **Verification:** TEST_EXISTS

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/qa/ProjectQueryController.java; develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/ChatGatewayController.java; develop:openspec/changes/t-082-qa-grounding-spotlighting-chat-routing/specs/project-qa/spec.md; worktree:backend/ai-impl/src/main/java/io/devflow/ai/internal/ask/ProjectAskController.java; worktree:backend/ai-impl/src/main/java/io/devflow/ai/internal/ask/ProjectAskService.java; worktree:backend/ai-impl/src/main/java/io/devflow/ai/internal/ProjectQuestions.java |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop:frontend/src/components/ChatPanel.tsx; develop:frontend/src/hooks/useChatWebSocket.ts; worktree:frontend/src/components/chat/chatHistory.ts; worktree:frontend/src/components/ask/AskPanelBody.tsx; worktree:frontend/src/components/ask/AskAnswer.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop:frontend/demo/server.mjs |
| gallery | PARTIAL · LOCAL_STATE | worktree:docs/component-gallery/src/sections/AiSection.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/ai-review/AiChatPanel.tsx; worktree:docs/component-gallery/src/product/index.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-AI-002 · AI task breakdown and proposal creation

- **Module:** ai
- **Description:** Break down requirement/error into editable subtasks and create them after explicit confirmation.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** Similar tasks are found without AI before anything is planned; A request that is too vague gets one to three questions, once; Reviewed tasks are created together or not at all, and a retry creates nothing twice; AI never proposes story points; A planning request typed in the project panel opens the planning table with that text and uses no AI turn until it is submitted; Splitting a task sends its title, description and checklist, and leaves the task out of similar and existing tasks; Only near existing tasks (similarity floor 0.25) are given to the model, with their status; a partial search of a large workspace is stated; Reviewed plans count created, edited and dropped tasks once per plan
- **Screens:** SCR-AI-001
- **Interactions:** INT-AI-002
- **API contracts:** `POST /api/v1/ai/task-breakdown`, `POST /api/v1/ai/plans`, `POST /api/v1/boards/{boardId}/planned-tasks`
- **Event contracts:** —
- **Specs:** openspec/changes/t-081-structured-breakdown-and-feature-routing/specs/task-breakdown/spec.md; openspec/changes/ai-planning-handoff/specs/work-planning/spec.md
- **Tests:** frontend/src/components/chat/TaskProposalCard.test.tsx; frontend/src/components/planning/PlanTasksModal.test.tsx; backend/ai-impl/src/test/java/io/devflow/ai/internal/plan/PlanServiceTest.java; backend/ai-impl/src/test/java/io/devflow/ai/internal/plan/SimilarTitlesTest.java; backend/app/src/test/java/io/devflow/board/api/PlannedTasksApiH2IntegrationTest.java
- **Known limitations:** Scripted proposals.
- **Next action:** REUSE · **Verification:** TEST_EXISTS

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/breakdown/TaskBreakdownController.java; develop:openspec/changes/t-081-structured-breakdown-and-feature-routing/specs/task-breakdown/spec.md; worktree:backend/ai-impl/src/main/java/io/devflow/ai/internal/plan/PlanController.java; worktree:backend/board-impl/src/main/java/io/devflow/board/internal/PlannedTasksController.java; worktree:backend/ai-impl/src/main/java/io/devflow/ai/internal/plan/PlanService.java; worktree:backend/ai-impl/src/main/java/io/devflow/ai/internal/plan/SimilarTitles.java; worktree:backend/board-impl/src/main/java/io/devflow/board/internal/PlannedTasksService.java |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop:frontend/src/components/chat/TaskProposalCard.tsx; worktree:frontend/src/components/planning/PlanTasksModal.tsx; worktree:frontend/src/components/planning/PlanReview.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop:frontend/demo/server.mjs |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/ai-review/AiChatPanel.tsx; worktree:docs/component-gallery/src/product/index.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-AI-003 · AI task summary

- **Module:** ai
- **Description:** Generate/read/edit/dismiss task summary from thread and Git context.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** What blocks a task is computed without AI: open blocking tasks, the open pull request, failed CI, overdue, nobody assigned; One saved summary per task and language is shared; it is made only by a click and says when the task changed since; A question about a task gets its status, assignees, priority, points, sprint, due date and current time in the reader's time zone, checklist with ticked state and unfinished blocking tasks by key and title; when a read fails the answer says which data could not be read; A drafted comment or free-question answer names no task key or pull request number that is not in the data, the question or earlier turns; unknown ones are retried once and counted
- **Screens:** SCR-BOARD-007
- **Interactions:** INT-AI-003
- **API contracts:** `POST /api/v1/ai/tasks/{taskId}/summary`, `GET /api/v1/ai/tasks/{taskId}/blockers`, `GET, POST /api/v1/ai/tasks/{taskId}/saved-summary`
- **Event contracts:** —
- **Specs:** openspec/specs/ai-task-summary-and-board-generation/spec.md; openspec/changes/ai-task-context/specs/task-assistant/spec.md; openspec/changes/ai-proposal-feedback/specs/task-assistant/spec.md
- **Tests:** frontend/src/components/board/TaskSummarySection.test.tsx; backend/ai-impl/src/test/java/io/devflow/ai/internal/assistant/TaskAiContextLoaderTest.java; backend/ai-impl/src/test/java/io/devflow/ai/internal/assistant/AssistantAnswersTest.java; backend/service-ai/src/test/java/io/devflow/split/AiTaskFeaturesSplitIntegrationTest.java; frontend/src/components/ChatPanel.context.test.tsx
- **Known limitations:** Scripted output.
- **Next action:** REUSE · **Verification:** TEST_EXISTS

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/summary/TaskSummaryController.java; worktree:backend/ai-impl/src/main/java/io/devflow/ai/internal/taskhelp/TaskHelpController.java; worktree:backend/ai-impl/src/main/java/io/devflow/ai/internal/assistant/TaskAiContextLoader.java; worktree:backend/ai-impl/src/main/java/io/devflow/ai/internal/assistant/AssistantValidator.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskSummarySection.tsx; worktree:frontend/src/components/taskHelp/TaskHelpPanel.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/ai-review/TaskSummaryPanel.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-AI-004 · AI board draft and creation

- **Module:** ai
- **Description:** Generate board/columns/tasks draft from AI prompt and confirm save as board.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** Starter tasks carry an optional priority and up to five checklist items, saved with the board or not at all; Starter tasks are never proposed in a finished column; A refused answer is asked again with the broken rule, never the refused text; Deadlines are compared with today in the member's time zone
- **Screens:** SCR-BOARD-010
- **Interactions:** INT-AI-004
- **API contracts:** `POST /api/v1/ai/board-drafts`, `POST /api/v1/workspaces/{workspaceId}/boards/from-draft`
- **Event contracts:** —
- **Specs:** openspec/specs/ai-task-summary-and-board-generation/spec.md
- **Tests:** frontend/src/components/board/AiBoardDraftModal.test.tsx; backend/ai-impl/src/test/java/io/devflow/ai/internal/draft/BoardDraftValidatorTest.java; backend/ai-impl/src/test/java/io/devflow/ai/internal/draft/BoardDraftServiceTest.java; backend/board-impl/src/test/java/io/devflow/board/internal/BoardDraftSaveServiceUnitTest.java; backend/app/src/test/java/io/devflow/ai/AiSummaryAndBoardDraftApiIntegrationTest.java
- **Known limitations:** Scripted draft.
- **Next action:** REUSE · **Verification:** TEST_EXISTS

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/draft/BoardDraftController.java; worktree:backend/ai-impl/src/main/java/io/devflow/ai/internal/draft/BoardDraftService.java; worktree:backend/ai-impl/src/main/java/io/devflow/ai/internal/draft/BoardDraftValidator.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardController.java; worktree:backend/board-impl/src/main/java/io/devflow/board/internal/BoardDraftSaveService.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/AiBoardDraftModal.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/ai-review/AiBoardDraftDialog.tsx; worktree:docs/component-gallery/src/product/index.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-AI-005 · AI suggested fix and checklist proposal

- **Module:** ai
- **Description:** Request fix for failed CI attempt, show summary/diff/confidence, select checklist suggestions and confirm per-item writes; copy Markdown/MCP handoff.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** A checklist for a task with only a title starts after the member adds a description or chooses to use the title; A checklist request that is refused for the task, membership or archive uses no AI turn; The web reports a proposed checklist as accepted, changed or rejected when answers are recorded
- **Screens:** SCR-BOARD-007, SCR-GITCI-001, SCR-GITCI-002
- **Interactions:** INT-GITCI-004, INT-GITCI-005
- **API contracts:** `POST /api/v1/ai/tasks/{taskId}/suggested-fix`, `POST /api/v1/ai/tasks/{taskId}/checklist`
- **Event contracts:** —
- **Specs:** openspec/specs/ai-suggested-fix-and-checklist/spec.md; openspec/changes/t-080-fix-ci-summary-and-clustering-p0/specs/ci-failure-summary/spec.md; openspec/changes/ai-proposal-feedback/specs/task-assistant/spec.md
- **Tests:** frontend/src/components/board/TaskAiFixSection.test.tsx; frontend/src/components/board/aiFixCommand.test.ts
- **Known limitations:** Scripted AI response.
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/fix/SuggestedFixController.java; develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/fix/AiChecklistController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskAiFixSection.tsx; develop:frontend/src/components/board/aiFixCommand.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/ai-review/TaskAiFixPanel.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md

### CAP-MCP-001 · MCP server and PAT tools

- **Module:** mcp
- **Description:** Authenticated MCP tools over SSE/stream: project Q&A (rules before the model), one task with description and checklist, My Tasks with key and priority, CI failure lookup, plus suggested fix MCP handoff command copy.
- **Roles:** USER
- **Permission rules:** Personal access token scoped to caller; no PAT embedding in UI
- **Business rules:** —
- **Screens:** SCR-GITCI-002, SCR-ACCT-002
- **Interactions:** —
- **API contracts:** `GET /sse`, `POST /mcp/message`, `POST/DELETE /api/v1/auth/tokens`
- **Event contracts:** —
- **Specs:** openspec/specs/mcp-server/spec.md
- **Tests:** backend/app/src/test/java/io/devflow/auth/api/PersonalAccessTokenApiIntegrationTest.java; backend/app/src/test/java/io/devflow/ai/McpServerIntegrationTest.java; backend/service-ai/src/test/java/io/devflow/split/McpSplitIntegrationTest.java; backend/ai-impl/src/test/java/io/devflow/ai/internal/tasks/TaskDetailsServiceTest.java
- **Known limitations:** T-085 restricted demo keeps MCP closed by default
- **Next action:** PRESERVE · **Verification:** TEST_EXISTS

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/McpToolConfig.java; develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/PersonalAccessTokenController.java; develop:openspec/specs/mcp-server/spec.md |
| productionFrontend | PARTIAL · API_CONNECTED | develop:frontend/src/components/board/aiFixCommand.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | PARTIAL · LOCAL_STATE | worktree:docs/component-gallery/src/sections/Triage.tsx; worktree:docs/component-gallery/src/product/account/index.tsx |

**Evidence:** worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md

### CAP-NOTIF-001 · In-app notifications

- **Module:** notification
- **Description:** Notification bell/unread badge, paginated list, mark one/all read, mute task, realtime sync and reconnect resync.
- **Roles:** USER
- **Permission rules:** —
- **Business rules:** A deadline alert gives its reasons in the reader's language; A HIGH deadline alert is sent at once; MEDIUM and LOW are collected into one alert a day at the person's digest time
- **Screens:** SCR-NOTIF-001, SCR-NOTIF-002
- **Interactions:** INT-SHELL-002, INT-NOTIF-001, INT-NOTIF-002, INT-NOTIF-003, INT-NOTIF-005
- **API contracts:** `GET /api/v1/notifications`, `GET /api/v1/notifications/unread-count`, `PATCH /api/v1/notifications/{id}/read`, `POST /api/v1/notifications/read-all`, `DELETE /api/v1/notifications/{id}`
- **Event contracts:** —
- **Specs:** openspec/specs/task-comment-notifications/spec.md; openspec/changes/ai-deadline-risk-alerts/specs/deadline-risk-detection/spec.md
- **Tests:** frontend/src/components/notification/NotificationBell.test.tsx; frontend/src/components/notification/notificationText.test.ts
- **Known limitations:** No server mark-unread or search/filter API; prototype claim/handoff notices and checklist notices are not backend events
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationController.java |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop:frontend/src/components/notification/NotificationBell.tsx; develop:frontend/src/components/notification/NotificationDropdown.tsx; develop:frontend/src/hooks/useNotificationSync.ts |
| frontendDemo | PARTIAL · FIXTURE | develop:frontend/demo/fixtures.mjs |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/shell/quick-actions.tsx; worktree:docs/component-gallery/src/sections/Inbox.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-NOTIF-002 · Notification preferences and mute

- **Module:** notification
- **Description:** Per-user categories × in-app/email, digest time/zone and preview, task/workspace mute controls.
- **Roles:** USER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-NOTIF-003, SCR-NOTIF-002, SCR-ACCT-001
- **Interactions:** INT-ACCT-005, INT-NOTIF-004, INT-NOTIF-006
- **API contracts:** `GET/PUT /api/v1/notifications/preferences`, `GET/POST /api/v1/notifications/mute`, `GET /api/v1/notifications/digest/preview`
- **Event contracts:** —
- **Specs:** openspec/specs/notification-email-delivery/spec.md; openspec/changes/m-003-mobile-backend-prereqs/specs/notification-email-delivery/spec.md
- **Tests:** frontend/src/components/account/NotificationSettingsSection.test.tsx
- **Known limitations:** Prototype preview is local; no real digest scheduling; workspace mute/board mute API UI not exposed in SPA yet
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationSettingsController.java; develop:openspec/specs/notification-email-delivery/spec.md |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/account/NotificationSettingsSection.tsx; develop:frontend/src/components/notification/NotificationMuteMenu.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | VISUAL_ONLY · FIXTURE | worktree:docs/component-gallery/src/sections/Inbox.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/WorkspaceSettings.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, worktree:docs/product-registry/evidence/pr-0/frontend/MERGE.md, worktree:docs/product-registry/evidence/pr-1/REVIEW.md

### CAP-NOTIF-003 · Email notification delivery

- **Module:** notification
- **Description:** Email channel preferences, digest schedule/quiet hours and email delivery pipeline.
- **Roles:** USER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-NOTIF-003
- **Interactions:** —
- **API contracts:** `GET/PUT /api/v1/notifications/preferences`, `GET /api/v1/notifications/digest/preview`
- **Event contracts:** —
- **Specs:** openspec/specs/notification-email-delivery/spec.md
- **Tests:** —
- **Known limitations:** Not verified live in this session
- **Next action:** PRESERVE · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationSettingsController.java; develop:openspec/specs/notification-email-delivery/spec.md |
| productionFrontend | PARTIAL · API_CONNECTED | develop:frontend/src/components/account/NotificationSettingsSection.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | UNKNOWN · UNKNOWN | No email delivery in prototype; local preview only |

**Evidence:** worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md

### CAP-NOTIF-004 · Chat webhook alerts

- **Module:** notification
- **Description:** Slack/Discord/Teams integration with event selection, test delivery, retry and circuit breaker.
- **Roles:** OWNER, ADMIN
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-WORK-007
- **Interactions:** INT-WORK-005, INT-NOTIF-007
- **API contracts:** `GET/POST/PUT/DELETE /api/v1/workspaces/{workspaceId}/webhooks`, `POST /api/v1/workspaces/{workspaceId}/webhooks/{webhookId}/test`
- **Event contracts:** —
- **Specs:** openspec/specs/chat-webhook-alerts/spec.md
- **Tests:** frontend/src/pages/WorkspaceWebhookSettingsPage.test.tsx
- **Known limitations:** No HTTP delivery or circuit breaker behaviour.
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/ChatWebhookController.java; develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/ChatWebhookService.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/WorkspaceWebhookSettingsPage.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/notifications-settings/WebhookSettingsPanel.tsx; worktree:docs/component-gallery/src/sections/WorkspaceSettings.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-SEARCH-001 · Workspace task search

- **Module:** search
- **Description:** Workspace-scoped task search across boards/tasks with permissions and deep-link opening.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-AI-002, SCR-BOARD-006
- **Interactions:** INT-SEARCH-001
- **API contracts:** `GET /api/v1/workspaces/{workspaceId}/tasks/search`
- **Event contracts:** —
- **Specs:** openspec/specs/workspace-task-discovery/spec.md
- **Tests:** frontend/src/components/search/GlobalSearch.test.tsx
- **Known limitations:** Prototype does not enforce workspace scoping or stale permission on result
- **Next action:** CONNECT · **Verification:** STALE_EVIDENCE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskDiscoveryController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/search/GlobalSearch.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/shell/quick-actions.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, runtime:docs/product-registry/evidence/batch-2/results.json

### CAP-RT-001 · Board realtime synchronization

- **Module:** realtime
- **Description:** STOMP board subscriptions, snapshots after reconnect, remote event dedupe and optimistic update reconciliation.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-002
- **Interactions:** —
- **API contracts:** —
- **Event contracts:** Board task change events via STOMP /topic/boards/{boardId}
- **Specs:** openspec/changes/t-077-ux-polish-i18n-shortcuts-presence/specs/ux-polish-i18n-shortcuts-presence-reactions/spec.md; openspec/changes/devflow-redesign-c/specs/workspace-interface/spec.md
- **Tests:** frontend/src/realtime/boardMutation.test.ts; backend/app/src/test/java/io/devflow/gitci/GitCiReadApiAndRealtimeIntegrationTest.java
- **Known limitations:** Prototype realtime is simulated only; T-085 five-service transport is spec only
- **Next action:** PRESERVE · **Verification:** TEST_EXISTS

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/app/src/main/java/io/devflow/config/WebSocketConfig.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardPresenceController.java |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop:frontend/src/hooks/useBoardSync.ts; develop:frontend/src/board/boardSyncCoordinator.ts; develop:frontend/src/realtime/boardMutation.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | PARTIAL · LOCAL_STATE | worktree:docs/component-gallery/src/product/Demo.tsx; worktree:docs/component-gallery/src/sections/Inbox.tsx |

**Evidence:** develop:docs/ARCHITECTURE.md, worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md

### CAP-RT-002 · Board presence

- **Module:** realtime
- **Description:** Realtime board presence snapshot and connection status shown in board presence bar.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-BOARD-002
- **Interactions:** —
- **API contracts:** `GET /api/v1/boards/{boardId}/presence`
- **Event contracts:** —
- **Specs:** —
- **Tests:** frontend/src/components/board/BoardPresenceBar.test.tsx
- **Known limitations:** Presence is simulated; no socket snapshot or join/leave events.
- **Next action:** EXTEND · **Verification:** TEST_EXISTS

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardPresenceController.java |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop:frontend/src/components/board/BoardPresenceBar.tsx; develop:frontend/src/realtime/boardPresence.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | PARTIAL · LOCAL_STATE | worktree:docs/component-gallery/src/product/task-collaboration/BoardPresenceStrip.tsx |

**Evidence:** worktree:docs/component-gallery/audit/09-UI_INTERACTION_REAUDIT.md

### CAP-RT-003 · Notification realtime sync

- **Module:** realtime
- **Description:** STOMP /user/queue/notifications delivery, unread count sync, reconnect and dedupe.
- **Roles:** USER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-NOTIF-001, SCR-NOTIF-002
- **Interactions:** —
- **API contracts:** —
- **Event contracts:** TaskAssignedEvent, TaskCommentedEvent, TaskWatcherSubscribedEvent
- **Specs:** openspec/specs/task-comment-notifications/spec.md
- **Tests:** frontend/src/hooks/notificationStore.test.ts
- **Known limitations:** Prototype reconnect/retry is visual simulation only
- **Next action:** PRESERVE · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationController.java |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop:frontend/src/hooks/useNotificationSync.ts; develop:frontend/src/stores/notificationStore.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | PARTIAL · LOCAL_STATE | worktree:docs/component-gallery/src/sections/Inbox.tsx |

**Evidence:** worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md

### CAP-RT-004 · Chat streaming realtime

- **Module:** realtime
- **Description:** Chat WebSocket stream chunks/cancel, user-scoped queue and task proposal frames.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-AI-001
- **Interactions:** —
- **API contracts:** —
- **Event contracts:** Chat STOMP /app/chat, /app/chat/cancel, /user/queue/chat
- **Specs:** openspec/changes/devflow-redesign-c/specs/workspace-interface/spec.md
- **Tests:** —
- **Known limitations:** No real streaming transport.
- **Next action:** PRESERVE · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/ChatGatewayController.java |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop:frontend/src/hooks/useChatWebSocket.ts; develop:frontend/src/components/chat/chatStream.ts |
| frontendDemo | PARTIAL · FIXTURE | develop:frontend/demo/server.mjs |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | PARTIAL · LOCAL_STATE | worktree:docs/component-gallery/src/product/ai-review/AiChatPanel.tsx; worktree:docs/component-gallery/src/product/index.tsx |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-A11Y-001 · Accessibility baseline

- **Module:** accessibility
- **Description:** Keyboard navigation, focus restoration, skip link, 44px touch targets, WCAG AA contrast, axe scans and manual checks.
- **Roles:** MEMBER, ADMIN, OWNER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-SHELL-001, SCR-BOARD-007, SCR-BOARD-016, SCR-SHELL-002, SCR-SHELL-003
- **Interactions:** INT-A11Y-001
- **API contracts:** —
- **Event contracts:** —
- **Specs:** openspec/changes/t-077-ux-polish-i18n-shortcuts-presence/specs/ux-polish-i18n-shortcuts-presence-reactions/spec.md; docs/component-gallery/DESIGN_SYSTEM.md
- **Tests:** —
- **Known limitations:** Manual axe items open; three legacy script failures remain GAP-055; screen reader/Safari/physical device not verified
- **Next action:** EXTEND · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | NOT_APPLICABLE · NOT_APPLICABLE | — |
| productionFrontend | PARTIAL · UNKNOWN | develop:frontend/src/components/common/UiPrimitives.tsx; develop:frontend/src/components/common/PageBoundary.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | PARTIAL · LOCAL_STATE | worktree:docs/component-gallery/DESIGN_SYSTEM.md; runtime:docs/component-gallery/audit/evidence/batch-1-5/identity-matrix.jsonl; runtime:docs/component-gallery/audit/evidence/batch-1-5/product-matrix.json |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, runtime:docs/component-gallery/audit/11-BATCH_1_5_REVIEW.md

### CAP-I18N-001 · Internationalization (VI/EN)

- **Module:** internationalization
- **Description:** Vietnamese/English messages across production and prototype, persisted locale in production/document lang, locale-aware formatting.
- **Roles:** USER
- **Permission rules:** —
- **Business rules:** —
- **Screens:** SCR-SHELL-001
- **Interactions:** INT-A11Y-002
- **API contracts:** —
- **Event contracts:** —
- **Specs:** openspec/changes/t-077-ux-polish-i18n-shortcuts-presence/specs/ux-polish-i18n-shortcuts-presence-reactions/spec.md
- **Tests:** frontend/src/i18n/I18nProvider.test.tsx
- **Known limitations:** Prototype locale persists in local storage; translation coverage across production pages was not audited.
- **Next action:** ALIGN · **Verification:** SOURCE_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | NOT_APPLICABLE · NOT_APPLICABLE | — |
| productionFrontend | IMPLEMENTED · LOCAL_STATE | develop:frontend/src/i18n/I18nProvider.tsx; develop:frontend/src/i18n/messages.vi.ts; develop:frontend/src/i18n/messages.en.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | PARTIAL · LOCAL_STATE | worktree:docs/component-gallery/src/product/shell/index.tsx; runtime:docs/component-gallery/audit/evidence/batch-1-5/product-matrix.json |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### CAP-PLAT-001 · Five-service restricted release profile (T-085)

- **Module:** platform
- **Description:** Specification for splitting monolith into five services + gateway with five databases, restricted route profile, signed Git/CI flow and Expo demo.
- **Roles:** SYSTEM
- **Permission rules:** —
- **Business rules:** —
- **Screens:** —
- **Interactions:** —
- **API contracts:** —
- **Event contracts:** —
- **Specs:** openspec/changes/archive/2026-12-31-t-085-five-service-migration/
- **Tests:** —
- **Known limitations:** Does not gate full product parity; separate release verification required
- **Next action:** INVESTIGATE · **Verification:** NOT_VERIFIED

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | SPEC_ONLY · NOT_APPLICABLE | develop:openspec/changes/archive/2026-12-31-t-085-five-service-migration/design.md; develop:openspec/changes/archive/2026-12-31-t-085-five-service-migration/proposal.md |
| productionFrontend | NOT_APPLICABLE · NOT_APPLICABLE | Profile is backend/gateway behavior; frontend must handle closed routes |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | — |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | PARTIAL · UNKNOWN | worktree:docs/component-gallery/src/product/Demo.tsx |

**Evidence:** worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md, worktree:docs/component-gallery/audit/08-DESIGN_FREEZE_CHECKLIST.md
