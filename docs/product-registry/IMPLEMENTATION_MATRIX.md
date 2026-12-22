<!-- GENERATED FILE — do not edit tables by hand. Source: docs/product-registry/data/capabilities. Run: node docs/product-registry/scripts/generate.mjs -->
# Implementation Matrix

> Route and surface mapping. Every production route from `origin/develop:frontend/src/App.tsx` and every prototype route from `docs/component-gallery/src/product/routes.ts` + identity routes are mapped to a logical screen. `GALLERY`, `wireframes` and `design-review` are listed separately and are not product routes.

## Production routes (origin/develop @ 91d6d5c)

| Route | Screen | Guard / note | Screen name | Prod FE | Backend |
|---|---|---|---|---|---|
| /login | SCR-AUTH-001 | guest gate | Sign in | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /register | SCR-AUTH-002 | guest gate | Register | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /oauth/github/callback | SCR-AUTH-003 | public callback/link | GitHub OAuth callback | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /verify-email | SCR-AUTH-004 | public callback/link | Verify email | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /forgot-password | SCR-AUTH-005 | public | Forgot password | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /reset-password | SCR-AUTH-006 | public callback/link | Reset password | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /invitations/accept | SCR-WORK-008 | public, token held in memory | Invitation accept | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /workspaces | SCR-WORK-001 | RequireAuth | Workspace selection | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /workspaces/new | SCR-WORK-002 | RequireAuth | Create workspace | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /workspaces/:workspaceId/members | SCR-WORK-003 | RequireAuth | Workspace members | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /workspaces/:workspaceId/settings | SCR-WORK-004 | RequireAuth, added on develop after prototype fork | Workspace settings | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /workspaces/:workspaceId/audit-logs | SCR-WORK-005 | RequireAuth, added on develop after prototype fork | Workspace audit logs | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /account | SCR-ACCT-001 | RequireAuth | Account | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /boards | SCR-BOARD-001 | RequireAuth; BoardPage initialView=list | Boards index / chooser | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /boards/:boardId | SCR-BOARD-002 | RequireAuth; BoardPage initialView=list (Kanban/List/Timeline/Calendar switcher) | Board workspace (Kanban, List, Timeline, Calendar) | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /boards/:boardId/backlog | SCR-BOARD-003 | RequireAuth; BacklogSprintPage | Backlog and Sprint | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /boards/:boardId/reports | SCR-BOARD-004 | RequireAuth; BoardReportsPage | Board reports | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /boards/:boardId/automation | SCR-BOARD-005 | RequireAuth; BoardAutomationPage | Board automation | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /workspaces/:workspaceId/repositories | SCR-WORK-006 | RequireAuth | Repository connections | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /workspaces/:workspaceId/webhooks | SCR-WORK-007 | RequireAuth | Workspace webhook settings | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| /my-tasks | SCR-BOARD-006 | RequireAuth | My tasks | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · API_CONNECTED |
| * | SCR-SHELL-003 | Navigate DEFAULT_AFTER_LOGIN (/workspaces) | Error boundary and route fallback | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE · NOT_APPLICABLE |

Wildcard and non-route surfaces as noted in audit 02: modals, overlays and tabs are counted at capability/screen level, not as additional routes. GlobalSearch floats when signed-in user is outside workspace shell paths; ChatPanel lazy panel is mounted for signed-in users.

## Product prototype routes (worktree @ a20a597 + uncommitted batch 1/1.5 changes)

| Route (prefix #product/) | Screen | Variant / note | Prototype status |
|---|---|---|---|
| #product/dashboard | SCR-DASH-001 | page + task/<id> dialog | IMPLEMENTED · LOCAL_STATE |
| #product/board | SCR-BOARD-002 | sample board Platform + task/<id> | PARTIAL · LOCAL_STATE |
| #product/mobile/board | SCR-BOARD-002 | empty scope variant | PARTIAL · LOCAL_STATE |
| #product/studio/board | SCR-BOARD-002 | empty scope variant | PARTIAL · LOCAL_STATE |
| #product/first-board | SCR-BOARD-002 | new board variant (redirects to boards if absent) | PARTIAL · LOCAL_STATE |
| #product/backlog | SCR-BOARD-003 | TableSection list + task/<id> | PARTIAL · LOCAL_STATE |
| #product/calendar | SCR-BOARD-002 | Kibo month calendar + task/<id> | PARTIAL · LOCAL_STATE |
| #product/sprint | SCR-BOARD-003 | SprintReview B + task/<id> | PARTIAL · LOCAL_STATE |
| #product/triage | SCR-GITCI-001 | Runs list; optional /<pr> detail | IMPLEMENTED · LOCAL_STATE |
| #product/triage/<pr> | SCR-GITCI-002 | PR 142 failed journey / 138,139 passed detail | IMPLEMENTED · LOCAL_STATE |
| #product/notifications | SCR-NOTIF-002 | inbox; task links open detail | IMPLEMENTED · LOCAL_STATE |
| #product/settings | SCR-WORK-007 | 4 tabs: channels, members, repos, preferences | PARTIAL · LOCAL_STATE |
| #product/login | SCR-AUTH-001 | identity gate | IMPLEMENTED · LOCAL_STATE |
| #product/register | SCR-AUTH-002 | identity gate | IMPLEMENTED · LOCAL_STATE |
| #product/oauth/github/callback | SCR-AUTH-003 | identity gate | IMPLEMENTED · LOCAL_STATE |
| #product/verify-email | SCR-AUTH-004 | identity gate | IMPLEMENTED · LOCAL_STATE |
| #product/forgot-password | SCR-AUTH-005 | identity gate | IMPLEMENTED · LOCAL_STATE |
| #product/reset-password | SCR-AUTH-006 | identity gate | IMPLEMENTED · LOCAL_STATE |
| #product/mfa | SCR-AUTH-007 | step state, not production route | IMPLEMENTED · LOCAL_STATE |
| #product/invitations/accept | SCR-WORK-008 | public invitation gate | IMPLEMENTED · LOCAL_STATE |
| #product/workspaces | SCR-WORK-001 | identity onboarding | IMPLEMENTED · LOCAL_STATE |
| #product/workspaces/new | SCR-WORK-002 | identity onboarding | IMPLEMENTED · LOCAL_STATE |
| #product/boards | SCR-BOARD-001 | workspace board chooser | IMPLEMENTED · LOCAL_STATE |
| #product/account | SCR-ACCT-001 | account sections + dialogs | IMPLEMENTED · LOCAL_STATE |
| #product/<page>/task/<id> | SCR-BOARD-007 | detail deep link over source page; invalid reverts with toast | PARTIAL · LOCAL_STATE |
| #product/<unknown> | SCR-SHELL-003 | fallback to dashboard with toast | PARTIAL · LOCAL_STATE |

Routes documented as state, not URL: `mfa` (step inside /login or OAuth callback), `first-board` (temporary destination after board creation), and detail deep link `#product/<page>/task/<taskId>`.

## Frontend local demo (origin/develop frontend/demo)

| Route / behavior | Screen | Note |
|---|---|---|
| /login | SCR-AUTH-001 | Signed-out layout only; no live account administration |
| /boards/b-1 and /boards/<boardId> | SCR-BOARD-002 | Synthetic workspace/board, fixture tasks, checklist, notifications, chat STOMP fixture; unimplemented API returns 501 |
| / (redirect) | SCR-BOARD-002 | Redirects to /boards/<boardId> or /boards/b-1 |
| /workspaces/w-1/* (redirect) | SCR-WORK-001 | Redirects to seeded workspace UUID |

## Capability surface matrix

| ID | Capability | Backend | Prod FE | Frontend demo | Gallery | Prototype |
|---|---|---|---|---|---|---|
| CAP-AUTH-001 | Password authentication | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | PARTIAL | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-AUTH-002 | Registration and email verification | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-AUTH-003 | Password recovery | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-AUTH-004 | GitHub OAuth sign-in | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-AUTH-005 | MFA challenge | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-AUTH-006 | Session lifecycle and safe return-to | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-IDENT-001 | Account profile overview | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-IDENT-002 | Connected sign-in methods | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-IDENT-003 | MFA enrollment and recovery codes | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-IDENT-004 | Browser session management | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-IDENT-005 | Personal access tokens | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-IDENT-006 | Account deletion | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-WORK-001 | Workspace selection and creation | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-WORK-002 | Workspace settings lifecycle | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | NOT_IMPLEMENTED · NOT_APPLICABLE |
| CAP-WORK-003 | Membership and invitations management | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-WORK-004 | Invitation acceptance | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-WORK-005 | GitHub repository onboarding | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-WORK-006 | Workspace chat webhook destinations | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-WORK-007 | Workspace audit log and export | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | NOT_IMPLEMENTED · NOT_APPLICABLE |
| CAP-WORK-008 | Role-based access control | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-WORK-009 | Workspace and board navigation | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-SHELL-001 | Application shell and responsive navigation | NOT_APPLICABLE | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-SHELL-002 | Global search and command palette | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-SHELL-003 | Theme and language preferences | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-SHELL-004 | Keyboard shortcuts | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-SHELL-005 | Error handling and resilience | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-DASH-001 | Workspace dashboard overview | PARTIAL | NOT_IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-DASH-002 | My tasks | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | IMPLEMENTED · FIXTURE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-DASH-003 | Board progress and insights | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-DASH-004 | Board presence and activity history | IMPLEMENTED | IMPLEMENTED · REALTIME_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-BOARD-001 | Board lifecycle and column management | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-BOARD-002 | Kanban board and drag/move | IMPLEMENTED | IMPLEMENTED · REALTIME_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-BOARD-003 | List view | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-BOARD-004 | Board filters and saved presets | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-BOARD-005 | Bulk actions and undo | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | NOT_IMPLEMENTED · NOT_APPLICABLE |
| CAP-BOARD-006 | Backlog and sprint operations | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-BOARD-007 | Timeline and calendar scheduling | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-BOARD-008 | Board analytics reports | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | NOT_IMPLEMENTED · NOT_APPLICABLE |
| CAP-BOARD-009 | Board automation, templates and recurring tasks | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | PARTIAL · FIXTURE | NOT_APPLICABLE | NOT_IMPLEMENTED · NOT_APPLICABLE |
| CAP-BOARD-010 | Labels | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | PARTIAL · FIXTURE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-BOARD-011 | Custom fields | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | NOT_IMPLEMENTED · NOT_APPLICABLE |
| CAP-BOARD-012 | Board export | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | NOT_IMPLEMENTED · NOT_APPLICABLE |
| CAP-TASK-001 | Task create and edit fields | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-TASK-002 | Task detail modal | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-TASK-003 | Comments, mentions and reactions | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-TASK-004 | Checklist and watchers | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-TASK-005 | Task attachments | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | NOT_IMPLEMENTED · NOT_APPLICABLE |
| CAP-TASK-006 | Dependencies and estimation | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | NOT_IMPLEMENTED · NOT_APPLICABLE |
| CAP-TASK-007 | Task archive, restore and delete | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-TASK-008 | Task activity history | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-GITCI-001 | Task Git/PR/CI read model | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-GITCI-002 | Pipeline evidence and PR checks | IMPLEMENTED | PARTIAL · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-GITCI-003 | CI failure clustering | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | NOT_IMPLEMENTED · NOT_APPLICABLE |
| CAP-GITCI-004 | GitHub webhook ingestion | IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | NOT_APPLICABLE | NOT_APPLICABLE |
| CAP-FAIL-001 | CI failure ownership and handoff | PARTIAL | NOT_IMPLEMENTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-AI-001 | AI chat and project Q&A | IMPLEMENTED | IMPLEMENTED · REALTIME_CONNECTED | PARTIAL · FIXTURE | PARTIAL · LOCAL_STATE | NOT_IMPLEMENTED · NOT_APPLICABLE |
| CAP-AI-002 | AI task breakdown and proposal creation | IMPLEMENTED | IMPLEMENTED · REALTIME_CONNECTED | PARTIAL · FIXTURE | NOT_APPLICABLE | NOT_IMPLEMENTED · NOT_APPLICABLE |
| CAP-AI-003 | AI task summary | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-AI-004 | AI board draft and creation | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | NOT_IMPLEMENTED · NOT_APPLICABLE |
| CAP-AI-005 | AI suggested fix and checklist proposal | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-MCP-001 | MCP server and PAT tools | IMPLEMENTED | PARTIAL · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-NOTIF-001 | In-app notifications | IMPLEMENTED | IMPLEMENTED · REALTIME_CONNECTED | PARTIAL · FIXTURE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-NOTIF-002 | Notification preferences and mute | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-NOTIF-003 | Email notification delivery | IMPLEMENTED | PARTIAL · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | NOT_IMPLEMENTED · NOT_APPLICABLE |
| CAP-NOTIF-004 | Chat webhook alerts | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-SEARCH-001 | Workspace task search | IMPLEMENTED | IMPLEMENTED · API_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE |
| CAP-RT-001 | Board realtime synchronization | IMPLEMENTED | IMPLEMENTED · REALTIME_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-RT-002 | Board presence | IMPLEMENTED | IMPLEMENTED · REALTIME_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-RT-003 | Notification realtime sync | IMPLEMENTED | IMPLEMENTED · REALTIME_CONNECTED | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-RT-004 | Chat streaming realtime | IMPLEMENTED | IMPLEMENTED · REALTIME_CONNECTED | PARTIAL · FIXTURE | NOT_APPLICABLE | NOT_IMPLEMENTED · NOT_APPLICABLE |
| CAP-A11Y-001 | Accessibility baseline | NOT_APPLICABLE | PARTIAL | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-I18N-001 | Internationalization (VI/EN) | NOT_APPLICABLE | IMPLEMENTED · LOCAL_STATE | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL · LOCAL_STATE |
| CAP-PLAT-001 | Five-service restricted release profile (T-085) | SPEC_ONLY | NOT_APPLICABLE | NOT_APPLICABLE | NOT_APPLICABLE | PARTIAL |

## Surfaces excluded from product route counting

| Surface | Evidence | Why excluded |
|---|---|---|
| Component Gallery routes `#board`, `#dashboard`, `#flow/*`, `#compare/*`, `#shadcn/kibo/ai/table/feedback/mantine/overview` | docs/component-gallery/src/App.tsx | Isolated components and variants; see SCR-ALT-002 |
| Design review `?v=a/b/c` | docs/design-review/index.html, app.js | Historical direction mock; only C is selected, see DEC-001/020 |
| Wireframes preview (41 frames) | docs/wireframes/devflow-wireframe-preview/index.html | Historical reference only (DEC-019); stale MISSING frames |
