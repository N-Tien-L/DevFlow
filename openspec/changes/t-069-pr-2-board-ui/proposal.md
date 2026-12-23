# Proposal

## Why

PR #121 (PR-0) landed shared `--df-*` semantic and chart tokens and PR #122 (PR-1) aligned workspace administration on `origin/develop` (`a679d25a`). Across the board workspace, however, `BoardListView`, `BoardCalendarView`, `BoardTimelineView`, and `BacklogSprintPage` still render only single `task.assigneeId` instead of the multi-assignee `assigneeIds[]` contract shipped in `#120`, `AssigneeAvatarStack` uses light-only rings and hardcoded Vietnamese strings, and `ReportCharts` / `BoardReportsPage` still use hardcoded Tailwind chart fills instead of the PR-0 `--df-chart-*` semantic tokens (`DEC-018`).

Historical acceptance from [T-069](https://trello.com/c/8RNulbvL/96-t-069-implement-backlog-sprint-planning-advanced-progress-workload-reports), quoted from its archived proposal. This UI migration does not reopen the ticket or alter backend contracts.

> Backlog has drag-and-drop rank ordering persisted durably; start/complete sprint moves tasks according to user selection.
>
> Cycle Time, Lead Time, Cumulative Flow, and Burndown reports compute accurately on a fixture dataset (verified by automated tests asserting exact numbers).
>
> Workload view displays task count and story points per developer and warns when overloaded.
>
> Starting a sprint is rejected when the board already has an active sprint; completing a sprint handles unfinished tasks according to the user's choice.

## What Changes

- Unify multiple-assignee rendering (`assigneeIds[]`, up to 10 assignees per `#120`) across `BoardListView`, `BoardCalendarView`, `BoardTimelineView`, `BacklogSprintPage`, and `TaskCard` using a theme-aware, i18n-localized `AssigneeAvatarStack` (replacing light-only `ring-white` and hardcoded Vietnamese strings).
- Preserve `@dnd-kit/react` across Kanban drag-and-drop (`DEC-022`), WIP overload warnings, optimistic version conflict recovery, keyboard/touch move controls, and Undo toast behavior without introducing `@dnd-kit/core`.
- Migrate `ReportCharts` (Burndown, CFD, Cycle Time/Lead Time histograms, and Developer Workload) and `BoardReportsPage` to PR-0 `--df-chart-*` and semantic status tokens (`DEC-018`) while strictly preserving the `#120` workload contract (active tasks exclude `DONE` columns, unassigned tasks remain separated in `unassignedTaskCount`/`unassignedStoryPoints`, and threshold validation/error handling remain intact).
- Align board sub-navigation (`BoardSubNav`), view switcher (`BoardViewSwitcher`), page heading/surface tokens, dark-theme contrast, and VI/EN localization across `BoardPage`, `BacklogSprintPage`, `BoardReportsPage`, and `BoardAutomationPage` while keeping all existing routes, filter presets, bulk actions, and STOMP real-time synchronization unchanged.

## Capabilities

### New Capabilities

- `board-views-and-workload-ui`: covers theme-aware, localized board view presentation (Kanban, List, Timeline, Calendar), Backlog/Sprint planning UI, multi-assignee display parity (`assigneeIds[]`, max 10), and token-aligned Workload/Analytics reports over existing production backend contracts.

### Modified Capabilities

None. Existing backend and functional contracts in `board-crud-ui`, `board-list-view-and-bulk-operations`, `board-timeline-calendar-and-wip`, `backlog-sprints-and-reports`, and `board-automation-and-templates` remain unchanged.

## Impact

| Area | Owner | Impact |
|---|---|---|
| Frontend (`frontend/src/components/board/`, `frontend/src/pages/`, `frontend/src/i18n/`) | Xuan Le (board domain) / Tien Lam (UI migration execution) | UI/token/i18n/multi-assignee rendering updates in `AssigneeAvatarStack`, `BoardListView`, `BoardCalendarView`, `BoardTimelineView`, `TaskCard`, `BoardColumnView`, `ReportCharts`, `BoardReportsPage`, `BacklogSprintPage`, `BoardAutomationPage`, `messages.vi.ts`, `messages.en.ts`, and targeted Vitest suites |
| Backend (`backend/*`) | Xuan Le | **No changes** — zero API, DTO, event, or Flyway migration changes; `#120` contract preserved verbatim |
| Dependencies (`frontend/package.json`) | Shared | **No changes** — `@dnd-kit/react` retained per `DEC-022` |

### Out of Scope

- Backend API, DTO, Spring event, or Flyway database schema changes (including any change to `#120` max-10 assignee cap or workload SQL).
- Replacing `@dnd-kit/react` with `@dnd-kit/core` (`DEC-022`).
- `TaskDetailModal` minimalist redesign / `Cấu hình` modal (deferred to PR-3; `DEC-023` keeps production 255/5000 limits).
- Notification Inbox & Mute redesign (PR-4) and AI/CI panels (PR-5).
- Adding mock fixtures, persona switchers, or prototype-only controls to production frontend.
