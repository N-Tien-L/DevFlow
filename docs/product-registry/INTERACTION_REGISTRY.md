<!-- GENERATED FILE — do not edit tables by hand. Source: docs/product-registry/data/interactions. Run: node docs/product-registry/scripts/generate.mjs -->
# Interaction Registry

> **81 business interactions.** Presence of a button or handler does not mean the interaction is complete. Each interaction records its surface status separately and distinguishes visual-only, toast-only, mock local state, navigation to an incomplete destination, complete demo journey, API-connected and realtime-connected behavior.

## Classification

- Buttons with no handler: recorded as `VISUAL_ONLY`/missing states where observed.
- Handler with toast only: recorded as `PARTIAL` + `LOCAL_STATE` and noted.
- Mock state / session persistence: `LOCAL_STATE` or `FIXTURE`.
- Navigation to incomplete destination: noted in `navigationTarget`/`missingStates`.
- Full demo journey: prototype `IMPLEMENTED` + `RUNTIME_VERIFIED` with journey evidence.
- Real API / persistence / realtime: production/backend surfaces `API_CONNECTED`/`REALTIME_CONNECTED`; prototype never claimed as real API persistence.

## Interaction matrix

| ID | Capability | Screen | Interaction | Backend | Prod FE | Prototype | Data source | States | Missing | Verification | Next |
|---|---|---|---|---|---|---|---|---|---|---|---|
| INT-AUTH-001 | CAP-AUTH-001 | SCR-AUTH-001 | Sign in with email and password | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 7 | 1 | SOURCE_VERIFIED | PRESERVE |
| INT-AUTH-002 | CAP-AUTH-004 | SCR-AUTH-001 | Continue with GitHub / OAuth callback | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 5 | 1 | SOURCE_VERIFIED | ALIGN |
| INT-AUTH-003 | CAP-AUTH-005 | SCR-AUTH-007 | Verify MFA challenge | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 5 | 1 | SOURCE_VERIFIED | PRESERVE |
| INT-AUTH-004 | CAP-AUTH-002 | SCR-AUTH-002 | Register account and resend verification | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 4 | 2 | SOURCE_VERIFIED | PRESERVE |
| INT-AUTH-005 | CAP-AUTH-003 | SCR-AUTH-005 | Forgot and reset password | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 4 | 1 | SOURCE_VERIFIED | PRESERVE |
| INT-AUTH-006 | CAP-AUTH-006 | SCR-SHELL-001 | Session expiry and renewal with return-to | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 7 | 2 | TEST_PASSED | ALIGN |
| INT-AUTH-007 | CAP-AUTH-006 | SCR-SHELL-001 | Sign out | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 3 | 1 | SOURCE_VERIFIED | PRESERVE |
| INT-AUTH-008 | CAP-WORK-004 | SCR-WORK-008 | Accept workspace invitation | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 8 | 1 | TEST_PASSED | PRESERVE |
| INT-AUTH-009 | CAP-WORK-001 | SCR-WORK-002 | Create workspace and first board then task | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 8 | 2 | TEST_PASSED | MERGE |
| INT-ACCT-001 | CAP-IDENT-002 | SCR-ACCT-001 | Link or unlink GitHub account | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 5 | 1 | SOURCE_VERIFIED | PRESERVE |
| INT-ACCT-002 | CAP-IDENT-003 | SCR-ACCT-001 | Enable MFA and replace recovery codes | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 5 | 2 | SOURCE_VERIFIED | PRESERVE |
| INT-ACCT-003 | CAP-IDENT-004 | SCR-ACCT-002 | Revoke browser session | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 4 | 1 | SOURCE_VERIFIED | ALIGN |
| INT-ACCT-004 | CAP-IDENT-005 | SCR-ACCT-002 | Create, copy and revoke personal access token | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 7 | 1 | SOURCE_VERIFIED | PRESERVE |
| INT-ACCT-005 | CAP-NOTIF-002 | SCR-NOTIF-003 | Open notification preferences from account/settings | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 2 | 1 | SOURCE_VERIFIED | PRESERVE |
| INT-ACCT-006 | CAP-IDENT-006 | SCR-ACCT-002 | Delete account with verification | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 5 | 1 | SOURCE_VERIFIED | PRESERVE |
| INT-WORK-001 | CAP-WORK-009 | SCR-WORK-001 | Switch workspace and board | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 6 | 1 | TEST_PASSED | PRESERVE |
| INT-WORK-002 | CAP-WORK-003 | SCR-WORK-003 | Invite, change role, revoke member/invitation | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 5 | 4 | STALE_EVIDENCE | EXTEND |
| INT-WORK-003 | CAP-WORK-002 | SCR-WORK-004 | Rename workspace, set default board, delete workspace | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | API_CONNECTED | 4 | 1 | STALE_EVIDENCE | REUSE |
| INT-WORK-004 | CAP-WORK-005 | SCR-WORK-006 | Connect repository and rotate webhook secret | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 4 | 0 | SOURCE_VERIFIED | EXTEND |
| INT-WORK-005 | CAP-NOTIF-004 | SCR-WORK-007 | Toggle and test chat webhook channel | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 5 | 1 | SOURCE_VERIFIED | EXTEND |
| INT-WORK-006 | CAP-WORK-007 | SCR-WORK-005 | Filter and export audit logs | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | API_CONNECTED | 3 | 1 | STALE_EVIDENCE | REUSE |
| INT-SHELL-001 | CAP-SHELL-002 | SCR-AI-002 | Open Ctrl/Cmd K search and jump | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 7 | 1 | SOURCE_VERIFIED | CONNECT |
| INT-SHELL-002 | CAP-NOTIF-001 | SCR-NOTIF-001 | Open bell and mark notification read | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 6 | 1 | SOURCE_VERIFIED | PRESERVE |
| INT-SHELL-003 | CAP-SHELL-003 | SCR-SHELL-001 | Toggle language and theme | NOT_APPLICABLE | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 4 | 1 | SOURCE_VERIFIED | ALIGN |
| INT-SHELL-004 | CAP-SHELL-001 | SCR-SHELL-002 | Open mobile navigation drawer and switch context | NOT_APPLICABLE | IMPLEMENTED | IMPLEMENTED | COMPOSED | 5 | 1 | SOURCE_VERIFIED | PRESERVE |
| INT-SHELL-005 | CAP-SHELL-004 | SCR-BOARD-016 | Use board keyboard shortcuts | NOT_APPLICABLE | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 8 | 2 | SOURCE_VERIFIED | ALIGN |
| INT-SHELL-006 | CAP-DASH-001 | SCR-SHELL-003 | Open deep link and handle invalid/unknown route | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 5 | 1 | SOURCE_VERIFIED | PRESERVE |
| INT-DASH-001 | CAP-DASH-001 | SCR-DASH-001 | Switch dashboard persona | NOT_APPLICABLE | UNKNOWN | IMPLEMENTED | LOCAL_STATE | 3 | 1 | SOURCE_VERIFIED | DEFER |
| INT-DASH-002 | CAP-DASH-001 | SCR-DASH-001 | Filter dashboard work by status/owner/date and open task | PARTIAL | PARTIAL | IMPLEMENTED | LOCAL_STATE | 5 | 2 | SOURCE_VERIFIED | DEFER |
| INT-DASH-003 | CAP-DASH-001 | SCR-DASH-001 | Pin or hide dashboard widgets | UNKNOWN | UNKNOWN | IMPLEMENTED | LOCAL_STATE | 3 | 1 | SOURCE_VERIFIED | DEFER |
| INT-DASH-004 | CAP-DASH-002 | SCR-BOARD-006 | Open task from dashboard/My Tasks | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 4 | 1 | SOURCE_VERIFIED | PRESERVE |
| INT-DASH-005 | CAP-DASH-003 | SCR-DASH-001 | Load more board activity / view progress | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 4 | 0 | SOURCE_VERIFIED | CONNECT |
| INT-BOARD-001 | CAP-BOARD-001 | SCR-BOARD-009 | Create board | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 6 | 1 | TEST_PASSED | MERGE |
| INT-BOARD-002 | CAP-BOARD-001 | SCR-BOARD-011 | Edit board settings and lifecycle | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | API_CONNECTED | 5 | 1 | TEST_EXISTS | REUSE |
| INT-BOARD-003 | CAP-BOARD-001 | SCR-BOARD-012 | Manage board columns and WIP | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 4 | 0 | TEST_PASSED | EXTEND |
| INT-BOARD-004 | CAP-BOARD-003 | SCR-BOARD-002 | Switch board views | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 6 | 1 | SOURCE_VERIFIED | MERGE |
| INT-BOARD-005 | CAP-TASK-001 | SCR-BOARD-008 | Create task quickly or with full fields | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 5 | 0 | TEST_PASSED | EXTEND |
| INT-BOARD-006 | CAP-BOARD-002 | SCR-BOARD-002 | Move card between columns (drag/pointer/touch/keyboard) | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 10 | 5 | TEST_PASSED | MERGE |
| INT-BOARD-007 | CAP-BOARD-004 | SCR-BOARD-002 | Search and filter board | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 6 | 0 | SOURCE_VERIFIED | EXTEND |
| INT-BOARD-008 | CAP-BOARD-005 | SCR-BOARD-002 | Select rows and run bulk actions with undo | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 4 | 1 | SOURCE_VERIFIED | EXTEND |
| INT-BOARD-009 | CAP-TASK-007 | SCR-BOARD-013 | Browse archived cards, restore or delete | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | API_CONNECTED | 1 | 0 | SOURCE_VERIFIED | REUSE |
| INT-BOARD-010 | CAP-BOARD-010 | SCR-BOARD-014 | Manage labels and assign to task | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 1 | 0 | SOURCE_VERIFIED | EXTEND |
| INT-BOARD-011 | CAP-BOARD-011 | SCR-BOARD-015 | Define custom fields and edit task values | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | API_CONNECTED | 2 | 0 | SOURCE_VERIFIED | REUSE |
| INT-BOARD-012 | CAP-BOARD-012 | SCR-BOARD-002 | Export board CSV/PDF | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | API_CONNECTED | 1 | 1 | SOURCE_VERIFIED | REUSE |
| INT-BOARD-013 | CAP-BOARD-006 | SCR-BOARD-003 | Rank backlog and run sprint lifecycle | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 4 | 0 | SOURCE_VERIFIED | EXTEND |
| INT-BOARD-014 | CAP-BOARD-007 | SCR-BOARD-002 | Navigate calendar and open/edit task schedule | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 7 | 3 | SOURCE_VERIFIED | EXTEND |
| INT-BOARD-015 | CAP-BOARD-007 | SCR-BOARD-003 | Inspect timeline/sprint roadmap | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 6 | 0 | SOURCE_VERIFIED | EXTEND |
| INT-BOARD-016 | CAP-BOARD-008 | SCR-BOARD-004 | View board analytics reports | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | API_CONNECTED | 1 | 0 | TEST_EXISTS | REUSE |
| INT-BOARD-017 | CAP-BOARD-009 | SCR-BOARD-005 | Manage automation, templates and recurring tasks | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | API_CONNECTED | 1 | 0 | SOURCE_VERIFIED | REUSE |
| INT-TASK-001 | CAP-TASK-002 | SCR-BOARD-007 | Open and close task detail from source | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 9 | 1 | SOURCE_VERIFIED | PRESERVE |
| INT-TASK-002 | CAP-TASK-001 | SCR-BOARD-007 | Edit task title | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 7 | 2 | TEST_PASSED | ALIGN |
| INT-TASK-003 | CAP-TASK-001 | SCR-BOARD-008 | Edit task fields (description, assignee, priority, dates) | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 3 | 1 | SOURCE_VERIFIED | EXTEND |
| INT-TASK-004 | CAP-TASK-003 | SCR-BOARD-007 | Reply, edit and delete task comments with mentions | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 5 | 0 | SOURCE_VERIFIED | EXTEND |
| INT-TASK-005 | CAP-TASK-003 | SCR-BOARD-007 | Toggle emoji reaction on comment | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 4 | 2 | SOURCE_VERIFIED | PRESERVE |
| INT-TASK-006 | CAP-TASK-004 | SCR-BOARD-007 | Tick/add checklist items and subscribe watcher | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 3 | 1 | SOURCE_VERIFIED | EXTEND |
| INT-TASK-007 | CAP-TASK-005 | SCR-BOARD-007 | Upload, download and delete task attachment | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | API_CONNECTED | 1 | 1 | TEST_EXISTS | REUSE |
| INT-TASK-008 | CAP-TASK-006 | SCR-BOARD-007 | Set task type/story points and manage dependencies | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | API_CONNECTED | 1 | 0 | TEST_EXISTS | REUSE |
| INT-TASK-009 | CAP-TASK-008 | SCR-BOARD-007 | View task activity history | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | API_CONNECTED | 1 | 1 | TEST_EXISTS | REUSE |
| INT-GITCI-001 | CAP-GITCI-001 | SCR-BOARD-007 | Open PR/CI linked from a task | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 4 | 2 | SOURCE_VERIFIED | EXTEND |
| INT-GITCI-002 | CAP-FAIL-001 | SCR-GITCI-002 | Claim, request help and hand off CI failure | UNKNOWN | UNKNOWN | IMPLEMENTED | LOCAL_STATE | 9 | 1 | SOURCE_VERIFIED | DEFER |
| INT-GITCI-003 | CAP-GITCI-002 | SCR-GITCI-001 | Filter PR/CI runs list | PARTIAL | PARTIAL | IMPLEMENTED | LOCAL_STATE | 6 | 1 | SOURCE_VERIFIED | ALIGN |
| INT-GITCI-004 | CAP-AI-005 | SCR-GITCI-002 | Analyze CI failure, retry and accept checklist items | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 9 | 3 | SOURCE_VERIFIED | EXTEND |
| INT-GITCI-005 | CAP-AI-005 | SCR-GITCI-002 | Copy AI Markdown or MCP command | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 3 | 1 | SOURCE_VERIFIED | PRESERVE |
| INT-GITCI-006 | CAP-GITCI-003 | SCR-GITCI-003 | View or request CI failure clusters | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | API_CONNECTED | 1 | 0 | SOURCE_VERIFIED | REUSE |
| INT-AI-001 | CAP-AI-001 | SCR-AI-001 | Open chat panel, ask project question and cancel stream | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | API_CONNECTED | 3 | 1 | TEST_EXISTS | REUSE |
| INT-AI-002 | CAP-AI-002 | SCR-AI-001 | Approve task proposal from chat | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | API_CONNECTED | 2 | 0 | TEST_EXISTS | REUSE |
| INT-AI-003 | CAP-AI-003 | SCR-BOARD-007 | Generate and manage task summary | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 1 | 0 | SOURCE_VERIFIED | REUSE |
| INT-AI-004 | CAP-AI-004 | SCR-BOARD-010 | Generate and confirm AI board draft | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | API_CONNECTED | 3 | 0 | TEST_EXISTS | REUSE |
| INT-AI-005 | CAP-AI-001 | SCR-AI-001 | Ask grounded project Q&A in chat | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | API_CONNECTED | 1 | 1 | SOURCE_VERIFIED | REUSE |
| INT-NOTIF-001 | CAP-NOTIF-001 | SCR-NOTIF-001 | Open notification and navigate to target | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 6 | 1 | SOURCE_VERIFIED | PRESERVE |
| INT-NOTIF-002 | CAP-NOTIF-001 | SCR-NOTIF-002 | Filter/search inbox and preview notification | PARTIAL | UNKNOWN | IMPLEMENTED | LOCAL_STATE | 8 | 3 | SOURCE_VERIFIED | ALIGN |
| INT-NOTIF-003 | CAP-NOTIF-001 | SCR-NOTIF-002 | Mark notification read or read all | PARTIAL | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 4 | 1 | SOURCE_VERIFIED | ALIGN |
| INT-NOTIF-004 | CAP-NOTIF-002 | SCR-NOTIF-002 | Mute notification for a task | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 4 | 2 | SOURCE_VERIFIED | EXTEND |
| INT-NOTIF-005 | CAP-NOTIF-001 | SCR-NOTIF-002 | Recover inbox after disconnect/offline | PARTIAL | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 4 | 1 | SOURCE_VERIFIED | ALIGN |
| INT-NOTIF-006 | CAP-NOTIF-002 | SCR-NOTIF-003 | Configure notification preferences, digest and preview | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 7 | 2 | SOURCE_VERIFIED | ALIGN |
| INT-NOTIF-007 | CAP-NOTIF-004 | SCR-WORK-007 | Simulate webhook retry after delivery failure | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 5 | 1 | SOURCE_VERIFIED | PRESERVE |
| INT-SEARCH-001 | CAP-SEARCH-001 | SCR-AI-002 | Search workspace task and open deep link | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 5 | 2 | STALE_EVIDENCE | CONNECT |
| INT-A11Y-001 | CAP-A11Y-001 | SCR-SHELL-001 | Skip to main content and focus management | NOT_APPLICABLE | IMPLEMENTED | IMPLEMENTED | NOT_APPLICABLE | 5 | 4 | SOURCE_VERIFIED | EXTEND |
| INT-A11Y-002 | CAP-I18N-001 | SCR-SHELL-001 | Switch language preserving open task/filter | NOT_APPLICABLE | IMPLEMENTED | IMPLEMENTED | LOCAL_STATE | 3 | 2 | SOURCE_VERIFIED | ALIGN |
| INT-A11Y-003 | CAP-AUTH-006 | SCR-SHELL-001 | Handle expired session modal and return to source | IMPLEMENTED | IMPLEMENTED | IMPLEMENTED | COMPOSED | 5 | 2 | TEST_PASSED | ALIGN |
| INT-A11Y-004 | CAP-SHELL-005 | SCR-SHELL-003 | Recover from route/render error or unknown link | NOT_APPLICABLE | IMPLEMENTED | PARTIAL | COMPOSED | 3 | 2 | SOURCE_VERIFIED | EXTEND |

## Interaction records

### INT-AUTH-001 · Sign in with email and password

- **Capability:** CAP-AUTH-001 · **Screen:** SCR-AUTH-001
- **Trigger:** Submit /login form (Enter or button)
- **Preconditions:** Valid email/password; Turnstile satisfied
- **Allowed roles:** GUEST
- **State:** idle -> submitting -> authenticated \| challenge \| error → Authenticated session and redirect to returnTo or /workspaces
- **Transition:** Session none -> authenticated; pending if MFA
- **Navigation target:** /workspaces or returnTo
- **Connected data source:** COMPOSED
- **Implemented states:** idle; field validation; security check; submitting; error; pending; success
- **Missing states:** 429 countdown production verified? (prototype has demo cooldown)
- **Error handling:** Field errors; neutral auth errors; simulated 429/503/challenge fail in prototype
- **Keyboard / mobile:** Form submit + focus first invalid / Verified 390/360 in identity matrix
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/LoginPage.tsx; develop:frontend/src/pages/LoginPage.test.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/auth/EmailForm.tsx; worktree:docs/component-gallery/src/product/identity/session.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/10-BATCH_1_REVIEW.md

### INT-AUTH-002 · Continue with GitHub / OAuth callback

- **Capability:** CAP-AUTH-004 · **Screen:** SCR-AUTH-001
- **Trigger:** Click Continue with GitHub → authorize/deny/expire
- **Preconditions:** Provider enabled
- **Allowed roles:** GUEST
- **State:** idle -> pendingOAuth -> callback outcome -> authenticated/error → Successful GitHub sign-in returns to safe destination; denial/expiry returns with message
- **Transition:** pending OAuth -> callback consumed -> authenticated or guest
- **Navigation target:** #product/oauth/github/callback; production /oauth/github/callback
- **Connected data source:** COMPOSED
- **Implemented states:** provider disabled hidden; authorize; deny; expire; allow -> MFA optional
- **Missing states:** Real external provider exchange
- **Error handling:** Notice on login for deny/expire; callback expired message
- **Keyboard / mobile:** Buttons reachable / Verified by identity routes
- **Verification:** SOURCE_VERIFIED · **Next action:** ALIGN

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/GitHubOAuthController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/GitHubCallbackPage.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/auth/index.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### INT-AUTH-003 · Verify MFA challenge

- **Capability:** CAP-AUTH-005 · **Screen:** SCR-AUTH-007
- **Trigger:** Submit TOTP or switch to recovery code
- **Preconditions:** Password/OAuth first factor passed; MFA enrolled or scenario require-MFA
- **Allowed roles:** GUEST
- **State:** challenge -> submitting -> authenticated \| error \| expired \| locked → TOTP or unused recovery code gives access; invalid/expired/reused code stays blocked
- **Transition:** pending -> authenticated; failure count resets/locks
- **Navigation target:** /workspaces or returnTo after success
- **Connected data source:** COMPOSED
- **Implemented states:** Totp; recovery code; expired; used code rejected; lockout
- **Missing states:** Real TOTP secret/enrollment
- **Error handling:** Inline error and lockout message; focus to field
- **Keyboard / mobile:** Form + switch button / Verified in auth journeys
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/mfa/MfaChallengeController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/auth/MfaChallengeForm.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/auth/SecondFactor.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### INT-AUTH-004 · Register account and resend verification

- **Capability:** CAP-AUTH-002 · **Screen:** SCR-AUTH-002
- **Trigger:** Submit register form → open sample email link → resend
- **Preconditions:** Password meets checklist; Security check passed
- **Allowed roles:** GUEST
- **State:** form -> check-email -> link state -> verified → Neutral response for any email; valid link completes verification; invalid/used link shows recovery
- **Transition:** guest -> pending verification -> verified
- **Navigation target:** /verify-email then /login
- **Connected data source:** COMPOSED
- **Implemented states:** duplicate neutral; password checklist; missing/valid/used/expired link; resend
- **Missing states:** Real email delivery; Token signature validation
- **Error handling:** Neutral feedback; resend available
- **Keyboard / mobile:** Forms + links / Verified J01
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/RegisterPage.tsx; develop:frontend/src/pages/EmailVerificationPage.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/auth/index.tsx; worktree:docs/component-gallery/src/product/auth/PasswordFlow.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### INT-AUTH-005 · Forgot and reset password

- **Capability:** CAP-AUTH-003 · **Screen:** SCR-AUTH-005
- **Trigger:** Login → Forgot password → reset email link → new password
- **Preconditions:** Email; valid reset token on final screen
- **Allowed roles:** GUEST, USER
- **State:** request -> sent -> link check -> set password -> login → Reset succeeds and sessions revoked; success message on login
- **Transition:** guest/user -> logged out; password changed
- **Navigation target:** /reset-password then /login
- **Connected data source:** COMPOSED
- **Implemented states:** neutral sent; missing/valid/used/expired; password validation; completed
- **Missing states:** Real email
- **Error handling:** Generic response; inline field validation
- **Keyboard / mobile:** Forms / Verified J06
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/ForgotPasswordPage.tsx; develop:frontend/src/pages/ResetPasswordPage.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/auth/PasswordFlow.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### INT-AUTH-006 · Session expiry and renewal with return-to

- **Capability:** CAP-AUTH-006 · **Screen:** SCR-SHELL-001
- **Trigger:** Demo → Expire in 8s, open task / Renew in 3s; production 401 refresh
- **Preconditions:** Authenticated
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** authenticated -> refreshing -> expired -> login -> return → Successful renew keeps session; failure redirects to login and returns to original task after login
- **Transition:** session refreshed or expired; returnTo preserved safely
- **Navigation target:** Same task/route after re-login; without fragments
- **Connected data source:** COMPOSED
- **Implemented states:** renew success; expiry; return to task; back; reload; offline sign-in failure; safe target
- **Missing states:** Real token/refresh family; Socket/cache reset
- **Error handling:** RefreshNotice modal, login expired notice, offline abort to login
- **Keyboard / mobile:** Modal non-cancelable; login form / Verified 1440/390
- **Verification:** TEST_PASSED · **Next action:** ALIGN

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/auth/AuthProvider.tsx; develop:frontend/src/auth/returnTo.ts |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/identity/session.tsx; worktree:docs/component-gallery/src/product/identity/views.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/11-BATCH_1_5_REVIEW.md

### INT-AUTH-007 · Sign out

- **Capability:** CAP-AUTH-006 · **Screen:** SCR-SHELL-001
- **Trigger:** Profile menu → Đăng xuất
- **Preconditions:** Authenticated
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** authenticated -> guest → Session cleared, app gated to login, Back cannot reopen protected UI
- **Transition:** authenticated -> guest (signedOut)
- **Navigation target:** #product/login; production /login
- **Connected data source:** COMPOSED
- **Implemented states:** sign out lock; back blocked; re-login restores identity sample
- **Missing states:** Multi-account switching
- **Error handling:** Offline blocked by redirect
- **Keyboard / mobile:** Menu item / Profile menu in shell
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/auth/AuthProvider.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/shell/index.tsx; worktree:docs/component-gallery/src/product/identity/session.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/entry.jsonl

### INT-AUTH-008 · Accept workspace invitation

- **Capability:** CAP-WORK-004 · **Screen:** SCR-WORK-008
- **Trigger:** Open invitation link; sign in; click Join workspace
- **Preconditions:** Invitation token valid and matches signed-in account
- **Allowed roles:** GUEST, USER
- **State:** loading -> preview -> wrong/expired/revoked/already -> join -> accepted → Once-only workspace membership; wrong account triggers sign-in switch; failures explain state
- **Transition:** not member -> member; single add
- **Navigation target:** /workspaces or invite workspace boards
- **Connected data source:** COMPOSED
- **Implemented states:** guest login return; normal; wrong; expired; revoked; already member; 429; 503 retry
- **Missing states:** Real token in URL (demo passes none)
- **Error handling:** Feedback and retry countdown; switch account/back actions
- **Keyboard / mobile:** Buttons/forms / Verified 360px invitation flow
- **Verification:** TEST_PASSED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/WorkspaceController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/InvitationAcceptPage.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/onboarding/Invitation.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### INT-AUTH-009 · Create workspace and first board then task

- **Capability:** CAP-WORK-001 · **Screen:** SCR-WORK-002
- **Trigger:** New user onboarding: Create workspace → Create first board → add task
- **Preconditions:** Signed in with no workspaces
- **Allowed roles:** USER
- **State:** empty workspaces -> workspace created -> board created -> task created/moved/edited → New workspace/board/task persisted in session and isolated from other boards
- **Transition:** workspace list grows; board columns default; task column/position updated
- **Navigation target:** #product/workspaces/new -> #product/boards -> #product/first-board
- **Connected data source:** COMPOSED
- **Implemented states:** duplicate workspace name; template/empty/partial board; empty columns guidance; create task; edit title; move column; switch workspace/board; second board empty
- **Missing states:** Real persistence across reload; Server validation/authorization
- **Error handling:** Inline error, long description field error + focus
- **Keyboard / mobile:** Enter submit, title focus, Escape dialog / Verified board touch/mobile scroll; 360/390/1440
- **Verification:** TEST_PASSED · **Next action:** MERGE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/WorkspaceController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/WorkspaceCreatePage.tsx; develop:frontend/src/pages/BoardPage.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/onboarding/Workspaces.tsx; worktree:docs/component-gallery/src/product/onboarding/Boards.tsx; worktree:docs/component-gallery/src/product/identity/FirstBoard.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/board.jsonl, worktree:docs/component-gallery/audit/11-BATCH_1_5_REVIEW.md

### INT-ACCT-001 · Link or unlink GitHub account

- **Capability:** CAP-IDENT-002 · **Screen:** SCR-ACCT-001
- **Trigger:** Account → Connected accounts → Link/Unlink → reauth → confirm
- **Preconditions:** Signed in; Reauthentication; Cannot unlink last sign-in method
- **Allowed roles:** USER
- **State:** idle -> reauth -> confirm -> applied/error → GitHub linked/unlinked; last method block prevents lockout
- **Transition:** signInMethods.github toggled
- **Navigation target:** —
- **Connected data source:** COMPOSED
- **Implemented states:** link; unlink; last-method blocked; reauth wrong; sample request failure retry
- **Missing states:** Real GitHub OAuth
- **Error handling:** Inline dialog error + focus field
- **Keyboard / mobile:** Dialog focus restore / Verified account journeys
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/GitHubOAuthController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/account/ConnectedAccounts.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/account/AccountDialog.tsx; worktree:docs/component-gallery/src/product/account/index.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### INT-ACCT-002 · Enable MFA and replace recovery codes

- **Capability:** CAP-IDENT-003 · **Screen:** SCR-ACCT-001
- **Trigger:** Account → Security → Enable MFA / Replace codes
- **Preconditions:** Reauthentication; TOTP code 123456 in demo
- **Allowed roles:** USER
- **State:** idle -> reauth -> verify -> codes displayed -> applied → MFA enabled; recovery codes shown once; new set replaces old
- **Transition:** mfa true; recovery codes regenerated
- **Navigation target:** —
- **Connected data source:** COMPOSED
- **Implemented states:** reauth; verify; generated codes; replace codes; invalid code error
- **Missing states:** QR/secret provisioning in prototype?; Real TOTP verification
- **Error handling:** Dialog errors, focus field
- **Keyboard / mobile:** Dialog / Verified account journeys
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/mfa/MfaController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/account/MfaSettingsSection.tsx; develop:frontend/src/components/account/RecoveryCodes.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/account/AccountDialog.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### INT-ACCT-003 · Revoke browser session

- **Capability:** CAP-IDENT-004 · **Screen:** SCR-ACCT-002
- **Trigger:** Account → Security → session list → Revoke
- **Preconditions:** Signed in; session belongs to user
- **Allowed roles:** USER
- **State:** idle -> confirm -> revoked -> session current may sign out → Selected session revoked; revoking current signs out
- **Transition:** session list shrinks; current session -> guest if current
- **Navigation target:** —
- **Connected data source:** COMPOSED
- **Implemented states:** load more sessions; revoke other; revoke current -> sign out; revoke error retry
- **Missing states:** Bulk revoke others web UI (API only)
- **Error handling:** Sample failure retry message
- **Keyboard / mobile:** Buttons + focus restore / Verified account journeys
- **Verification:** SOURCE_VERIFIED · **Next action:** ALIGN

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/BrowserSessionController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/account/BrowserSessionsSection.tsx; develop:frontend/src/components/account/SessionList.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/account/index.tsx; worktree:docs/component-gallery/src/product/account/AccountDialog.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### INT-ACCT-004 · Create, copy and revoke personal access token

- **Capability:** CAP-IDENT-005 · **Screen:** SCR-ACCT-002
- **Trigger:** Account → Tokens → Create token → name/expiry → copy → revoke
- **Preconditions:** Signed in; Reauth where required
- **Allowed roles:** USER
- **State:** form -> secret receipt shown once -> closed -> revoked → PAT created with expiry, shown once, copy works/sample fallback, revoke removes token
- **Transition:** tokens list adds/removes
- **Navigation target:** —
- **Connected data source:** COMPOSED
- **Implemented states:** name required; expiry select; one-time receipt; copy; MCP snippet; revoke; failure retry
- **Missing states:** Real token entropy
- **Error handling:** Dialog field error, retry banner
- **Keyboard / mobile:** Dialog focus / Verified account journeys
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/PersonalAccessTokenController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/account/PersonalAccessTokenSection.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/account/AccountDialog.tsx; worktree:docs/component-gallery/src/product/account/index.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### INT-ACCT-005 · Open notification preferences from account/settings

- **Capability:** CAP-NOTIF-002 · **Screen:** SCR-NOTIF-003
- **Trigger:** Click notification preferences / View notifications
- **Preconditions:** Signed in
- **Allowed roles:** USER
- **State:** navigate → Notification settings visible with focus restored
- **Transition:** route/tab change
- **Navigation target:** Account notification section or prototype #product/settings (Preferences)
- **Connected data source:** COMPOSED
- **Implemented states:** navigation; focus heading
- **Missing states:** Production email preview real service
- **Error handling:** Section error states
- **Keyboard / mobile:** Tab order / Verified account navigation 390/1440
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationSettingsController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/account/NotificationSettingsSection.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/account/index.tsx; worktree:docs/component-gallery/src/sections/WorkspaceSettings.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### INT-ACCT-006 · Delete account with verification

- **Capability:** CAP-IDENT-006 · **Screen:** SCR-ACCT-002
- **Trigger:** Account danger zone → Delete → verify → confirm
- **Preconditions:** Reauthentication; Cannot delete if owner? owner must transfer in demo
- **Allowed roles:** USER
- **State:** confirm -> verify -> deleting -> deleted \| blocked → Account deleted and signed out; cancel keeps account
- **Transition:** account removed -> guest
- **Navigation target:** /login
- **Connected data source:** COMPOSED
- **Implemented states:** reauth; verify; owner block scenario; cancel; delete
- **Missing states:** Actual server erasure verification in prototype
- **Error handling:** Inline errors; blocked owner explanation
- **Keyboard / mobile:** Dialog literal confirm / Verified J15
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/account/DeleteAccountDialog.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/account/AccountDialog.tsx; worktree:docs/component-gallery/src/product/account/index.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/10-BATCH_1_REVIEW.md

### INT-WORK-001 · Switch workspace and board

- **Capability:** CAP-WORK-009 · **Screen:** SCR-WORK-001
- **Trigger:** Sidebar workspace/board picker; workspace selection card
- **Preconditions:** Signed in; Membership in workspace
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** current scope -> selected scope → Tasks/notices/filters isolated to selected board/workspace; empty scope shows informative state
- **Transition:** selected workspace/board; URL/hash updated
- **Navigation target:** #product/board or #product/first-board; production /boards/:boardId
- **Connected data source:** COMPOSED
- **Implemented states:** workspace switch; board switch; new board; sample board; empty mobile/studio scope; history selection
- **Missing states:** Server error/loading states
- **Error handling:** Empty scope return to Platform
- **Keyboard / mobile:** Buttons/menus / Drawer + ⇄ switch on mobile
- **Verification:** TEST_PASSED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/WorkspaceController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/WorkspaceSelectionPage.tsx; develop:frontend/src/components/layout/WorkspaceShell.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/shell/navigation.tsx; worktree:docs/component-gallery/src/product/onboarding/Boards.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/entry.jsonl

### INT-WORK-002 · Invite, change role, revoke member/invitation

- **Capability:** CAP-WORK-003 · **Screen:** SCR-WORK-003
- **Trigger:** Members tab/settings → invite email, role select, revoke
- **Preconditions:** Owner for role change/remove/transfer; admin can invite member/revoke
- **Allowed roles:** OWNER, ADMIN
- **State:** roster -> invite -> pending -> accept/revoke; role changed → Membership and invitation state updated with permission enforcement; member read-only
- **Transition:** invitations/members list changes
- **Navigation target:** —
- **Connected data source:** COMPOSED
- **Implemented states:** invite; revoke; role change; member read-only; empty validation
- **Missing states:** Remove member; Transfer ownership; ADMIN role view; Self-operation guards
- **Error handling:** Sample errors not all mocked
- **Keyboard / mobile:** Form/buttons / Settings matrix includes mobile
- **Verification:** STALE_EVIDENCE · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/WorkspaceController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/WorkspaceManagementPage.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/workspace/Members.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, runtime:docs/product-registry/evidence/batch-2/results.json

### INT-WORK-003 · Rename workspace, set default board, delete workspace

- **Capability:** CAP-WORK-002 · **Screen:** SCR-WORK-004
- **Trigger:** Workspace settings form / danger zone confirmation
- **Preconditions:** ADMIN/OWNER for update; OWNER only delete
- **Allowed roles:** ADMIN, OWNER
- **State:** settings loaded -> edited -> saved/deleted → Workspace name/default board updated; delete requires owner confirmation and redirects
- **Transition:** workspace settings changed/removed
- **Navigation target:** /workspaces
- **Connected data source:** API_CONNECTED
- **Implemented states:** load; save; validation; delete confirm
- **Missing states:** Prototype visual design
- **Error handling:** ProblemDetail + inline errors in production page
- **Keyboard / mobile:** Production forms; not audited here / Production page responsive per tests? not re-verified
- **Verification:** STALE_EVIDENCE · **Next action:** REUSE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/workspace/WorkspaceSettingsController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/WorkspaceSettingsPage.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/workspace/ReviewSettings.tsx; runtime:docs/product-registry/evidence/batch-2/prototype-approval/results.json |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/workspace/ReviewSettings.tsx |

**Evidence:** worktree:docs/component-gallery/audit/evidence/batch-1-5/baseline.json, develop:openspec/specs/workspace-settings-and-audit-log/spec.md, runtime:docs/product-registry/evidence/batch-2/results.json

### INT-WORK-004 · Connect repository and rotate webhook secret

- **Capability:** CAP-WORK-005 · **Screen:** SCR-WORK-006
- **Trigger:** Repositories → Connect / Rotate secret / view masked secret
- **Preconditions:** Workspace manager role
- **Allowed roles:** OWNER, ADMIN
- **State:** list -> connect -> secret one-time -> rotate -> error hint → Repo registered; secret displayed once; masked afterwards; rotate replaces secret
- **Transition:** repositories list updated
- **Navigation target:** —
- **Connected data source:** COMPOSED
- **Implemented states:** connect; rotate; error status; member blocked
- **Missing states:** —
- **Error handling:** Demo feedback; production page tests
- **Keyboard / mobile:** Buttons / Settings matrix
- **Verification:** SOURCE_VERIFIED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/gitci-impl/src/main/java/io/devflow/gitci/internal/GitHubRepositoryOnboardingController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/RepositoryConnectionsPage.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/repository-review/RepositoryConnectionsPanel.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### INT-WORK-005 · Toggle and test chat webhook channel

- **Capability:** CAP-NOTIF-004 · **Screen:** SCR-WORK-007
- **Trigger:** Channels tab → select Slack/Discord/Teams → enable/disable → Test delivery / Retry
- **Preconditions:** Owner/admin; channel enabled
- **Allowed roles:** OWNER, ADMIN
- **State:** idle -> delivering -> success \| failed -> retry → Per-channel result and history; member cannot mutate; masked URL shown
- **Transition:** channel log/status updated locally
- **Navigation target:** —
- **Connected data source:** COMPOSED
- **Implemented states:** select channel; toggle on/off; test; simulated failure + retry; member disabled
- **Missing states:** Real delivery and circuit breaker status
- **Error handling:** Error log + retry action
- **Keyboard / mobile:** Checkbox/buttons / Settings matrix
- **Verification:** SOURCE_VERIFIED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/ChatWebhookController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/WorkspaceWebhookSettingsPage.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/notifications-settings/WebhookSettingsPanel.tsx; worktree:docs/component-gallery/src/sections/WorkspaceSettings.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/09-UI_INTERACTION_REAUDIT.md

### INT-WORK-006 · Filter and export audit logs

- **Capability:** CAP-WORK-007 · **Screen:** SCR-WORK-005
- **Trigger:** Audit log page → apply filters / Export CSV/JSON
- **Preconditions:** ADMIN/OWNER
- **Allowed roles:** ADMIN, OWNER
- **State:** loaded -> filtered -> export → Filtered audit rows; export downloads CSV/JSON
- **Transition:** query params / download
- **Navigation target:** —
- **Connected data source:** API_CONNECTED
- **Implemented states:** load; filter; export
- **Missing states:** Prototype representation
- **Error handling:** Production page ProblemDetail
- **Keyboard / mobile:** Production controls; not audited / Not verified
- **Verification:** STALE_EVIDENCE · **Next action:** REUSE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/workspace/WorkspaceAuditController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/WorkspaceAuditLogPage.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/workspace/ReviewSettings.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/workspace/ReviewSettings.tsx; runtime:docs/product-registry/evidence/batch-2/prototype-approval/results.json |

**Evidence:** worktree:docs/component-gallery/audit/evidence/batch-1-5/baseline.json, runtime:docs/product-registry/evidence/batch-2/results.json

### INT-SHELL-001 · Open Ctrl/Cmd K search and jump

- **Capability:** CAP-SHELL-002 · **Screen:** SCR-AI-002
- **Trigger:** Ctrl/Cmd K or search button → type → select task/page
- **Preconditions:** No modal open; not editing input
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** closed -> open -> query -> select -> navigate/open task → Single palette; matching task/page opens; focus returns
- **Transition:** dialog open/closed; navigation
- **Navigation target:** Task detail or page route
- **Connected data source:** COMPOSED
- **Implemented states:** open via shortcut/button; empty; task result; page result; Escape close focus restore; IME guard; modal guard
- **Missing states:** Workspace-scoped server search in prototype
- **Error handling:** No results state
- **Keyboard / mobile:** Arrow/Enter/Escape / Search trigger in header; tests viewport
- **Verification:** SOURCE_VERIFIED · **Next action:** CONNECT

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskDiscoveryController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/search/GlobalSearch.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/shell/quick-actions.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/entry.jsonl

### INT-SHELL-002 · Open bell and mark notification read

- **Capability:** CAP-NOTIF-001 · **Screen:** SCR-NOTIF-001
- **Trigger:** Bell → click notice item
- **Preconditions:** Unread notification exists
- **Allowed roles:** USER
- **State:** unread -> read -> navigate/target → Unread badge decrements; target task/triage/archived warning opens
- **Transition:** notification read; route/task opens
- **Navigation target:** Task detail / triage / inbox / archived notice
- **Connected data source:** COMPOSED
- **Implemented states:** badge count; open dropdown; mark read; CI notice to triage; archived link warning; empty state
- **Missing states:** Production deep-link mapping for all notice types?
- **Error handling:** Archived toast; dismiss on route
- **Keyboard / mobile:** Popover button list, Escape / Header bell, dropdown max-width
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationController.java |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop:frontend/src/components/notification/NotificationDropdown.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/shell/quick-actions.tsx; worktree:docs/component-gallery/src/product/index.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json

### INT-SHELL-003 · Toggle language and theme

- **Capability:** CAP-SHELL-003 · **Screen:** SCR-SHELL-001
- **Trigger:** Header EN/VI button; theme sun/moon button
- **Preconditions:** Any authenticated/public shell screen
- **Allowed roles:** GUEST, USER
- **State:** locale/theme -> toggled -> applied → UI strings/theme change; open task/filter preserved; persistence per surface contract
- **Transition:** locale/theme changed
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** theme toggle/persistence; language VI/EN; document lang; state preserved on toggle
- **Missing states:** Production translation coverage audit
- **Error handling:** Storage errors ignored
- **Keyboard / mobile:** Buttons / Header buttons visible; matrix includes langs/themes
- **Verification:** SOURCE_VERIFIED · **Next action:** ALIGN

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | NOT_APPLICABLE · NOT_APPLICABLE | — |
| productionFrontend | IMPLEMENTED · LOCAL_STATE | develop:frontend/src/i18n/I18nProvider.tsx; develop:frontend/src/components/common/appearance.ts |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/shell/index.tsx; worktree:docs/component-gallery/src/theme.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-matrix.json, develop:frontend/src/i18n/I18nProvider.tsx

### INT-SHELL-004 · Open mobile navigation drawer and switch context

- **Capability:** CAP-SHELL-001 · **Screen:** SCR-SHELL-002
- **Trigger:** Hamburger button (narrow viewport) → choose page/workspace/board
- **Preconditions:** Viewport < lg (prototype) / shell breakpoint
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** closed -> open -> navigate -> closed → Drawer opens with navigation; selection closes drawer and navigates; Escape closes and restores focus
- **Transition:** drawer open/closed
- **Navigation target:** Chosen page/board
- **Connected data source:** COMPOSED
- **Implemented states:** open/close; navigate closes; Escape; focus restore; desktop resize closes
- **Missing states:** Touch-specific test production
- **Error handling:** Not needed
- **Keyboard / mobile:** Sheet/Dialog focus trap + Escape / Verified touch and entry 360-390
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | NOT_APPLICABLE · NOT_APPLICABLE | — |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/layout/WorkspaceShell.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/shell/index.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/entry.jsonl

### INT-SHELL-005 · Use board keyboard shortcuts

- **Capability:** CAP-SHELL-004 · **Screen:** SCR-BOARD-016
- **Trigger:** Press N, /, 1-4, ?, Esc while board context focused
- **Preconditions:** Not in input/contenteditable/IME/modal
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** idle -> action → N opens create task, / focuses search, 1-4 switches views, ? opens help, Esc closes top overlay
- **Transition:** view/dialog/focus changes
- **Navigation target:** Board view / help dialog
- **Connected data source:** LOCAL_STATE
- **Implemented states:** N; /; 1-4; ?; Esc; IME guard; input/modal guard; reduced motion
- **Missing states:** Shortcuts outside board (production T-077); Prototype 3 maps Sprint vs production Timeline
- **Error handling:** Not needed
- **Keyboard / mobile:** Global key handler / Shortcuts not primary on touch
- **Verification:** SOURCE_VERIFIED · **Next action:** ALIGN

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | NOT_APPLICABLE · NOT_APPLICABLE | — |
| productionFrontend | IMPLEMENTED · LOCAL_STATE | develop:frontend/src/hooks/useBoardShortcuts.ts; develop:frontend/src/components/board/KeyboardShortcutsHelpModal.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/Board.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json

### INT-SHELL-006 · Open deep link and handle invalid/unknown route

- **Capability:** CAP-DASH-001 · **Screen:** SCR-SHELL-003
- **Trigger:** Navigate to #product/<page>/task/<id> or unknown path; reload
- **Preconditions:** Route parser
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** parsing -> valid task/path \| invalid → Valid deep link opens source page + task modal; invalid link returns to source page with warning; unknown route to dashboard
- **Transition:** route replaces invalid path; dialog opens
- **Navigation target:** Source product page (or dashboard fallback)
- **Connected data source:** COMPOSED
- **Implemented states:** valid task deep link; unknown page -> dashboard; unknown task -> toast+source; pasted invalid id; reload
- **Missing states:** Production workspace/board id invalid error page?
- **Error handling:** Toast and replace; archived warning
- **Keyboard / mobile:** Focus fallback to search/trigger / Verified deep-links journey viewports
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/App.tsx; develop:frontend/src/components/board/TaskDetailModal.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/routes.ts; worktree:docs/component-gallery/src/product/index.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/entry.jsonl

### INT-DASH-001 · Switch dashboard persona

- **Capability:** CAP-DASH-001 · **Screen:** SCR-DASH-001
- **Trigger:** Dashboard persona toggle Developer / Team lead (Trưởng nhóm)
- **Preconditions:** Prototype/gallery dashboard
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** developer <-> lead → Dashboard widget composition switches persona view; pins/layout preserved in session
- **Transition:** persona state changed
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** developer; team lead; preference session
- **Missing states:** Production/persistence scope decision
- **Error handling:** None
- **Keyboard / mobile:** Radio/buttons / Verified product matrix
- **Verification:** SOURCE_VERIFIED · **Next action:** DEFER

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | NOT_APPLICABLE · NOT_APPLICABLE | — |
| productionFrontend | UNKNOWN · UNKNOWN | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/DashboardViews.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-matrix.json

### INT-DASH-002 · Filter dashboard work by status/owner/date and open task

- **Capability:** CAP-DASH-001 · **Screen:** SCR-DASH-001
- **Trigger:** Select status/owner/due filter or click work row
- **Preconditions:** Dashboard loaded
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** all -> filtered -> task detail → Work list reflects fixture filter; clicking row opens task modal
- **Transition:** filter state; route task modal
- **Navigation target:** Task detail (#product/dashboard/task/<id>)
- **Connected data source:** LOCAL_STATE
- **Implemented states:** status filter; owner filter; due today; personal open/due/pinned; open task
- **Missing states:** Cross-workspace aggregate source; Server-driven time windows
- **Error handling:** Empty status message
- **Keyboard / mobile:** Buttons/selects, task row buttons / Verified product matrix
- **Verification:** SOURCE_VERIFIED · **Next action:** DEFER

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | PARTIAL · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskDiscoveryController.java |
| productionFrontend | PARTIAL · API_CONNECTED | develop:frontend/src/pages/MyTasksPage.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/DashboardViews.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md

### INT-DASH-003 · Pin or hide dashboard widgets

- **Capability:** CAP-DASH-001 · **Screen:** SCR-DASH-001
- **Trigger:** Pin task row; Customize toggles for review queue/activity
- **Preconditions:** Dashboard
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** visible/hidden; pinned/unpinned → Pin and visibility change immediately in session
- **Transition:** usePreference local store
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** pin/unpin; hide/show widgets; session only
- **Missing states:** Persistence scope decision (session/user/workspace)
- **Error handling:** None
- **Keyboard / mobile:** Buttons aria-pressed / Product matrix
- **Verification:** SOURCE_VERIFIED · **Next action:** DEFER

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | UNKNOWN · UNKNOWN | No preference store API for dashboard |
| productionFrontend | UNKNOWN · UNKNOWN | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/DashboardViews.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### INT-DASH-004 · Open task from dashboard/My Tasks

- **Capability:** CAP-DASH-002 · **Screen:** SCR-BOARD-006
- **Trigger:** Click a work row or task link
- **Preconditions:** Task belongs to loaded fixture/API page
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** list -> detail modal → Correct task opens in detail with source preserved on close
- **Transition:** task selected; hash taskId
- **Navigation target:** Task detail dialog
- **Connected data source:** COMPOSED
- **Implemented states:** open task; close restore focus; deep link from dashboard; back/forward
- **Missing states:** Production equivalent of #product dashboard task deep link
- **Error handling:** Invalid/archived link warnings
- **Keyboard / mobile:** Card button, modal Escape / Verified 390
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/MyTasksPage.tsx; develop:frontend/src/components/board/TaskDetailModal.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/index.tsx; worktree:docs/component-gallery/src/product/board-review/ProductControls.tsx; worktree:docs/component-gallery/src/product/board-review/session.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, worktree:docs/product-registry/evidence/batch-3/PROTOTYPE.md

### INT-DASH-005 · Load more board activity / view progress

- **Capability:** CAP-DASH-003 · **Screen:** SCR-DASH-001
- **Trigger:** Dashboard/insights "Show more" or activity load more
- **Preconditions:** Board activity/goal data
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** collapsed -> loaded more → More activity or work rows appear; board progress matches done/total
- **Transition:** pagination/showAll state
- **Navigation target:** —
- **Connected data source:** COMPOSED
- **Implemented states:** show more work rows; collapse; static activity; progress numbers
- **Missing states:** —
- **Error handling:** None in prototype
- **Keyboard / mobile:** Buttons / Product matrix
- **Verification:** SOURCE_VERIFIED · **Next action:** CONNECT

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardAnalyticsController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/BoardInsightsPanel.tsx; develop:frontend/src/components/layout/BoardProgress.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/Review.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### INT-BOARD-001 · Create board

- **Capability:** CAP-BOARD-001 · **Screen:** SCR-BOARD-009
- **Trigger:** Boards list → Create board → choose template/empty → name/description → submit
- **Preconditions:** Workspace selected; Member can create board
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** list -> dialog -> validating -> creating -> board created → Board created with default/explicit columns; partial creation warns and opens created board; description >10000 rejected
- **Transition:** workspace boards grows
- **Navigation target:** New board
- **Connected data source:** COMPOSED
- **Implemented states:** standard template; empty board; partial creation warning; name validation; description 10001 error; board isolation
- **Missing states:** Server errors
- **Error handling:** Inline field error + focus, retry create
- **Keyboard / mobile:** Enter submit, Escape cancel / Verified 1440/390/360
- **Verification:** TEST_PASSED · **Next action:** MERGE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/CreateBoardModal.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/onboarding/Boards.tsx; worktree:docs/component-gallery/src/product/identity/FirstBoard.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/11-BATCH_1_5_REVIEW.md

### INT-BOARD-002 · Edit board settings and lifecycle

- **Capability:** CAP-BOARD-001 · **Screen:** SCR-BOARD-011
- **Trigger:** Board toolbar → Board settings → edit/archive/delete
- **Preconditions:** Board member with manage rights
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** dialog -> edited -> saved/archived/deleted → Board fields/lifecycle updated; delete needs confirmation
- **Transition:** board updated/removed
- **Navigation target:** Board list after delete
- **Connected data source:** API_CONNECTED
- **Implemented states:** open; edit; archive; delete confirm; validation
- **Missing states:** Prototype UI
- **Error handling:** Production modal error states (tests)
- **Keyboard / mobile:** Dialog production / Not verified this session
- **Verification:** TEST_EXISTS · **Next action:** REUSE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/BoardSettingsModal.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/index.tsx; worktree:docs/component-gallery/src/product/board-review/ProductControls.tsx; worktree:docs/component-gallery/src/product/board-review/session.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** develop:frontend/src/components/board/BoardSettingsModal.test.tsx, worktree:docs/product-registry/evidence/batch-3/PROTOTYPE.md

### INT-BOARD-003 · Manage board columns and WIP

- **Capability:** CAP-BOARD-001 · **Screen:** SCR-BOARD-012
- **Trigger:** Add/edit/reorder/delete column; set WIP limit
- **Preconditions:** Board manage rights
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** column list -> modal -> saved/reordered/deleted → Columns updated with status category and WIP; reorder persists
- **Transition:** columns array changes
- **Navigation target:** —
- **Connected data source:** COMPOSED
- **Implemented states:** add preset column; preset dedupe; columns count; task column select
- **Missing states:** —
- **Error handling:** Duplicate preset silently no-op
- **Keyboard / mobile:** Buttons / FirstBoard add column dialog tested 390
- **Verification:** TEST_PASSED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/ColumnController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/ColumnModal.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/Review.tsx; worktree:docs/component-gallery/src/product/board-review/ProductControls.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/board.jsonl, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### INT-BOARD-004 · Switch board views

- **Capability:** CAP-BOARD-003 · **Screen:** SCR-BOARD-002
- **Trigger:** View switcher buttons or keys 1-4
- **Preconditions:** Board loaded
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** kanban <-> list <-> timeline <-> calendar (prototype navigates pages) → Selected view renders with same board/filter context
- **Transition:** view mode change or route navigation
- **Navigation target:** #product/backlog | #product/sprint | #product/calendar; production BoardViewSwitcher
- **Connected data source:** COMPOSED
- **Implemented states:** Kanban; List/Backlog; Timeline/Sprint; Calendar; keyboard 1-4; same board via routes
- **Missing states:** Prototype preserves filter across view switch? (Board query shared via gallery context on sample board)
- **Error handling:** Loading fallback
- **Keyboard / mobile:** Keys 1-4 and buttons / Buttons wrap
- **Verification:** SOURCE_VERIFIED · **Next action:** MERGE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/BoardViewSwitcher.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/index.tsx; worktree:docs/component-gallery/src/Board.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/product-matrix.json

### INT-BOARD-005 · Create task quickly or with full fields

- **Capability:** CAP-TASK-001 · **Screen:** SCR-BOARD-008
- **Trigger:** Board N / New task button or column add task → title (→ fields in production) → Create
- **Preconditions:** Board writable
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** dialog -> validating -> created → Task appears in chosen column (production default backlog/column), title validation, notification
- **Transition:** tasks list grows; count increments
- **Navigation target:** Task detail or stays on board
- **Connected data source:** COMPOSED
- **Implemented states:** title required; title max 255 code points; column default backlog on sample board; toast/notice; cancel
- **Missing states:** —
- **Error handling:** Native validation + custom message
- **Keyboard / mobile:** N opens, Enter submits, Escape / Dialog tested
- **Verification:** TEST_PASSED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/CreateTaskModal.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/TaskOpsUi.tsx; worktree:docs/component-gallery/src/product/board-review/TaskOpsUi.tsx; worktree:docs/component-gallery/src/sections/TaskDetail.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### INT-BOARD-006 · Move card between columns (drag/pointer/touch/keyboard)

- **Capability:** CAP-BOARD-002 · **Screen:** SCR-BOARD-002
- **Trigger:** Drag card body; select column on mobile; Space/arrows; card menu
- **Preconditions:** Board writable; no conflicting overlay; production blocks drag while filtered or incomplete columns
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** idle -> dragging -> preview -> commit \| cancel → Card moves/order changes once; cancel/Esc restores; column counts update; production sends move API with version
- **Transition:** task column/position updated
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** drag pointer; touch hold; keyboard Space/arrow/Space; menu select column; mobile select column; Esc cancel; drop outside cancel; same/different column; empty column; focus scroll adjustment
- **Missing states:** Version conflict/remote delete; Undo; Realtime echo reconciliation; WIP enforcement; Filtered drag lock
- **Error handling:** Cancel restores position; no server error path in prototype
- **Keyboard / mobile:** Space arrows Escape + menu / Verified 390 px select column + scroll bounds
- **Verification:** TEST_PASSED · **Next action:** MERGE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop:frontend/src/pages/BoardPage.tsx; develop:frontend/src/components/board/BoardColumnView.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/components/kibo-ui/kanban/index.tsx; worktree:docs/component-gallery/src/Board.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/board.jsonl, runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### INT-BOARD-007 · Search and filter board

- **Capability:** CAP-BOARD-004 · **Screen:** SCR-BOARD-002
- **Trigger:** Search input / / key; click avatar filter; saved preset (production)
- **Preconditions:** Board loaded
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** unfiltered <-> filtered → Kanban/list show matching tasks; clear restores all; production locks drag while filtered
- **Transition:** filter query/state
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** search tasks; / focus; avatar filter toggle; empty state; list search; clear
- **Missing states:** —
- **Error handling:** Empty results message
- **Keyboard / mobile:** / focuses search / Verified mobile views
- **Verification:** SOURCE_VERIFIED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardFilterPresetController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/FilterPresetsBar.tsx; develop:frontend/src/board/boardFilters.ts |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/Review.tsx; worktree:docs/component-gallery/src/product/board-review/ProductControls.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### INT-BOARD-008 · Select rows and run bulk actions with undo

- **Capability:** CAP-BOARD-005 · **Screen:** SCR-BOARD-002
- **Trigger:** List view select checkboxes/select-all → bulk move/archive/priority/assign
- **Preconditions:** List view; production rights
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** selection -> bulk toolbar -> confirm -> result \| partial error -> undo → Selected tasks mutated once, partial failures reported, undo available
- **Transition:** selected task fields/columns change
- **Navigation target:** —
- **Connected data source:** COMPOSED
- **Implemented states:** checkbox selection; select all page; bulk clear selection after filter shows unselect all; selection kept across pagination
- **Missing states:** Server partial errors
- **Error handling:** Not implemented in prototype
- **Keyboard / mobile:** Checkbox keyboard / List table horizontal
- **Verification:** SOURCE_VERIFIED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardBulkActionController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/BulkActionToolbar.tsx; develop:frontend/src/components/board/UndoToast.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/ProductControls.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/09-UI_INTERACTION_REAUDIT.md

### INT-BOARD-009 · Browse archived cards, restore or delete

- **Capability:** CAP-TASK-007 · **Screen:** SCR-BOARD-013
- **Trigger:** Board → Archived drawer → restore/delete
- **Preconditions:** Board member; archived cards exist
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** closed -> open -> restore/delete -> updated → Restored card returns to board; delete is permanent with confirmation; archived link warning handled
- **Transition:** archived flag/list changes
- **Navigation target:** —
- **Connected data source:** API_CONNECTED
- **Implemented states:** production drawer load/restore/delete
- **Missing states:** —
- **Error handling:** Production ProblemDetail
- **Keyboard / mobile:** Production drawer / Not verified this session
- **Verification:** SOURCE_VERIFIED · **Next action:** REUSE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/ArchivedCardsDrawer.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/TaskOpsUi.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md#gap-031

### INT-BOARD-010 · Manage labels and assign to task

- **Capability:** CAP-BOARD-010 · **Screen:** SCR-BOARD-014
- **Trigger:** Board settings → Labels; task → label picker
- **Preconditions:** Board manage/member rights
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** label list -> edit -> task assign/unassign -> filter → Label catalog updated; task label chips reflect assignment; filter updates
- **Transition:** labels/tasks updated
- **Navigation target:** —
- **Connected data source:** COMPOSED
- **Implemented states:** tag filter chip
- **Missing states:** —
- **Error handling:** None in prototype
- **Keyboard / mobile:** Chip buttons / Tag filter wraps
- **Verification:** SOURCE_VERIFIED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardLabelController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/BoardLabelsModal.tsx; develop:frontend/src/components/board/TaskLabelPicker.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/TaskOpsUi.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### INT-BOARD-011 · Define custom fields and edit task values

- **Capability:** CAP-BOARD-011 · **Screen:** SCR-BOARD-015
- **Trigger:** Board → Custom fields → add type/name; task detail → custom fields section
- **Preconditions:** Board manage rights for schema; member for values
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** schema list -> dialog -> save; task values form -> save → Typed fields appear on task; values validated/saved
- **Transition:** fields/values updated
- **Navigation target:** —
- **Connected data source:** API_CONNECTED
- **Implemented states:** production schema CRUD; task values typed
- **Missing states:** —
- **Error handling:** Production ProblemDetail
- **Keyboard / mobile:** Production forms / Not verified this session
- **Verification:** SOURCE_VERIFIED · **Next action:** REUSE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardCustomFieldController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/BoardCustomFieldsModal.tsx; develop:frontend/src/components/board/TaskCustomFieldsSection.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/CustomFieldsUi.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### INT-BOARD-012 · Export board CSV/PDF

- **Capability:** CAP-BOARD-012 · **Screen:** SCR-BOARD-002
- **Trigger:** Board toolbar → Export → choose format/scope
- **Preconditions:** Member with access; board loaded
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** menu -> export -> download → CSV/PDF download respects filters and permissions
- **Transition:** browser download
- **Navigation target:** —
- **Connected data source:** API_CONNECTED
- **Implemented states:** production menu/export
- **Missing states:** Server generated export
- **Error handling:** Production error states
- **Keyboard / mobile:** Production menu / Not verified this session
- **Verification:** SOURCE_VERIFIED · **Next action:** REUSE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardExportController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/BoardExportMenu.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/ExportMenu.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, worktree:docs/product-registry/evidence/batch-3/PROTOTYPE.md

### INT-BOARD-013 · Rank backlog and run sprint lifecycle

- **Capability:** CAP-BOARD-006 · **Screen:** SCR-BOARD-003
- **Trigger:** Backlog/Sprint page: rank, assign/remove task, start/complete sprint
- **Preconditions:** Board member; planned/active sprint state rules
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** backlog/planned -> active -> completed (unfinished moved) → Ranking persists; sprint starts with dates; completing handles unfinished tasks per chosen action
- **Transition:** backlogRank/sprintId/status changes
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** list tasks; status filter; progress count; Sprint B/A toggle
- **Missing states:** —
- **Error handling:** None in prototype
- **Keyboard / mobile:** Table/list controls / Table responsive; Sprint uses list
- **Verification:** SOURCE_VERIFIED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BacklogController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/SprintController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/BacklogSprintPage.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/SprintsPage.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### INT-BOARD-014 · Navigate calendar and open/edit task schedule

- **Capability:** CAP-BOARD-007 · **Screen:** SCR-BOARD-002
- **Trigger:** Calendar month grid or mini calendar date select → open task → change/clear deadline
- **Preconditions:** Board calendar loaded
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** month selected -> day selected -> task opened -> due changed → Selected day tasks shown; task opens; deadline updates board/calendar/backlog
- **Transition:** selected date/month; task due date changed
- **Navigation target:** Task detail dialog
- **Connected data source:** LOCAL_STATE
- **Implemented states:** month prev/next; month/year select; day select; day task list; open task; change/clear due; focus restore
- **Missing states:** Week view edit; Timeline drag schedule; Server schedule API
- **Error handling:** Null due handled; date limits before start
- **Keyboard / mobile:** Grid buttons, month/year controls / Month + agenda verified 390
- **Verification:** SOURCE_VERIFIED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardScheduleController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/BoardCalendarView.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/KiboCalendar.tsx; worktree:docs/component-gallery/src/sections/TaskDetail.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/product-matrix.json

### INT-BOARD-015 · Inspect timeline/sprint roadmap

- **Capability:** CAP-BOARD-007 · **Screen:** SCR-BOARD-003
- **Trigger:** Board → Timeline/Sprint view; zoom; select task bar
- **Preconditions:** Board with scheduled tasks
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** timeline visible -> select/filter/zoom → Bars show start/due spans and filters; task selection opens detail
- **Transition:** timeline filter/zoom state
- **Navigation target:** Task detail
- **Connected data source:** LOCAL_STATE
- **Implemented states:** sprint timeline rows; A/B sprint toggle; status filter; open task; outside sprint label; empty state
- **Missing states:** —
- **Error handling:** Empty filtered state
- **Keyboard / mobile:** Row buttons / Sprint B list on narrow
- **Verification:** SOURCE_VERIFIED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardScheduleController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/BoardTimelineView.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/TimelinePlan.tsx; worktree:docs/component-gallery/src/sections/KiboRoadmap.tsx; worktree:docs/component-gallery/src/sections/KiboCalendar.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, worktree:docs/product-registry/evidence/batch-3/PROTOTYPE.md

### INT-BOARD-016 · View board analytics reports

- **Capability:** CAP-BOARD-008 · **Screen:** SCR-BOARD-004
- **Trigger:** Board reports page → cycle/lead/CFD/burndown/workload
- **Preconditions:** Board loaded; Member
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** loading -> reports rendered → Charts reflect report APIs and threshold semantics
- **Transition:** tab/range query
- **Navigation target:** —
- **Connected data source:** API_CONNECTED
- **Implemented states:** production report tabs/charts
- **Missing states:** —
- **Error handling:** Production error states
- **Keyboard / mobile:** Production tabs / Report tests exist; not re-verified
- **Verification:** TEST_EXISTS · **Next action:** REUSE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardReportsController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/BoardReportsPage.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/ReportsPage.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** develop:frontend/src/pages/BoardReportsPage.test.tsx

### INT-BOARD-017 · Manage automation, templates and recurring tasks

- **Capability:** CAP-BOARD-009 · **Screen:** SCR-BOARD-005
- **Trigger:** Automation page → create/edit/toggle rule; template list; recurring CRUD
- **Preconditions:** Read member; write admin/owner
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** list -> edit -> save/toggle/delete; template create task → Automation rules/templates/recurring persisted and execution history visible
- **Transition:** rule/template/recurring lists change
- **Navigation target:** —
- **Connected data source:** API_CONNECTED
- **Implemented states:** production CRUD/toggle/history/templates/recurring
- **Missing states:** —
- **Error handling:** Production error handling
- **Keyboard / mobile:** Production forms / Not verified
- **Verification:** SOURCE_VERIFIED · **Next action:** REUSE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardAutomationController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/BoardAutomationPage.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop:frontend/demo/fixtures.mjs |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/AutomationPage.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### INT-TASK-001 · Open and close task detail from source

- **Capability:** CAP-TASK-002 · **Screen:** SCR-BOARD-007
- **Trigger:** Click card body / list title / dashboard row / notification / deep link; Escape/close
- **Preconditions:** Task exists in current board/scope
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** closed -> open -> closed (focus restored) → Detail opens with task title focus; close restores source focus/scroll/filter; invalid id warns and returns
- **Transition:** history push for in-app open; modal state
- **Navigation target:** #product/<source>/task/<id>
- **Connected data source:** COMPOSED
- **Implemented states:** open from card body; open from list; open from notification; deep link; Escape close; back/forward; focus return; invalid id fallback; card controls excluded from open
- **Missing states:** Production huge modal all sections not re-verified
- **Error handling:** Toast on invalid/archived link
- **Keyboard / mobile:** Button + Escape + focus restore / Verified 390 dialog, mobile scroll
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskDetailModal.tsx; develop:frontend/src/pages/BoardPage.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/index.tsx; worktree:docs/component-gallery/src/product/workflows/index.tsx; worktree:docs/component-gallery/src/sections/TaskDetail.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/board.jsonl

### INT-TASK-002 · Edit task title

- **Capability:** CAP-TASK-001 · **Screen:** SCR-BOARD-007
- **Trigger:** Task detail → Edit title → input → Save/Cancel
- **Preconditions:** Task member can edit; task not archived/readonly
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** view -> editing -> saved/cancelled → Title trimmed, persisted in session, lists/views update; empty disabled
- **Transition:** task title updated
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** open editor; focus+select; trim; empty disabled; save; cancel; session persistence across views
- **Missing states:** 255-code-point parity in prototype task detail (160 currently); Version conflict/optimistic lock
- **Error handling:** Required; no error message for empty beyond disabled
- **Keyboard / mobile:** Input + Enter/buttons + Escape close dialog / Verified FirstBoard title edit 390
- **Verification:** TEST_PASSED · **Next action:** ALIGN

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskDetailModal.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/TaskDetail.tsx; worktree:docs/component-gallery/src/product/identity/FirstBoard.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, develop:frontend/src/board/boardValidation.ts

### INT-TASK-003 · Edit task fields (description, assignee, priority, dates)

- **Capability:** CAP-TASK-001 · **Screen:** SCR-BOARD-008
- **Trigger:** Task detail fields / create modal full fields
- **Preconditions:** Editable task; board data loaded
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** view -> editing -> saving -> saved \| error → Fields update task and views; validation/concurrency respected
- **Transition:** task fields updated
- **Navigation target:** —
- **Connected data source:** COMPOSED
- **Implemented states:** change due date; clear due date; date limits
- **Missing states:** Server version mapping
- **Error handling:** No server failure path in prototype
- **Keyboard / mobile:** Popover calendar keyboard / Verified deadline change 390/1440
- **Verification:** SOURCE_VERIFIED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskDetailModal.tsx; develop:frontend/src/components/board/CreateTaskModal.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/TaskOpsUi.tsx; worktree:docs/component-gallery/src/product/board-review/TaskOpsUi.tsx; worktree:docs/component-gallery/src/sections/TaskDetail.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/09-UI_INTERACTION_REAUDIT.md

### INT-TASK-004 · Reply, edit and delete task comments with mentions

- **Capability:** CAP-TASK-003 · **Screen:** SCR-BOARD-007
- **Trigger:** Task detail comment box → submit; edit/delete own comment; mention picker
- **Preconditions:** Task member; edit/delete rules by author/moderator
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** typing draft -> submit -> posted -> edited/deleted → Comment appears in thread, mentions notify; own comments editable; errors handled
- **Transition:** comment list updated; draft cleared
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** draft persists per task in settings; reply; reaction on comment; mention suggestion insert; empty guard?
- **Missing states:** —
- **Error handling:** No error path in prototype
- **Keyboard / mobile:** Textarea + button / Verified detail 390
- **Verification:** SOURCE_VERIFIED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskDetailModal.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/TaskOpsUi.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### INT-TASK-005 · Toggle emoji reaction on comment

- **Capability:** CAP-TASK-003 · **Screen:** SCR-BOARD-007
- **Trigger:** Click reaction button on comment; hover count to see users
- **Preconditions:** Comment exists
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** unpressed <-> pressed; count 0/1 + hover list → Own reaction toggles on/off and count updates; production persists via API
- **Transition:** comment reaction set changes
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** toggle; count; aria-pressed; hover/click responders
- **Missing states:** Real other users reactions (fixture only); API error rollback
- **Error handling:** No error path in prototype
- **Keyboard / mobile:** Button aria-pressed / Verified 390
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskCommentReactionController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/CommentReactionsBar.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/CommentReactions.tsx; worktree:docs/component-gallery/src/sections/TaskDetail.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, worktree:docs/component-gallery/audit/09-UI_INTERACTION_REAUDIT.md

### INT-TASK-006 · Tick/add checklist items and subscribe watcher

- **Capability:** CAP-TASK-004 · **Screen:** SCR-BOARD-007
- **Trigger:** Checkbox toggle; add/edit/delete/reorder checklist; watch toggle
- **Preconditions:** Task member
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** item list -> toggle/CRUD -> progress → Item state and completed/total progress update; watcher state toggles
- **Transition:** checklist items/watchers change
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** tick criterion; AI checklist select/accept/skip/restore; progress count from accepted
- **Missing states:** Checklist API persistence
- **Error handling:** None in prototype
- **Keyboard / mobile:** Native checkbox/label / Verified detail 390
- **Verification:** SOURCE_VERIFIED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskChecklistController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskWatcherController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskChecklistSection.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/task-collaboration/TaskCollaborationPanel.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### INT-TASK-007 · Upload, download and delete task attachment

- **Capability:** CAP-TASK-005 · **Screen:** SCR-BOARD-007
- **Trigger:** Task detail → Attachments → upload/download/delete
- **Preconditions:** Task member; quota and file limits
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** list -> uploading -> uploaded; download; delete confirm → Attachment saved and listed; download works; delete removes
- **Transition:** attachments list changes
- **Navigation target:** —
- **Connected data source:** API_CONNECTED
- **Implemented states:** production presign/upload/list/download/delete
- **Missing states:** Real object storage
- **Error handling:** Production quota/error mapping
- **Keyboard / mobile:** Production input/buttons / Not verified
- **Verification:** TEST_EXISTS · **Next action:** REUSE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskAttachmentController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskAttachmentsSection.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/task-collaboration/TaskCollaborationPanel.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** develop:frontend/src/components/board/TaskAttachmentsSection.test.tsx

### INT-TASK-008 · Set task type/story points and manage dependencies

- **Capability:** CAP-TASK-006 · **Screen:** SCR-BOARD-007
- **Trigger:** Task detail → estimation/dependency section → add/remove link
- **Preconditions:** Task member; no cycle/self block
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** no links <-> blockedBy/blocks lists → Estimation and dependency links saved; navigation to related task; concurrency checked
- **Transition:** task estimation/link updated
- **Navigation target:** Related task detail
- **Connected data source:** API_CONNECTED
- **Implemented states:** production estimation/links
- **Missing states:** —
- **Error handling:** Production error mapping
- **Keyboard / mobile:** Production forms / Not verified
- **Verification:** TEST_EXISTS · **Next action:** REUSE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskLinkController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskDependenciesSection.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/board-review/TaskOpsUi.tsx; worktree:docs/component-gallery/src/product/board-review/TaskOpsUi.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** develop:frontend/src/pages/BoardPage.dependencies.test.tsx

### INT-TASK-009 · View task activity history

- **Capability:** CAP-TASK-008 · **Screen:** SCR-BOARD-007
- **Trigger:** Open task detail → activity section; load more
- **Preconditions:** Task exists
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** loading -> list -> paginated more → Chronological activities visible with actor/change
- **Transition:** activity page state
- **Navigation target:** —
- **Connected data source:** API_CONNECTED
- **Implemented states:** production activity section
- **Missing states:** Server activity feed
- **Error handling:** Production loading/error
- **Keyboard / mobile:** Production section / Not verified
- **Verification:** TEST_EXISTS · **Next action:** REUSE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardAnalyticsController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskActivityHistorySection.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/task-collaboration/TaskCollaborationPanel.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** develop:frontend/src/components/board/TaskActivityHistorySection.test.tsx

### INT-GITCI-001 · Open PR/CI linked from a task

- **Capability:** CAP-GITCI-001 · **Screen:** SCR-BOARD-007
- **Trigger:** Task detail Git/CI panel or task Git badges
- **Preconditions:** Task has linked PR/CI in provider data or demo fixture
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** collapsed -> expanded PR/checks → Shows linked PR/check status/links; stale/head correctness; opens triage detail in prototype
- **Transition:** panel expanded/route
- **Navigation target:** #product/triage/142 or production task PR panel
- **Connected data source:** COMPOSED
- **Implemented states:** linked PR/CI panel; unlinked empty state; open triage; Git badges in list/detail
- **Missing states:** Multiple PRs/commit history; Check per head/stale attempt
- **Error handling:** Empty state; no failure simulation in task panel
- **Keyboard / mobile:** Buttons/links / Verified Task detail 390
- **Verification:** SOURCE_VERIFIED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/gitci-impl/src/main/java/io/devflow/gitci/internal/TaskPullRequestController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskGitBadges.tsx; develop:frontend/src/components/board/TaskPullRequestPanel.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/TaskDetail.tsx; worktree:docs/component-gallery/src/sections/PipelineEvidence.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/09-UI_INTERACTION_REAUDIT.md

### INT-GITCI-002 · Claim, request help and hand off CI failure

- **Capability:** CAP-FAIL-001 · **Screen:** SCR-GITCI-002
- **Trigger:** Triage PR #142 → Claim / Ask help / Transfer / Accept / Decline
- **Preconditions:** Demo actor selected in Demo menu; mock failure active
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** pending/team queue -> active(owner) -> handoff requested -> accepted/declined -> resolved → Ownership mock changes with history/notifications while task assignee stays separate
- **Transition:** failure.owner/helper/transfer/phase/history
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** claim; request help; transfer request; accept; decline; history; notification on change; task assignee unchanged; role actor selection
- **Missing states:** Server ownership/concurrency/audit/permissions
- **Error handling:** Disabled states; no error path
- **Keyboard / mobile:** Dialog buttons/select / Verified ownership/triage mobile
- **Verification:** SOURCE_VERIFIED · **Next action:** DEFER

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | UNKNOWN · UNKNOWN | No failure ownership API/entity/event contract |
| productionFrontend | UNKNOWN · UNKNOWN | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/FailureOwner.tsx; worktree:docs/component-gallery/src/sections/failure.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, worktree:docs/component-gallery/FAILURE_OWNERSHIP.md

### INT-GITCI-003 · Filter PR/CI runs list

- **Capability:** CAP-GITCI-002 · **Screen:** SCR-GITCI-001
- **Trigger:** Triage page filter tabs Failed / Passed / All
- **Preconditions:** Triage loaded
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** failed default <-> passed <-> all → Visible runs match filter; empty state offers View all
- **Transition:** filter state
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** failed; passed; all; counts; empty state + view all; CI rerun moves row status
- **Missing states:** Dedicated production triage page
- **Error handling:** Empty state
- **Keyboard / mobile:** Buttons aria-pressed / Verified triage matrix
- **Verification:** SOURCE_VERIFIED · **Next action:** ALIGN

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | PARTIAL · SERVER_MANAGED | develop:backend/gitci-impl/src/main/java/io/devflow/gitci/internal/GitCiReadController.java |
| productionFrontend | PARTIAL · API_CONNECTED | develop:frontend/src/pages/BoardPage.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/workflows/Runs.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-matrix.json, worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md

### INT-GITCI-004 · Analyze CI failure, retry and accept checklist items

- **Capability:** CAP-AI-005 · **Screen:** SCR-GITCI-002
- **Trigger:** Triage → Analyze with AI → timeout/error → retry → select suggestions → Add to checklist
- **Preconditions:** Task/PR context; AI availability
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** idle -> loading -> ready \| timeout/error -> retry -> ready -> accept/skip → Simulated diagnosis/diff/suggestions appear; selected items added to task checklist; one accepted item demo; failure handled
- **Transition:** review key ready; checklist accepted/skipped
- **Navigation target:** Task detail to verify checklist
- **Connected data source:** LOCAL_STATE
- **Implemented states:** loading; ready; timeout/error retry; idle no analysis; select suggestions; accept adds checklist item + notice; ignore/restore; one accepted item per requirement; checklist copy
- **Missing states:** Provider attempt/expired/stale semantics; Per-item write failure/retry; Partial result metrics
- **Error handling:** Timeout error + retry; empty selection no-op
- **Keyboard / mobile:** Checkbox/buttons / Verified triage mobile/1440
- **Verification:** SOURCE_VERIFIED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/fix/SuggestedFixController.java; develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/fix/AiChecklistController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskAiFixSection.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/Triage.tsx; worktree:docs/component-gallery/src/sections/suggestions.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### INT-GITCI-005 · Copy AI Markdown or MCP command

- **Capability:** CAP-AI-005 · **Screen:** SCR-GITCI-002
- **Trigger:** Triage → Copy guidance / Copy MCP command
- **Preconditions:** Analysis ready for Markdown; task context for MCP
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** ready -> copied \| manual fallback → Clipboard contains diagnosis/steps/diff/MCP command; fallback selectable text
- **Transition:** copy feedback state
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** copy MCP command; copy Markdown where available; clipboard blocked fallback text
- **Missing states:** Real PAT security
- **Error handling:** Fallback text when clipboard rejected
- **Keyboard / mobile:** Button focus/select / Triage mobile
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/McpToolConfig.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/aiFixCommand.ts; develop:frontend/src/components/board/TaskAiFixSection.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/CopyAction.tsx; worktree:docs/component-gallery/src/sections/Triage.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md

### INT-GITCI-006 · View or request CI failure clusters

- **Capability:** CAP-GITCI-003 · **Screen:** SCR-GITCI-003
- **Trigger:** CI clusters panel load / request clustering
- **Preconditions:** Repo linked; failures recorded
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** idle -> loading -> list \| empty \| request clustering → Clusters grouped by signature with count; request triggers recompute
- **Transition:** cluster list updated
- **Navigation target:** —
- **Connected data source:** API_CONNECTED
- **Implemented states:** production cluster list/request
- **Missing states:** —
- **Error handling:** Production error states
- **Keyboard / mobile:** Production panel / Not verified
- **Verification:** SOURCE_VERIFIED · **Next action:** REUSE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/gitci-impl/src/main/java/io/devflow/gitci/internal/CiFailureClusterController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/CiFailureClustersPanel.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/repository-review/CiFailureClustersSection.tsx; worktree:docs/component-gallery/src/product/workflows/Runs.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** develop:openspec/specs/ci-failure-clustering/spec.md

### INT-AI-001 · Open chat panel, ask project question and cancel stream

- **Capability:** CAP-AI-001 · **Screen:** SCR-AI-001
- **Trigger:** Open ChatPanel; type message; send; cancel while streaming
- **Preconditions:** Authenticated workspace member
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** closed -> open -> idle -> streaming -> complete \| cancelled \| error → Grounded streaming answer appears; cancel stops stream; conversation scoped to user+workspace
- **Transition:** chat messages/stream state
- **Navigation target:** —
- **Connected data source:** API_CONNECTED
- **Implemented states:** production open/send/stream/cancel; demo fixture stream/proposal; scope remount on workspace change
- **Missing states:** Real LLM live verification
- **Error handling:** Stream error codes mapped; retry?
- **Keyboard / mobile:** Production chat controls / Not verified this session
- **Verification:** TEST_EXISTS · **Next action:** REUSE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · REALTIME_CONNECTED | develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/ChatGatewayController.java; develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/qa/ProjectQueryController.java |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop:frontend/src/components/ChatPanel.tsx; develop:frontend/src/hooks/useChatWebSocket.ts |
| frontendDemo | PARTIAL · FIXTURE | develop:frontend/demo/server.mjs |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/ai-review/AiChatPanel.tsx; worktree:docs/component-gallery/src/product/index.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** develop:frontend/src/components/ChatPanel.test.tsx, develop:openspec/changes/t-082-qa-grounding-spotlighting-chat-routing/specs/project-qa/spec.md

### INT-AI-002 · Approve task proposal from chat

- **Capability:** CAP-AI-002 · **Screen:** SCR-AI-001
- **Trigger:** Chat proposal card → edit/confirm create tasks
- **Preconditions:** Proposal frame received; board context
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** proposal shown -> confirmed -> tasks created \| discarded → Tasks created in target board/column after explicit confirmation; proposal doesn't write on stream
- **Transition:** task list updated
- **Navigation target:** Board context
- **Connected data source:** API_CONNECTED
- **Implemented states:** production proposal accept/create/discard; demo fixture proposal
- **Missing states:** —
- **Error handling:** Production problem error
- **Keyboard / mobile:** Production card buttons / Not verified
- **Verification:** TEST_EXISTS · **Next action:** REUSE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/breakdown/TaskBreakdownController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop:frontend/src/components/chat/TaskProposalCard.tsx; develop:frontend/src/hooks/useChatBoardContext.ts |
| frontendDemo | PARTIAL · FIXTURE | develop:frontend/demo/server.mjs |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/ai-review/AiChatPanel.tsx; worktree:docs/component-gallery/src/product/index.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** develop:frontend/src/components/chat/TaskProposalCard.test.tsx, develop:openspec/changes/t-081-structured-breakdown-and-feature-routing/specs/task-breakdown/spec.md

### INT-AI-003 · Generate and manage task summary

- **Capability:** CAP-AI-003 · **Screen:** SCR-BOARD-007
- **Trigger:** Task detail Summary → Generate/refresh/edit/dismiss
- **Preconditions:** Task exists; AI available
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** idle -> loading -> summary \| error → Summary shown with edit/dismiss option; production persists per API
- **Transition:** summary content
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** display summary sample
- **Missing states:** —
- **Error handling:** None in prototype
- **Keyboard / mobile:** Static / Detail responsive
- **Verification:** SOURCE_VERIFIED · **Next action:** REUSE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/summary/TaskSummaryController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/TaskSummarySection.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/ai-review/TaskSummaryPanel.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### INT-AI-004 · Generate and confirm AI board draft

- **Capability:** CAP-AI-004 · **Screen:** SCR-BOARD-010
- **Trigger:** Board → Create board with AI → prompt → review draft → confirm
- **Preconditions:** Workspace member
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** idle -> generating (elapsed seconds, cancel) -> draft (editable priority and checklist) -> confirm creating -> created → Board/columns/tasks created from confirmed draft
- **Transition:** workspace boards grows
- **Navigation target:** New board
- **Connected data source:** API_CONNECTED
- **Implemented states:** production modal; review with priority and checklist; waiting elapsed seconds and cancel
- **Missing states:** —
- **Error handling:** Production ProblemDetail
- **Keyboard / mobile:** Production modal / 375 px build preview checked with a mock draft response
- **Verification:** TEST_EXISTS · **Next action:** REUSE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/draft/BoardDraftController.java; develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/board/AiBoardDraftModal.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/ai-review/AiBoardDraftDialog.tsx; worktree:docs/component-gallery/src/product/index.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** develop:frontend/src/components/board/AiBoardDraftModal.test.tsx, worktree:backend/ai-impl/src/test/java/io/devflow/ai/internal/draft/BoardDraftValidatorTest.java, worktree:backend/board-impl/src/test/java/io/devflow/board/internal/BoardDraftSaveServiceUnitTest.java

### INT-AI-005 · Ask grounded project Q&A in chat

- **Capability:** CAP-AI-001 · **Screen:** SCR-AI-001
- **Trigger:** Chat “how many tasks left?” / project query
- **Preconditions:** Workspace member; grounded snapshot
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** idle -> streaming -> complete → Answer grounded in task snapshot or abstains if insufficient
- **Transition:** messages
- **Navigation target:** —
- **Connected data source:** API_CONNECTED
- **Implemented states:** production Q&A
- **Missing states:** Real LLM grounding
- **Error handling:** Production mapped errors
- **Keyboard / mobile:** Chat controls / Not verified
- **Verification:** SOURCE_VERIFIED · **Next action:** REUSE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/ai-impl/src/main/java/io/devflow/ai/internal/qa/ProjectQueryController.java |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop:frontend/src/components/ChatPanel.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/ai-review/AiChatPanel.tsx; worktree:docs/component-gallery/src/product/index.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** develop:openspec/changes/t-082-qa-grounding-spotlighting-chat-routing/specs/project-qa/spec.md

### INT-NOTIF-001 · Open notification and navigate to target

- **Capability:** CAP-NOTIF-001 · **Screen:** SCR-NOTIF-001
- **Trigger:** Bell dropdown → click notification row
- **Preconditions:** Notification exists
- **Allowed roles:** USER
- **State:** unread -> read -> target → Notification marked read and target task/triage/inbox opened; archived link warned
- **Transition:** read state; navigation
- **Navigation target:** Task detail/triage/notifications/archived warning
- **Connected data source:** COMPOSED
- **Implemented states:** mark read; count decrement; navigate to task; CI to triage; archived link toast; inbox open button
- **Missing states:** Production deep-link mapping for checklist/PR?
- **Error handling:** Archived toast; dismiss
- **Keyboard / mobile:** Popover list + Escape / Verified 390 header bell
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationController.java |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop:frontend/src/components/notification/NotificationDropdown.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/shell/quick-actions.tsx; worktree:docs/component-gallery/src/product/index.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json

### INT-NOTIF-002 · Filter/search inbox and preview notification

- **Capability:** CAP-NOTIF-001 · **Screen:** SCR-NOTIF-002
- **Trigger:** Inbox tabs All/Unread/Mentions/CI-PR; search input; select row
- **Preconditions:** Inbox loaded
- **Allowed roles:** USER
- **State:** all -> filtered -> selected preview -> marked read → List and preview reflect filter/query; unread preview stays unread until opened; archived snapshot displays warning
- **Transition:** filter/query/picked/read
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** all; unread; mentions; CI/PR; search; select preview; archived link warning; muted mention feedback
- **Missing states:** Production inbox page; Server search; Pagination load more
- **Error handling:** Empty status, archived alert
- **Keyboard / mobile:** Tabs/buttons/list / Mobile preview inline
- **Verification:** SOURCE_VERIFIED · **Next action:** ALIGN

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | PARTIAL · SERVER_MANAGED | develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationController.java |
| productionFrontend | UNKNOWN · UNKNOWN | No inbox page; only dropdown |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/Inbox.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-matrix.json, worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md

### INT-NOTIF-003 · Mark notification read or read all

- **Capability:** CAP-NOTIF-001 · **Screen:** SCR-NOTIF-002
- **Trigger:** Click read action; Read all button
- **Preconditions:** Inbox/bell available
- **Allowed roles:** USER
- **State:** unread <-> read; all read → Read state and counts update; production persists mark read/all
- **Transition:** notification.read changed
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** read one; read all; unread count; archived link
- **Missing states:** Server mark-unread (not in API)
- **Error handling:** No error in prototype
- **Keyboard / mobile:** Buttons / Verified inbox matrix
- **Verification:** SOURCE_VERIFIED · **Next action:** ALIGN

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | PARTIAL · SERVER_MANAGED | develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/notification/NotificationDropdown.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/Inbox.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/09-UI_INTERACTION_REAUDIT.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### INT-NOTIF-004 · Mute notification for a task

- **Capability:** CAP-NOTIF-002 · **Screen:** SCR-NOTIF-002
- **Trigger:** Inbox item → Tắt thông báo T-204 / Account mute menu
- **Preconditions:** Notification setting/mute API
- **Allowed roles:** USER
- **State:** unmuted <-> muted; new event suppressed → Mute stored; demo trigger mention shows suppressed feedback while muted
- **Transition:** notification mute target add/remove
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** mute toggle; suppressed mention feedback; unmuted receive; inbox mute task only
- **Missing states:** Board mute entry; Workspace mute API UI
- **Error handling:** Feedback text
- **Keyboard / mobile:** Checkbox/button / Inbox mobile
- **Verification:** SOURCE_VERIFIED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationSettingsController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/notification/NotificationMuteMenu.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/Inbox.tsx; worktree:docs/component-gallery/src/product/Demo.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### INT-NOTIF-005 · Recover inbox after disconnect/offline

- **Capability:** CAP-NOTIF-001 · **Screen:** SCR-NOTIF-002
- **Trigger:** Demo → Mất kết nối hộp thư; retry; offline then online
- **Preconditions:** Inbox open
- **Allowed roles:** USER
- **State:** online -> offline/error -> retry -> recovered → Inbox remains readable offline, retry action resolves, archived link remains readable through resync
- **Transition:** sync state idle/busy/error/done
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** offline readable; simulated disconnect error; retry busy->done; archived link remains
- **Missing states:** Real socket reconnect in prototype
- **Error handling:** Retry countdown/actions
- **Keyboard / mobile:** Buttons / Inbox matrix includes 390/768
- **Verification:** SOURCE_VERIFIED · **Next action:** ALIGN

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | PARTIAL · SERVER_MANAGED | develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationController.java |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop:frontend/src/hooks/useNotificationSync.ts; develop:frontend/src/components/notification/NotificationDropdown.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/Inbox.tsx; worktree:docs/component-gallery/src/product/Demo.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json

### INT-NOTIF-006 · Configure notification preferences, digest and preview

- **Capability:** CAP-NOTIF-002 · **Screen:** SCR-NOTIF-003
- **Trigger:** Settings/Account preferences → toggle channels/categories, time/zone, Preview, Save
- **Preconditions:** Signed in
- **Allowed roles:** USER
- **State:** form -> dirty -> preview -> saved \| error → Preferences saved with version; digest preview shows scheduled summary; unsubscribe mention preference respected in demo
- **Transition:** preferences updated
- **Navigation target:** —
- **Connected data source:** COMPOSED
- **Implemented states:** edit fields; preview toggle; validation time required; save disabled until dirty; cancel; saved status; view notifications link
- **Missing states:** Server conflict/version handling in prototype; Real digest
- **Error handling:** Missing time alert
- **Keyboard / mobile:** Checkboxes/selects/buttons / Settings matrix includes mobile/tablet
- **Verification:** SOURCE_VERIFIED · **Next action:** ALIGN

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationSettingsController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/account/NotificationSettingsSection.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/WorkspaceSettings.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json

### INT-NOTIF-007 · Simulate webhook retry after delivery failure

- **Capability:** CAP-NOTIF-004 · **Screen:** SCR-WORK-007
- **Trigger:** Demo → Gây lỗi lần gửi thử CI tiếp theo → Settings Channels → Test → Retry
- **Preconditions:** Owner role, channel enabled
- **Allowed roles:** OWNER
- **State:** delivery error -> failed -> retry -> succeeded → Channel shows failure then success while other channels retain prior result; members disabled
- **Transition:** channel log prepends 0/1 result
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** error injection; failed delivery; retry; per-channel history; member disabled
- **Missing states:** Real HTTP/webhook
- **Error handling:** Error feedback + retry
- **Keyboard / mobile:** Buttons / Settings matrix
- **Verification:** SOURCE_VERIFIED · **Next action:** PRESERVE

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/notification-impl/src/main/java/io/devflow/notification/internal/ChatWebhookController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/pages/WorkspaceWebhookSettingsPage.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/sections/WorkspaceSettings.tsx; worktree:docs/component-gallery/src/product/Demo.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json

### INT-SEARCH-001 · Search workspace task and open deep link

- **Capability:** CAP-SEARCH-001 · **Screen:** SCR-AI-002
- **Trigger:** Ctrl K → query task key/title → Enter; click result
- **Preconditions:** Workspace member; task accessible
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** closed -> query -> results -> open task → Search result opens task detail/source board with context; empty query shows pages
- **Transition:** navigation + modal
- **Navigation target:** Task detail / board
- **Connected data source:** COMPOSED
- **Implemented states:** task result; page result; no results; select opens task; Escape/focus return
- **Missing states:** Permission removed while open; Server pagination in palette
- **Error handling:** No results
- **Keyboard / mobile:** Arrow/Enter/Escape / Search button in header; 390 tested
- **Verification:** STALE_EVIDENCE · **Next action:** CONNECT

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskDiscoveryController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/search/GlobalSearch.tsx |
| frontendDemo | IMPLEMENTED · FIXTURE | develop:frontend/demo/fixtures.mjs |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/shell/quick-actions.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, develop:frontend/src/components/search/GlobalSearch.test.tsx, runtime:docs/product-registry/evidence/batch-2/results.json

### INT-A11Y-001 · Skip to main content and focus management

- **Capability:** CAP-A11Y-001 · **Screen:** SCR-SHELL-001
- **Trigger:** Tab on page start → skip link; close overlays restores focus
- **Preconditions:** Keyboard navigation
- **Allowed roles:** GUEST, USER
- **State:** focus anywhere -> main or trigger → Skip link focuses main; dialogs/popovers trap then restore focus; reduced motion respected
- **Transition:** focus state
- **Navigation target:** —
- **Connected data source:** NOT_APPLICABLE
- **Implemented states:** skip link; dialog/popper focus restore; reduced motion; keyboard drag; Escape top overlay
- **Missing states:** Screen reader manual; Safari/physical device; 200% zoom; RTL
- **Error handling:** Not applicable
- **Keyboard / mobile:** Full keyboard paths tested in product journeys / Touch tested; not screen reader
- **Verification:** SOURCE_VERIFIED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| productionFrontend | IMPLEMENTED · LOCAL_STATE | develop:frontend/src/components/common/UiPrimitives.tsx; develop:frontend/src/components/common/PageBoundary.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/shell/index.tsx; worktree:docs/component-gallery/src/product/workflows/index.tsx |
| backend | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/identity-matrix.jsonl, runtime:docs/component-gallery/audit/11-BATCH_1_5_REVIEW.md

### INT-A11Y-002 · Switch language preserving open task/filter

- **Capability:** CAP-I18N-001 · **Screen:** SCR-SHELL-001
- **Trigger:** Header VI/EN toggle while task or filter open
- **Preconditions:** Any app screen
- **Allowed roles:** GUEST, USER
- **State:** locale VI <-> EN → Strings update without closing task/filter/losing focus; document lang updated
- **Transition:** locale state
- **Navigation target:** —
- **Connected data source:** LOCAL_STATE
- **Implemented states:** VI<->EN; open task preserved; product matrix all langs
- **Missing states:** Prototype reload persistence; Production full coverage audit
- **Error handling:** None
- **Keyboard / mobile:** Button / Header button
- **Verification:** SOURCE_VERIFIED · **Next action:** ALIGN

| Surface | Status · data | Evidence / note |
|---|---|---|
| productionFrontend | IMPLEMENTED · LOCAL_STATE | develop:frontend/src/i18n/I18nProvider.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/shell/index.tsx; runtime:docs/component-gallery/audit/evidence/batch-1-5/identity-matrix.jsonl |
| backend | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-matrix.json, develop:frontend/src/i18n/I18nProvider.test.tsx

### INT-A11Y-003 · Handle expired session modal and return to source

- **Capability:** CAP-AUTH-006 · **Screen:** SCR-SHELL-001
- **Trigger:** Demo → Expire in 8s; open task; login again
- **Preconditions:** Authenticated
- **Allowed roles:** MEMBER, ADMIN, OWNER
- **State:** authenticated -> expired -> guest login -> return target → Expired notice shown; after login returns to task with state/back preserved
- **Transition:** session -> expired -> authenticated
- **Navigation target:** Same task deep link
- **Connected data source:** COMPOSED
- **Implemented states:** expiry timer; login expired notice; return to exact task; Back works; renew success/fail
- **Missing states:** Real token refresh failure race; Socket/cache cleanup verification
- **Error handling:** Expired notice; refresh failure to login
- **Keyboard / mobile:** Modal/form / Verified J10/J16 both viewports
- **Verification:** TEST_PASSED · **Next action:** ALIGN

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop:backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/auth/AuthProvider.tsx; develop:frontend/src/auth/returnTo.ts |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree:docs/component-gallery/src/product/identity/session.tsx; worktree:docs/component-gallery/src/product/identity/views.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/entry.jsonl

### INT-A11Y-004 · Recover from route/render error or unknown link

- **Capability:** CAP-SHELL-005 · **Screen:** SCR-SHELL-003
- **Trigger:** Open invalid hash/deep link; page error boundary
- **Preconditions:** App loaded
- **Allowed roles:** GUEST, USER
- **State:** error -> fallback -> recovered → Unknown path goes dashboard (prototype) or /workspaces (production); boundary offers recovery link
- **Transition:** redirect/replace
- **Navigation target:** Dashboard / workspaces
- **Connected data source:** COMPOSED
- **Implemented states:** invalid page; invalid task id; unknown scope?
- **Missing states:** Lazy chunk load error boundary; 403/404 route-specific fallback
- **Error handling:** Toast + replace; production PageBoundary
- **Keyboard / mobile:** Redirect / Historical entry checks covered viewport layouts. Render-error recovery remains unverified.
- **Verification:** SOURCE_VERIFIED · **Next action:** EXTEND

| Surface | Status · data | Evidence / note |
|---|---|---|
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop:frontend/src/components/common/PageBoundary.tsx; develop:frontend/src/App.tsx |
| prototype | PARTIAL · LOCAL_STATE | worktree:docs/component-gallery/src/product/routes.ts; worktree:docs/component-gallery/src/product/index.tsx |
| backend | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/entry.jsonl, develop:frontend/src/components/common/PageBoundary.test.tsx
