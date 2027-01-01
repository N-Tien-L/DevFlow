<!-- GENERATED FILE — do not edit tables by hand. Source: docs/product-registry/data/screens. Run: node docs/product-registry/scripts/generate.mjs -->
# Screen Registry

> **47 logical screens.** A logical screen is counted once even when it has multiple routes or implementations (e.g. Board workspace across production /boards/:boardId and prototype #product/board). Route variants, modals, dialogs, drawers, steps and historical design surfaces are recorded explicitly.

## Summary table

| ID | Name | Module | Type | Production routes | Prototype routes | Surface status | Non-NA surfaces | Design | Verification | Next |
|---|---|---|---|---|---|---|---|---|---|---|
| SCR-AUTH-001 | Sign in | auth | page | /login | #product/login | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:PARTIAL, gallery:PARTIAL, prototype:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | ALIGN |
| SCR-AUTH-002 | Register | auth | page | /register | #product/register | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:UNKNOWN, gallery:PARTIAL, prototype:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | ALIGN |
| SCR-AUTH-003 | GitHub OAuth callback | auth | callback | /oauth/github/callback | #product/oauth/github/callback | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:UNKNOWN, prototype:IMPLEMENTED | PROPOSED | TEST_PASSED | ALIGN |
| SCR-AUTH-004 | Verify email | auth | page | /verify-email | #product/verify-email | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:UNKNOWN, prototype:IMPLEMENTED | NEEDS_REVIEW | TEST_PASSED | ALIGN |
| SCR-AUTH-005 | Forgot password | auth | page | /forgot-password | #product/forgot-password | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:UNKNOWN, prototype:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | ALIGN |
| SCR-AUTH-006 | Reset password | auth | page | /reset-password | #product/reset-password | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:UNKNOWN, prototype:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | ALIGN |
| SCR-AUTH-007 | MFA challenge | auth | step | — | #product/mfa | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:UNKNOWN, prototype:IMPLEMENTED | PROPOSED | SOURCE_VERIFIED | ALIGN |
| SCR-WORK-008 | Invitation accept | workspace | page | /invitations/accept | #product/invitations/accept | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:UNKNOWN, prototype:IMPLEMENTED | NEEDS_REVIEW | TEST_PASSED | PRESERVE |
| SCR-ACCT-001 | Account | identity | page | /account | #product/account | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:PARTIAL, prototype:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | ALIGN |
| SCR-ACCT-002 | Account confirmation and secret display dialog | identity | dialog | — | — | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, prototype:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | ALIGN |
| SCR-WORK-001 | Workspace selection | workspace | page | /workspaces | #product/workspaces | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:IMPLEMENTED, prototype:IMPLEMENTED | NEEDS_REVIEW | TEST_PASSED | PRESERVE |
| SCR-WORK-002 | Create workspace | workspace | page | /workspaces/new | #product/workspaces/new | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:UNKNOWN, prototype:IMPLEMENTED | NEEDS_REVIEW | TEST_PASSED | PRESERVE |
| SCR-WORK-003 | Workspace members | workspace | page | /workspaces/:workspaceId/members | #product/settings<br>#product/mobile/settings<br>#product/studio/settings | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:IMPLEMENTED, prototype:IMPLEMENTED | NEEDS_REVIEW | STALE_EVIDENCE | EXTEND |
| SCR-WORK-004 | Workspace settings | workspace | page | /workspaces/:workspaceId/settings | #product/settings<br>#product/mobile/settings<br>#product/studio/settings<br>#product/settings/general<br>#product/mobile/settings/general<br>#product/studio/settings/general | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:UNKNOWN, prototype:IMPLEMENTED, gallery:IMPLEMENTED | PROPOSED | STALE_EVIDENCE | REUSE |
| SCR-WORK-005 | Workspace audit logs | workspace | page | /workspaces/:workspaceId/audit-logs | #product/settings/audit<br>#product/mobile/settings/audit<br>#product/studio/settings/audit | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:UNKNOWN, prototype:IMPLEMENTED, gallery:IMPLEMENTED | PROPOSED | STALE_EVIDENCE | REUSE |
| SCR-WORK-006 | Repository connections | workspace | page | /workspaces/:workspaceId/repositories | #product/settings<br>#product/mobile/settings<br>#product/studio/settings | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:PARTIAL, prototype:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | EXTEND |
| SCR-WORK-007 | Workspace webhook settings | workspace | page | /workspaces/:workspaceId/webhooks | #product/settings<br>#product/mobile/settings<br>#product/studio/settings | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:UNKNOWN, prototype:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | EXTEND |
| SCR-BOARD-001 | Boards index / chooser | board | page | /boards | #product/boards<br>#product/boards?workspace=:workspaceId | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:IMPLEMENTED, prototype:IMPLEMENTED | NEEDS_REVIEW | TEST_PASSED | MERGE |
| SCR-BOARD-002 | Board workspace (Kanban, List, Timeline, Calendar) | board | page | /boards/:boardId<br>/boards/:boardId?task=:taskRef | #product/first-board<br>#product/board<br>#product/mobile/board<br>#product/studio/board<br>#product/calendar<br>#product/mobile/calendar<br>#product/studio/calendar<br>#product/sprint<br>#product/mobile/sprint<br>#product/studio/sprint<br>#product/:page/task/:taskId<br>#product/timeline<br>#product/boards/:boardId?task=:taskId&workspace=:workspaceId | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:PARTIAL, prototype:IMPLEMENTED, gallery:VISUAL_ONLY | NEEDS_REVIEW | TEST_PASSED | MERGE |
| SCR-BOARD-003 | Backlog and Sprint | board | page | /boards/:boardId/backlog | #product/backlog<br>#product/mobile/backlog<br>#product/studio/backlog<br>#product/sprint<br>#product/mobile/sprint<br>#product/studio/sprint<br>#product/sprints<br>#product/mobile/sprints<br>#product/studio/sprints | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:PARTIAL, prototype:IMPLEMENTED, gallery:VISUAL_ONLY | NEEDS_REVIEW | SOURCE_VERIFIED | EXTEND |
| SCR-BOARD-004 | Board reports | board | page | /boards/:boardId/reports | #product/reports<br>#product/mobile/reports<br>#product/studio/reports | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:PARTIAL, gallery:PARTIAL, prototype:IMPLEMENTED | PROPOSED | SOURCE_VERIFIED | REUSE |
| SCR-BOARD-005 | Board automation | board | page | /boards/:boardId/automation | #product/automation<br>#product/mobile/automation<br>#product/studio/automation | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:PARTIAL, prototype:IMPLEMENTED | PROPOSED | SOURCE_VERIFIED | REUSE |
| SCR-BOARD-006 | My tasks | dashboard | page | /my-tasks | #product/my-tasks<br>#product/mobile/my-tasks<br>#product/studio/my-tasks | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:IMPLEMENTED, prototype:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | EXTEND |
| SCR-BOARD-007 | Task detail dialog | task | dialog | /boards/:boardId?task=:taskRef | #product/:page/task/:taskId<br>#product/triage/:prId/task/:taskId<br>#product/boards/:boardId?task=:taskId&workspace=:workspaceId<br>#product/my-tasks<br>#product/mobile/my-tasks<br>#product/studio/my-tasks | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:PARTIAL, prototype:IMPLEMENTED, gallery:VISUAL_ONLY | NEEDS_REVIEW | SOURCE_VERIFIED | EXTEND |
| SCR-BOARD-008 | Create task dialog | task | dialog | — | — | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:IMPLEMENTED, prototype:IMPLEMENTED | NEEDS_REVIEW | TEST_PASSED | EXTEND |
| SCR-BOARD-009 | Create board dialog | board | dialog | — | — | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:PARTIAL, prototype:IMPLEMENTED | NEEDS_REVIEW | TEST_PASSED | PRESERVE |
| SCR-BOARD-010 | AI board draft dialog | ai | dialog | — | — | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:UNKNOWN, prototype:IMPLEMENTED | PROPOSED | SOURCE_VERIFIED | REUSE |
| SCR-BOARD-011 | Board settings dialog | board | dialog | — | — | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, prototype:IMPLEMENTED | PROPOSED | SOURCE_VERIFIED | REUSE |
| SCR-BOARD-012 | Column settings dialog | board | dialog | — | — | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, prototype:IMPLEMENTED | PROPOSED | SOURCE_VERIFIED | REUSE |
| SCR-BOARD-013 | Archived cards drawer | task | drawer | — | — | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, prototype:IMPLEMENTED | PROPOSED | SOURCE_VERIFIED | REUSE |
| SCR-BOARD-014 | Board labels dialog | board | dialog | — | — | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:PARTIAL, prototype:IMPLEMENTED | PROPOSED | SOURCE_VERIFIED | EXTEND |
| SCR-BOARD-015 | Board custom fields dialog | board | dialog | — | — | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, prototype:IMPLEMENTED | PROPOSED | SOURCE_VERIFIED | REUSE |
| SCR-BOARD-016 | Keyboard shortcuts help dialog | shell | dialog | — | — | Production FE: IMPLEMENTED · LOCAL_STATE<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: NOT_APPLICABLE · NOT_APPLICABLE | productionFrontend:IMPLEMENTED, prototype:IMPLEMENTED | NEEDS_REVIEW | STALE_EVIDENCE | PRESERVE |
| SCR-DASH-001 | Workspace dashboard overview | dashboard | page | — | / (URL root, empty hash)<br>#product<br>#product/dashboard<br>#product/mobile/dashboard<br>#product/studio/dashboard | Production FE: NOT_IMPLEMENTED · NOT_APPLICABLE<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: PARTIAL · SERVER_MANAGED | backend:PARTIAL, productionFrontend:NOT_IMPLEMENTED, frontendDemo:UNKNOWN, gallery:IMPLEMENTED, prototype:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | CONNECT |
| SCR-GITCI-001 | AI triage / PR & CI runs list | gitci | page | — | #product/triage<br>#product/mobile/triage<br>#product/studio/triage<br>#product/triage/:prId/task/:taskId | Production FE: PARTIAL · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: PARTIAL · SERVER_MANAGED | backend:PARTIAL, productionFrontend:PARTIAL, frontendDemo:PARTIAL, prototype:IMPLEMENTED, gallery:VISUAL_ONLY | NEEDS_REVIEW | SOURCE_VERIFIED | DEFER |
| SCR-GITCI-002 | Pull request pipeline detail | gitci | page | — | #product/triage<br>#product/mobile/triage<br>#product/studio/triage<br>#product/triage/:prId<br>#product/triage/:prId/task/:taskId | Production FE: PARTIAL · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: PARTIAL · SERVER_MANAGED | backend:PARTIAL, productionFrontend:PARTIAL, prototype:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | ALIGN |
| SCR-GITCI-003 | CI failure clusters panel | gitci | panel | — | — | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, prototype:IMPLEMENTED | PROPOSED | SOURCE_VERIFIED | REUSE |
| SCR-AI-001 | Project chat assistant panel | ai | overlay | — | — | Production FE: IMPLEMENTED · REALTIME_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · REALTIME_CONNECTED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:PARTIAL, prototype:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | REUSE |
| SCR-AI-002 | Command / global search palette | search | overlay | — | — | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:IMPLEMENTED, prototype:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | CONNECT |
| SCR-NOTIF-001 | Notification bell dropdown | notification | overlay | — | — | Production FE: IMPLEMENTED · REALTIME_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:IMPLEMENTED, prototype:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | PRESERVE |
| SCR-NOTIF-002 | Notifications inbox | notification | page | — | #product/notifications<br>#product/mobile/notifications<br>#product/studio/notifications | Production FE: PARTIAL · REALTIME_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: PARTIAL · SERVER_MANAGED | backend:PARTIAL, productionFrontend:PARTIAL, frontendDemo:PARTIAL, prototype:IMPLEMENTED, gallery:VISUAL_ONLY | NEEDS_REVIEW | SOURCE_VERIFIED | ALIGN |
| SCR-NOTIF-003 | Notification preferences | notification | section | — | #product/settings<br>#product/mobile/settings<br>#product/studio/settings | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: IMPLEMENTED · SERVER_MANAGED | backend:IMPLEMENTED, productionFrontend:IMPLEMENTED, frontendDemo:PARTIAL, prototype:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | ALIGN |
| SCR-SHELL-001 | Application shell | shell | layout | — | — | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: NOT_APPLICABLE · NOT_APPLICABLE | productionFrontend:IMPLEMENTED, frontendDemo:IMPLEMENTED, prototype:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | ALIGN |
| SCR-SHELL-002 | Mobile navigation drawer | shell | drawer | — | — | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: IMPLEMENTED · LOCAL_STATE<br>Backend: NOT_APPLICABLE · NOT_APPLICABLE | productionFrontend:IMPLEMENTED, prototype:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | PRESERVE |
| SCR-SHELL-003 | Error boundary and route fallback | shell | error | /<br>* | — | Production FE: IMPLEMENTED · API_CONNECTED<br>Prototype: PARTIAL · LOCAL_STATE<br>Backend: NOT_APPLICABLE · NOT_APPLICABLE | productionFrontend:IMPLEMENTED, prototype:PARTIAL | PROPOSED | SOURCE_VERIFIED | EXTEND |
| SCR-ALT-001 | Design review direction prototype (A/B/C) | design | variant | — | — | Production FE: NOT_APPLICABLE · NOT_APPLICABLE<br>Prototype: NOT_APPLICABLE · NOT_APPLICABLE<br>Backend: NOT_APPLICABLE · NOT_APPLICABLE | gallery:IMPLEMENTED | SUPERSEDED | SOURCE_VERIFIED | PRESERVE |
| SCR-ALT-002 | Component gallery reference workspace | design | variant | — | — | Production FE: NOT_APPLICABLE · NOT_APPLICABLE<br>Prototype: NOT_APPLICABLE · NOT_APPLICABLE<br>Backend: NOT_APPLICABLE · NOT_APPLICABLE | gallery:IMPLEMENTED | NEEDS_REVIEW | SOURCE_VERIFIED | PRESERVE |

## Screen records

### SCR-AUTH-001 · Sign in

- **Module:** auth · **Type:** page · **Parent:** —
- **Description:** Email/password sign-in with Turnstile bot check, GitHub entry, resend verification and links to register/reset.
- **Routes:** prod: `/login`<br>proto: `#product/login`<br>demo: `/login`
- **Sources:** `frontend/src/pages/LoginPage.tsx`, `frontend/src/components/auth/AuthLayout.tsx`, `frontend/src/components/auth/TurnstileField.tsx`, `docs/component-gallery/src/product/auth/index.tsx`, `docs/component-gallery/src/product/auth/EmailForm.tsx`, `docs/component-gallery/src/product/auth/controls.tsx`
- **Components:** LoginPage, AuthLayout, GitHubSignIn, TurnstileField, MfaChallengeForm, AuthCard, EmailForm
- **Entry points:** Direct URL /login; Redirect from RequireAuth; Demo menu → Đăng nhập; Guest-only redirect guard
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/login.jpg; docs/wireframes/devflow-wireframe-preview/shots-v2/mobile-login.jpg
- **Design references:** docs/design-review/README.md#L14; docs/component-gallery/DESIGN_SYSTEM.md
- **Capabilities:** CAP-AUTH-001, CAP-AUTH-004, CAP-AUTH-005, CAP-AUTH-006, CAP-SHELL-003
- **Interactions:** INT-AUTH-001, INT-AUTH-002
- **Decisions:** DEC-001, DEC-002, DEC-012, DEC-017
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** ALIGN · **Confidence:** medium
- **Notes:** Prototype login is a local mock and does not prove server auth or Turnstile. Production has AuthLayout illustrated for both login and register.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java (login/refresh/me endpoints) |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/LoginPage.tsx; develop: frontend/src/auth/AuthProvider.tsx; develop: frontend/src/pages/LoginPage.test.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop: frontend/demo/README.md (Demo serves synthetic session; /login opens signed-out layout only) |
| gallery | PARTIAL · LOCAL_STATE | worktree: docs/component-gallery/src/product/auth/index.tsx; worktree: docs/component-gallery/src/product/auth/EmailForm.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/auth/index.tsx; runtime: docs/component-gallery/audit/evidence/batch-1/checks.json (J02, auth journeys) |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/identity-matrix.jsonl, worktree:docs/component-gallery/audit/10-BATCH_1_REVIEW.md

### SCR-AUTH-002 · Register

- **Module:** auth · **Type:** page · **Parent:** —
- **Description:** Account registration with password checklist, security check, neutral check-your-email response and resend verification.
- **Routes:** prod: `/register`<br>proto: `#product/register`
- **Sources:** `frontend/src/pages/RegisterPage.tsx`, `frontend/src/auth/validation.ts`, `docs/component-gallery/src/product/auth/index.tsx`, `docs/component-gallery/src/product/auth/EmailForm.tsx`
- **Components:** RegisterPage, AuthLayout, PasswordChecklist, TurnstileField, ResendVerification, AuthCard, EmailForm
- **Entry points:** Direct URL /register; Link from /login; Demo menu → Người dùng mới
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/register.jpg
- **Design references:** —
- **Capabilities:** CAP-AUTH-001, CAP-AUTH-002
- **Interactions:** INT-AUTH-004
- **Decisions:** DEC-002, DEC-017
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** ALIGN · **Confidence:** medium
- **Notes:** Neutral registration response is enforced in prototype; production uses AuthController register semantics and tests.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java; develop: openspec/specs/account-registration/spec.md |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/RegisterPage.tsx; develop: frontend/src/pages/LoginPage.test.tsx |
| frontendDemo | UNKNOWN · UNKNOWN | develop: frontend/demo/README.md |
| gallery | PARTIAL · LOCAL_STATE | worktree: docs/component-gallery/src/product/auth/index.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/auth/index.tsx; runtime: docs/component-gallery/audit/evidence/batch-1/checks.json (J01) |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/baseline.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/identity-matrix.jsonl

### SCR-AUTH-003 · GitHub OAuth callback

- **Module:** auth · **Type:** callback · **Parent:** —
- **Description:** Consumes GitHub OAuth handoff code/token and completes sign-in or link flow.
- **Routes:** prod: `/oauth/github/callback`<br>proto: `#product/oauth/github/callback`
- **Sources:** `frontend/src/pages/GitHubCallbackPage.tsx`, `frontend/src/auth/oauthUrl.ts`, `docs/component-gallery/src/product/auth/index.tsx`, `docs/component-gallery/src/product/identity/views.tsx`
- **Components:** GitHubCallbackPage, GitHubSignIn, AuthCard
- **Entry points:** GitHub authorize redirect; Direct public callback URL; Prototype Demo → GitHub
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/github-callback.jpg
- **Design references:** —
- **Capabilities:** CAP-AUTH-004, CAP-AUTH-006, CAP-IDENT-002
- **Interactions:** —
- **Decisions:** DEC-001
- **Verification:** TEST_PASSED · **Design:** PROPOSED · **Next action:** ALIGN · **Confidence:** medium
- **Notes:** OAuth handoff in prototype is simulated; production callback consumes the real handoff.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/GitHubOAuthController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/GitHubCallbackPage.tsx; develop: frontend/src/pages/GitHubCallbackPage.test.tsx |
| frontendDemo | UNKNOWN · UNKNOWN | develop: frontend/demo/README.md |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/auth/index.tsx; runtime: docs/component-gallery/audit/evidence/batch-1/checks.json (J03) |

**Evidence:** runtime:docs/component-gallery/audit/10-BATCH_1_REVIEW.md, worktree:docs/component-gallery/audit/04-GAP_REGISTER.md#gap-002

### SCR-AUTH-004 · Verify email

- **Module:** auth · **Type:** page · **Parent:** —
- **Description:** Email verification link handling, resend verification, expired/invalid link states.
- **Routes:** prod: `/verify-email`<br>proto: `#product/verify-email`
- **Sources:** `frontend/src/pages/EmailVerificationPage.tsx`, `frontend/src/components/auth/ResendVerification.tsx`, `docs/component-gallery/src/product/auth/PasswordFlow.tsx`, `docs/component-gallery/src/product/identity/views.tsx`
- **Components:** EmailVerificationPage, ResendVerification, AuthLayout, PasswordFlow
- **Entry points:** Email verification link; Register check-email state; Demo register flow
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/verify-email-no-token.jpg
- **Design references:** —
- **Capabilities:** CAP-AUTH-002, CAP-AUTH-003
- **Interactions:** —
- **Decisions:** DEC-001
- **Verification:** TEST_PASSED · **Design:** NEEDS_REVIEW · **Next action:** ALIGN · **Confidence:** medium
- **Notes:** Prototype supports missing/valid/used/expired states; no real email is sent.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java (verify-email/resend-verification) |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/EmailVerificationPage.tsx |
| frontendDemo | UNKNOWN · UNKNOWN | develop: frontend/demo/README.md |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/auth/index.tsx; worktree: docs/component-gallery/src/product/auth/PasswordFlow.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### SCR-AUTH-005 · Forgot password

- **Module:** auth · **Type:** page · **Parent:** —
- **Description:** Password reset request with neutral response, rate limit and resend.
- **Routes:** prod: `/forgot-password`<br>proto: `#product/forgot-password`
- **Sources:** `frontend/src/pages/ForgotPasswordPage.tsx`, `docs/component-gallery/src/product/auth/index.tsx`, `docs/component-gallery/src/product/auth/EmailForm.tsx`
- **Components:** ForgotPasswordPage, AuthLayout, EmailForm, TurnstileField
- **Entry points:** Link from /login; Direct URL
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/forgot-password.jpg
- **Design references:** —
- **Capabilities:** CAP-AUTH-003
- **Interactions:** INT-AUTH-005
- **Decisions:** DEC-001
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** ALIGN · **Confidence:** medium
- **Notes:** —

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/ForgotPasswordPage.tsx |
| frontendDemo | UNKNOWN · UNKNOWN | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/auth/index.tsx; worktree: docs/component-gallery/src/product/auth/PasswordFlow.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### SCR-AUTH-006 · Reset password

- **Module:** auth · **Type:** page · **Parent:** —
- **Description:** Set new password from emailed token, invalid/expired/reused link states.
- **Routes:** prod: `/reset-password`<br>proto: `#product/reset-password`
- **Sources:** `frontend/src/pages/ResetPasswordPage.tsx`, `docs/component-gallery/src/product/auth/PasswordFlow.tsx`
- **Components:** ResetPasswordPage, PasswordFlow, PasswordChecklist
- **Entry points:** Reset email link; Demo forgot password flow
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/reset-password-no-token.jpg
- **Design references:** —
- **Capabilities:** CAP-AUTH-003, CAP-AUTH-006
- **Interactions:** —
- **Decisions:** DEC-001
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** ALIGN · **Confidence:** medium
- **Notes:** Prototype resolves to login with success message; production revokes sessions server-side.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java (reset-password revokes sessions) |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/ResetPasswordPage.tsx; develop: frontend/src/pages/ResetPasswordPage.test.tsx |
| frontendDemo | UNKNOWN · UNKNOWN | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/auth/PasswordFlow.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### SCR-AUTH-007 · MFA challenge

- **Module:** auth · **Type:** step · **Parent:** —
- **Description:** Second factor step after password or GitHub OAuth: TOTP or one-time recovery code with expiry, attempt limits and lockout.
- **Routes:** proto: `#product/mfa`
- **Sources:** `frontend/src/components/auth/MfaChallengeForm.tsx`, `backend/auth-impl/src/main/java/io/devflow/auth/internal/mfa/MfaChallengeController.java`, `docs/component-gallery/src/product/auth/SecondFactor.tsx`
- **Components:** MfaChallengeForm, SecondFactor, AuthCard
- **Entry points:** Returned as step from /login or OAuth callback; no dedicated production route
- **Wireframes:** —
- **Design references:** —
- **Capabilities:** CAP-AUTH-005, CAP-IDENT-003
- **Interactions:** INT-AUTH-003
- **Decisions:** DEC-001
- **Verification:** SOURCE_VERIFIED · **Design:** PROPOSED · **Next action:** ALIGN · **Confidence:** medium
- **Notes:** Not a production route; counted as a logical screen because it is a blocking step. Prototype MFA simulation keeps consumed recovery codes for session identity.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/mfa/MfaChallengeController.java; develop: openspec/specs/account-mfa/spec.md |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/LoginPage.tsx (challenge state); develop: frontend/src/pages/GitHubCallbackPage.tsx |
| frontendDemo | UNKNOWN · UNKNOWN | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/auth/SecondFactor.tsx; worktree: docs/component-gallery/src/product/auth/index.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/10-BATCH_1_REVIEW.md

### SCR-WORK-008 · Invitation accept

- **Module:** workspace · **Type:** page · **Parent:** —
- **Description:** Preview and accept a workspace invitation after sign-in; handles wrong account, expired, revoked, already-member, rate and service failure.
- **Routes:** prod: `/invitations/accept`<br>proto: `#product/invitations/accept`
- **Sources:** `frontend/src/pages/InvitationAcceptPage.tsx`, `docs/component-gallery/src/product/onboarding/Invitation.tsx`
- **Components:** InvitationAcceptPage, Invitation, AuthLayout
- **Entry points:** Invitation link; Demo → Nhận lời mời; Login redirect return
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/invitation-no-token.jpg
- **Design references:** —
- **Capabilities:** CAP-AUTH-006, CAP-WORK-004
- **Interactions:** INT-AUTH-008
- **Decisions:** DEC-001
- **Verification:** TEST_PASSED · **Design:** NEEDS_REVIEW · **Next action:** PRESERVE · **Confidence:** medium
- **Notes:** Prototype verifies guest/account mismatch, single acceptance without duplicating members and scenarios.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/WorkspaceController.java (invitations/preview acceptInvitation) |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/InvitationAcceptPage.tsx |
| frontendDemo | UNKNOWN · UNKNOWN | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/onboarding/Invitation.tsx; runtime: docs/component-gallery/audit/evidence/batch-1/checks.json (J08-J09) |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/11-BATCH_1_5_REVIEW.md, worktree:docs/component-gallery/audit/04-GAP_REGISTER.md#gap-010

### SCR-ACCT-001 · Account

- **Module:** identity · **Type:** page · **Parent:** —
- **Description:** Account overview: profile, connected sign-in methods, MFA, browser sessions, PAT, notification settings and delete account.
- **Routes:** prod: `/account`<br>proto: `#product/account`
- **Sources:** `frontend/src/pages/AccountPage.tsx`, `frontend/src/components/account/SettingsPage.tsx`, `docs/component-gallery/src/product/account/index.tsx`
- **Components:** AccountPage, ConnectedAccounts, MfaSettingsSection, RecoveryCodes, BrowserSessionsSection, SessionList, PersonalAccessTokenSection, NotificationSettingsSection, DeleteAccountDialog, Account
- **Entry points:** Account menu; Sidebar profile; Demo profile menu → Tài khoản
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/account.jpg
- **Design references:** —
- **Capabilities:** CAP-IDENT-001, CAP-IDENT-002, CAP-IDENT-003, CAP-IDENT-004, CAP-IDENT-005, CAP-IDENT-006, CAP-NOTIF-002
- **Interactions:** INT-ACCT-001, INT-ACCT-002
- **Decisions:** DEC-011
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** ALIGN · **Confidence:** medium
- **Notes:** Prototype sections are sample data; production AccountPage owns real API calls. Profile edit and change-password API (M-003) have no web controls yet (GAP-056).

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/AuthController.java; develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/BrowserSessionController.java; develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/mfa/MfaController.java; develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/PersonalAccessTokenController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/AccountPage.tsx; develop: frontend/src/pages/AccountPage.test.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop: frontend/demo/README.md |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/account/index.tsx; runtime: docs/component-gallery/audit/evidence/batch-1/checks.json (J11-J15) |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/10-BATCH_1_REVIEW.md, runtime:docs/component-gallery/audit/evidence/batch-1-5/checks.json

### SCR-ACCT-002 · Account confirmation and secret display dialog

- **Module:** identity · **Type:** dialog · **Parent:** —
- **Description:** Reauthentication/verification dialog for link/unlink GitHub, enable MFA, replace recovery codes, create PAT, revoke session/token and delete account; shows one-time recovery codes/PAT.
- **Routes:** —
- **Sources:** `docs/component-gallery/src/product/account/AccountDialog.tsx`, `frontend/src/components/account/DeleteAccountDialog.tsx`, `frontend/src/components/account/MfaSettingsSection.tsx`, `frontend/src/components/account/PersonalAccessTokenSection.tsx`, `frontend/src/components/account/RecoveryCodes.tsx`
- **Components:** AccountDialog, DeleteAccountDialog, RecoveryCodes, PersonalAccessTokenSection
- **Entry points:** Buttons inside Account page sections
- **Wireframes:** —
- **Design references:** —
- **Capabilities:** CAP-IDENT-002, CAP-IDENT-003, CAP-IDENT-004, CAP-IDENT-005, CAP-IDENT-006, CAP-MCP-001
- **Interactions:** INT-ACCT-003, INT-ACCT-004, INT-ACCT-006
- **Decisions:** DEC-011
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** ALIGN · **Confidence:** medium
- **Notes:** Logical consolidated overlay in prototype; production has per-operation dialogs/sections. Focus restoration and reauth stage tested in prototype.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/PersonalAccessTokenController.java; develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/mfa/MfaController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/components/account/DeleteAccountDialog.tsx; develop: frontend/src/components/account/MfaSettingsSection.tsx; develop: frontend/src/components/account/PersonalAccessTokenSection.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/account/AccountDialog.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/10-BATCH_1_REVIEW.md, runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### SCR-WORK-001 · Workspace selection

- **Module:** workspace · **Type:** page · **Parent:** —
- **Description:** Choose/switch workspace and board, create workspace shortcut, search by workspace/board.
- **Routes:** prod: `/workspaces`<br>proto: `#product/workspaces`<br>demo: `/workspaces/w-1/*`
- **Sources:** `frontend/src/pages/WorkspaceSelectionPage.tsx`, `docs/component-gallery/src/product/onboarding/Workspaces.tsx`, `docs/component-gallery/src/product/onboarding/Boards.tsx`
- **Components:** WorkspaceSelectionPage, Workspaces, Boards, Sidebar scope picker
- **Entry points:** DEFAULT_AFTER_LOGIN; Sidebar workspace switcher; Account menu → Workspaces
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/workspaces.jpg
- **Design references:** —
- **Capabilities:** CAP-WORK-001, CAP-WORK-009
- **Interactions:** INT-WORK-001
- **Decisions:** DEC-003
- **Verification:** TEST_PASSED · **Design:** NEEDS_REVIEW · **Next action:** PRESERVE · **Confidence:** medium
- **Notes:** Prototype uses testable fixtures (DevFlow/Studio) and new workspaces in memory; production fetches membership-scoped workspaces.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/WorkspaceController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/WorkspaceSelectionPage.tsx |
| frontendDemo | IMPLEMENTED · FIXTURE | develop: frontend/demo/fixtures.mjs |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/onboarding/Workspaces.tsx; runtime: docs/component-gallery/audit/evidence/batch-1/checks.json (J02) |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/02-PRODUCTION_CAPABILITY_INVENTORY.md

### SCR-WORK-002 · Create workspace

- **Module:** workspace · **Type:** page · **Parent:** —
- **Description:** Create a workspace from empty onboarding and continue to first board.
- **Routes:** prod: `/workspaces/new`<br>proto: `#product/workspaces/new`
- **Sources:** `frontend/src/pages/WorkspaceCreatePage.tsx`, `docs/component-gallery/src/product/onboarding/Workspaces.tsx`
- **Components:** WorkspaceCreatePage, CreateWorkspace, NameField
- **Entry points:** Workspace selection → Create workspace; Demo new user flow
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/workspace-new.jpg
- **Design references:** —
- **Capabilities:** CAP-WORK-001
- **Interactions:** INT-AUTH-009
- **Decisions:** DEC-001
- **Verification:** TEST_PASSED · **Design:** NEEDS_REVIEW · **Next action:** PRESERVE · **Confidence:** medium
- **Notes:** —

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/WorkspaceController.java (POST /workspaces) |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/WorkspaceCreatePage.tsx |
| frontendDemo | UNKNOWN · UNKNOWN | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/onboarding/Workspaces.tsx; runtime: docs/component-gallery/audit/evidence/batch-1/checks.json (J07) |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md#gap-009, runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### SCR-WORK-003 · Workspace members

- **Module:** workspace · **Type:** page · **Parent:** —
- **Description:** Workspace roster, invitations, role changes and revocation (owners/admins); prototype contributes Members tab in settings.
- **Routes:** prod: `/workspaces/:workspaceId/members`<br>proto: `#product/settings`<br>proto: `#product/mobile/settings`<br>proto: `#product/studio/settings`
- **Sources:** `frontend/src/pages/WorkspaceManagementPage.tsx`, `docs/component-gallery/src/sections/WorkspaceSettings.tsx`
- **Components:** WorkspaceManagementPage, Members
- **Entry points:** Workspace shell → Members; Prototype Settings → Members
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/workspace-members.jpg
- **Design references:** —
- **Capabilities:** CAP-WORK-003, CAP-WORK-008
- **Interactions:** INT-WORK-002
- **Decisions:** DEC-011
- **Verification:** STALE_EVIDENCE · **Design:** NEEDS_REVIEW · **Next action:** EXTEND · **Confidence:** medium
- **Notes:** Previously drawn as MISSING in wireframes although production page existed.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/WorkspaceController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/WorkspaceManagementPage.tsx; develop: frontend/src/pages/WorkspaceManagementPage.test.tsx |
| frontendDemo | IMPLEMENTED · FIXTURE | develop: frontend/demo/fixtures.mjs (members fixture) |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/workspace/Members.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, runtime:docs/component-gallery/audit/evidence/batch-1-5/checks.json, runtime:docs/product-registry/evidence/batch-2/results.json

### SCR-WORK-004 · Workspace settings

- **Module:** workspace · **Type:** page · **Parent:** —
- **Description:** Workspace rename, default board and controlled delete (OWNER/ADMIN, delete OWNER only).
- **Routes:** prod: `/workspaces/:workspaceId/settings`<br>proto: `#product/settings`<br>proto: `#product/mobile/settings`<br>proto: `#product/studio/settings`<br>proto: `#product/settings/general`<br>proto: `#product/mobile/settings/general`<br>proto: `#product/studio/settings/general`<br>gallery: `#settings`<br>gallery: `#flow/settings`<br>gallery: `#settings/general`
- **Sources:** `frontend/src/pages/WorkspaceSettingsPage.tsx`, `frontend/src/api/workspaceSettingsApi.ts`, `docs/component-gallery/src/product/workspace/ReviewSettings.tsx`
- **Components:** WorkspaceSettingsPage
- **Entry points:** Workspace shell / settings links; no prototype equivalent
- **Wireframes:** —
- **Design references:** —
- **Capabilities:** CAP-WORK-002, CAP-WORK-008
- **Interactions:** INT-WORK-003
- **Decisions:** DEC-011, DEC-024
- **Verification:** STALE_EVIDENCE · **Design:** PROPOSED · **Next action:** REUSE · **Confidence:** medium
- **Notes:** Shared Gallery UI applied to the Product Prototype. Scoped design approval is recorded in DEC-024.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/workspace/WorkspaceSettingsController.java; develop: openspec/specs/workspace-settings-and-audit-log/spec.md |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/WorkspaceSettingsPage.tsx; develop: frontend/src/pages/WorkspaceSettingsPage.test.tsx |
| frontendDemo | UNKNOWN · UNKNOWN | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/workspace/ReviewSettings.tsx (Shared Gallery components in the Prototype shell with identity workspace state.); runtime: docs/product-registry/evidence/batch-2/prototype-approval/results.json |
| gallery | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/workspace/ReviewSettings.tsx |

**Evidence:** worktree:docs/component-gallery/audit/evidence/batch-1-5/baseline.json, worktree:docs/component-gallery/audit/evidence/batch-1-5/product-matrix.json, develop:openspec/specs/workspace-settings-and-audit-log/spec.md, runtime:docs/product-registry/evidence/batch-2/results.json, runtime:docs/product-registry/evidence/batch-2/ui-polish/results.json

### SCR-WORK-005 · Workspace audit logs

- **Module:** workspace · **Type:** page · **Parent:** —
- **Description:** Filter, inspect and export workspace audit events (CSV/JSON) for admins/owners.
- **Routes:** prod: `/workspaces/:workspaceId/audit-logs`<br>proto: `#product/settings/audit`<br>proto: `#product/mobile/settings/audit`<br>proto: `#product/studio/settings/audit`<br>gallery: `#settings/audit`
- **Sources:** `frontend/src/pages/WorkspaceAuditLogPage.tsx`, `backend/auth-impl/src/main/java/io/devflow/auth/internal/workspace/WorkspaceAuditController.java`, `docs/component-gallery/src/product/workspace/ReviewSettings.tsx`
- **Components:** WorkspaceAuditLogPage
- **Entry points:** Direct URL; no prototype equivalent
- **Wireframes:** —
- **Design references:** —
- **Capabilities:** CAP-WORK-007, CAP-WORK-008
- **Interactions:** INT-WORK-006
- **Decisions:** DEC-011, DEC-024
- **Verification:** STALE_EVIDENCE · **Design:** PROPOSED · **Next action:** REUSE · **Confidence:** medium
- **Notes:** Shared Gallery UI applied to the Product Prototype. Scoped design approval is recorded in DEC-024.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/auth-impl/src/main/java/io/devflow/auth/internal/workspace/WorkspaceAuditController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/WorkspaceAuditLogPage.tsx; develop: frontend/src/pages/WorkspaceAuditLogPage.test.tsx |
| frontendDemo | UNKNOWN · UNKNOWN | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/workspace/ReviewSettings.tsx (Shared Gallery components in the Prototype shell with identity workspace state.); runtime: docs/product-registry/evidence/batch-2/prototype-approval/results.json |
| gallery | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/workspace/ReviewSettings.tsx |

**Evidence:** worktree:docs/component-gallery/audit/evidence/batch-1-5/product-matrix.json, develop:openspec/specs/workspace-settings-and-audit-log/spec.md, runtime:docs/product-registry/evidence/batch-2/results.json, runtime:docs/product-registry/evidence/batch-2/ui-polish/results.json

### SCR-WORK-006 · Repository connections

- **Module:** workspace · **Type:** page · **Parent:** —
- **Description:** Connect GitHub repositories to workspace/board, rotate webhook secret, view masked secret and CI error hints.
- **Routes:** prod: `/workspaces/:workspaceId/repositories`<br>proto: `#product/settings`<br>proto: `#product/mobile/settings`<br>proto: `#product/studio/settings`<br>gallery: `#settings`<br>gallery: `#flow/settings`
- **Sources:** `frontend/src/pages/RepositoryConnectionsPage.tsx`, `frontend/src/components/account/SettingsPage.tsx`, `docs/component-gallery/src/sections/WorkspaceSettings.tsx`
- **Components:** RepositoryConnectionsPage, SecretPanel, Repositories
- **Entry points:** Workspace shell → Repositories; Prototype Settings → Repositories
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/repositories.jpg
- **Design references:** —
- **Capabilities:** CAP-WORK-005, CAP-WORK-008, CAP-GITCI-001, CAP-GITCI-004
- **Interactions:** INT-WORK-004
- **Decisions:** DEC-011
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** EXTEND · **Confidence:** medium
- **Notes:** Production restricts list/connect to A/O; prototype Member read-only branch shown.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/gitci-impl/src/main/java/io/devflow/gitci/internal/GitHubRepositoryOnboardingController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/RepositoryConnectionsPage.tsx; develop: frontend/src/pages/RepositoryConnectionsPage.test.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop: frontend/demo/fixtures.mjs (repositories + masked webhook URL fixture) |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/repository-review/RepositoryConnectionsPanel.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, worktree:docs/component-gallery/audit/10-BATCH_1_REVIEW.md

### SCR-WORK-007 · Workspace webhook settings

- **Module:** workspace · **Type:** page · **Parent:** —
- **Description:** Slack/Discord/Teams webhook destinations, event toggles, masked URL, test delivery, retry and circuit breaker state.
- **Routes:** prod: `/workspaces/:workspaceId/webhooks`<br>proto: `#product/settings`<br>proto: `#product/mobile/settings`<br>proto: `#product/studio/settings`<br>gallery: `#settings`<br>gallery: `#flow/settings`
- **Sources:** `frontend/src/pages/WorkspaceWebhookSettingsPage.tsx`, `frontend/src/api/workspaceWebhookApi.ts`, `docs/component-gallery/src/sections/WorkspaceSettings.tsx`
- **Components:** WorkspaceWebhookSettingsPage, Channels
- **Entry points:** Workspace shell → Channels; Prototype Settings → Channels
- **Wireframes:** —
- **Design references:** —
- **Capabilities:** CAP-WORK-006, CAP-WORK-008, CAP-NOTIF-004
- **Interactions:** INT-WORK-005, INT-NOTIF-007
- **Decisions:** DEC-011
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** EXTEND · **Confidence:** medium
- **Notes:** Audit 09 corrects earlier missing claim: Settings Channels tab and production page have interactions; history is fixture.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/notification-impl/src/main/java/io/devflow/notification/internal/ChatWebhookController.java; develop: backend/notification-impl/src/main/java/io/devflow/notification/internal/ChatWebhookService.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/WorkspaceWebhookSettingsPage.tsx; develop: frontend/src/pages/WorkspaceWebhookSettingsPage.test.tsx |
| frontendDemo | UNKNOWN · UNKNOWN | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/notifications-settings/WebhookSettingsPanel.tsx; worktree: docs/component-gallery/src/sections/WorkspaceSettings.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/09-UI_INTERACTION_REAUDIT.md, worktree:docs/component-gallery/audit/11-BATCH_1_5_REVIEW.md

### SCR-BOARD-001 · Boards index / chooser

- **Module:** board · **Type:** page · **Parent:** —
- **Description:** Board selection for a workspace; production /boards uses BoardPage list mode/empty state; prototype #product/boards lists boards with create entry.
- **Routes:** prod: `/boards`<br>proto: `#product/boards`<br>proto: `#product/boards?workspace=:workspaceId`
- **Sources:** `frontend/src/pages/BoardPage.tsx`, `docs/component-gallery/src/product/onboarding/Boards.tsx`
- **Components:** BoardPage, Boards, CreateBoardModal
- **Entry points:** Workspace shell → Boards; Workspace selection → board; Sidebar scope board selector
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/workspaces.jpg
- **Design references:** —
- **Capabilities:** CAP-WORK-001, CAP-BOARD-001
- **Interactions:** —
- **Decisions:** DEC-004, DEC-007
- **Verification:** TEST_PASSED · **Design:** NEEDS_REVIEW · **Next action:** MERGE · **Confidence:** medium
- **Notes:** Different responsibilities on the same URL: prototype #product/boards = workspace board chooser; production /boards = BoardPage list/empty state. Migration should merge deliberately, not assume equivalence.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/board-impl/src/main/java/io/devflow/board/internal/BoardController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/BoardPage.tsx (initialView=list); develop: openspec/specs/board-crud-ui/spec.md |
| frontendDemo | IMPLEMENTED · FIXTURE | develop: frontend/demo/server.mjs (redirects / and /boards/b-1 to board id) |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/onboarding/Boards.tsx; worktree: docs/component-gallery/src/product/index.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### SCR-BOARD-002 · Board workspace (Kanban, List, Timeline, Calendar)

- **Module:** board · **Type:** page · **Parent:** —
- **Description:** Main board workspace with Kanban/List/Timeline/Calendar views, board controls, task detail entry, empty/first-board variants and empty sample scopes.
- **Routes:** prod: `/boards/:boardId`<br>prod: `/boards/:boardId?task=:taskRef`<br>proto: `#product/first-board`<br>proto: `#product/board`<br>proto: `#product/mobile/board`<br>proto: `#product/studio/board`<br>proto: `#product/calendar`<br>proto: `#product/mobile/calendar`<br>proto: `#product/studio/calendar`<br>proto: `#product/sprint`<br>proto: `#product/mobile/sprint`<br>proto: `#product/studio/sprint`<br>proto: `#product/:page/task/:taskId`<br>proto: `#product/timeline`<br>proto: `#product/boards/:boardId?task=:taskId&workspace=:workspaceId`<br>gallery: `#board`<br>gallery: `#calendar`<br>gallery: `#flow/board`<br>gallery: `#flow/calendar`<br>gallery: `#compare/board`<br>gallery: `#compare/calendar`<br>gallery: `#batch-3/:boardId`<br>demo: `/`<br>demo: `/boards/b-1`<br>demo: `/boards/:boardId`
- **Sources:** `frontend/src/pages/BoardPage.tsx`, `frontend/src/components/board/BoardColumnView.tsx`, `frontend/src/components/board/BoardListView.tsx`, `frontend/src/components/board/BoardTimelineView.tsx`, `frontend/src/components/board/BoardCalendarView.tsx`, `docs/component-gallery/src/Board.tsx`, `docs/component-gallery/src/product/identity/FirstBoard.tsx`
- **Components:** BoardPage, BoardViewSwitcher, BoardColumnView, BoardListView, BoardTimelineView, BoardCalendarView, TaskCard, Board, FirstBoard, BoardDemo
- **Entry points:** Board chooser; Sidebar board selector; Demo new-user first-board; Board sample → Platform/Mobile; Studio workspace → Design (empty scope)
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/board-kanban.jpg; docs/wireframes/devflow-wireframe-preview/shots-v2/board-list-view.jpg; docs/wireframes/devflow-wireframe-preview/shots-v2/board-timeline.jpg; docs/wireframes/devflow-wireframe-preview/shots-v2/board-calendar.jpg; docs/wireframes/devflow-wireframe-preview/shots-v2/mobile-board.jpg; docs/wireframes/devflow-wireframe-preview/shots/board-empty-ws.png; docs/wireframes/devflow-wireframe-preview/shots/board-empty-cols.png
- **Design references:** —
- **Capabilities:** CAP-WORK-008, CAP-DASH-003, CAP-DASH-004, CAP-BOARD-001, CAP-BOARD-002, CAP-BOARD-003, CAP-BOARD-004, CAP-BOARD-005, CAP-BOARD-007, CAP-BOARD-010, CAP-BOARD-011, CAP-BOARD-012, CAP-TASK-001, CAP-TASK-002, CAP-RT-001, CAP-RT-002
- **Interactions:** INT-BOARD-004, INT-BOARD-006, INT-BOARD-007, INT-BOARD-008, INT-BOARD-012, INT-BOARD-014
- **Decisions:** DEC-003, DEC-005, DEC-007, DEC-008, DEC-012, DEC-013, DEC-018, DEC-022, DEC-025
- **Verification:** TEST_PASSED · **Design:** NEEDS_REVIEW · **Next action:** MERGE · **Confidence:** medium
- **Notes:** Variant matrix: sample board vs new board differ substantially in available interactions; empty mobile/studio scopes show navigation-only empty panel. Production /boards and /boards/:boardId both use BoardPage with List initial view.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/board-impl/src/main/java/io/devflow/board/internal/BoardController.java; develop: backend/board-impl/src/main/java/io/devflow/board/internal/ColumnController.java; develop: backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java; develop: backend/board-impl/src/main/java/io/devflow/board/internal/BoardScheduleController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/BoardPage.tsx; develop: frontend/src/hooks/useBoardSync.ts |
| frontendDemo | PARTIAL · FIXTURE | develop: frontend/demo/fixtures.mjs; develop: frontend/demo/server.mjs |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/Board.tsx; worktree: docs/component-gallery/src/product/index.tsx |
| gallery | VISUAL_ONLY · FIXTURE | worktree: docs/component-gallery/src/Board.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/board.jsonl, runtime:docs/component-gallery/audit/evidence/batch-1-5/product-matrix.json, worktree:docs/component-gallery/audit/11-BATCH_1_5_REVIEW.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### SCR-BOARD-003 · Backlog and Sprint

- **Module:** board · **Type:** page · **Parent:** —
- **Description:** Backlog ranking, sprint assignment, sprint start/complete and sprint progress timeline; prototype splits list (#product/backlog via TableSection) and sprint (#product/sprint via SprintReview B).
- **Routes:** prod: `/boards/:boardId/backlog`<br>proto: `#product/backlog`<br>proto: `#product/mobile/backlog`<br>proto: `#product/studio/backlog`<br>proto: `#product/sprint`<br>proto: `#product/mobile/sprint`<br>proto: `#product/studio/sprint`<br>proto: `#product/sprints`<br>proto: `#product/mobile/sprints`<br>proto: `#product/studio/sprints`<br>gallery: `#backlog`<br>gallery: `#calendar`<br>gallery: `#flow/backlog`<br>gallery: `#flow/calendar`<br>gallery: `#compare/table`<br>gallery: `#sprint`
- **Sources:** `frontend/src/pages/BacklogSprintPage.tsx`, `docs/component-gallery/src/sections/TableSection.tsx`, `docs/component-gallery/src/sections/SprintReview.tsx`
- **Components:** BacklogSprintPage, TableDemo, SprintReview
- **Entry points:** Board sub navigation → Backlog; Board view switcher List/Timeline; Prototype Board view switcher → Danh sách/Tiến độ
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/backlog.jpg
- **Design references:** —
- **Capabilities:** CAP-BOARD-003, CAP-BOARD-005, CAP-BOARD-006, CAP-BOARD-007
- **Interactions:** INT-BOARD-013, INT-BOARD-015
- **Decisions:** DEC-007, DEC-008
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** EXTEND · **Confidence:** medium
- **Notes:** Prototype TableSection and SprintReview are separate design surfaces; production BacklogSprintPage has sprint lifecycle. Not the same implementation.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/board-impl/src/main/java/io/devflow/board/internal/BacklogController.java; develop: backend/board-impl/src/main/java/io/devflow/board/internal/SprintController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/BacklogSprintPage.tsx; develop: frontend/src/pages/BacklogSprintPage.test.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop: frontend/demo/fixtures.mjs (planning fixture) |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/board-review/SprintsPage.tsx |
| gallery | VISUAL_ONLY · FIXTURE | worktree: docs/component-gallery/src/sections/TableSection.tsx |

**Evidence:** worktree:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### SCR-BOARD-004 · Board reports

- **Module:** board · **Type:** page · **Parent:** —
- **Description:** Board analytics: cycle time, lead time, cumulative flow diagram, burndown and workload thresholds.
- **Routes:** prod: `/boards/:boardId/reports`<br>proto: `#product/reports`<br>proto: `#product/mobile/reports`<br>proto: `#product/studio/reports`
- **Sources:** `frontend/src/pages/BoardReportsPage.tsx`, `frontend/src/components/board/ReportCharts.tsx`
- **Components:** BoardReportsPage, ReportCharts
- **Entry points:** Board sub navigation → Reports; No prototype equivalent; dashboard sample is not a replacement
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/reports.jpg
- **Design references:** —
- **Capabilities:** CAP-BOARD-008
- **Interactions:** INT-BOARD-016
- **Decisions:** DEC-004
- **Verification:** SOURCE_VERIFIED · **Design:** PROPOSED · **Next action:** REUSE · **Confidence:** medium
- **Notes:** Production implementation exists and is tested; prototype has no visual design for reports yet.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/board-impl/src/main/java/io/devflow/board/internal/BoardReportsController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/BoardReportsPage.tsx; develop: frontend/src/pages/BoardReportsPage.test.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop: frontend/demo/fixtures.mjs (report aggregation helpers) |
| gallery | PARTIAL · LOCAL_STATE | worktree: docs/component-gallery/src/sections/DashboardChart.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/board-review/ReportsPage.tsx |

**Evidence:** worktree:docs/component-gallery/audit/evidence/batch-1-5/baseline.json, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### SCR-BOARD-005 · Board automation

- **Module:** board · **Type:** page · **Parent:** —
- **Description:** Automation rules CRUD/toggle, execution history, task templates and recurring tasks.
- **Routes:** prod: `/boards/:boardId/automation`<br>proto: `#product/automation`<br>proto: `#product/mobile/automation`<br>proto: `#product/studio/automation`
- **Sources:** `frontend/src/pages/BoardAutomationPage.tsx`
- **Components:** BoardAutomationPage
- **Entry points:** Board sub navigation → Automation; No prototype representation
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/automation.jpg
- **Design references:** —
- **Capabilities:** CAP-BOARD-009
- **Interactions:** INT-BOARD-017
- **Decisions:** DEC-001
- **Verification:** SOURCE_VERIFIED · **Design:** PROPOSED · **Next action:** REUSE · **Confidence:** medium
- **Notes:** Earlier PROTOTYPE_REGISTRY mentions Board.tsx automation, but current source has no automation screen in #product; production BoardAutomationPage is the existing implementation.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/board-impl/src/main/java/io/devflow/board/internal/BoardAutomationController.java; develop: backend/board-impl/src/main/java/io/devflow/board/internal/BoardTaskTemplateController.java; develop: backend/board-impl/src/main/java/io/devflow/board/internal/BoardRecurringTaskController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/BoardAutomationPage.tsx; develop: frontend/src/pages/BoardAutomationPage.test.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop: frontend/demo/fixtures.mjs (automation rules/templates/recurring fixtures) |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/board-review/AutomationPage.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### SCR-BOARD-006 · My tasks

- **Module:** dashboard · **Type:** page · **Parent:** —
- **Description:** Cross-board personal task list with filters, sorting and pagination.
- **Routes:** prod: `/my-tasks`<br>proto: `#product/my-tasks`<br>proto: `#product/mobile/my-tasks`<br>proto: `#product/studio/my-tasks`<br>gallery: `#batch-3`
- **Sources:** `frontend/src/pages/MyTasksPage.tsx`, `docs/component-gallery/src/sections/DashboardViews.tsx`
- **Components:** MyTasksPage, WorkList, WorkRow
- **Entry points:** Workspace shell → My tasks; Prototype Dashboard → My work widget
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/my-tasks.jpg
- **Design references:** —
- **Capabilities:** CAP-DASH-002, CAP-SEARCH-001
- **Interactions:** INT-DASH-004
- **Decisions:** DEC-004, DEC-025
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** EXTEND · **Confidence:** medium
- **Notes:** Prototype widget is not a replacement for MyTasksPage.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/board-impl/src/main/java/io/devflow/board/internal/TaskDiscoveryController.java (GET /tasks/me) |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/pages/MyTasksPage.tsx; develop: frontend/src/pages/MyTasksPage.test.tsx |
| frontendDemo | IMPLEMENTED · FIXTURE | develop: frontend/demo/fixtures.mjs (tasks/me filter) |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/board-review/ProductControls.tsx; worktree: docs/component-gallery/src/product/board-review/session.ts |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md, worktree:docs/product-registry/evidence/batch-3/PROTOTYPE.md

### SCR-BOARD-007 · Task detail dialog

- **Module:** task · **Type:** dialog · **Parent:** —
- **Description:** Task detail overlay: title, deadline, comments/reactions, checklist, Git/PR/CI context, AI fix/checklist, summary and discussion; production adds full editable sections.
- **Routes:** prod: `/boards/:boardId?task=:taskRef`<br>proto: `#product/:page/task/:taskId`<br>proto: `#product/triage/:prId/task/:taskId`<br>proto: `#product/boards/:boardId?task=:taskId&workspace=:workspaceId`<br>proto: `#product/my-tasks`<br>proto: `#product/mobile/my-tasks`<br>proto: `#product/studio/my-tasks`<br>gallery: `#detail`<br>gallery: `#flow/detail`<br>gallery: `#batch-3/:boardId/:taskId`
- **Sources:** `frontend/src/components/board/TaskDetailModal.tsx`, `docs/component-gallery/src/sections/TaskDetail.tsx`, `docs/component-gallery/src/product/workflows/index.tsx`
- **Components:** TaskDetailModal, TaskDetail, Detail, Deadline, Comment, TaskDraftEditor
- **Entry points:** Click card body / list title / dashboard task / search / notification / deep link ?task= or #product/<page>/task/<id>
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/task-detail.jpg; docs/wireframes/devflow-wireframe-preview/shots-v2/task-detail-pull-request.jpg
- **Design references:** —
- **Capabilities:** CAP-DASH-004, CAP-TASK-001, CAP-TASK-002, CAP-TASK-003, CAP-TASK-004, CAP-TASK-005, CAP-TASK-006, CAP-TASK-007, CAP-TASK-008, CAP-GITCI-001, CAP-GITCI-002, CAP-GITCI-005, CAP-AI-003, CAP-AI-005, CAP-A11Y-001
- **Interactions:** INT-TASK-001, INT-TASK-002, INT-TASK-004, INT-TASK-005, INT-TASK-006, INT-TASK-007, INT-TASK-008, INT-TASK-009, INT-GITCI-001, INT-AI-003
- **Decisions:** DEC-006, DEC-009, DEC-020, DEC-023, DEC-025, DEC-027
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** EXTEND · **Confidence:** medium
- **Notes:** Prototype title input maxLength=160 and comment maxLength=1500 vs production TASK_TITLE_MAX_LENGTH=255 and comment maxLength=5000 (drift GAP-060). Production modal sections are far richer than prototype task detail. DEC-027 replaces the one-column layout with tabs in production; the prototype keeps the old one.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java; develop: backend/board-impl/src/main/java/io/devflow/board/internal/TaskLinkController.java; develop: backend/board-impl/src/main/java/io/devflow/board/internal/TaskChecklistController.java; develop: backend/board-impl/src/main/java/io/devflow/board/internal/TaskCommentReactionController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/components/board/TaskDetailModal.tsx; develop: frontend/src/components/board/TaskDetailModal.test.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop: frontend/demo/fixtures.mjs (task detail/comments/checklist fixture) |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/sections/TaskDetail.tsx; worktree: docs/component-gallery/src/product/board-review/TaskOpsUi.tsx; worktree: docs/component-gallery/src/product/task-collaboration/TaskCollaborationPanel.tsx |
| gallery | VISUAL_ONLY · FIXTURE | worktree: docs/component-gallery/src/sections/TaskDetail.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, runtime:docs/component-gallery/audit/evidence/batch-1-5/board.jsonl, worktree:docs/component-gallery/audit/09-UI_INTERACTION_REAUDIT.md

### SCR-BOARD-008 · Create task dialog

- **Module:** task · **Type:** dialog · **Parent:** —
- **Description:** Create a task in a column with title and optional fields (description, assignee, priority, dates, labels, etc.).
- **Routes:** —
- **Sources:** `frontend/src/components/board/CreateTaskModal.tsx`, `docs/component-gallery/src/Board.tsx`
- **Components:** CreateTaskModal, Board create task dialog, FirstBoard add task dialog
- **Entry points:** Board toolbar → New task / N shortcut; Column add task; First board column add task
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/create-task-modal.jpg; docs/wireframes/devflow-wireframe-preview/shots-v2/create-board-modal.jpg
- **Design references:** —
- **Capabilities:** CAP-TASK-001
- **Interactions:** INT-BOARD-005, INT-TASK-003
- **Decisions:** DEC-006, DEC-027
- **Verification:** TEST_PASSED · **Design:** NEEDS_REVIEW · **Next action:** EXTEND · **Confidence:** medium
- **Notes:** Production modal has full field set; prototype quick-create is intentionally narrow and fails GAP-029.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java (POST /columns/{columnId}/tasks) |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/components/board/CreateTaskModal.tsx; develop: frontend/src/components/board/CreateTaskModal.test.tsx |
| frontendDemo | IMPLEMENTED · FIXTURE | develop: frontend/demo/fixtures.mjs (column task create) |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/board-review/TaskOpsUi.tsx; worktree: docs/component-gallery/src/product/board-review/TaskOpsUi.tsx; worktree: docs/component-gallery/src/sections/TaskDetail.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/11-BATCH_1_5_REVIEW.md

### SCR-BOARD-009 · Create board dialog

- **Module:** board · **Type:** dialog · **Parent:** —
- **Description:** Create a board in a workspace with name, optional description and default columns.
- **Routes:** —
- **Sources:** `frontend/src/components/board/CreateBoardModal.tsx`, `docs/component-gallery/src/product/onboarding/Boards.tsx`
- **Components:** CreateBoardModal, CreateBoard
- **Entry points:** Boards index → Create board; Prototype board list → Create board
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/create-board-modal.jpg
- **Design references:** —
- **Capabilities:** CAP-BOARD-001
- **Interactions:** INT-BOARD-001
- **Decisions:** DEC-001
- **Verification:** TEST_PASSED · **Design:** NEEDS_REVIEW · **Next action:** PRESERVE · **Confidence:** medium
- **Notes:** —

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/board-impl/src/main/java/io/devflow/board/internal/BoardController.java (POST /boards) |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/components/board/CreateBoardModal.tsx; develop: frontend/src/components/board/CreateBoardModal.test.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop: frontend/demo/server.mjs (boards fixture) |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/onboarding/Boards.tsx (CreateBoard); worktree: docs/component-gallery/src/product/identity/FirstBoard.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/audit/11-BATCH_1_5_REVIEW.md

### SCR-BOARD-010 · AI board draft dialog

- **Module:** ai · **Type:** dialog · **Parent:** —
- **Description:** Generate a board draft from AI and confirm creating board/columns/tasks.
- **Routes:** —
- **Sources:** `frontend/src/components/board/AiBoardDraftModal.tsx`, `backend/ai-impl/src/main/java/io/devflow/ai/internal/draft/BoardDraftService.java`, `backend/board-impl/src/main/java/io/devflow/board/internal/BoardController.java`, `backend/board-impl/src/main/java/io/devflow/board/internal/BoardDraftSaveService.java`
- **Components:** AiBoardDraftModal
- **Entry points:** Board toolbar → Create board with AI
- **Wireframes:** —
- **Design references:** —
- **Capabilities:** CAP-AI-004
- **Interactions:** INT-AI-004
- **Decisions:** DEC-013
- **Verification:** SOURCE_VERIFIED · **Design:** PROPOSED · **Next action:** REUSE · **Confidence:** medium
- **Notes:** Production implemented; prototype has no equivalent. Don’t create a second wizard when integrating. Review edits an optional priority and up to five checklist items; waiting shows elapsed seconds, what the member will get and a cancel button.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/ai-impl/src/main/java/io/devflow/ai/internal/draft/BoardDraftController.java; worktree: backend/ai-impl/src/main/java/io/devflow/ai/internal/draft/BoardDraftValidator.java; develop: openspec/specs/ai-task-summary-and-board-generation/spec.md |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/components/board/AiBoardDraftModal.tsx; develop: frontend/src/components/board/AiBoardDraftModal.test.tsx |
| frontendDemo | UNKNOWN · UNKNOWN | — |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/ai-review/AiBoardDraftDialog.tsx; worktree: docs/component-gallery/src/product/index.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### SCR-BOARD-011 · Board settings dialog

- **Module:** board · **Type:** dialog · **Parent:** —
- **Description:** Board name/description edit, archive/delete lifecycle and settings.
- **Routes:** —
- **Sources:** `frontend/src/components/board/BoardSettingsModal.tsx`
- **Components:** BoardSettingsModal
- **Entry points:** Board toolbar → Board settings
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/board-settings-modal.jpg
- **Design references:** —
- **Capabilities:** CAP-BOARD-001
- **Interactions:** INT-BOARD-002
- **Decisions:** DEC-005, DEC-025
- **Verification:** SOURCE_VERIFIED · **Design:** PROPOSED · **Next action:** REUSE · **Confidence:** medium
- **Notes:** Production modal exists; prototype design lacks board lifecycle/settings.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/board-impl/src/main/java/io/devflow/board/internal/BoardController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/components/board/BoardSettingsModal.tsx; develop: frontend/src/components/board/BoardSettingsModal.test.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/board-review/ProductControls.tsx; worktree: docs/component-gallery/src/product/board-review/session.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/evidence/batch-1-5/baseline.json, worktree:docs/product-registry/evidence/batch-3/PROTOTYPE.md

### SCR-BOARD-012 · Column settings dialog

- **Module:** board · **Type:** dialog · **Parent:** —
- **Description:** Create/edit/reorder/delete status column with status category and soft WIP limit.
- **Routes:** —
- **Sources:** `frontend/src/components/board/ColumnModal.tsx`
- **Components:** ColumnModal
- **Entry points:** Board column controls → Add/Edit column
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/column-modal.jpg
- **Design references:** —
- **Capabilities:** CAP-BOARD-001
- **Interactions:** INT-BOARD-003
- **Decisions:** DEC-005, DEC-025
- **Verification:** SOURCE_VERIFIED · **Design:** PROPOSED · **Next action:** REUSE · **Confidence:** medium
- **Notes:** Production ColumnModal has full CRUD; prototype partial.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/board-impl/src/main/java/io/devflow/board/internal/ColumnController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/components/board/ColumnModal.tsx; develop: frontend/src/components/board/ColumnModal.test.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/board-review/ProductControls.tsx; worktree: docs/component-gallery/src/product/board-review/session.ts |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/04-GAP_REGISTER.md#gap-019, worktree:docs/product-registry/evidence/batch-3/PROTOTYPE.md

### SCR-BOARD-013 · Archived cards drawer

- **Module:** task · **Type:** drawer · **Parent:** —
- **Description:** Browse archived cards for a board, restore or permanently delete.
- **Routes:** —
- **Sources:** `frontend/src/components/board/ArchivedCardsDrawer.tsx`
- **Components:** ArchivedCardsDrawer
- **Entry points:** Board toolbar → Archive
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/archived-drawer.jpg
- **Design references:** —
- **Capabilities:** CAP-TASK-007
- **Interactions:** INT-BOARD-009
- **Decisions:** DEC-001
- **Verification:** SOURCE_VERIFIED · **Design:** PROPOSED · **Next action:** REUSE · **Confidence:** medium
- **Notes:** Reusable production implementation; prototype mock retained for review but does not provide restore/delete.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/board-impl/src/main/java/io/devflow/board/internal/TaskController.java (archived/archive restore/delete) |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/components/board/ArchivedCardsDrawer.tsx; develop: frontend/src/components/board/ArchivedCardsDrawer.test.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/board-review/TaskOpsUi.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### SCR-BOARD-014 · Board labels dialog

- **Module:** board · **Type:** dialog · **Parent:** —
- **Description:** Manage label catalog and assign/unassign labels to tasks.
- **Routes:** —
- **Sources:** `frontend/src/components/board/BoardLabelsModal.tsx`, `frontend/src/components/board/TaskLabelPicker.tsx`
- **Components:** BoardLabelsModal, TaskLabelPicker
- **Entry points:** Board toolbar / task detail label picker
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/labels-modal.jpg
- **Design references:** —
- **Capabilities:** CAP-BOARD-010
- **Interactions:** INT-BOARD-010
- **Decisions:** DEC-001
- **Verification:** SOURCE_VERIFIED · **Design:** PROPOSED · **Next action:** EXTEND · **Confidence:** medium
- **Notes:** —

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/board-impl/src/main/java/io/devflow/board/internal/BoardLabelController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/components/board/BoardLabelsModal.tsx; develop: frontend/src/components/board/BoardLabelsModal.test.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop: frontend/demo/fixtures.mjs (single label fixture + task assign/unassign) |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/board-review/TaskOpsUi.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### SCR-BOARD-015 · Board custom fields dialog

- **Module:** board · **Type:** dialog · **Parent:** —
- **Description:** Define custom fields per board and edit task custom field values with typed inputs.
- **Routes:** —
- **Sources:** `frontend/src/components/board/BoardCustomFieldsModal.tsx`, `frontend/src/components/board/TaskCustomFieldsSection.tsx`
- **Components:** BoardCustomFieldsModal, TaskCustomFieldsSection
- **Entry points:** Board toolbar / task detail custom fields section
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/custom-fields-modal.jpg
- **Design references:** —
- **Capabilities:** CAP-BOARD-011
- **Interactions:** INT-BOARD-011
- **Decisions:** DEC-001
- **Verification:** SOURCE_VERIFIED · **Design:** PROPOSED · **Next action:** REUSE · **Confidence:** medium
- **Notes:** —

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/board-impl/src/main/java/io/devflow/board/internal/BoardCustomFieldController.java |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/components/board/BoardCustomFieldsModal.tsx; develop: frontend/src/components/board/TaskCustomFieldsSection.test.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/board-review/CustomFieldsUi.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### SCR-BOARD-016 · Keyboard shortcuts help dialog

- **Module:** shell · **Type:** dialog · **Parent:** —
- **Description:** Keyboard shortcut reference for board (N, /, 1-4, ?, Ctrl/Cmd K, Esc).
- **Routes:** —
- **Sources:** `frontend/src/components/board/KeyboardShortcutsHelpModal.tsx`, `docs/component-gallery/src/Board.tsx`
- **Components:** KeyboardShortcutsHelpModal, Board help dialog
- **Entry points:** Board → ? key or Shortcuts button
- **Wireframes:** —
- **Design references:** —
- **Capabilities:** CAP-SHELL-004, CAP-A11Y-001
- **Interactions:** INT-SHELL-005
- **Decisions:** DEC-001
- **Verification:** STALE_EVIDENCE · **Design:** NEEDS_REVIEW · **Next action:** PRESERVE · **Confidence:** medium
- **Notes:** —

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | NOT_APPLICABLE · NOT_APPLICABLE | — |
| productionFrontend | IMPLEMENTED · LOCAL_STATE | develop: frontend/src/components/board/KeyboardShortcutsHelpModal.tsx; develop: frontend/src/hooks/useBoardShortcuts.ts |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/Board.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1/checks.json, worktree:docs/component-gallery/SCENARIOS.md, runtime:docs/product-registry/evidence/batch-2/results.json

### SCR-DASH-001 · Workspace dashboard overview

- **Module:** dashboard · **Type:** page · **Parent:** —
- **Description:** Direction C hybrid dashboard: persona (developer/lead), work queue, due today, sprint/person breakdown, CI incident card, review queue, activity, pins and widget visibility.
- **Routes:** proto: `/ (URL root, empty hash)`<br>proto: `#product`<br>proto: `#product/dashboard`<br>proto: `#product/mobile/dashboard`<br>proto: `#product/studio/dashboard`<br>gallery: `#dashboard`<br>gallery: `#dashboard/a`<br>gallery: `#dashboard/b`<br>gallery: `#dashboard/c`<br>gallery: `#dashboard/original`
- **Sources:** `docs/component-gallery/src/sections/DashboardViews.tsx`, `docs/component-gallery/src/sections/Dashboard.tsx`, `docs/component-gallery/src/sections/DashboardChart.tsx`
- **Components:** DashboardViews, Dashboard, WorkList, WorkRow, Incident, DashboardChart, TaskPanel, TeamReview
- **Entry points:** Prototype default #product/dashboard; Gallery #dashboard; No production route; production separates /workspaces, /my-tasks, /boards/:boardId/reports
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/board-kanban-full.jpg
- **Design references:** —
- **Capabilities:** CAP-DASH-001, CAP-DASH-002, CAP-DASH-003, CAP-DASH-004, CAP-BOARD-008
- **Interactions:** INT-DASH-001, INT-DASH-002, INT-DASH-003, INT-DASH-005
- **Decisions:** DEC-004, DEC-014
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** CONNECT · **Confidence:** medium
- **Notes:** Approved layout C exists only as gallery/prototype; production needs owner decision on scope/freshness/review queue first (GAP-051, GAP-052).

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | PARTIAL · SERVER_MANAGED | develop: backend/board-impl/src/main/java/io/devflow/board/internal/BoardAnalyticsController.java; develop: backend/board-impl/src/main/java/io/devflow/board/internal/TaskDiscoveryController.java |
| productionFrontend | NOT_IMPLEMENTED · NOT_APPLICABLE | develop: frontend/src/App.tsx (no dashboard route) |
| frontendDemo | UNKNOWN · UNKNOWN | — |
| gallery | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/sections/Dashboard.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/sections/DashboardViews.tsx; runtime: docs/component-gallery/audit/evidence/batch-1-5/product-matrix.json |

**Evidence:** worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md, worktree:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json

### SCR-GITCI-001 · AI triage / PR & CI runs list

- **Module:** gitci · **Type:** page · **Parent:** —
- **Description:** PR and CI run list with failed/passed/all filter; default failed PR #142, passed PR #138/#139, opens PR/pipeline detail.
- **Routes:** proto: `#product/triage`<br>proto: `#product/mobile/triage`<br>proto: `#product/studio/triage`<br>proto: `#product/triage/:prId/task/:taskId`<br>gallery: `#triage`<br>gallery: `#flow/triage`
- **Sources:** `docs/component-gallery/src/product/workflows/Runs.tsx`, `docs/component-gallery/src/sections/PipelineEvidence.tsx`, `docs/component-gallery/src/sections/dashboardReviews.ts`
- **Components:** Runs, Triage, PipelineEvidence, FailureOwner
- **Entry points:** Sidebar Operations → AI triage; Dashboard incident Analyze with AI; Notification CI link
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/insights-panel.jpg
- **Design references:** —
- **Capabilities:** CAP-GITCI-001, CAP-GITCI-002, CAP-GITCI-003, CAP-GITCI-005, CAP-FAIL-001, CAP-AI-005
- **Interactions:** INT-GITCI-003
- **Decisions:** DEC-009, DEC-015, DEC-016, DEC-027
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** DEFER · **Confidence:** medium
- **Notes:** Prototype triage has two distinct parts: existing provider read/evidence (production APIs exist) and failure ownership/handoff simulation (no spec/API, owner decision needed). Production shows failure groups on the CI failures page (DEC-027).

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | PARTIAL · SERVER_MANAGED | develop: backend/gitci-impl/src/main/java/io/devflow/gitci/internal/GitCiReadController.java; develop: backend/gitci-impl/src/main/java/io/devflow/gitci/internal/TaskPullRequestController.java; develop: backend/gitci-impl/src/main/java/io/devflow/gitci/internal/CiFailureClusterController.java |
| productionFrontend | PARTIAL · API_CONNECTED | develop: frontend/src/pages/BoardPage.tsx (insights/Git summaries); develop: frontend/src/components/board/TaskPullRequestPanel.tsx; develop: frontend/src/components/board/TaskAiFixSection.tsx; develop: frontend/src/components/board/CiFailureClustersPanel.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop: frontend/demo/fixtures.mjs (git summaries + task PR) |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/workflows/Runs.tsx; worktree: docs/component-gallery/src/sections/Triage.tsx |
| gallery | VISUAL_ONLY · FIXTURE | worktree: docs/component-gallery/src/sections/Triage.tsx |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md

### SCR-GITCI-002 · Pull request pipeline detail

- **Module:** gitci · **Type:** page · **Parent:** —
- **Description:** PR #142 detail with pipeline steps, STOMP timing evidence, diagnosis/diff, checklist selection, claim/handoff, CI retry history and MCP/Markdown copy.
- **Routes:** proto: `#product/triage`<br>proto: `#product/mobile/triage`<br>proto: `#product/studio/triage`<br>proto: `#product/triage/:prId`<br>proto: `#product/triage/:prId/task/:taskId`<br>gallery: `#triage`<br>gallery: `#flow/triage`
- **Sources:** `docs/component-gallery/src/product/workflows/Runs.tsx`, `docs/component-gallery/src/sections/Triage.tsx`, `docs/component-gallery/src/sections/FailureOwner.tsx`, `docs/component-gallery/src/sections/PipelineEvidence.tsx`, `docs/component-gallery/src/sections/AiSection.tsx`
- **Components:** Runs, Triage, FailureOwner, PipelineEvidence, AiSection, Failure
- **Entry points:** AI triage list → PR row; Dashboard incident → Analyze with AI; Task detail PR/CI link
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/task-detail-pull-request.jpg
- **Design references:** —
- **Capabilities:** CAP-GITCI-002, CAP-GITCI-003, CAP-FAIL-001, CAP-AI-005, CAP-MCP-001
- **Interactions:** INT-GITCI-002, INT-GITCI-004, INT-GITCI-005
- **Decisions:** DEC-009, DEC-015
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** ALIGN · **Confidence:** medium
- **Notes:** Failure ownership claim/help/transfer/handoff and CI pass/fail simulation are PROTOTYPE_ONLY pending owner decision/spec (GAP-041/042). Do not map to task assignee.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | PARTIAL · SERVER_MANAGED | develop: backend/gitci-impl/src/main/java/io/devflow/gitci/internal/TaskPullRequestController.java; develop: backend/ai-impl/src/main/java/io/devflow/ai/internal/fix/SuggestedFixController.java; develop: backend/ai-impl/src/main/java/io/devflow/ai/internal/fix/AiChecklistController.java |
| productionFrontend | PARTIAL · API_CONNECTED | develop: frontend/src/components/board/TaskAiFixSection.tsx; develop: frontend/src/components/board/TaskPullRequestPanel.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/sections/Triage.tsx; worktree: docs/component-gallery/src/sections/FailureOwner.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md, worktree:docs/component-gallery/FAILURE_OWNERSHIP.md, runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json

### SCR-GITCI-003 · CI failure clusters panel

- **Module:** gitci · **Type:** panel · **Parent:** —
- **Description:** View and request grouping of repeated CI failures per repository.
- **Routes:** —
- **Sources:** `frontend/src/components/board/CiFailureClustersPanel.tsx`, `backend/gitci-impl/src/main/java/io/devflow/gitci/internal/CiFailureClusterController.java`
- **Components:** CiFailureClustersPanel
- **Entry points:** Task/board Git CI area (production); no prototype control
- **Wireframes:** —
- **Design references:** —
- **Capabilities:** CAP-GITCI-003
- **Interactions:** INT-GITCI-006
- **Decisions:** DEC-009
- **Verification:** SOURCE_VERIFIED · **Design:** PROPOSED · **Next action:** REUSE · **Confidence:** medium
- **Notes:** —

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/gitci-impl/src/main/java/io/devflow/gitci/internal/CiFailureClusterController.java; develop: openspec/specs/ci-failure-clustering/spec.md |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/components/board/CiFailureClustersPanel.tsx |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/repository-review/CiFailureClustersSection.tsx; worktree: docs/component-gallery/src/product/workflows/Runs.tsx |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### SCR-AI-001 · Project chat assistant panel

- **Module:** ai · **Type:** overlay · **Parent:** —
- **Description:** Global/lazy chat panel opened from app shell: streaming Q&A, task breakdown proposals and confirmation to create tasks, cancel stream.
- **Routes:** —
- **Sources:** `frontend/src/components/ChatPanel.tsx`, `frontend/src/components/chat/TaskProposalCard.tsx`, `frontend/src/hooks/useChatWebSocket.ts`, `frontend/src/components/ask/AskPanelBody.tsx`
- **Components:** ChatPanel, ChatInput, MessageList, MarkdownRenderer, TaskProposalCard, AskPanelBody
- **Entry points:** Authenticated App mounts the floating ChatPanel keyed by user and scope.; Sending requires a resolved workspace and connected socket. Prototype triage is a distinct flow.
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/chat-panel.jpg; docs/wireframes/devflow-wireframe-preview/shots-v2/chat-response.jpg; docs/wireframes/ai-qa-redesign/index.html
- **Design references:** —
- **Capabilities:** CAP-AI-001, CAP-AI-002, CAP-RT-004
- **Interactions:** INT-AI-001, INT-AI-002, INT-AI-005
- **Decisions:** DEC-016, DEC-028, DEC-029, DEC-030
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** REUSE · **Confidence:** medium
- **Notes:** Previously assessed as missing because only Triage had an AI button; production ChatPanel exists and prototype lacks integration. Not a new screen to build from scratch. Production opens the panel from the AI tab with the task as context. With devflow.ai.project-ask.enabled the panel is called Ask the project and shows lists of tasks (DEC-028).

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · REALTIME_CONNECTED | develop: backend/ai-impl/src/main/java/io/devflow/ai/internal/qa/ProjectQueryController.java; develop: backend/ai-impl/src/main/java/io/devflow/ai/internal/breakdown/TaskBreakdownController.java; develop: backend/ai-impl/src/main/java/io/devflow/ai/internal/ChatGatewayController.java; develop: openspec/specs/ai-task-summary-and-board-generation/spec.md |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop: frontend/src/components/ChatPanel.tsx; develop: frontend/src/components/chat/TaskProposalCard.tsx; develop: frontend/src/hooks/useChatWebSocket.ts; worktree: frontend/src/components/ask/AskPanelBody.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop: frontend/demo/server.mjs (local STOMP fixture streams sample progress reply + task proposal) |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | Gallery #ai showcases AI Elements. It does not mount the project chat panel. |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/ai-review/AiChatPanel.tsx; worktree: docs/component-gallery/src/product/index.tsx |

**Evidence:** worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, develop:frontend/src/App.tsx, develop:frontend/src/components/ChatPanel.tsx

### SCR-AI-002 · Command / global search palette

- **Module:** search · **Type:** overlay · **Parent:** —
- **Description:** Ctrl/Cmd K palette to search tasks and pages and jump/navigate; production GlobalSearch floating when outside workspace; prototype CommandSearch in shell.
- **Routes:** —
- **Sources:** `frontend/src/components/search/GlobalSearch.tsx`, `docs/component-gallery/src/product/shell/quick-actions.tsx`
- **Components:** GlobalSearch, CommandSearch
- **Entry points:** Ctrl/Cmd K; Header search trigger
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/global-search.jpg; docs/wireframes/devflow-wireframe-preview/shots-v2/global-search-results.jpg
- **Design references:** —
- **Capabilities:** CAP-SHELL-002, CAP-SEARCH-001
- **Interactions:** INT-SHELL-001, INT-SEARCH-001
- **Decisions:** DEC-003
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** CONNECT · **Confidence:** medium
- **Notes:** Prototype CommandSearch has single owner Ctrl/Cmd K; production GlobalSearch only floats outside workspace shell paths (App.tsx inWorkspace check).

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/board-impl/src/main/java/io/devflow/board/internal/TaskDiscoveryController.java (GET /workspaces/{id}/tasks/search) |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/components/search/GlobalSearch.tsx; develop: frontend/src/components/search/GlobalSearch.test.tsx |
| frontendDemo | IMPLEMENTED · FIXTURE | develop: frontend/demo/fixtures.mjs (tasks/search fixture) |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/shell/quick-actions.tsx (CommandSearch); runtime: docs/component-gallery/audit/evidence/batch-1/checks.json (keyboard-search-settings journey) |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/evidence/runtime.md, runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json

### SCR-NOTIF-001 · Notification bell dropdown

- **Module:** notification · **Type:** overlay · **Parent:** —
- **Description:** Bell with unread badge, recent notifications popover, open item navigation, open inbox link.
- **Routes:** —
- **Sources:** `frontend/src/components/notification/NotificationBell.tsx`, `frontend/src/components/notification/NotificationDropdown.tsx`, `frontend/src/components/notification/NotificationItem.tsx`, `docs/component-gallery/src/product/shell/quick-actions.tsx`
- **Components:** NotificationBell, NotificationDropdown, NotificationItem, NotificationBell prototype
- **Entry points:** App header bell
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/notifications-dropdown.jpg
- **Design references:** —
- **Capabilities:** CAP-NOTIF-001, CAP-RT-003
- **Interactions:** INT-SHELL-002, INT-NOTIF-001
- **Decisions:** DEC-010
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** PRESERVE · **Confidence:** medium
- **Notes:** —

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationController.java; develop: backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationSettingsController.java |
| productionFrontend | IMPLEMENTED · REALTIME_CONNECTED | develop: frontend/src/components/notification/NotificationBell.tsx; develop: frontend/src/hooks/useNotificationSync.ts; develop: frontend/src/components/notification/NotificationBell.test.tsx |
| frontendDemo | IMPLEMENTED · FIXTURE | develop: frontend/demo/fixtures.mjs (notices + unread-count/mute) |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/shell/quick-actions.tsx (NotificationBell); worktree: docs/component-gallery/src/sections/Inbox.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json, worktree:docs/component-gallery/audit/09-UI_INTERACTION_REAUDIT.md

### SCR-NOTIF-002 · Notifications inbox

- **Module:** notification · **Type:** page · **Parent:** —
- **Description:** Full inbox with filters (all/unread/mentions/CI-PR), search, split preview, mark read/unread, read all, mute task, archived link handling, reconnect/retry.
- **Routes:** proto: `#product/notifications`<br>proto: `#product/mobile/notifications`<br>proto: `#product/studio/notifications`<br>gallery: `#notifications`<br>gallery: `#flow/notifications`
- **Sources:** `frontend/src/components/notification/NotificationDropdown.tsx`, `frontend/src/components/notification/NotificationItem.tsx`, `docs/component-gallery/src/sections/Inbox.tsx`
- **Components:** NotificationDropdown, NotificationItem, NotificationMuteMenu, Inbox
- **Entry points:** Bell → Open inbox; Sidebar Operations → Notifications; Gallery #notifications
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/notifications-dropdown.jpg
- **Design references:** —
- **Capabilities:** CAP-NOTIF-001, CAP-NOTIF-002, CAP-RT-003
- **Interactions:** INT-NOTIF-002, INT-NOTIF-003, INT-NOTIF-004, INT-NOTIF-005
- **Decisions:** DEC-010, DEC-026
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** ALIGN · **Confidence:** medium
- **Notes:** Prototype invented mark-unread/pin/seen and generated checklist notice that notification API does not support (GAP-048). Production has no inbox page.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | PARTIAL · SERVER_MANAGED | develop: backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationController.java; develop: backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationSettingsController.java |
| productionFrontend | PARTIAL · REALTIME_CONNECTED | develop: frontend/src/components/notification/NotificationDropdown.tsx; develop: frontend/src/components/notification/NotificationMuteMenu.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop: frontend/demo/fixtures.mjs (notifications page/read/mute) |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/sections/Inbox.tsx; runtime: docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json (inbox/recovery steps) |
| gallery | VISUAL_ONLY · FIXTURE | worktree: docs/component-gallery/src/sections/Inbox.tsx |

**Evidence:** worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md, worktree:docs/component-gallery/audit/09-UI_INTERACTION_REAUDIT.md

### SCR-NOTIF-003 · Notification preferences

- **Module:** notification · **Type:** section · **Parent:** —
- **Description:** Five notification categories × in-app/email channels, digest time/zone, preview, save, task mute.
- **Routes:** proto: `#product/settings`<br>proto: `#product/mobile/settings`<br>proto: `#product/studio/settings`<br>gallery: `#settings`<br>gallery: `#flow/settings`
- **Sources:** `frontend/src/components/account/NotificationSettingsSection.tsx`, `docs/component-gallery/src/sections/WorkspaceSettings.tsx`
- **Components:** NotificationSettingsSection, NotificationMuteMenu, Preferences
- **Entry points:** Account page → Notification settings; Prototype Settings → My notifications
- **Wireframes:** —
- **Design references:** —
- **Capabilities:** CAP-NOTIF-002, CAP-NOTIF-003
- **Interactions:** INT-ACCT-005, INT-NOTIF-006
- **Decisions:** DEC-011
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** ALIGN · **Confidence:** medium
- **Notes:** —

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | IMPLEMENTED · SERVER_MANAGED | develop: backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationSettingsController.java; develop: openspec/specs/notification-email-delivery/spec.md |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/components/account/NotificationSettingsSection.tsx; develop: frontend/src/components/account/NotificationSettingsSection.test.tsx |
| frontendDemo | PARTIAL · FIXTURE | develop: frontend/demo/fixtures.mjs (preferences + digest preview) |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/sections/WorkspaceSettings.tsx (Preferences); worktree: docs/component-gallery/src/product/Demo.tsx (mention respects pref) |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, runtime:docs/component-gallery/audit/evidence/batch-1-5/product-journeys.json

### SCR-SHELL-001 · Application shell

- **Module:** shell · **Type:** layout · **Parent:** —
- **Description:** Authenticated workspace shell: navigation sidebar, workspace/board switchers, breadcrumbs, global search, notification bell, language/theme toggles, profile menu, mobile drawer.
- **Routes:** —
- **Sources:** `frontend/src/components/layout/WorkspaceShell.tsx`, `frontend/src/components/layout/BoardTopBar.tsx`, `docs/component-gallery/src/product/shell/index.tsx`, `docs/component-gallery/src/product/shell/navigation.tsx`
- **Components:** WorkspaceShell, BoardTopBar, GlobalSearch, ThemeToggle, ProductShell, SidebarNavigation, Breadcrumbs, PersonalMenu, CommandSearch, NotificationBell
- **Entry points:** All authenticated routes
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/account-menu.jpg; docs/wireframes/devflow-wireframe-preview/shots-v2/mobile-board.jpg
- **Design references:** —
- **Capabilities:** CAP-AUTH-006, CAP-WORK-009, CAP-SHELL-001, CAP-SHELL-002, CAP-SHELL-003, CAP-SHELL-004, CAP-A11Y-001, CAP-I18N-001
- **Interactions:** INT-AUTH-006, INT-AUTH-007, INT-SHELL-003, INT-A11Y-001, INT-A11Y-002, INT-A11Y-003
- **Decisions:** DEC-001, DEC-003, DEC-012, DEC-013, DEC-014, DEC-018
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** ALIGN · **Confidence:** medium
- **Notes:** Prototype login/logout gate and identity menu are in shell; production WorkspaceShell navigation does not include workspace settings/audit links from the sidebar (they are reached by links within pages/direct URLs) — verify during migration.

| Surface | Status · data | Evidence / note |
|---|---|---|
| backend | NOT_APPLICABLE · NOT_APPLICABLE | — |
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/components/layout/WorkspaceShell.tsx; develop: frontend/src/components/layout/WorkspaceShell.tsx (sidebar + mobile dialog) |
| frontendDemo | IMPLEMENTED · FIXTURE | develop: frontend/demo/server.mjs (serves built SPA) |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/shell/index.tsx; worktree: docs/component-gallery/src/product/shell/navigation.tsx |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/evidence/batch-1-5/entry.jsonl, runtime:docs/component-gallery/audit/evidence/batch-1-5/product-matrix.json

### SCR-SHELL-002 · Mobile navigation drawer

- **Module:** shell · **Type:** drawer · **Parent:** —
- **Description:** Narrow-screen Sheet/Dialog navigation containing workspace/board switchers and page links; closes on navigate and restores focus.
- **Routes:** —
- **Sources:** `frontend/src/components/layout/WorkspaceShell.tsx`, `docs/component-gallery/src/product/shell/index.tsx`
- **Components:** WorkspaceShell native dialog menu, Sheet in ProductShell
- **Entry points:** Header hamburger at small widths
- **Wireframes:** docs/wireframes/devflow-wireframe-preview/shots-v2/mobile-board.jpg
- **Design references:** —
- **Capabilities:** CAP-WORK-009, CAP-SHELL-001, CAP-A11Y-001
- **Interactions:** INT-SHELL-004
- **Decisions:** DEC-003
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** PRESERVE · **Confidence:** medium
- **Notes:** —

| Surface | Status · data | Evidence / note |
|---|---|---|
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/components/layout/WorkspaceShell.tsx (df-menu dialog) |
| prototype | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/product/shell/index.tsx (Sheet) |
| backend | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/entry.jsonl, runtime:docs/component-gallery/audit/evidence/batch-1/checks.json

### SCR-SHELL-003 · Error boundary and route fallback

- **Module:** shell · **Type:** error · **Parent:** —
- **Description:** PageBoundary fallback for route errors, unknown route fallback/redirect, unauthorized/expired session redirect.
- **Routes:** prod: `/`<br>prod: `*`
- **Sources:** `frontend/src/components/common/PageBoundary.tsx`, `frontend/src/App.tsx`, `docs/component-gallery/src/product/index.tsx`, `docs/component-gallery/src/product/routes.ts`
- **Components:** PageBoundary, Navigate, parseRoute fallback
- **Entry points:** Render error in lazy page; Unknown route; Invalid deep-link id
- **Wireframes:** —
- **Design references:** —
- **Capabilities:** CAP-AUTH-006, CAP-SHELL-002, CAP-SHELL-005, CAP-DASH-001, CAP-A11Y-001
- **Interactions:** INT-SHELL-006, INT-A11Y-004
- **Decisions:** DEC-001
- **Verification:** SOURCE_VERIFIED · **Design:** PROPOSED · **Next action:** EXTEND · **Confidence:** medium
- **Notes:** Production wildcard redirects to /workspaces; prototype unknown/invalid link redirects to Dashboard with toast (ALIGN per registry).

| Surface | Status · data | Evidence / note |
|---|---|---|
| productionFrontend | IMPLEMENTED · API_CONNECTED | develop: frontend/src/components/common/PageBoundary.tsx; develop: frontend/src/components/common/PageBoundary.test.tsx; develop: frontend/src/App.tsx (wildcard Navigate DEFAULT_AFTER_LOGIN) |
| prototype | PARTIAL · LOCAL_STATE | worktree: docs/component-gallery/src/product/routes.ts; worktree: docs/component-gallery/src/product/index.tsx (invalid route toast and replaceRoute) |
| backend | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| gallery | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/component-gallery/audit/evidence/batch-1-5/entry.jsonl, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md

### SCR-ALT-001 · Design review direction prototype (A/B/C)

- **Module:** design · **Type:** variant · **Parent:** —
- **Description:** Historical standalone in-memory design direction mockups for A (teal/sidebar), B (paper/list+branch illustration) and C (selected hybrid).
- **Routes:** —
- **Sources:** `docs/design-review/index.html`, `docs/design-review/app.js`, `docs/design-review/README.md`
- **Components:** Direction A/B/C mock
- **Entry points:** python http.server docs/design-review → ?v=a|b|c
- **Wireframes:** —
- **Design references:** docs/design-review/README.md#L14
- **Capabilities:** —
- **Interactions:** —
- **Decisions:** DEC-001, DEC-002, DEC-003, DEC-004, DEC-019, DEC-020
- **Verification:** SOURCE_VERIFIED · **Design:** SUPERSEDED · **Next action:** PRESERVE · **Confidence:** medium
- **Notes:** Only direction C is approved baseline; this artifact is historical evidence.

| Surface | Status · data | Evidence / note |
|---|---|---|
| gallery | IMPLEMENTED · STATIC | worktree: docs/design-review/index.html; worktree: docs/design-review/app.js |
| productionFrontend | NOT_APPLICABLE · NOT_APPLICABLE | — |
| backend | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| prototype | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** worktree:docs/design-review/README.md, worktree:docs/component-gallery/audit/01-EXECUTIVE_SUMMARY.md

### SCR-ALT-002 · Component gallery reference workspace

- **Module:** design · **Type:** variant · **Parent:** —
- **Description:** Standalone component gallery with library views (shadcn, Kibo, AI, table, feedback, Mantine, overview), workflow view, compare A/B and screen samples.
- **Routes:** gallery: `#shadcn`<br>gallery: `#kibo`<br>gallery: `#ai`<br>gallery: `#table`<br>gallery: `#feedback`<br>gallery: `#mantine`<br>gallery: `#overview`<br>gallery: `#team`
- **Sources:** `docs/component-gallery/src/App.tsx`, `docs/component-gallery/src/gallery.tsx`, `docs/component-gallery/src/Board.tsx`, `docs/component-gallery/README.md`
- **Components:** App Shell, ShadcnSection, KiboSection, AiSection, TableSection, FeedbackSection, MantineSection, ThemeAdapter, ShadcnOverlays, Compare
- **Entry points:** #board default gallery; Header Mở prototype → #product/dashboard
- **Wireframes:** —
- **Design references:** docs/component-gallery/COMPONENT_DECISIONS.md; docs/component-gallery/DESIGN_SYSTEM.md
- **Capabilities:** —
- **Interactions:** —
- **Decisions:** DEC-012, DEC-013, DEC-014, DEC-020, DEC-022, DEC-023
- **Verification:** SOURCE_VERIFIED · **Design:** NEEDS_REVIEW · **Next action:** PRESERVE · **Confidence:** medium
- **Notes:** Gallery is a source of components and variants, not a product surface. Compare and library views are not counted as product screens.

| Surface | Status · data | Evidence / note |
|---|---|---|
| gallery | IMPLEMENTED · LOCAL_STATE | worktree: docs/component-gallery/src/App.tsx; worktree: docs/component-gallery/README.md |
| prototype | NOT_APPLICABLE · NOT_APPLICABLE | — |
| backend | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| productionFrontend | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |
| frontendDemo | NOT_APPLICABLE · NOT_APPLICABLE | No dedicated implementation on this surface. |

**Evidence:** runtime:docs/component-gallery/audit/evidence/batch-1-5/checks.json, worktree:docs/component-gallery/COMPONENT_DECISIONS.md
