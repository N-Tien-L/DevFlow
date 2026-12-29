# board-views-and-workload-ui Specification

## Purpose

Provide consistent, theme-aware, localized Board Views (Kanban, List, Timeline, Calendar), Backlog/Sprint planning, multi-assignee rendering, and Workload/Analytics reports over existing DevFlow backend contracts.

## Requirements

### Requirement: Multi-assignee rendering parity across board views

All board task surfaces (`TaskCard`, `BoardListView`, `BoardCalendarView`, `BoardTimelineView`, and `BacklogSprintPage`) SHALL render a task's `assigneeIds` list (falling back to `assigneeId` only when `assigneeIds` is absent) via a theme-aware, localized `AssigneeAvatarStack` that shows up to 3 avatars plus a `+N` overflow badge and enforces the 10-assignee limit in pickers.

#### Scenario: Task with multiple assignees across views

- **WHEN** a task has 4 assignees in `assigneeIds` and the user switches between Kanban, List, Timeline, Calendar, and Backlog/Sprint views
- **THEN** every view renders 3 avatar badges and a `+1` overflow indicator with accessible full-name labels in the active locale and dark/light theme surface rings

#### Scenario: Unassigned task and picker cap boundary

- **WHEN** a task has empty `assigneeIds` or a user attempts to add an 11th assignee in `CreateTaskModal` or `BulkActionToolbar`
- **THEN** unassigned tasks display the localized unassigned indicator and the picker blocks selection beyond 10 assignees without issuing an invalid API request

### Requirement: Kanban drag-and-drop and WIP preservation on @dnd-kit/react

Board Kanban interactions SHALL retain `@dnd-kit/react` (`DEC-022`), preserving column drag-and-drop, keyboard/menu moves, WIP overload visual warnings, optimistic concurrency conflict recovery, and Undo toast behavior across light and dark themes.

#### Scenario: Column exceeds WIP limit during move

- **WHEN** a member moves a task into a column whose active count exceeds `wipLimit`
- **THEN** the move completes using `@dnd-kit/react`, the column header displays a theme-aware overload warning, and the Undo toast remains actionable until expiry

#### Scenario: Optimistic version conflict or network failure on move

- **WHEN** a move or Undo request returns `409`/`412` or fails with a network error
- **THEN** the board reconciles with authoritative server state and surfaces a localized `ProblemDetail` error without leaving duplicate or phantom cards

### Requirement: Token-aligned analytics and workload reports

`BoardReportsPage` and `ReportCharts` SHALL consume the shared `--df-chart-*` and semantic status CSS variables (`DEC-018`) across light and dark themes while preserving the `#120` workload contract (active tasks exclude `DONE` columns and unassigned tasks are reported separately from per-member totals).

#### Scenario: Workload report separates unassigned tasks and highlights overload

- **WHEN** `GET /api/v1/boards/{boardId}/reports/workload` returns active member counts (excluding `DONE`), unassigned totals, and overloaded members
- **THEN** the summary displays active tasks and unassigned totals separately, renders overloaded members with semantic danger indicators, and uses `--df-chart-*` fills for chart series

#### Scenario: Invalid workload threshold or throttled report fetch

- **WHEN** a user submits a non-positive `maxTasks`/`maxPoints` threshold or the report API returns `429` or `503`
- **THEN** client validation blocks invalid thresholds inline, `429`/`503` responses preserve current filter inputs and surface a localized retry message (including `Retry-After` when present), and stale in-flight requests are aborted on filter change

### Requirement: Accessible board sub-navigation and sprint planning feedback

`BoardPage`, `BacklogSprintPage`, `BoardReportsPage`, and `BoardAutomationPage` SHALL expose consistent `<h1>` page headings, `BoardSubNav` active-page indication, keyboard-navigable `BoardViewSwitcher`, and clear feedback for sprint lifecycle invariants.

#### Scenario: Keyboard switching across board views and sub-navigation

- **WHEN** a member navigates `BoardViewSwitcher` with Arrow/Home/End keys or switches between Board, Backlog, Reports, and Automation via `BoardSubNav`
- **THEN** the active tab and `aria-current="page"` state update immediately without losing URL or workspace context and maintain WCAG contrast in both light and dark themes

#### Scenario: Starting a second active sprint is rejected

- **WHEN** a member attempts to start a planned sprint while another sprint on the board is already `ACTIVE`
- **THEN** the server conflict error is displayed cleanly in-page, the existing active sprint remains unchanged, and no local state becomes inconsistent
