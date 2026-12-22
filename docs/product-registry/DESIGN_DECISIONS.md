<!-- GENERATED FILE — do not edit tables by hand. Source: docs/product-registry/data/decisions. Run: node docs/product-registry/scripts/generate.mjs -->
# Design Decisions Registry

> 23 recorded design decisions. `APPROVED` is only assigned with explicit approval evidence. `NEEDS_REVIEW` marks decisions with source drift or missing owner confirmation; `SUPERSEDED` links to the selected decision. Design drift discovered against approved decisions is marked **DESIGN_DRIFT** and also tracked as gaps (GAP-059, GAP-060).

## Decision summary

| ID | Scope | Decision | Status | Superseded by | Affected screens | Drift? |
|---|---|---|---|---|---|---|
| DEC-001 | Overall product visual direction | Choose Direction C hybrid (sidebar A + B voice/list/illustration) | APPROVED | — | SCR-SHELL-001, SCR-AUTH-001, SCR-SHELL-003 | YES |
| DEC-002 | Login and register illustration | Restore Direction B branch illustration in auth layout | APPROVED | — | SCR-AUTH-001, SCR-AUTH-002 | YES |
| DEC-003 | Application shell and sidebar | Sidebar navigation from Direction A with workspace/board switchers | APPROVED | — | SCR-SHELL-001, SCR-SHELL-002, SCR-AI-002 | YES |
| DEC-004 | Dashboard overview | Choose Direction C hybrid workspace dashboard | APPROVED | — | SCR-DASH-001, SCR-BOARD-006 | YES |
| DEC-005 | Kanban board layout | Choose Kanban A (card due date, menu move) | APPROVED | — | SCR-BOARD-002 | YES |
| DEC-006 | Task detail layout | Choose Task Detail A (original single column header) | APPROVED | — | SCR-BOARD-007 | YES |
| DEC-007 | List/backlog view layout | Choose Backlog/List A full-column table | APPROVED | — | SCR-BOARD-002, SCR-BOARD-003 | YES |
| DEC-008 | Calendar and sprint planning layouts | Choose Calendar month A and Sprint Timeline B (fit sprint) | APPROVED | — | SCR-BOARD-002, SCR-BOARD-003 | YES |
| DEC-009 | AI triage & CI detail layout | Keep CI and failure owner side by side; full-width AI block below | APPROVED | — | SCR-GITCI-001, SCR-GITCI-002, SCR-BOARD-007 | YES |
| DEC-010 | Notification layout | Keep notification list and reader split; narrow opens content under selected row | APPROVED | — | SCR-NOTIF-001, SCR-NOTIF-002 | YES |
| DEC-011 | Settings navigation layout | Shared settings frame with personal and workspace sections separated | APPROVED | — | SCR-WORK-003, SCR-WORK-006, SCR-WORK-007, SCR-NOTIF-003, SCR-ACCT-001 | YES |
| DEC-012 | Design tokens and typography | Warm Manrope/terracotta token system (--df-*) | APPROVED | — | SCR-SHELL-001, SCR-AUTH-001, SCR-BOARD-002 | YES |
| DEC-013 | Component library and migration strategy | Use shared primitives (UiPrimitives + shadcn/Radix wrappers), Kibo reference, optional TanStack/Mantine/DnD decisions by slice | NEEDS_REVIEW | — | SCR-ALT-002, SCR-SHELL-001, SCR-BOARD-002 | YES |
| DEC-014 | Prototype entry point and demo controls | Canonical #product entry opens Dashboard; Demo menu isolated to prototype | APPROVED | — | SCR-SHELL-001, SCR-DASH-001, SCR-ALT-002 | YES |
| DEC-015 | CI failure ownership model | Proposal: separate CI failure ownership from task assignee (claim/help/handoff) | PROPOSED | — | SCR-GITCI-001, SCR-GITCI-002 | YES |
| DEC-016 | AI chat entry and placement | Use production ChatPanel for Q&A/breakdown; prototype Triage AI is not chat | NEEDS_REVIEW | — | SCR-AI-001, SCR-GITCI-001 | YES |
| DEC-017 | Auth responsive illustration behavior | Responsive auth illustration behavior differs between approved production layout and prototype | NEEDS_REVIEW | — | SCR-AUTH-001, SCR-AUTH-002 | YES |
| DEC-018 | Design system token/status color parity | Gallery defines success/warning/destructive CSS tokens documented in DESIGN_SYSTEM; verify production parity | NEEDS_REVIEW | — | SCR-SHELL-001, SCR-BOARD-002 | YES |
| DEC-019 | Wireframes and design-review alternatives authority | Wireframes/design-review alternatives are historical references unless explicit approval | NEEDS_REVIEW | — | SCR-ALT-001 | YES |
| DEC-020 | Direction A/B alternatives | Keep Direction A and B design-review prototypes as historical comparison | SUPERSEDED | DEC-001 | SCR-ALT-001, SCR-ALT-002 | no |
| DEC-021 | T-085 five-service restricted release | Owner approved restricted hosted demo first with general production behind a separate gate | PROPOSED | — | — | YES |
| DEC-022 | Kanban drag-and-drop dependency | Production keeps @dnd-kit/react; gallery Kibo Kanban uses @dnd-kit/core | NEEDS_REVIEW | — | SCR-BOARD-002 | YES |
| DEC-023 | Prototype task title and comment validation limits | Prototype task title maxLength 160 / comments 1500 diverges from production 255 / 5000 | NEEDS_REVIEW | — | SCR-BOARD-007 | YES |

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
- **Affected screens:** SCR-SHELL-001, SCR-AUTH-001, SCR-SHELL-003
- **Affected components:** WorkspaceShell, ProductShell, AuthLayout, AuthCard, ThemeProvider
- **Known deviations / DESIGN_DRIFT:** Production and prototype differ in navigation IA and some auth responsive behavior; see DEC-017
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
- **Affected screens:** SCR-AUTH-001, SCR-AUTH-002
- **Affected components:** AuthLayout, AuthCard, BranchIllustration
- **Known deviations / DESIGN_DRIFT:** Production renders BranchIllustration on mobile as h-28 top strip; prototype hides illustration below 55rem (see DEC-017)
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
- **Affected screens:** SCR-SHELL-001, SCR-SHELL-002, SCR-AI-002
- **Affected components:** WorkspaceShell, ProductShell, SidebarNavigation, PersonalMenu, CommandSearch, NotificationBell
- **Known deviations / DESIGN_DRIFT:** Prototype groups pages Work/Planning/Operations with fixed fixture switchers; production rail uses Workspace/My tasks/Boards/Members/Repositories and board subnav; profile is bottom link in production vs dropdown in prototype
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
- **Affected screens:** SCR-DASH-001, SCR-BOARD-006
- **Affected components:** DashboardViews, WorkList, WorkRow, Incident, DashboardChart
- **Known deviations / DESIGN_DRIFT:** Not implemented in production frontend; no dashboard route; data scope/review queue/prefs unresolved (GAP-051/052)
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
- **Affected screens:** SCR-BOARD-002
- **Affected components:** BoardColumnView, TaskCard, Kanban board, Board
- **Known deviations / DESIGN_DRIFT:** Prototype uses @dnd-kit/core while production uses @dnd-kit/react (DEC-022); production has WIP/version/undo not in prototype
- **Evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md
- **Notes:** Layout A approved; migration must preserve production behavior.

### DEC-006 · Choose Task Detail A (original single column header)

- **Scope:** Task detail layout
- **Status:** APPROVED
- **Selected design:** Task detail modal with full-width header/summary then discussion, checklist/PR/AI sections; split B remains comparison only.
- **Alternatives:** Task detail B split panes
- **Approval evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md (Đã chốt Task detail A); worktree:docs/component-gallery/FRONTEND_MIGRATION_PLAN.md (Task Detail đã chốt bản gốc A)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/components/board/TaskDetailModal.tsx
  - prototype: worktree:docs/component-gallery/src/sections/TaskDetail.tsx, worktree:docs/component-gallery/src/product/workflows/index.tsx
- **Affected screens:** SCR-BOARD-007
- **Affected components:** TaskDetailModal, TaskDetail, Detail
- **Known deviations / DESIGN_DRIFT:** Prototype sample detail much narrower than production modal; title limit 160 vs production 255 (GAP-060)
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
- **Affected screens:** SCR-BOARD-002, SCR-BOARD-003
- **Affected components:** BoardListView, TableSection
- **Known deviations / DESIGN_DRIFT:** Prototype table lacks bulk toolbar/preview/export; production List has them; production uses HTML/UiPrimitives vs gallery TanStack demo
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
- **Known deviations / DESIGN_DRIFT:** Prototype Sprint page is static review B; production sprint lifecycle/backlog page differs; Calendar/Timeline edit interactions differ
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
- **Affected screens:** SCR-GITCI-001, SCR-GITCI-002, SCR-BOARD-007
- **Affected components:** Triage, Runs, FailureOwner, TaskAiFixSection, PipelineEvidence
- **Known deviations / DESIGN_DRIFT:** No production triage route; failure owner mock has no API; owner vs CI position test failure triage-matrix is legacy GAP-055
- **Evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md, worktree:docs/component-gallery/FAILURE_OWNERSHIP.md
- **Notes:** Layout approved; failure ownership is separate proposed capability.

### DEC-010 · Keep notification list and reader split; narrow opens content under selected row

- **Scope:** Notification layout
- **Status:** APPROVED
- **Selected design:** Inbox list + reading pane on wide; inline preview under selected row on narrow; mark read/all and mute task use API; mark unread proposed UX.
- **Alternatives:** Bell dropdown only (production current)
- **Approval evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md (Thông báo · đã chốt bố cục)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/components/notification/NotificationDropdown.tsx, develop:frontend/src/components/notification/NotificationMuteMenu.tsx
  - prototype: worktree:docs/component-gallery/src/sections/Inbox.tsx, worktree:docs/component-gallery/src/product/shell/quick-actions.tsx
- **Affected screens:** SCR-NOTIF-001, SCR-NOTIF-002
- **Affected components:** Inbox, NotificationDropdown, NotificationBell, NotificationMuteMenu
- **Known deviations / DESIGN_DRIFT:** Production has no inbox page; prototype mark-unread/pin/seen not supported by API (GAP-048)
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
- **Affected screens:** SCR-WORK-003, SCR-WORK-006, SCR-WORK-007, SCR-NOTIF-003, SCR-ACCT-001
- **Affected components:** WorkspaceSettings, SettingsPage, NotificationSettingsSection
- **Known deviations / DESIGN_DRIFT:** Production workspace settings and audit log pages added later have no prototype design; prototype only owner/member role not ADMIN; prototype preferences mixed under Settings despite personal scope
- **Evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md
- **Notes:** Layout approved for four prototype tabs; workspace lifecycle/audit UI reuse production until designed.

### DEC-012 · Warm Manrope/terracotta token system (--df-*)

- **Scope:** Design tokens and typography
- **Status:** APPROVED
- **Selected design:** Manrope variable self-hosted, warm neutral canvas/surface/ink + terracotta brand, semantic roles, light/dark values shared between production and gallery.
- **Alternatives:** Geist teal/charcoal Direction A palette
- **Approval evidence:** worktree:docs/component-gallery/DESIGN_SYSTEM.md (Bản hướng dẫn cho migration); develop:frontend/src/index.css (tokens implemented)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/index.css
  - gallery: worktree:docs/component-gallery/src/index.css, worktree:docs/component-gallery/src/theme.tsx
- **Affected screens:** SCR-SHELL-001, SCR-AUTH-001, SCR-BOARD-002
- **Affected components:** ThemeProvider, index.css
- **Known deviations / DESIGN_DRIFT:** Prototype mirrors --df-* values but adds shadcn semantic tokens and uses @dnd-kit/core/TanStack/Mantine deps; production remaps slate/indigo utilities; status token values in DESIGN_SYSTEM not all present as CSS variables (success/warning/destructive added in gallery only?)
- **Evidence:** develop:frontend/src/index.css, worktree:docs/component-gallery/src/index.css
- **Notes:** Token values match for shared --df-*; verify success/warning/destructive tokens during migration.

### DEC-013 · Use shared primitives (UiPrimitives + shadcn/Radix wrappers), Kibo reference, optional TanStack/Mantine/DnD decisions by slice

- **Scope:** Component library and migration strategy
- **Status:** NEEDS_REVIEW
- **Selected design:** Keep app stack React/Router/Tailwind/Zustand/STOMP/i18n/@dnd-kit/react; adopt gallery markup/tokens per slice; shadcn/Radix overlay wrappers when needed; Kibo as reference; TanStack/Mantine/date picker only via separate PRs with measured budget.
- **Alternatives:** Adopt Mantine provider globally; Adopt Kibo/Gantt wholesale; Keep prototype gallery deps
- **Approval evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md (Table rows: Apply/Pilot/Reference; not all approved)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/components/common/UiPrimitives.tsx
  - gallery: worktree:docs/component-gallery/package.json, worktree:docs/component-gallery/src/components/ui
- **Affected screens:** SCR-ALT-002, SCR-SHELL-001, SCR-BOARD-002
- **Affected components:** UiPrimitives, shadcn/Radix gallery primitives, Kibo components, MantineSection
- **Known deviations / DESIGN_DRIFT:** Gallery depends on @dnd-kit/core, TanStack Table, Mantine, Radix, Sonner, Shiki; production uses @dnd-kit/react and custom UiPrimitives. Package decisions marked Pilot/Pending in Component decisions.
- **Evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md, worktree:docs/component-gallery/FRONTEND_MIGRATION_PLAN.md, develop:frontend/package.json
- **Notes:** Not an approved blanket dependency adoption; per-slice owner decisions still required.

### DEC-014 · Canonical #product entry opens Dashboard; Demo menu isolated to prototype

- **Scope:** Prototype entry point and demo controls
- **Status:** APPROVED
- **Selected design:** Empty root/#product replaces to #product/dashboard; Demo menu provides login/new-user/invite/role/CI/session/reset/gallery actions for review only; production must never include them.
- **Alternatives:** Production-style split entry; No demo controls
- **Approval evidence:** worktree:docs/component-gallery/PROTOTYPE_REGISTRY.md (Dùng đúng nguồn: review #product); develop:openspec/changes/devflow-redesign-c/design.md (no demo provider in production)
- **Current implementation:**
  - prototype: worktree:docs/component-gallery/src/App.tsx, worktree:docs/component-gallery/src/product/Demo.tsx
  - productionFrontend: —
- **Affected screens:** SCR-SHELL-001, SCR-DASH-001, SCR-ALT-002
- **Affected components:** App root hash canonicalization, Demo
- **Known deviations / DESIGN_DRIFT:** Production has no dashboard route; #product is review-only; Demo controls must not migrate
- **Evidence:** worktree:docs/component-gallery/PROTOTYPE_REGISTRY.md, develop:openspec/changes/devflow-redesign-c/design.md
- **Notes:** Prototype entry is approved for review; not a production requirement.

### DEC-015 · Proposal: separate CI failure ownership from task assignee (claim/help/handoff)

- **Scope:** CI failure ownership model
- **Status:** PROPOSED
- **Selected design:** Suggested actor -> claim -> active owner -> help/transfer -> accept/decline -> awaiting CI -> resolved; immutable history; notifications; permission rules per workspace/repo/run attempt.
- **Alternatives:** Keep CI ownership as task assignee only; Read-only CI evidence without ownership
- **Approval evidence:** worktree:docs/component-gallery/FAILURE_OWNERSHIP.md (Đề xuất · chưa duyệt); worktree:docs/component-gallery/audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md (Đề nghị cách ly cho tới khi duyệt)
- **Current implementation:**
  - prototype: worktree:docs/component-gallery/src/sections/FailureOwner.tsx, worktree:docs/component-gallery/src/sections/failure.ts
- **Affected screens:** SCR-GITCI-001, SCR-GITCI-002
- **Affected components:** FailureOwner, Triage, Runs
- **Known deviations / DESIGN_DRIFT:** Only prototype simulation; no backend entity/API/events; needs OpenSpec before implementation
- **Evidence:** worktree:docs/component-gallery/FAILURE_OWNERSHIP.md, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md
- **Notes:** Owner decision required.

### DEC-016 · Use production ChatPanel for Q&A/breakdown; prototype Triage AI is not chat

- **Scope:** AI chat entry and placement
- **Status:** NEEDS_REVIEW
- **Selected design:** Lazy ChatPanel overlay keyed by user/workspace scope; task proposals require confirmation; Triage AI button runs suggested fix, not project chat.
- **Alternatives:** Add separate chat as triage-only AI button
- **Approval evidence:** worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md (GAP-046 REUSE: Dùng chat thật ... thay vì coi nút AI triage là chat); develop:openspec/changes/t-081-structured-breakdown-and-feature-routing/proposal.md
- **Current implementation:**
  - productionFrontend: develop:frontend/src/components/ChatPanel.tsx, develop:frontend/src/App.tsx
  - gallery: worktree:docs/component-gallery/src/sections/AiSection.tsx
- **Affected screens:** SCR-AI-001, SCR-GITCI-001
- **Affected components:** ChatPanel, TaskProposalCard, Triage
- **Known deviations / DESIGN_DRIFT:** Prototype has no chat entry; production ChatPanel exists; placement in production shell does not match prototype sidebar navigation
- **Evidence:** develop:frontend/src/components/ChatPanel.tsx, worktree:docs/component-gallery/audit/12-DUPLICATION_REVIEW.md
- **Notes:** Reuse existing production chat; prototype entry design not yet reviewed/implemented.

### DEC-017 · Responsive auth illustration behavior differs between approved production layout and prototype

- **Scope:** Auth responsive illustration behavior
- **Status:** NEEDS_REVIEW
- **Selected design:** Production AuthLayout (illustrated=true) renders BranchIllustration as a shallow h-28 top strip on mobile and side panel from md; prototype AuthCard hides illustration below 55rem.
- **Alternatives:** Production top strip on mobile; Prototype hidden illustration on mobile/focused card
- **Approval evidence:** develop:frontend/src/components/auth/AuthLayout.tsx (implemented production layout); worktree:docs/component-gallery/audit/11-BATCH_1_5_REVIEW.md (responsive adjustment not pixel-confirmed)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/components/auth/AuthLayout.tsx
  - prototype: worktree:docs/component-gallery/src/product/auth/controls.tsx
- **Affected screens:** SCR-AUTH-001, SCR-AUTH-002
- **Affected components:** AuthLayout, AuthCard, BranchIllustration
- **Known deviations / DESIGN_DRIFT:** DESIGN_DRIFT: mobile/tablet auth illustration presence and breakpoint (md vs 55rem) differ; audit 11 states prototype adjustment not confirmed with AuthLayout
- **Evidence:** develop:frontend/src/components/auth/AuthLayout.tsx, worktree:docs/component-gallery/src/product/auth/controls.tsx, worktree:docs/component-gallery/audit/11-BATCH_1_5_REVIEW.md
- **Notes:** Owner review required before migration; do not change UI in this registry task.

### DEC-018 · Gallery defines success/warning/destructive CSS tokens documented in DESIGN_SYSTEM; verify production parity

- **Scope:** Design system token/status color parity
- **Status:** NEEDS_REVIEW
- **Selected design:** DESIGN_SYSTEM documents success #116452/#7BDFB7, warning #884400/#FFC46F, destructive #B42318/#FF968C and chart tokens.
- **Alternatives:** Use utility colors directly (production uses Tailwind classes/var fallbacks in places)
- **Approval evidence:** worktree:docs/component-gallery/DESIGN_SYSTEM.md (documented token table)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/index.css
  - gallery: worktree:docs/component-gallery/src/index.css
- **Affected screens:** SCR-SHELL-001, SCR-BOARD-002
- **Affected components:** index.css
- **Known deviations / DESIGN_DRIFT:** Shared --df-* tokens match; production index.css does not define success/warning/destructive CSS custom properties (uses other classes/vars), while gallery defines them in semantic tokens. Token parity for status/chart colors not verified.
- **Evidence:** develop:frontend/src/index.css, worktree:docs/component-gallery/src/index.css
- **Notes:** Potential design token drift; verify before migration.

### DEC-019 · Wireframes/design-review alternatives are historical references unless explicit approval

- **Scope:** Wireframes and design-review alternatives authority
- **Status:** NEEDS_REVIEW
- **Selected design:** docs/wireframes v2 and A/B direction prototypes remain historical evidence; approved decisions above are baseline.
- **Alternatives:** Treat wireframes as current UI source of truth
- **Approval evidence:** worktree:docs/wireframes/README.md (Đây là tài liệu thiết kế tham chiếu, không phải code chạy trong app); worktree:docs/component-gallery/audit/01-EXECUTIVE_SUMMARY.md (Wireframes ... là tư liệu đối chiếu)
- **Current implementation:**
  - —
- **Affected screens:** SCR-ALT-001
- **Affected components:** —
- **Known deviations / DESIGN_DRIFT:** Wireframe shots include stale "MISSING" frames (workspace members/PAT) and 2 planned frames; use registry for current state
- **Evidence:** worktree:docs/wireframes/README.md, worktree:docs/design-review/README.md
- **Notes:** Reference-only status confirmed by docs; owner sign-off on treating as historical not separately recorded.

### DEC-020 · Keep Direction A and B design-review prototypes as historical comparison

- **Scope:** Direction A/B alternatives
- **Status:** SUPERSEDED (superseded by DEC-001)
- **Selected design:** A/B prototypes retained for history/comparison only; C selected.
- **Alternatives:** A; B
- **Approval evidence:** worktree:docs/design-review/README.md (Hướng đã chọn là C); worktree:docs/component-gallery/audit/01-EXECUTIVE_SUMMARY.md (Các phương án A/B gốc vẫn có trong gallery)
- **Current implementation:**
  - gallery: worktree:docs/component-gallery/src/App.tsx
- **Affected screens:** SCR-ALT-001, SCR-ALT-002
- **Affected components:** Compare
- **Known deviations / DESIGN_DRIFT:** —
- **Evidence:** worktree:docs/design-review/README.md
- **Notes:** Historical only.

### DEC-021 · Owner approved restricted hosted demo first with general production behind a separate gate

- **Scope:** T-085 five-service restricted release
- **Status:** PROPOSED
- **Selected design:** Five independently deployable services + gateway with 5 isolated databases, restricted route profile, synthetic seeded demo, signed Git/CI to AI summary and one inbox notification on web+Expo; general release separate.
- **Alternatives:** Keep single monolith release
- **Approval evidence:** develop:openspec/changes/t-085-five-service-migration/proposal.md (owner approved a restricted hosted demo first)
- **Current implementation:**
  - —
- **Affected screens:** —
- **Affected components:** Gateway, Service split, Expo app
- **Known deviations / DESIGN_DRIFT:** Design/proposal only; tasks 0/47; monolith is current baseline; Expo app external to this repo
- **Evidence:** develop:openspec/changes/t-085-five-service-migration/proposal.md, develop:openspec/changes/t-085-five-service-migration/design.md
- **Notes:** Restricted demo scope must be tracked separately from full-product gaps (GAP-058).

### DEC-022 · Production keeps @dnd-kit/react; gallery Kibo Kanban uses @dnd-kit/core

- **Scope:** Kanban drag-and-drop dependency
- **Status:** NEEDS_REVIEW
- **Selected design:** Production migration should first trial skin/behavior on existing @dnd-kit/react provider; adopting @dnd-kit/core requires separate slice decision.
- **Alternatives:** Adopt gallery @dnd-kit/core driver; Keep production @dnd-kit/react
- **Approval evidence:** worktree:docs/component-gallery/COMPONENT_DECISIONS.md (Chọn A · driver @dnd-kit/react hiện có); worktree:docs/component-gallery/FRONTEND_MIGRATION_PLAN.md (Phần 4 dependency decisions)
- **Current implementation:**
  - productionFrontend: develop:frontend/package.json, develop:frontend/src/pages/BoardPage.tsx
  - gallery: worktree:docs/component-gallery/package.json, worktree:docs/component-gallery/src/components/kibo-ui/kanban/index.tsx
- **Affected screens:** SCR-BOARD-002
- **Affected components:** BoardPage/BoardColumnView, Kibo Kanban
- **Known deviations / DESIGN_DRIFT:** Two different DnD libraries; two implementations of the board drag behavior exist (duplication).
- **Evidence:** develop:frontend/package.json, worktree:docs/component-gallery/package.json, worktree:docs/component-gallery/FRONTEND_MIGRATION_PLAN.md
- **Notes:** Integration decision pending; do not add parallel driver in production without approval.

### DEC-023 · Prototype task title maxLength 160 / comments 1500 diverges from production 255 / 5000

- **Scope:** Prototype task title and comment validation limits
- **Status:** NEEDS_REVIEW
- **Selected design:** Production validates task/board title 255 code points and comments max 5000 (TaskDetailModal); prototype TaskDetail title input maxLength=160 and comment textarea maxLength=1500.
- **Alternatives:** Match production 255/5000; Keep narrower prototype limits
- **Approval evidence:** develop:frontend/src/board/boardValidation.ts (TASK_TITLE_MAX_LENGTH=255); develop:backend/board-impl/src/main/java/io/devflow/board/internal/TaskManagementService.java (MAX_TITLE_CODE_POINTS=255)
- **Current implementation:**
  - productionFrontend: develop:frontend/src/board/boardValidation.ts, develop:frontend/src/components/board/TaskDetailModal.tsx
  - prototype: worktree:docs/component-gallery/src/sections/TaskDetail.tsx
- **Affected screens:** SCR-BOARD-007
- **Affected components:** TaskDetail, TaskDetailModal
- **Known deviations / DESIGN_DRIFT:** DESIGN/BEHAVIOR_DRIFT: prototype title 160, comment 1500; production 255/5000; QuickCreate in Board allows 255 code points already
- **Evidence:** develop:frontend/src/board/boardValidation.ts, worktree:docs/component-gallery/src/sections/TaskDetail.tsx
- **Notes:** Owner/design review required; record as GAP-060.
