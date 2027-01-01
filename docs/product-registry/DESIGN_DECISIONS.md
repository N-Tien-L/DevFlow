<!-- GENERATED FILE — do not edit tables by hand. Source: docs/product-registry/data/decisions. Run: node docs/product-registry/scripts/generate.mjs -->
# Design Decisions Registry

> 30 recorded design decisions. `APPROVED` is only assigned with explicit approval evidence. `NEEDS_REVIEW` marks decisions with source drift or missing owner confirmation; `SUPERSEDED` links to the selected decision. Design drift discovered against approved decisions is marked **DESIGN_DRIFT** and also tracked as gaps (GAP-059, GAP-060).

## Decision summary

| ID | Scope | Decision | Status | Superseded by | Affected screens | Drift? |
|---|---|---|---|---|---|---|
| DEC-001 | Overall product visual direction | Choose Direction C hybrid (sidebar A + B voice/list/illustration) | APPROVED | — | SCR-SHELL-001, SCR-AUTH-001, SCR-SHELL-003, SCR-AUTH-003, SCR-AUTH-004, SCR-AUTH-005, SCR-AUTH-006, SCR-AUTH-007, SCR-WORK-008, SCR-WORK-002, SCR-BOARD-005, SCR-BOARD-009, SCR-BOARD-013, SCR-BOARD-014, SCR-BOARD-015, SCR-BOARD-016, SCR-ALT-001 | YES |
| DEC-002 | Login and register illustration | Restore Direction B branch illustration in auth layout | APPROVED | — | SCR-AUTH-001, SCR-AUTH-002, SCR-ALT-001 | YES |
| DEC-003 | Application shell and sidebar | Sidebar navigation from Direction A with workspace/board switchers | APPROVED | — | SCR-SHELL-001, SCR-SHELL-002, SCR-AI-002, SCR-WORK-001, SCR-BOARD-002, SCR-ALT-001 | YES |
| DEC-004 | Dashboard overview | Choose Direction C hybrid workspace dashboard | APPROVED | — | SCR-DASH-001, SCR-BOARD-006, SCR-BOARD-001, SCR-BOARD-004, SCR-ALT-001 | YES |
| DEC-005 | Kanban board layout | Choose Kanban A (card due date, menu move) | APPROVED | — | SCR-BOARD-002, SCR-BOARD-011, SCR-BOARD-012 | YES |
| DEC-006 | Task detail layout | Choose Task Detail A (original single column header) | SUPERSEDED | DEC-027 | SCR-BOARD-007, SCR-BOARD-008 | YES |
| DEC-007 | List/backlog view layout | Choose Backlog/List A full-column table | APPROVED | — | SCR-BOARD-002, SCR-BOARD-003, SCR-BOARD-001 | YES |
| DEC-008 | Calendar and sprint planning layouts | Choose Calendar month A and Sprint Timeline B (fit sprint) | APPROVED | — | SCR-BOARD-002, SCR-BOARD-003 | YES |
| DEC-009 | AI triage & CI detail layout | Keep CI and failure owner side by side; full-width AI block below | APPROVED | — | SCR-GITCI-001, SCR-GITCI-002, SCR-BOARD-007, SCR-GITCI-003 | YES |
| DEC-010 | Notification layout | Keep notification list and reader split; narrow opens content under selected row | APPROVED | — | SCR-NOTIF-001, SCR-NOTIF-002 | YES |
| DEC-011 | Settings navigation layout | Shared settings frame with personal and workspace sections separated | APPROVED | — | SCR-WORK-003, SCR-WORK-006, SCR-WORK-007, SCR-NOTIF-003, SCR-ACCT-001, SCR-ACCT-002, SCR-WORK-004, SCR-WORK-005 | YES |
| DEC-012 | Design tokens and typography | Warm Manrope/terracotta token system (--df-*) | APPROVED | — | SCR-SHELL-001, SCR-AUTH-001, SCR-BOARD-002, SCR-ALT-002 | YES |
| DEC-013 | Component library and migration strategy | Use shared primitives (UiPrimitives + shadcn/Radix wrappers), Kibo reference, optional TanStack/Mantine/DnD decisions by slice | APPROVED | — | SCR-ALT-002, SCR-SHELL-001, SCR-BOARD-002, SCR-BOARD-010 | YES |
| DEC-014 | Prototype entry point and demo controls | Unified Gallery → Prototype → Production workflow | APPROVED | — | SCR-SHELL-001, SCR-DASH-001, SCR-ALT-002 | YES |
| DEC-015 | CI failure ownership model | Proposal: separate CI failure ownership from task assignee (claim/help/handoff) | APPROVED | — | SCR-GITCI-001, SCR-GITCI-002 | YES |
| DEC-016 | AI chat entry and placement | Use production ChatPanel for Q&A/breakdown; prototype Triage AI is not chat | APPROVED | — | SCR-AI-001, SCR-GITCI-001 | YES |
| DEC-017 | Auth responsive illustration behavior | Responsive auth illustration: strip on small screens, side panel on desktop | APPROVED | — | SCR-AUTH-001, SCR-AUTH-002 | YES |
| DEC-018 | Design system token/status color parity | Semantic status and chart tokens across both themes | APPROVED | — | SCR-SHELL-001, SCR-BOARD-002 | YES |
| DEC-019 | Wireframes and design-review alternatives authority | Wireframes/design-review alternatives are historical references unless explicit approval | NEEDS_REVIEW | — | SCR-ALT-001 | YES |
| DEC-020 | Direction A/B alternatives | Keep Direction A and B design-review prototypes as historical comparison | SUPERSEDED | DEC-001 | SCR-ALT-001, SCR-ALT-002, SCR-BOARD-007 | no |
| DEC-021 | T-085 five-service restricted release | Owner approved restricted hosted demo first with general production behind a separate gate | PROPOSED | — | — | YES |
| DEC-022 | Kanban drag-and-drop dependency | Production keeps @dnd-kit/react; gallery Kibo Kanban uses @dnd-kit/core | APPROVED | — | SCR-BOARD-002, SCR-ALT-002 | YES |
| DEC-023 | Prototype task title and comment validation limits | Prototype task title maxLength 160 / comments 1500 diverges from production 255 / 5000 | APPROVED | — | SCR-BOARD-007, SCR-ALT-002 | YES |
| DEC-024 | Workspace Preview | Apply approved workspace settings and audit UI | APPROVED | — | SCR-WORK-004, SCR-WORK-005 | YES |
| DEC-025 | Batch 3 Gallery review | Integrate Batch 3 in the existing Product Prototype | APPROVED | — | SCR-BOARD-006, SCR-BOARD-002, SCR-BOARD-007, SCR-BOARD-011, SCR-BOARD-012 | YES |
| DEC-026 | Prototype features without a backend | Keep four prototype features hidden and drop two | APPROVED | — | SCR-NOTIF-002 | no |
| DEC-027 | Task detail layout and CI failure flow | Task data on top, then tabs AI, Comments, Git and CI, Activity | APPROVED | — | SCR-BOARD-007, SCR-BOARD-008, SCR-GITCI-001 | YES |
| DEC-028 | Project questions in the assistant panel | Ask the project answers with tasks and conditions | APPROVED | — | SCR-AI-001 | YES |
| DEC-029 | The assistant panel opened from a task | One panel with the scopes task, board and workspace | APPROVED | — | SCR-AI-001 | YES |
| DEC-030 | Planning work with AI | One table to review a plan before anything is created | APPROVED | — | SCR-AI-001 | YES |

## Decision records

### DEC-001 · Choose Direction C hybrid (sidebar A + B voice/list/illustration)

- **Scope:** Overall product visual direction
- **Status:** APPROVED
- **Selected design:** Warm Manrope/terracotta Direction C with sidebar from A and typography/list/auth illustration from B; responsive shell and consistent public/private pages.
- **Alternatives:** Direction A Geist teal/charcoal; Direction B Manrope terracotta paper top nav
- **Approval evidence:** worktree:docs/design-review/README.md (Hướng đã chọn là C); develop:openspec/changes/devflow-redesign-c/proposal.md (owner approved direction C); worktree:docs/component-gallery/audit/01-EXECUTIVE_SUMMARY.md (Direction C remains base)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/index.css, develop:frontend/src/components/layout/WorkspaceShell.tsx
  - prototype: worktree:docs/component-gallery/src/product/shell/index.tsx
  - gallery: worktree:docs/component-gallery/src/theme.tsx
- **Affected screens:** SCR-SHELL-001, SCR-AUTH-001, SCR-SHELL-003, SCR-AUTH-003, SCR-AUTH-004, SCR-AUTH-005, SCR-AUTH-006, SCR-AUTH-007, SCR-WORK-008, SCR-WORK-002, SCR-BOARD-005, SCR-BOARD-009, SCR-BOARD-013, SCR-BOARD-014, SCR-BOARD-015, SCR-BOARD-016, SCR-ALT-001
- **Affected components:** WorkspaceShell, ProductShell, AuthLayout, AuthCard, ThemeProvider
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** Production and prototype differ in navigation IA and some auth responsive behavior; see DEC-017
- **Evidence:** worktree:docs/design-review/README.md, develop:openspec/changes/devflow-redesign-c/design.md
- **Notes:** Direction C is the agreed visual baseline; alternative A/B remain historical.

### DEC-002 · Restore Direction B branch illustration in auth layout

- **Scope:** Login and register illustration
- **Status:** APPROVED
- **Selected design:** Branch illustration panel displayed in AuthLayout/AuthCard for login and register (desktop split; production shows a shallow top strip on mobile).
- **Alternatives:** Plain centered auth card (batch 1 initial gallery card); No illustration
- **Approval evidence:** worktree:docs/design-review/README.md (dùng đăng nhập của B); worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md (Restore layout not new flow)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/pages/LoginPage.tsx, develop:frontend/src/pages/RegisterPage.tsx, develop:frontend/src/components/auth/AuthLayout.tsx
  - prototype: worktree:docs/component-gallery/src/product/auth/controls.tsx
- **Affected screens:** SCR-AUTH-001, SCR-AUTH-002, SCR-ALT-001
- **Affected components:** AuthLayout, AuthCard, BranchIllustration
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** Production renders BranchIllustration on mobile as h-28 top strip; the prototype shows the same strip inside its card (see DEC-017)
- **Evidence:** develop:frontend/src/components/auth/AuthLayout.tsx, worktree:docs/component-gallery/src/product/auth/controls.tsx
- **Notes:** Design direction approved; responsive parity unconfirmed.

### DEC-003 · Sidebar navigation from Direction A with workspace/board switchers

- **Scope:** Application shell and sidebar
- **Status:** APPROVED
- **Selected design:** Desktop sidebar with workspace and board switchers, grouped primary navigation, mobile drawer; header utilities for search/notifications/profile/theme/language.
- **Alternatives:** Top horizontal navigation (Direction B)
- **Approval evidence:** worktree:docs/design-review/README.md (dùng thanh bên của A); develop:openspec/changes/devflow-redesign-c/design.md (responsive sidebar)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/components/layout/WorkspaceShell.tsx
  - prototype: worktree:docs/component-gallery/src/product/shell/index.tsx, worktree:docs/component-gallery/src/product/shell/navigation.tsx
- **Affected screens:** SCR-SHELL-001, SCR-SHELL-002, SCR-AI-002, SCR-WORK-001, SCR-BOARD-002, SCR-ALT-001
- **Affected components:** WorkspaceShell, ProductShell, SidebarNavigation, PersonalMenu, CommandSearch, NotificationBell
- **Drift assessment:** SOURCE_CONFIRMED
- **Known deviations:** Prototype groups pages Work/Planning/Operations with fixed fixture switchers; production rail uses Workspace/My tasks/Boards/Members/Repositories and board subnav; profile is bottom link in production vs dropdown in prototype
- **Evidence:** develop:frontend/src/components/layout/WorkspaceShell.tsx, worktree:docs/component-gallery/src/product/shell/navigation.tsx
- **Notes:** Visual concept approved; production IA may need alignment with prototype design during migration.

### DEC-004 · Choose Direction C hybrid workspace dashboard

- **Scope:** Dashboard overview
- **Status:** APPROVED
- **Selected design:** Dashboard C hybrid: persona switch (developer/team lead), personal work + due today, team sprint breakdown, CI incident, review queue, activity, pin/hide widgets.
- **Alternatives:** Dashboard A; Dashboard B; Production split pages (/my-tasks + board reports)
- **Approval evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md (Đã chốt C · Hybrid làm mặc định cho Tổng quan workspace); worktree:docs/component-gallery/audit/01-EXECUTIVE_SUMMARY.md (Giữ Dashboard C)
- **Current implementation:**
  - gallery: worktree:docs/component-gallery/src/sections/Dashboard.tsx, worktree:docs/component-gallery/src/sections/DashboardViews.tsx
  - prototype: worktree:docs/component-gallery/src/sections/DashboardViews.tsx
  - productionFrontend: —
- **Affected screens:** SCR-DASH-001, SCR-BOARD-006, SCR-BOARD-001, SCR-BOARD-004, SCR-ALT-001
- **Affected components:** DashboardViews, WorkList, WorkRow, Incident, DashboardChart
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** Not implemented in production frontend; no dashboard route; data scope/review queue/prefs unresolved (GAP-051/052)
- **Evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md, worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md
- **Notes:** Approved layout, implementation only in prototype/gallery.

### DEC-005 · Choose Kanban A (card due date, menu move)

- **Scope:** Kanban board layout
- **Status:** APPROVED
- **Selected design:** Kibo-style cards with due date, avatar, labels; whole-card open except controls; menu/column select and drag.
- **Alternatives:** Kanban B quick-move layout
- **Approval evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md (Chọn A · giao diện Kibo, driver @dnd-kit/react hiện có)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/components/board/BoardColumnView.tsx, develop:frontend/src/components/board/TaskCard.tsx
  - prototype: worktree:docs/component-gallery/src/components/kibo-ui/kanban/index.tsx, worktree:docs/component-gallery/src/Board.tsx
  - gallery: worktree:docs/component-gallery/src/Board.tsx
- **Affected screens:** SCR-BOARD-002, SCR-BOARD-011, SCR-BOARD-012
- **Affected components:** BoardColumnView, TaskCard, Kanban board, Board
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** Prototype uses @dnd-kit/core while production uses @dnd-kit/react (DEC-022); production has WIP/version/undo not in prototype
- **Evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md
- **Notes:** Layout A approved; migration must preserve production behavior.

### DEC-006 · Choose Task Detail A (original single column header)

- **Scope:** Task detail layout
- **Status:** SUPERSEDED (superseded by DEC-027)
- **Selected design:** Task detail modal with full-width header/summary then discussion, checklist/PR/AI sections; split B remains comparison only.
- **Alternatives:** Task detail B split panes
- **Approval evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md (Đã chốt Task detail A); worktree:docs/component-gallery/FRONTEND_MIGRATION_PLAN.md (Task Detail đã chốt bản gốc A)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/components/board/TaskDetailModal.tsx
  - prototype: worktree:docs/component-gallery/src/sections/TaskDetail.tsx, worktree:docs/component-gallery/src/product/workflows/index.tsx
- **Affected screens:** SCR-BOARD-007, SCR-BOARD-008
- **Affected components:** TaskDetailModal, TaskDetail, Detail
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** Prototype sample detail much narrower than production modal; title limit 160 vs production 255 (GAP-060)
- **Evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md, develop:frontend/src/components/board/TaskDetailModal.tsx
- **Notes:** Layout A approved.

### DEC-007 · Choose Backlog/List A full-column table

- **Scope:** List/backlog view layout
- **Status:** APPROVED
- **Selected design:** HTML table with ID pinned, all columns, sorting/search/column visibility/row selection, production default List view.
- **Alternatives:** Table B priority-first
- **Approval evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md (Chọn A · HTML table); worktree:docs/component-gallery/FRONTEND_MIGRATION_PLAN.md (Giữ List mặc định)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/components/board/BoardListView.tsx
  - prototype: worktree:docs/component-gallery/src/sections/TableSection.tsx
- **Affected screens:** SCR-BOARD-002, SCR-BOARD-003, SCR-BOARD-001
- **Affected components:** BoardListView, TableSection
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** Prototype table lacks bulk toolbar/preview/export; production List has them; production uses HTML/UiPrimitives vs gallery TanStack demo
- **Evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md, develop:frontend/src/App.tsx
- **Notes:** B remains a sortable preset idea.

### DEC-008 · Choose Calendar month A and Sprint Timeline B (fit sprint)

- **Scope:** Calendar and sprint planning layouts
- **Status:** APPROVED
- **Selected design:** Month grid with selected day list (desktop side-by-side, mobile below); Sprint B 15-day fit-sprint rows with A/B comparison retained in gallery.
- **Alternatives:** Calendar B five-day agenda; Sprint A monthly Gantt
- **Approval evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md (Đã chốt Calendar; Đã chốt tiến độ B); worktree:docs/component-gallery/FRONTEND_MIGRATION_PLAN.md
- **Current implementation:**
  - productionFrontend: develop:frontend/src/components/board/BoardCalendarView.tsx, develop:frontend/src/components/board/BoardTimelineView.tsx, develop:frontend/src/pages/BacklogSprintPage.tsx
  - prototype: worktree:docs/component-gallery/src/sections/KiboCalendar.tsx, worktree:docs/component-gallery/src/sections/SprintReview.tsx
- **Affected screens:** SCR-BOARD-002, SCR-BOARD-003
- **Affected components:** BoardCalendarView, BoardTimelineView, KiboCalendar, SprintReview
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** Prototype Sprint page is static review B; production sprint lifecycle/backlog page differs; Calendar/Timeline edit interactions differ
- **Evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md
- **Notes:** Calendar month approved; week/Timeline editing parity pending.

### DEC-009 · Keep CI and failure owner side by side; full-width AI block below

- **Scope:** AI triage & CI detail layout
- **Status:** APPROVED
- **Selected design:** Triage page with failed runs default, PR detail pipeline evidence, owner next to CI when wide, diagnosis/diff left + checklist/copy right; failure ownership separate proposal.
- **Alternatives:** Task-only AI fix panel (production current)
- **Approval evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md (Phân tích AI · đã chốt bố cục)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/components/board/TaskAiFixSection.tsx, develop:frontend/src/components/board/TaskPullRequestPanel.tsx, develop:frontend/src/components/board/CiFailureClustersPanel.tsx
  - prototype: worktree:docs/component-gallery/src/sections/Triage.tsx, worktree:docs/component-gallery/src/product/workflows/Runs.tsx, worktree:docs/component-gallery/src/sections/FailureOwner.tsx
- **Affected screens:** SCR-GITCI-001, SCR-GITCI-002, SCR-BOARD-007, SCR-GITCI-003
- **Affected components:** Triage, Runs, FailureOwner, TaskAiFixSection, PipelineEvidence
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** No production triage route; failure owner mock has no API; owner vs CI position test failure triage-matrix is legacy GAP-055
- **Evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md, worktree:docs/component-gallery/FAILURE_OWNERSHIP.md
- **Notes:** Layout approved; failure ownership is separate proposed capability.

### DEC-010 · Keep notification list and reader split; narrow opens content under selected row

- **Scope:** Notification layout
- **Status:** APPROVED
- **Selected design:** Inbox list + reading pane on wide; inline preview under selected row on narrow; mark read/all and mute task use API; mark unread dropped (DEC-026).
- **Alternatives:** Bell dropdown only (production current)
- **Approval evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md (Thông báo · đã chốt bố cục)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/components/notification/NotificationDropdown.tsx, develop:frontend/src/components/notification/NotificationMuteMenu.tsx
  - prototype: worktree:docs/component-gallery/src/sections/Inbox.tsx, worktree:docs/component-gallery/src/product/shell/quick-actions.tsx
- **Affected screens:** SCR-NOTIF-001, SCR-NOTIF-002
- **Affected components:** Inbox, NotificationDropdown, NotificationBell, NotificationMuteMenu
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** Production has no inbox page; prototype mark-unread/pin/seen not supported by API (GAP-048)
- **Evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md
- **Notes:** Approved layout; production integration needs contract alignment.

### DEC-011 · Shared settings frame with personal and workspace sections separated

- **Scope:** Settings navigation layout
- **Status:** APPROVED
- **Selected design:** Wide screen side navigation, narrow 2-column category grid; keep CI Channels, Members, GitHub Repos and personal Notifications; role display and sensitive confirmations.
- **Alternatives:** Separate production pages with independent headers (current production)
- **Approval evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md (Cài đặt · đã chốt bố cục)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/components/account/SettingsPage.tsx, develop:frontend/src/pages/WorkspaceWebhookSettingsPage.tsx, develop:frontend/src/pages/WorkspaceManagementPage.tsx, develop:frontend/src/pages/RepositoryConnectionsPage.tsx
  - prototype: worktree:docs/component-gallery/src/sections/WorkspaceSettings.tsx
- **Affected screens:** SCR-WORK-003, SCR-WORK-006, SCR-WORK-007, SCR-NOTIF-003, SCR-ACCT-001, SCR-ACCT-002, SCR-WORK-004, SCR-WORK-005
- **Affected components:** WorkspaceSettings, SettingsPage, NotificationSettingsSection
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** Production workspace settings and audit log pages added later have no prototype design; prototype only owner/member role not ADMIN; prototype preferences mixed under Settings despite personal scope
- **Evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md
- **Notes:** Layout approved for four prototype tabs; workspace lifecycle/audit UI reuse production until designed.

### DEC-012 · Warm Manrope/terracotta token system (--df-*)

- **Scope:** Design tokens and typography
- **Status:** APPROVED
- **Selected design:** Manrope variable self-hosted, warm neutral canvas/surface/ink + terracotta brand, semantic roles, light/dark values shared between production and gallery.
- **Alternatives:** Geist teal/charcoal Direction A palette
- **Approval evidence:** worktree:docs/design-review/README.md#L14 (Direction C explicitly keeps Direction B identity (table identifies Manrope and cam đất).)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/index.css
  - gallery: worktree:docs/component-gallery/src/index.css, worktree:docs/component-gallery/src/theme.tsx
- **Affected screens:** SCR-SHELL-001, SCR-AUTH-001, SCR-BOARD-002, SCR-ALT-002
- **Affected components:** ThemeProvider, index.css
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** Prototype mirrors --df-* values but adds shadcn semantic tokens and uses @dnd-kit/core/TanStack/Mantine deps; production remaps slate/indigo utilities; status token values in DESIGN_SYSTEM not all present as CSS variables (success/warning/destructive added in gallery only?)
- **Evidence:** develop:frontend/src/index.css, worktree:docs/component-gallery/src/index.css
- **Notes:** Token values match for shared --df-*; verify success/warning/destructive tokens during migration. Direction C approval covers the typography and color direction. Exact semantic tokens and implementation are still subject to DEC-018.

### DEC-013 · Use shared primitives (UiPrimitives + shadcn/Radix wrappers), Kibo reference, optional TanStack/Mantine/DnD decisions by slice

- **Scope:** Component library and migration strategy
- **Status:** APPROVED
- **Selected design:** Keep app stack React/Router/Tailwind/Zustand/STOMP/i18n/@dnd-kit/react; adopt gallery markup/tokens per slice; shadcn/Radix overlay wrappers when needed; Kibo as reference; TanStack/Mantine/date picker only via separate PRs with measured budget.
- **Alternatives:** Adopt Mantine provider globally; Adopt Kibo/Gantt wholesale; Keep prototype gallery deps
- **Approval evidence:** worktree:docs/product-registry/OWNER_APPROVALS.md (2026-12-23 PR-0 owner approval of DEC-013 only. Scoped source verification recorded separately after #121.)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/components/common/UiPrimitives.tsx
  - gallery: worktree:docs/component-gallery/package.json, worktree:docs/component-gallery/src/components/ui
- **Affected screens:** SCR-ALT-002, SCR-SHELL-001, SCR-BOARD-002, SCR-BOARD-010
- **Affected components:** UiPrimitives, shadcn/Radix gallery primitives, Kibo components, MantineSection
- **Drift assessment:** SOURCE_CONFIRMED
- **Known deviations:** Gallery depends on @dnd-kit/core, TanStack Table, Mantine, Radix, Sonner, Shiki; production uses @dnd-kit/react and custom UiPrimitives. Package decisions marked Pilot/Pending in Component decisions.
- **Evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md, worktree:docs/component-gallery/FRONTEND_MIGRATION_PLAN.md, develop:frontend/package.json, worktree:docs/component-gallery/COMPONENT_DECISIONS.md, worktree:docs/product-registry/evidence/pr-0/REVIEW.md, worktree:docs/product-registry/evidence/pr-0/frontend/REVIEW.md, worktree:docs/product-registry/evidence/pr-0/frontend/merge.json
- **Notes:** Not an approved blanket dependency adoption; per-slice owner decisions still required.

### DEC-014 · Unified Gallery → Prototype → Production workflow

- **Scope:** Prototype entry point and demo controls
- **Status:** APPROVED
- **Selected design:** Design and review UI assets in Component Gallery. Apply owner-approved UI in the integrated Product Prototype. Verify mock business parity and migration readiness before production integration and verification.
- **Alternatives:** Production-style split entry; No demo controls
- **Approval evidence:** worktree:docs/product-registry/OWNER_APPROVALS.md#2026-12-22--unified-devflow-ui-workflow-owner-instruction-for-registry-correction (Current owner instruction approves workflow scope only.)
- **Current implementation:**
  - prototype: worktree:docs/component-gallery/src/App.tsx, worktree:docs/component-gallery/src/product/Demo.tsx
  - productionFrontend: —
- **Affected screens:** SCR-SHELL-001, SCR-DASH-001, SCR-ALT-002
- **Affected components:** App root hash canonicalization, Demo
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** Production has no dashboard route; #product is review-only; Demo controls must not migrate
- **Evidence:** worktree:docs/component-gallery/PROTOTYPE_REGISTRY.md, develop:openspec/changes/devflow-redesign-c/design.md
- **Notes:** Prototype entry is approved for review; not a production requirement.

### DEC-015 · Proposal: separate CI failure ownership from task assignee (claim/help/handoff)

- **Scope:** CI failure ownership model
- **Status:** APPROVED
- **Selected design:** Suggested actor -> claim -> active owner -> help/transfer -> accept/decline -> awaiting CI -> resolved; immutable history; notifications; permission rules per workspace/repo/run attempt.
- **Alternatives:** Keep CI ownership as task assignee only; Read-only CI evidence without ownership
- **Approval evidence:** worktree:docs/product-registry/OWNER_APPROVALS.md (2026-12-23 owner confirmed keeping GAP-041 (separate CI failure ownership claim/help/handoff) DEFERRED.)
- **Current implementation:**
  - prototype: worktree:docs/component-gallery/src/sections/FailureOwner.tsx, worktree:docs/component-gallery/src/sections/failure.ts
- **Affected screens:** SCR-GITCI-001, SCR-GITCI-002
- **Affected components:** FailureOwner, Triage, Runs
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** Only prototype simulation; no backend entity/API/events; needs OpenSpec before implementation
- **Evidence:** worktree:docs/component-gallery/FAILURE_OWNERSHIP.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, worktree:docs/component-gallery/FAILURE_OWNERSHIP.md, worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md
- **Notes:** Owner confirmed deferral of separate CI failure ownership (GAP-041) out of UI migration PRs.

### DEC-016 · Use production ChatPanel for Q&A/breakdown; prototype Triage AI is not chat

- **Scope:** AI chat entry and placement
- **Status:** APPROVED
- **Selected design:** Lazy ChatPanel overlay keyed by user/workspace scope; task proposals require confirmation; Triage AI button runs suggested fix, not project chat. Since 2026-12-31 the AI tab of a task opens the same panel with the task as context and at most three actions.
- **Alternatives:** Add separate chat as triage-only AI button
- **Approval evidence:** worktree:docs/product-registry/OWNER_APPROVALS.md (2026-12-23 owner confirmed keeping production ChatPanel for Q&A/breakdown.); worktree:docs/product-registry/OWNER_APPROVALS.md (2026-12-31 owner approved the mockup of the CI and AI flow)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/components/ChatPanel.tsx, develop:frontend/src/App.tsx
  - gallery: worktree:docs/component-gallery/src/sections/AiSection.tsx
- **Affected screens:** SCR-AI-001, SCR-GITCI-001
- **Affected components:** ChatPanel, TaskProposalCard, Triage
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** Prototype has no chat entry; production ChatPanel exists; placement in production shell does not match prototype sidebar navigation
- **Evidence:** develop:frontend/src/components/ChatPanel.tsx, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md, develop:openspec/changes/t-081-structured-breakdown-and-feature-routing/proposal.md
- **Notes:** Owner confirmed keeping production ChatPanel; triage AI remains separate from project chat. The suggested fix is now analysed automatically and shown in the AI tab.

### DEC-017 · Responsive auth illustration: strip on small screens, side panel on desktop

- **Scope:** Auth responsive illustration behavior
- **Status:** APPROVED
- **Selected design:** Option A: a 112px BranchIllustration strip above the form below the 55rem card width, side panel above it. Matches the production h-28 mobile strip inside the prototype card.
- **Alternatives:** Faded motif beside the icon; Two columns from 768px, hidden on phones
- **Approval evidence:** worktree:docs/product-registry/evidence/parity-2026-12-28/OWNER_DECISIONS.md (owner chose option A)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/components/auth/AuthLayout.tsx
  - prototype: worktree:docs/component-gallery/src/product/auth/controls.tsx
- **Affected screens:** SCR-AUTH-001, SCR-AUTH-002
- **Affected components:** AuthLayout, AuthCard, BranchIllustration
- **Drift assessment:** SOURCE_CONFIRMED
- **Known deviations:** Production fills the page and switches to two columns at the viewport md breakpoint. The prototype keeps a centered card and switches at a 55rem container width.
- **Evidence:** develop:frontend/src/components/auth/AuthLayout.tsx, worktree:docs/component-gallery/src/product/auth/controls.tsx, worktree:docs/component-gallery/audit/11-BATCH_1_5_REVIEW.md, develop:frontend/src/components/auth/AuthLayout.tsx, worktree:docs/component-gallery/audit/11-BATCH_1_5_REVIEW.md
- **Notes:** Prototype implements option A. Production migration still has to reconcile the full-page layout and the breakpoint.

### DEC-018 · Semantic status and chart tokens across both themes

- **Scope:** Design system token/status color parity
- **Status:** APPROVED
- **Selected design:** DESIGN_SYSTEM documents success #116452/#7BDFB7, warning #884400/#FFC46F, destructive #B42318/#FF968C and chart tokens.
- **Alternatives:** Use utility colors directly (production uses Tailwind classes/var fallbacks in places)
- **Approval evidence:** worktree:docs/product-registry/OWNER_APPROVALS.md (2026-12-23 PR-0 owner approval of DEC-018 only. Scoped source verification recorded separately after #121.)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/index.css
  - gallery: worktree:docs/component-gallery/src/index.css
- **Affected screens:** SCR-SHELL-001, SCR-BOARD-002
- **Affected components:** index.css
- **Drift assessment:** SOURCE_CONFIRMED
- **Known deviations:** ReportCharts still uses its own series fills. Chart consumer migration remains in the Reports slice.
- **Evidence:** develop:frontend/src/index.css, worktree:docs/component-gallery/src/index.css, worktree:docs/component-gallery/DESIGN_SYSTEM.md, worktree:docs/product-registry/evidence/pr-0/REVIEW.md, worktree:docs/product-registry/evidence/pr-0/frontend/REVIEW.md, worktree:docs/product-registry/evidence/pr-0/frontend/merge.json
- **Notes:** Semantic badge foregrounds and five theme-aware chart variables merged in #121.

### DEC-019 · Wireframes/design-review alternatives are historical references unless explicit approval

- **Scope:** Wireframes and design-review alternatives authority
- **Status:** NEEDS_REVIEW
- **Selected design:** docs/wireframes v2 and A/B direction prototypes remain historical evidence; approved decisions above are baseline.
- **Alternatives:** Treat wireframes as current UI source of truth
- **Approval evidence:** — (not approved)
- **Current implementation:**
  - —
- **Affected screens:** SCR-ALT-001
- **Affected components:** —
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** Wireframe shots include stale "MISSING" frames (workspace members/PAT) and 2 planned frames; use registry for current state
- **Evidence:** worktree:docs/wireframes/README.md, worktree:docs/design-review/README.md, worktree:docs/wireframes/README.md, worktree:docs/component-gallery/audit/01-EXECUTIVE_SUMMARY.md
- **Notes:** Reference-only status confirmed by docs; owner sign-off on treating as historical not separately recorded.

### DEC-020 · Keep Direction A and B design-review prototypes as historical comparison

- **Scope:** Direction A/B alternatives
- **Status:** SUPERSEDED (superseded by DEC-001)
- **Selected design:** A/B prototypes retained for history/comparison only; C selected.
- **Alternatives:** A; B
- **Approval evidence:** — (not approved)
- **Current implementation:**
  - gallery: worktree:docs/component-gallery/src/App.tsx
- **Affected screens:** SCR-ALT-001, SCR-ALT-002, SCR-BOARD-007
- **Affected components:** Compare
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** —
- **Evidence:** worktree:docs/design-review/README.md, worktree:docs/design-review/README.md, worktree:docs/component-gallery/audit/01-EXECUTIVE_SUMMARY.md
- **Notes:** Historical only.

### DEC-021 · Owner approved restricted hosted demo first with general production behind a separate gate

- **Scope:** T-085 five-service restricted release
- **Status:** PROPOSED
- **Selected design:** Five independently deployable services + gateway with 5 isolated databases, restricted route profile, synthetic seeded demo, signed Git/CI to AI summary and one inbox notification on web+Expo; general release separate.
- **Alternatives:** Keep single monolith release
- **Approval evidence:** — (not approved)
- **Current implementation:**
  - —
- **Affected screens:** —
- **Affected components:** Gateway, Service split, Expo app
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** Design/proposal only; tasks 0/47; monolith is current baseline; Expo app external to this repo
- **Evidence:** develop:openspec/changes/archive/2026-12-31-t-085-five-service-migration/proposal.md, develop:openspec/changes/archive/2026-12-31-t-085-five-service-migration/design.md, develop:openspec/changes/archive/2026-12-31-t-085-five-service-migration/proposal.md
- **Notes:** Restricted demo scope must be tracked separately from full-product gaps (GAP-058).

### DEC-022 · Production keeps @dnd-kit/react; gallery Kibo Kanban uses @dnd-kit/core

- **Scope:** Kanban drag-and-drop dependency
- **Status:** APPROVED
- **Selected design:** Production migration should first trial skin/behavior on existing @dnd-kit/react provider; adopting @dnd-kit/core requires separate slice decision.
- **Alternatives:** Adopt gallery @dnd-kit/core driver; Keep production @dnd-kit/react
- **Approval evidence:** worktree:docs/product-registry/OWNER_APPROVALS.md (2026-12-23 owner confirmed keeping @dnd-kit/react in production (do not replace with Gallery @dnd-kit/core).)
- **Current implementation:**
  - productionFrontend: develop:frontend/package.json, develop:frontend/src/pages/BoardPage.tsx
  - gallery: worktree:docs/component-gallery/package.json, worktree:docs/component-gallery/src/components/kibo-ui/kanban/index.tsx
- **Affected screens:** SCR-BOARD-002, SCR-ALT-002
- **Affected components:** BoardPage/BoardColumnView, Kibo Kanban
- **Drift assessment:** SOURCE_CONFIRMED
- **Known deviations:** Two different DnD libraries; two implementations of the board drag behavior exist (duplication).
- **Evidence:** develop:frontend/package.json, worktree:docs/component-gallery/package.json, worktree:docs/component-gallery/FRONTEND_MIGRATION_PLAN.md, worktree:docs/component-gallery/COMPONENT_DECISIONS.md, worktree:docs/component-gallery/FRONTEND_MIGRATION_PLAN.md
- **Notes:** Owner confirmed keeping @dnd-kit/react in production; PR-2 migration preserves existing DnD driver.

### DEC-023 · Prototype task title maxLength 160 / comments 1500 diverges from production 255 / 5000

- **Scope:** Prototype task title and comment validation limits
- **Status:** APPROVED
- **Selected design:** Production validates task/board title 255 code points and comments max 5000 (TaskDetailModal); prototype TaskDetail title input maxLength=160 and comment textarea maxLength=1500.
- **Alternatives:** Match production 255/5000; Keep narrower prototype limits
- **Approval evidence:** worktree:docs/product-registry/OWNER_APPROVALS.md (2026-12-23 owner confirmed keeping production validation limits of 255 characters for task titles and 5000 characters for comments.)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/board/boardValidation.ts, develop:frontend/src/components/board/TaskDetailModal.tsx
  - prototype: worktree:docs/component-gallery/src/sections/TaskDetail.tsx
- **Affected screens:** SCR-BOARD-007, SCR-ALT-002
- **Affected components:** TaskDetail, TaskDetailModal
- **Drift assessment:** SOURCE_CONFIRMED
- **Known deviations:** 2026-12-28: product prototype aligned to 255/5000 (GAP-060 resolved; browser check pending). The non-product gallery reply demo in TaskDetail.tsx is still capped at 1,500.
- **Evidence:** develop:frontend/src/board/boardValidation.ts, worktree:docs/component-gallery/src/sections/TaskDetail.tsx, develop:frontend/src/board/boardValidation.ts, develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskManagementService.java, develop:frontend/src/components/board/TaskDetailModal.tsx, develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskCommentService.java
- **Notes:** Owner confirmed keeping production 255/5000 limits; PR-3 production contract is unblocked (GAP-060 prototype alignment remains separate).

### DEC-024 · Apply approved workspace settings and audit UI

- **Scope:** Workspace Preview
- **Status:** APPROVED
- **Selected design:** Polished Gallery General and Audit screens integrated with the Prototype workspace session.
- **Alternatives:** —
- **Approval evidence:** worktree:docs/product-registry/OWNER_APPROVALS.md (Owner approved both polished screens and requested application to Product Prototype.)
- **Current implementation:**
  - gallery: —
  - prototype: —
- **Affected screens:** SCR-WORK-004, SCR-WORK-005
- **Affected components:** WorkspaceSettingsFrame, General, Audit
- **Drift assessment:** SOURCE_CONFIRMED
- **Known deviations:** Production adapters and backend export behavior are outside this approval.
- **Evidence:** worktree:docs/component-gallery/src/product/workspace/ReviewSettings.tsx
- **Notes:** —

### DEC-025 · Integrate Batch 3 in the existing Product Prototype

- **Scope:** Batch 3 Gallery review
- **Status:** APPROVED
- **Selected design:** Keep Dashboard C, Kanban and Backlog. Expose My Tasks from the existing shell and add board-scoped controls on the existing board and list surfaces.
- **Alternatives:** —
- **Approval evidence:** worktree:docs/product-registry/OWNER_APPROVALS.md (Owner directed implementing all six groups in the existing Prototype after reviewing placement. Standalone Gallery composition stays separate.)
- **Current implementation:**
  - gallery: —
  - prototype: —
- **Affected screens:** SCR-BOARD-006, SCR-BOARD-002, SCR-BOARD-007, SCR-BOARD-011, SCR-BOARD-012
- **Affected components:** Review, BoardSettings, ColumnEditor, FilterFields, Progress
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** The standalone Gallery composition remains a separate study.; Production metric formulas and migration remain outside the verification scope.
- **Evidence:** worktree:docs/product-registry/evidence/batch-3/REVIEW.md, worktree:docs/component-gallery/src/product/board-review/Review.tsx, worktree:docs/product-registry/evidence/batch-3/PROTOTYPE.md, worktree:docs/component-gallery/src/product/index.tsx, runtime:docs/product-registry/evidence/batch-3/prototype-results.json, runtime:docs/product-registry/evidence/batch-3/prototype-results.json, worktree:docs/product-registry/evidence/batch-3/polish.cfbkeD/REVIEW.md
- **Notes:** —

### DEC-026 · Keep four prototype features hidden and drop two

- **Scope:** Prototype features without a backend
- **Status:** APPROVED
- **Selected design:** Overview dashboard, review queue, CI failure ownership and notification search stay in the prototype behind futureFeatures and do not move to production until a backend exists. Marking unread again and nested comment replies are removed.
- **Alternatives:** Remove all of them; Show them in the real app with local data
- **Approval evidence:** worktree:docs/product-registry/evidence/parity-2026-12-28/OWNER_DECISIONS.md (owner agreed to the proposal)
- **Current implementation:**
  - productionFrontend: —
  - prototype: worktree:docs/component-gallery/src/product/demo-mode.tsx
- **Affected screens:** SCR-NOTIF-002
- **Affected components:** DashboardViews, FailureOwner, Inbox, TaskDiscussionPanel
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** —
- **Evidence:** worktree:docs/component-gallery/src/product/demo-mode.tsx, worktree:docs/product-registry/evidence/parity-2026-12-28/OWNER_DECISIONS.md
- **Notes:** GAP-041, GAP-051 and GAP-052 stay DEFERRED.

### DEC-027 · Task data on top, then tabs AI, Comments, Git and CI, Activity

- **Scope:** Task detail layout and CI failure flow
- **Status:** APPROVED
- **Selected design:** The data of the task stays on top. Tabs follow: AI (first when CI fails), Comments with files, Git and CI, Activity. There is no files tab. The failure page is called CI failures and replaces AI analysis.
- **Alternatives:** Task Detail A, one column with every section; Separate tab for files
- **Approval evidence:** worktree:docs/product-registry/OWNER_APPROVALS.md (2026-12-31 owner approved the mockup of the CI and AI flow)
- **Current implementation:**
  - productionFrontend: worktree:frontend/src/components/board/TaskDetailModal.tsx, worktree:frontend/src/components/board/taskDialog/TaskAiTab.tsx, worktree:frontend/src/pages/BoardCiAnalysisPage.tsx
- **Affected screens:** SCR-BOARD-007, SCR-BOARD-008, SCR-GITCI-001
- **Affected components:** TaskDetailModal, TaskAiTab, TaskCommentsTab, BoardCiAnalysisPage
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** The Gallery and the Prototype still show Task Detail A.; A row on the CI failures page shows repository and branch, the mockup shows the error line.
- **Evidence:** worktree:openspec/changes/archive/2026-12-31-ci-ai-flow-redesign/design.md
- **Notes:** Supersedes DEC-006. The mockup was approved outside the Gallery.

### DEC-028 · Ask the project answers with tasks and conditions

- **Scope:** Project questions in the assistant panel
- **Status:** APPROVED
- **Selected design:** The panel opens on what needs attention, changes since yesterday and recent questions. An answer is one conclusion, a list of tasks, conditions that can be changed and a button that filters the board. The default scope is the open board.
- **Alternatives:** Chat bubbles with generated text; Three fixed sample questions
- **Approval evidence:** worktree:docs/product-registry/OWNER_APPROVALS.md (2027-01-01 owner approved the wireframe with nine scenes)
- **Current implementation:**
  - productionFrontend: worktree:frontend/src/components/ask/AskPanelBody.tsx, worktree:frontend/src/components/ChatPanel.tsx
- **Affected screens:** SCR-AI-001
- **Affected components:** ChatPanel, AskPanelBody
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** The Gallery and the Prototype still show the project chat.; The board hides cards outside the answer as its other filters do; the wireframe dims them.; Status dots use the colours of the app.
- **Evidence:** worktree:docs/wireframes/ai-qa-redesign/index.html, worktree:openspec/changes/ai-project-ask/design.md
- **Notes:** Extends DEC-016. The wireframe was approved outside the Gallery.

### DEC-029 · One panel with the scopes task, board and workspace

- **Scope:** The assistant panel opened from a task
- **Status:** APPROVED
- **Selected design:** With a task the panel says what blocks it and shows one summary shared by everybody on the task. The scope can be changed to the board or the workspace. An answer says that it is about the task and can be asked again for the project.
- **Alternatives:** A separate project question button inside the task
- **Approval evidence:** worktree:docs/product-registry/OWNER_APPROVALS.md (2027-01-01 owner approved the running screens)
- **Current implementation:**
  - productionFrontend: worktree:frontend/src/components/taskHelp/TaskHelpPanel.tsx, worktree:frontend/src/components/ChatPanel.tsx
- **Affected screens:** SCR-AI-001
- **Affected components:** ChatPanel, TaskHelpPanel
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** The Gallery and the Prototype do not show it.
- **Evidence:** worktree:openspec/changes/ai-task-help/design.md
- **Notes:** Extends DEC-028. The running demo was approved, outside the Gallery.

### DEC-030 · One table to review a plan before anything is created

- **Scope:** Planning work with AI
- **Status:** APPROVED
- **Selected design:** Tasks with nearly the same title come first. A vague request is asked back. The proposed tasks are edited in one table (person, due date, sprint, priority, points, checklist) and created together. It opens from the board, a task and the assistant panel.
- **Alternatives:** One card with checkboxes in the chat, created one by one
- **Approval evidence:** worktree:docs/product-registry/OWNER_APPROVALS.md (2027-01-01 owner approved the running screens)
- **Current implementation:**
  - productionFrontend: worktree:frontend/src/components/planning/PlanTasksModal.tsx, worktree:frontend/src/components/planning/PlanReview.tsx, worktree:frontend/src/components/ask/AskPanelBody.tsx
- **Affected screens:** SCR-AI-001
- **Affected components:** PlanTasksModal, AiBoardDraftModal, ChatPanel
- **Drift assessment:** NOT_ASSESSED
- **Known deviations:** The Gallery and the Prototype do not show it.
- **Evidence:** worktree:openspec/changes/ai-planning/design.md, worktree:openspec/changes/ai-planning-handoff/design.md
- **Notes:** The earlier breakdown card stays when planning is off. The running demo was approved, outside the Gallery.
