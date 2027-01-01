<!-- GENERATED FILE — do not edit tables by hand. Source: docs/product-registry/data/routes.json + capabilities.json. Run: node docs/product-registry/scripts/generate.mjs -->
# Implementation Matrix

Route, overlay, state, deep link and variant records link to logical screens. Production source is pinned to the recorded origin/develop baseline. Gallery and demo destinations have separate sections.

## Production FE

| Pattern | Kind | Screen | Variants | Guard and scope | Evidence |
|---|---|---|---|---|---|
| /login | PAGE | SCR-AUTH-001 | — | GuestOnly · Public sign-in. Signed-in user redirects to sanitized returnTo or /workspaces. MFA challenge is an embedded state, not a separate route. | develop:frontend/src/App.tsx |
| /register | PAGE | SCR-AUTH-002 | — | GuestOnly · Public registration with Turnstile. | develop:frontend/src/App.tsx |
| /oauth/github/callback | CALLBACK | SCR-AUTH-003 | — | none (explicitly outside GuestOnly) · Consumes one-time GitHub handoff code from the URL fragment. | develop:frontend/src/App.tsx |
| /verify-email | PAGE | SCR-AUTH-004 | — | public · Verification link landing page. | develop:frontend/src/App.tsx |
| /forgot-password | PAGE | SCR-AUTH-005 | — | public · Available to signed-in users too. | develop:frontend/src/App.tsx |
| /reset-password | PAGE | SCR-AUTH-006 | — | public · Reset token kept in memory; successful reset signs this tab out. | develop:frontend/src/App.tsx |
| /invitations/accept | PAGE | SCR-WORK-008 | — | public (not RequireAuth) · Invite token kept in memory and links to /login itself so token never enters returnTo. | develop:frontend/src/App.tsx |
| /workspaces | PAGE | SCR-WORK-001 | — | RequireAuth · Workspace selection. DEFAULT_AFTER_LOGIN is /workspaces. | develop:frontend/src/App.tsx |
| /workspaces/new | PAGE | SCR-WORK-002 | — | RequireAuth · Create workspace form. | develop:frontend/src/App.tsx |
| /workspaces/:workspaceId/members | PAGE | SCR-WORK-003 | — | RequireAuth · Workspace member management. | develop:frontend/src/App.tsx |
| /workspaces/:workspaceId/settings | PAGE | SCR-WORK-004 | — | RequireAuth · Workspace settings route; repositories and webhooks are separate production routes. | develop:frontend/src/App.tsx |
| /workspaces/:workspaceId/audit-logs | PAGE | SCR-WORK-005 | — | RequireAuth · Workspace audit log. | develop:frontend/src/App.tsx |
| /account | PAGE | SCR-ACCT-001 | — | RequireAuth · Personal account settings. | develop:frontend/src/App.tsx |
| /boards | PAGE | SCR-BOARD-001 | — | RequireAuth · BoardPage initialView="list". Production route for the workspace board list; NOT equivalent to prototype #product/boards identity board chooser. | develop:frontend/src/App.tsx |
| /boards/:boardId | PAGE | SCR-BOARD-002 | — | RequireAuth · BoardPage initialView="list"; Kanban/List/Timeline/Calendar are embedded views. Task detail opens as modal/deep-link state. | develop:frontend/src/App.tsx |
| /boards/:boardId/backlog | PAGE | SCR-BOARD-003 | — | RequireAuth · Backlog and sprint planning page. | develop:frontend/src/App.tsx |
| /boards/:boardId/reports | PAGE | SCR-BOARD-004 | — | RequireAuth · Board reports page. | develop:frontend/src/App.tsx |
| /boards/:boardId/automation | PAGE | SCR-BOARD-005 | — | RequireAuth · Board automation/templates/recurring page. | develop:frontend/src/App.tsx |
| /workspaces/:workspaceId/repositories | PAGE | SCR-WORK-006 | — | RequireAuth · Repository connection onboarding. | develop:frontend/src/App.tsx |
| /workspaces/:workspaceId/webhooks | PAGE | SCR-WORK-007 | — | RequireAuth · Workspace webhook destinations. | develop:frontend/src/App.tsx |
| /my-tasks | PAGE | SCR-BOARD-006 | — | RequireAuth · My Tasks cross-board list. | develop:frontend/src/App.tsx |
| / | REDIRECT | SCR-SHELL-003 | — | No standalone Route path="/"; URL root is matched by wildcard * and Navigate replace to /workspaces (then RequireAuth -> /login when signed out). | develop:frontend/src/App.tsx |
| * | WILDCARD | SCR-SHELL-003 | — | none (redirect); /workspaces then RequireAuth · Fallback wildcard route redirects to /workspaces, not a dedicated 404 page. | develop:frontend/src/App.tsx |
| (authenticated shell layout) | LAYOUT | SCR-SHELL-001 | — | WorkspaceShell/layout wrapper and RequireAuth-protected area; not a URL pattern. GlobalSearch and ChatPanel are mounted outside Routes. | develop:frontend/src/App.tsx |
| (ChatPanel floating overlay) | OVERLAY | SCR-AI-001 | — | Lazy mounted whenever authenticated user exists (user && ...). Scope path = pathname.match(/^\/(boards\|workspaces)\/[^/]+/i) or ?workspace=; sending chat requires workspace/connection. Distinct from AI triage. | develop:frontend/src/components/ChatPanel.tsx |
| (GlobalSearch floating overlay) | OVERLAY | SCR-AI-002 | — | Floats only when user && !inWorkspace; inWorkspace = /^\/(account\|workspaces\|boards\|my-tasks)(?:\/\|$)/i. Embedded in workspace/board pages via their own top bars. | develop:frontend/src/App.tsx |
| /login pending MFA challenge | STATE | SCR-AUTH-007 | — | Production has NO /mfa route; MfaChallengeForm is an embedded pending-login step on /login. | develop:frontend/src/App.tsx |
| (embedded board views: list / kanban / timeline / calendar) | STATE | SCR-BOARD-002 | list, kanban, timeline, calendar | Board view switches are in-page state on /boards/:boardId, not distinct URL routes. | develop:frontend/src/App.tsx |
| /boards/:boardId?task=:taskRef | DEEP_LINK | SCR-BOARD-007 | — | Production TaskDetailModal opens via board query state; also ?workspace= scope exists. Workspace task deep-link mappings preserved. | develop:frontend/src/pages/BoardPage.tsx |
| (NotificationBell dropdown) | OVERLAY | SCR-NOTIF-001 | — | Header notification bell dropdown in production shell; /notifications inbox route does not exist in production App.tsx (see SCR-NOTIF-002 production implemented as components only). | develop:frontend/src/components/notification/NotificationBell.tsx |
| (CreateTaskModal) | OVERLAY | SCR-BOARD-008 | — | Modal overlay from board page. | develop:frontend/src/components/board/CreateTaskModal.tsx |
| (CreateBoardModal) | OVERLAY | SCR-BOARD-009 | — | Create board dialog from workspace/board entry. | develop:frontend/src/components/board/CreateBoardModal.tsx |
| (AiBoardDraftModal) | OVERLAY | SCR-BOARD-010 | — | AI board draft modal overlay; production implemented, no prototype equivalent. Review edits task priority and checklist; waiting shows elapsed seconds and cancel. | develop:frontend/src/components/board/AiBoardDraftModal.tsx |
| (BoardSettingsModal) | OVERLAY | SCR-BOARD-011 | — | Board lifecycle settings modal overlay. | develop:frontend/src/components/board/BoardSettingsModal.tsx |
| (ColumnModal) | OVERLAY | SCR-BOARD-012 | — | Column settings modal overlay. | develop:frontend/src/components/board/ColumnModal.tsx |
| (ArchivedCardsDrawer) | OVERLAY | SCR-BOARD-013 | — | Archived cards drawer overlay. | develop:frontend/src/components/board/ArchivedCardsDrawer.tsx |
| (BoardLabelsModal) | OVERLAY | SCR-BOARD-014 | — | Board labels dialog overlay. | develop:frontend/src/components/board/BoardLabelsModal.tsx |
| (BoardCustomFieldsModal) | OVERLAY | SCR-BOARD-015 | — | Board custom fields dialog overlay. | develop:frontend/src/components/board/BoardCustomFieldsModal.tsx |
| (KeyboardShortcutsHelpModal) | OVERLAY | SCR-BOARD-016 | — | Keyboard shortcuts help dialog overlay. | develop:frontend/src/components/board/KeyboardShortcutsHelpModal.tsx |
| (Account confirmation/secret dialogs) | OVERLAY | SCR-ACCT-002 | — | Logical consolidation of per-operation production dialogs/sections; not one literal route. | develop:frontend/src/components/account/SettingsPage.tsx |
| (Mobile navigation drawer) | OVERLAY | SCR-SHELL-002 | — | Responsive navigation drawer state in production shell. | develop:frontend/src/components/layout/WorkspaceShell.tsx |
| (PageBoundary error fallback) | STATE | SCR-SHELL-003 | — | Route/component error boundary; wildcard route itself redirects to /workspaces. | develop:frontend/src/components/common/PageBoundary.tsx |

## Prototype

| Pattern | Kind | Screen | Variants | Guard and scope | Evidence |
|---|---|---|---|---|---|
| / (URL root, empty hash) | REDIRECT | SCR-DASH-001 | — | App currentHash() normalizes empty hash (and #product) to #product/dashboard via replaceState before render. | worktree:docs/component-gallery/src/App.tsx |
| #product | REDIRECT | SCR-DASH-001 | — | App currentHash() rewrites #product to #product/dashboard without adding history entry. | worktree:docs/component-gallery/src/App.tsx |
| #product/ | FALLBACK | SCR-SHELL-003 | — | currentHash() does not rewrite #product/; parseRoute marks it invalid and product index replaces to #product/dashboard with toast "Link no longer available". | worktree:docs/component-gallery/src/product/index.tsx |
| #product/login | PAGE | SCR-AUTH-001 | — | Identity auth route; active session redirects to #product/workspaces. | worktree:docs/component-gallery/src/product/identity/contract.ts |
| #product/register | PAGE | SCR-AUTH-002 | — | Identity auth route; linked from login. | worktree:docs/component-gallery/src/product/identity/contract.ts |
| #product/oauth/github/callback | PAGE | SCR-AUTH-003 | — | Identity auth route; simulated handoff. | worktree:docs/component-gallery/src/product/identity/contract.ts |
| #product/verify-email | PAGE | SCR-AUTH-004 | — | Identity auth route. | worktree:docs/component-gallery/src/product/identity/contract.ts |
| #product/forgot-password | PAGE | SCR-AUTH-005 | — | Identity auth route. | worktree:docs/component-gallery/src/product/identity/contract.ts |
| #product/reset-password | PAGE | SCR-AUTH-006 | — | Identity auth route. | worktree:docs/component-gallery/src/product/identity/contract.ts |
| #product/mfa | PAGE | SCR-AUTH-007 | — | Prototype-only #product/mfa route; production has no /mfa route (embedded login state). | worktree:docs/component-gallery/src/product/identity/contract.ts |
| #product/workspaces | PAGE | SCR-WORK-001 | — | Identity workspace route; default post-auth destination. | worktree:docs/component-gallery/src/product/identity/contract.ts |
| #product/workspaces/new | PAGE | SCR-WORK-002 | — | Identity workspace route. | worktree:docs/component-gallery/src/product/identity/contract.ts |
| #product/invitations/accept | PAGE | SCR-WORK-008 | — | Identity workspace route; invitation fixture. | worktree:docs/component-gallery/src/product/identity/contract.ts |
| #product/boards | PAGE | SCR-BOARD-001 | — | Identity workspace route; board chooser (distinct from production /boards BoardPage list). | worktree:docs/component-gallery/src/product/identity/contract.ts |
| #product/account | PAGE | SCR-ACCT-001 | — | Identity destination; account page from production Destination union. | worktree:docs/component-gallery/src/product/identity/contract.ts |
| #product/first-board | PAGE | SCR-BOARD-002 | new board fixture | Identity first-board onboarding route; redirects to #product/boards when no board exists. Not a production route. | worktree:docs/component-gallery/src/product/identity/contract.ts |
| #product/<auth\|blocked route> -> #product/login | REDIRECT | SCR-AUTH-001 | — | identity session blocked · When !active && !auth && !invite, identity session redirects to login with safeTarget. Active auth on auth routes redirects to #product/workspaces. | worktree:docs/component-gallery/src/product/identity/session.tsx |
| #product/<first-board without board> -> #product/boards | REDIRECT | SCR-BOARD-001 | — | first-board requires existing board · Identity session route handler. | worktree:docs/component-gallery/src/product/identity/session.tsx |
| #product/<no sample access> -> #product/workspaces | REDIRECT | SCR-WORK-001 | — | noSampleAccess · Identity session route handler. | worktree:docs/component-gallery/src/product/identity/session.tsx |
| #product/dashboard | PAGE | SCR-DASH-001 | #product/mobile/dashboard, #product/studio/dashboard | Workspace dashboard overview (default core page). Scopes: core, mobile, studio -> #product/[mobile\|studio]/<page>; non-core has demo empty-data shell section where applicable. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/board | PAGE | SCR-BOARD-002 | #product/mobile/board, #product/studio/board, sample board fixture | Kanban board workspace. Scopes: core, mobile, studio -> #product/[mobile\|studio]/<page>; non-core has demo empty-data shell section where applicable. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/backlog | PAGE | SCR-BOARD-003 | #product/mobile/backlog, #product/studio/backlog | Backlog list (TableDemo). Scopes: core, mobile, studio -> #product/[mobile\|studio]/<page>; non-core has demo empty-data shell section where applicable. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/calendar | PAGE | SCR-BOARD-002 | #product/mobile/calendar, #product/studio/calendar | Calendar view of board workspace (distinct from gallery #calendar preview but mapped to same logical board workspace). Scopes: core, mobile, studio -> #product/[mobile\|studio]/<page>; non-core has demo empty-data shell section where applicable. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/sprint | PAGE | SCR-BOARD-003 | #product/mobile/sprint, #product/studio/sprint | Sprint timeline/review. Scopes: core, mobile, studio -> #product/[mobile\|studio]/<page>; non-core has demo empty-data shell section where applicable. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/triage | PAGE | SCR-GITCI-001 | #product/mobile/triage, #product/studio/triage | AI triage / PR runs list; PR detail is a deep-link state. Scopes: core, mobile, studio -> #product/[mobile\|studio]/<page>; non-core has demo empty-data shell section where applicable. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/notifications | PAGE | SCR-NOTIF-002 | #product/mobile/notifications, #product/studio/notifications | Notifications inbox. Scopes: core, mobile, studio -> #product/[mobile\|studio]/<page>; non-core has demo empty-data shell section where applicable. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/settings | PAGE | SCR-WORK-004 | #product/mobile/settings, #product/studio/settings | Composite settings with channels, members, repositories, and preferences. Branch settings sections cover a subset of production behavior. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/triage/:prId | DEEP_LINK | SCR-GITCI-002 | — | Core PR detail accepts 142 and IDs from dashboardReviews. The PR is a nested state of the triage flow. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/:page/task/:taskId | DEEP_LINK | SCR-BOARD-007 | — | The parser accepts T-<digits> on known pages including mobile/studio. Only core can display a task. Other scopes recover to the scoped page. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/triage/:prId/task/:taskId | DEEP_LINK | SCR-BOARD-007 | — | Task detail from triage PR context (path(page)+/pr/task/id). | worktree:docs/component-gallery/src/product/routes.ts |
| #product/<unknown-or-invalid> | FALLBACK | SCR-SHELL-003 | — | Unknown pages default to dashboard. Invalid suffixes preserve the known page. The handler shows a toast and replaces the URL with path(page, scope). | worktree:docs/component-gallery/src/product/routes.ts |
| (missing/archived task deep link) | STATE | SCR-SHELL-003 | — | Missing tasks and non-core task links show a toast and return to the scoped page without PR or task suffix. Archived notification clicks warn before navigation. | worktree:docs/component-gallery/src/product/index.tsx |
| (Task detail dialog overlay) | OVERLAY | SCR-BOARD-007 | — | Task detail renders in Dialog over active page; close restores origin page/focus. | worktree:docs/component-gallery/src/product/workflows/index.tsx |
| (Quick create task overlay) | OVERLAY | SCR-BOARD-008 | — | Narrow quick-create form; partial field set vs production CreateTaskModal. | worktree:docs/component-gallery/src/Board.tsx |
| (Create board dialog) | OVERLAY | SCR-BOARD-009 | — | Boards onboarding dialog. | worktree:docs/component-gallery/src/product/onboarding/Boards.tsx |
| (Column settings dialog) | OVERLAY | SCR-BOARD-012 | — | Prototype column edit/menu overlay; partial vs production ColumnModal. | worktree:docs/component-gallery/src/Board.tsx |
| (Account confirmation/secret dialog) | OVERLAY | SCR-ACCT-002 | — | Logical consolidated overlay in prototype; production has per-operation dialogs. | worktree:docs/component-gallery/src/product/account/AccountDialog.tsx |
| (Mobile navigation sheet) | OVERLAY | SCR-SHELL-002 | — | Prototype shell Sheet drawer at narrow widths. | worktree:docs/component-gallery/src/product/shell/index.tsx |
| (#product shell layout) | LAYOUT | SCR-SHELL-001 | — | Shell wraps integrated prototype pages; not a route. Replaces previous misleading #product/* screen route. | worktree:docs/component-gallery/src/product/shell/index.tsx |
| #product/timeline | PAGE | SCR-BOARD-002 | — | Authenticated preview session and workspace access · Board view shortcut 3; reuses the Gallery roadmap. Sprint still has its own page. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/boards/:boardId?task=:taskId&workspace=:workspaceId | DEEP_LINK | SCR-BOARD-007 | — | Authenticated preview session and workspace access · Task key or fixture UUID. Workspace is optional when the board already identifies it. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/boards?workspace=:workspaceId | VARIANT | SCR-BOARD-001 | — | Authenticated preview session and workspace access · Known workspace selects the scoped board chooser. | worktree:docs/component-gallery/src/product/identity/session.tsx |
| #product/settings (Members tab) | STATE | SCR-WORK-003 | — | Authenticated preview session and workspace access · Select Members within the existing workspace settings surface. | worktree:docs/component-gallery/src/sections/WorkspaceSettings.tsx |
| #product/settings/general | PAGE | SCR-WORK-004 | #product/mobile/settings/general, #product/studio/settings/general | Authenticated workspace fixture with live membership checks · Settings submenu in the Product Prototype. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/settings/audit | PAGE | SCR-WORK-005 | #product/mobile/settings/audit, #product/studio/settings/audit | Authenticated workspace fixture with live membership checks · Settings submenu in the Product Prototype. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/my-tasks | PAGE | SCR-BOARD-006 | — | Signed-in workspace membership · My Tasks uses the shared fixture session, with workspaces filtered by membership. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/mobile/my-tasks | PAGE | SCR-BOARD-006 | — | Signed-in workspace membership · My Tasks uses the shared fixture session, with workspaces filtered by membership. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/studio/my-tasks | PAGE | SCR-BOARD-006 | — | Signed-in workspace membership · My Tasks uses the shared fixture session, with workspaces filtered by membership. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/sprints | PAGE | SCR-BOARD-003 | — | Signed-in workspace membership · Sprint planning and backlog ranking view sharing BoardWorkProvider state. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/mobile/sprints | PAGE | SCR-BOARD-003 | — | Signed-in workspace membership · Sprint planning and backlog ranking view sharing BoardWorkProvider state. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/studio/sprints | PAGE | SCR-BOARD-003 | — | Signed-in workspace membership · Sprint planning and backlog ranking view sharing BoardWorkProvider state. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/reports | PAGE | SCR-BOARD-004 | — | Signed-in workspace membership · Board reports (CFD, cycle/lead time, workload, sprint burndown) using local snapshot data. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/mobile/reports | PAGE | SCR-BOARD-004 | — | Signed-in workspace membership · Board reports (CFD, cycle/lead time, workload, sprint burndown) using local snapshot data. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/studio/reports | PAGE | SCR-BOARD-004 | — | Signed-in workspace membership · Board reports (CFD, cycle/lead time, workload, sprint burndown) using local snapshot data. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/automation | PAGE | SCR-BOARD-005 | — | Signed-in workspace membership · Simulated automation rules, task templates, recurring schedules, and execution logs. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/mobile/automation | PAGE | SCR-BOARD-005 | — | Signed-in workspace membership · Simulated automation rules, task templates, recurring schedules, and execution logs. | worktree:docs/component-gallery/src/product/routes.ts |
| #product/studio/automation | PAGE | SCR-BOARD-005 | — | Signed-in workspace membership · Simulated automation rules, task templates, recurring schedules, and execution logs. | worktree:docs/component-gallery/src/product/routes.ts |

## Gallery

| Pattern | Kind | Screen | Variants | Guard and scope | Evidence |
|---|---|---|---|---|---|
| #shadcn | LIBRARY | SCR-ALT-002 | — | Library showcase: shadcn. | worktree:docs/component-gallery/src/App.tsx |
| #kibo | LIBRARY | SCR-ALT-002 | — | Library showcase: kibo. | worktree:docs/component-gallery/src/App.tsx |
| #ai | LIBRARY | SCR-ALT-002 | — | AI Elements showcase (sections/AiSection), NOT production ChatPanel. SCR-AI-001 gallery mapping removed. | worktree:docs/component-gallery/src/App.tsx |
| #table | LIBRARY | SCR-ALT-002 | — | Library showcase: table. | worktree:docs/component-gallery/src/App.tsx |
| #feedback | LIBRARY | SCR-ALT-002 | — | Library showcase: feedback. | worktree:docs/component-gallery/src/App.tsx |
| #mantine | LIBRARY | SCR-ALT-002 | — | Library showcase: mantine. | worktree:docs/component-gallery/src/App.tsx |
| #overview | LIBRARY | SCR-ALT-002 | — | Library overview rendering Dashboard sample. | worktree:docs/component-gallery/src/App.tsx |
| #dashboard | PAGE | SCR-DASH-001 | — | Dashboard review screen; default variant C when variant omitted/invalid. | worktree:docs/component-gallery/src/App.tsx |
| #dashboard/a | VARIANT | SCR-DASH-001 | — | Dashboard design variant a. | worktree:docs/component-gallery/src/App.tsx |
| #dashboard/b | VARIANT | SCR-DASH-001 | — | Dashboard design variant b. | worktree:docs/component-gallery/src/App.tsx |
| #dashboard/c | VARIANT | SCR-DASH-001 | — | Dashboard design variant c. | worktree:docs/component-gallery/src/App.tsx |
| #dashboard/original | VARIANT | SCR-DASH-001 | — | Dashboard design variant original. | worktree:docs/component-gallery/src/App.tsx |
| #board | PAGE | SCR-BOARD-002 | — | Gallery Board with list/calendar/roadmap slots. | worktree:docs/component-gallery/src/App.tsx |
| #detail | PAGE | SCR-BOARD-007 | — | TaskDetail preview. | worktree:docs/component-gallery/src/App.tsx |
| #backlog | PAGE | SCR-BOARD-003 | — | Backlog TableDemo preview. | worktree:docs/component-gallery/src/App.tsx |
| #calendar | PAGE | SCR-BOARD-002 | — | CalendarDemo + Roadmap preview; maps to board workspace calendar view. | worktree:docs/component-gallery/src/App.tsx |
| #triage | PAGE | SCR-GITCI-001 | — | Triage preview including PR evidence/detail state. | worktree:docs/component-gallery/src/App.tsx |
| #notifications | PAGE | SCR-NOTIF-002 | — | Inbox preview. | worktree:docs/component-gallery/src/App.tsx |
| #settings | PAGE | SCR-WORK-004 | — | WorkspaceSettings as Integrations; shared implementation with prototype settings. | worktree:docs/component-gallery/src/App.tsx |
| #flow/board | FLOW | SCR-BOARD-002 | — | Workflow review mode for board; dashboard is excluded from flow links. | worktree:docs/component-gallery/src/App.tsx |
| #flow/detail | FLOW | SCR-BOARD-007 | — | Workflow review mode for detail; dashboard is excluded from flow links. | worktree:docs/component-gallery/src/App.tsx |
| #flow/backlog | FLOW | SCR-BOARD-003 | — | Workflow review mode for backlog; dashboard is excluded from flow links. | worktree:docs/component-gallery/src/App.tsx |
| #flow/calendar | FLOW | SCR-BOARD-002 | — | Workflow review mode for calendar; dashboard is excluded from flow links. | worktree:docs/component-gallery/src/App.tsx |
| #flow/triage | FLOW | SCR-GITCI-001 | — | Workflow review mode for triage; dashboard is excluded from flow links. | worktree:docs/component-gallery/src/App.tsx |
| #flow/notifications | FLOW | SCR-NOTIF-002 | — | Workflow review mode for notifications; dashboard is excluded from flow links. | worktree:docs/component-gallery/src/App.tsx |
| #flow/settings | FLOW | SCR-WORK-004 | — | Workflow review mode for settings; dashboard is excluded from flow links. | worktree:docs/component-gallery/src/App.tsx |
| #compare/board | COMPARE | SCR-BOARD-002 | — | Compare board implementation(s). | worktree:docs/component-gallery/src/App.tsx |
| #compare/table | COMPARE | SCR-BOARD-003 | — | Compare table implementation(s). | worktree:docs/component-gallery/src/App.tsx |
| #compare/calendar | COMPARE | SCR-BOARD-002 | — | Compare calendar implementation(s). | worktree:docs/component-gallery/src/App.tsx |
| #sprint | PAGE | SCR-BOARD-003 | — | SprintReview preview. | worktree:docs/component-gallery/src/App.tsx |
| #team | PAGE | SCR-ALT-002 | — | TeamReview gallery reference. | worktree:docs/component-gallery/src/App.tsx |
| #<unknown-gallery-route> | FALLBACK | SCR-DASH-001 | — | Gallery Shell falls back to dashboard screen for unknown hashes; empty hash is canonicalized to #product/dashboard by App first. | worktree:docs/component-gallery/src/App.tsx |
| (gallery interaction and overlay demos) | STATE | SCR-ALT-002 | — | Dialogs, drawers, popovers, dropdowns, command palette and toasts demonstrated in gallery sections; not addressable routes and not product business flows. | worktree:docs/component-gallery/src/sections/ShadcnSection.tsx |
| (gallery loading/skeleton/empty/error state demos) | STATE | SCR-ALT-002 | — | Component state showcase in library/feedback sections. | worktree:docs/component-gallery/src/sections/FeedbackSection.tsx |
| #settings/general | PAGE | SCR-WORK-004 | — | Gallery-only settings and erasure fixture pending owner approval. | worktree:docs/component-gallery/src/App.tsx |
| #settings/audit | PAGE | SCR-WORK-005 | — | Gallery-only filtered audit and export fixture pending owner approval. | worktree:docs/component-gallery/src/App.tsx |
| #batch-3 | PAGE | SCR-BOARD-006 | — | Gallery scenario for owner review. Uses the Batch 2 sample-workspace shapes and isolated task fixtures. | worktree:docs/component-gallery/src/App.tsx |
| #batch-3/:boardId | PAGE | SCR-BOARD-002 | — | Local board membership and archive state · Gallery scenario for owner review. Uses the Batch 2 sample-workspace shapes and isolated task fixtures. | worktree:docs/component-gallery/src/product/board-review/Review.tsx |
| #batch-3/:boardId/:taskId | PAGE | SCR-BOARD-007 | — | Local board membership and archive state · Gallery scenario for owner review. Uses the Batch 2 sample-workspace shapes and isolated task fixtures. | worktree:docs/component-gallery/src/product/board-review/Review.tsx |

## Frontend demo

| Pattern | Kind | Screen | Variants | Guard and scope | Evidence |
|---|---|---|---|---|---|
| / | REDIRECT | SCR-BOARD-002 | — | 302 -> /boards/<seeded boardId>. | develop:frontend/demo/server.mjs |
| /boards/b-1 | REDIRECT | SCR-BOARD-002 | — | 302 -> /boards/<seeded boardId>; also matches /boards/b-1/* prefix preserving subpath. Previous SCR-BOARD-001 demo route /boards/b-1 was inaccurate and removed. | develop:frontend/demo/server.mjs |
| /workspaces/w-1/* | REDIRECT | SCR-WORK-001 | — | 302 -> /workspaces/<seeded workspaceId>/* preserving suffix. | develop:frontend/demo/server.mjs |
| /login | PAGE | SCR-AUTH-001 | — | Demo serves signed-out layout; no server auth (synthetic session for other routes). | develop:frontend/demo/server.mjs |
| /boards/:boardId | PAGE | SCR-BOARD-002 | — | SPA shell served by non-API GET fallback; fixture API supplies board data. | develop:frontend/demo/server.mjs |
| /api/* | API_FIXTURE | — | — | Fixture API. Known /api/v1/* handlers return local fixtures; unknown endpoints return 501 application/problem+json. No real backend/network calls. · Demo transport or server shell fallback has no logical screen of its own. | develop:frontend/demo/server.mjs |
| /ws (STOMP SEND /app/chat) | API_FIXTURE | — | — | Local WebSocket STOMP fixture on /ws; /app/chat returns local CHUNK/TASK_PROPOSAL frames, no LLM call leaves process. · Demo transport or server shell fallback has no logical screen of its own. | develop:frontend/demo/server.mjs |
| /* (non-API GET) | FALLBACK | — | — | Any non-API GET returns SPA shell HTML; static asset extensions served from demo dist. · Demo transport or server shell fallback has no logical screen of its own. | develop:frontend/demo/server.mjs |

## designReview

| Pattern | Kind | Screen | Variants | Guard and scope | Evidence |
|---|---|---|---|---|---|
| docs/design-review/* | EXTERNAL_REFERENCE | SCR-ALT-001 | — | Historical Direction A/B/C review prototypes; reference only, not active product route. | worktree:docs/design-review/README.md |

## Capability surface matrix

| ID | Capability | Backend | Prod FE | Frontend demo | Gallery | Prototype |
|---|---|---|---|---|---|---|
| CAP-AUTH-001 | Password authentication | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | PARTIAL · UNKNOWN | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-AUTH-002 | Registration and email verification | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-AUTH-003 | Password recovery | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-AUTH-004 | GitHub OAuth sign-in | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-AUTH-005 | MFA challenge | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-AUTH-006 | Session lifecycle and safe return-to | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-IDENT-001 | Account profile overview | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-IDENT-002 | Connected sign-in methods | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-IDENT-003 | MFA enrollment and recovery codes | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-IDENT-004 | Browser session management | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-IDENT-005 | Personal access tokens | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-IDENT-006 | Account deletion | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-WORK-001 | Workspace selection and creation | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-WORK-002 | Workspace settings lifecycle | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE | IMPLEMENTED · LOCAL_STATE |
| CAP-WORK-003 | Membership and invitations management | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-WORK-004 | Invitation acceptance | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-WORK-005 | GitHub repository onboarding | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-WORK-006 | Workspace chat webhook destinations | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-WORK-007 | Workspace audit log and export | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE | IMPLEMENTED · LOCAL_STATE |
| CAP-WORK-008 | Role-based access control | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | VISUAL_ONLY · FIXTURE | PARTIAL · LOCAL_STATE |
| CAP-WORK-009 | Workspace and board navigation | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-SHELL-001 | Application shell and responsive navigation | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-SHELL-002 | Global search and command palette | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-SHELL-003 | Theme and language preferences | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-SHELL-004 | Keyboard shortcuts | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-SHELL-005 | Error handling and resilience | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-DASH-001 | Workspace dashboard overview | PARTIAL · SERVER_MANAGED | NOT_IMPLEMENTED · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | VISUAL_ONLY · FIXTURE | IMPLEMENTED · LOCAL_STATE |
| CAP-DASH-002 | My tasks | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · FIXTURE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-DASH-003 | Board progress and insights | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-DASH-004 | Board presence and activity history | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · REALTIME_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-BOARD-001 | Board lifecycle and column management | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-BOARD-002 | Kanban board and drag/move | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · REALTIME_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | VISUAL_ONLY · FIXTURE | IMPLEMENTED · LOCAL_STATE |
| CAP-BOARD-003 | List view | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | VISUAL_ONLY · FIXTURE | IMPLEMENTED · LOCAL_STATE |
| CAP-BOARD-004 | Board filters and saved presets | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-BOARD-005 | Bulk actions and undo | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-BOARD-006 | Backlog and sprint operations | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-BOARD-007 | Timeline and calendar scheduling | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-BOARD-008 | Board analytics reports | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-BOARD-009 | Board automation, templates and recurring tasks | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | PARTIAL · FIXTURE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-BOARD-010 | Labels | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | PARTIAL · FIXTURE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-BOARD-011 | Custom fields | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-BOARD-012 | Board export | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-TASK-001 | Task create and edit fields | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | VISUAL_ONLY · FIXTURE | IMPLEMENTED · LOCAL_STATE |
| CAP-TASK-002 | Task detail modal | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-TASK-003 | Comments, mentions and reactions | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | VISUAL_ONLY · FIXTURE | IMPLEMENTED · LOCAL_STATE |
| CAP-TASK-004 | Checklist and watchers | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-TASK-005 | Task attachments | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-TASK-006 | Dependencies and estimation | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-TASK-007 | Task archive, restore and delete | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-TASK-008 | Task activity history | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-GITCI-001 | Task Git/PR/CI read model | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-GITCI-002 | Pipeline evidence and PR checks | IMPLEMENTED · SERVER_MANAGED | PARTIAL · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-GITCI-003 | CI failure clustering | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-GITCI-004 | GitHub webhook ingestion | IMPLEMENTED · SERVER_MANAGED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE |
| CAP-GITCI-005 | How a CI failure was solved | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-FAIL-001 | CI failure ownership and handoff | PARTIAL · SERVER_MANAGED | UNKNOWN · UNKNOWN | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-AI-001 | AI chat and project Q&A | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · REALTIME_CONNECTED | PARTIAL · FIXTURE | PARTIAL · LOCAL_STATE | IMPLEMENTED · LOCAL_STATE |
| CAP-AI-002 | AI task breakdown and proposal creation | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · REALTIME_CONNECTED | PARTIAL · FIXTURE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-AI-003 | AI task summary | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-AI-004 | AI board draft and creation | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-AI-005 | AI suggested fix and checklist proposal | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-MCP-001 | MCP server and PAT tools | IMPLEMENTED · SERVER_MANAGED | PARTIAL · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-NOTIF-001 | In-app notifications | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · REALTIME_CONNECTED | PARTIAL · FIXTURE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-NOTIF-002 | Notification preferences and mute | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | VISUAL_ONLY · FIXTURE | IMPLEMENTED · LOCAL_STATE |
| CAP-NOTIF-003 | Email notification delivery | IMPLEMENTED · SERVER_MANAGED | PARTIAL · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | UNKNOWN · UNKNOWN |
| CAP-NOTIF-004 | Chat webhook alerts | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-SEARCH-001 | Workspace task search | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-RT-001 | Board realtime synchronization | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · REALTIME_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-RT-002 | Board presence | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · REALTIME_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-RT-003 | Notification realtime sync | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · REALTIME_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-RT-004 | Chat streaming realtime | IMPLEMENTED · SERVER_MANAGED | IMPLEMENTED · REALTIME_CONNECTED | PARTIAL · FIXTURE | NOT_APPLICABLE · NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-A11Y-001 | Accessibility baseline | NOT_APPLICABLE · NOT_APPLICABLE | PARTIAL · UNKNOWN | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-I18N-001 | Internationalization (VI/EN) | NOT_APPLICABLE · NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-PLAT-001 | Five-service restricted release profile (T-085) | SPEC_ONLY · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | NOT_APPLICABLE · NOT_APPLICABLE | PARTIAL · UNKNOWN |
