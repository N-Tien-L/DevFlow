# Tasks

## 1. Multi-assignee rendering parity & localization (Slice A)

- [x] 1.1 Write failing Vitest cases for theme-aware/localized `AssigneeAvatarStack` (0, 1, 3, 4..10 assignees, VI/EN labels, `ring-[var(--df-surface)]`) and multi-assignee rendering in `BoardListView`, `BoardCalendarView`, `BoardTimelineView`, and `BacklogSprintPage` (`npx vitest run src/components/board/BoardListView.test.tsx src/components/board/BoardCalendarView.test.tsx src/components/board/BoardTimelineView.test.tsx src/pages/BacklogSprintPage.test.tsx`).
- [x] 1.2 Add a shared `resolveTaskAssigneeIds` helper, localize `AssigneeAvatarStack` via `useI18n()` with dark-theme surface rings, and wire `AssigneeAvatarStack` across `BoardListView`, `BoardCalendarView`, `BoardTimelineView`, `BacklogSprintPage`, and `TaskCard` while keeping `CreateTaskModal` / `BulkActionToolbar` / `TaskAssigneeMultiPicker` capped at 10 assignees (`#120`). Verify targeted Vitest suites pass.

## 2. Token-aligned Analytics & Workload Reports (Slice B)

- [x] 2.1 Write failing Vitest cases in `BoardReportsPage.test.tsx` (and chart unit tests) asserting `--df-chart-*` / semantic status token usage in `ReportCharts`, `#120` workload parity (active tasks exclude `DONE`, `unassignedTaskCount`/`unassignedStoryPoints` rendered separately, overload badge/alert), invalid threshold rejection, and `429`/`503` retry recovery without losing filter state (`npx vitest run src/pages/BoardReportsPage.test.tsx`).
- [x] 2.2 Migrate `ReportCharts.tsx` (Burndown, CFD, Duration Histograms, WorkloadChart) and `BoardReportsPage.tsx` to `--df-chart-*` and `--df-*` semantic tokens (`DEC-018`) with VI/EN localization and preserved `AbortController` stale-request guards. Verify `BoardReportsPage.test.tsx` passes.

## 3. Kanban `@dnd-kit/react`, Board views & Backlog/Sprint polish (Slice C)

- [x] 3.1 Add Vitest regression coverage for `BoardColumnView`, `BoardViewSwitcher`, `BoardPage` (WIP overload warning, optimistic move conflict recovery, Undo toast, keyboard view switching), and `BacklogSprintPage` (single-active-sprint conflict handling, backlog reorder, sprint complete). Verify tests run against `@dnd-kit/react` (`DEC-022`).
- [x] 3.2 Align light/dark `--df-*` surface/heading contrast, `<h1>` hierarchy, `BoardSubNav`, and VI/EN labels across `BoardPage`, `BoardColumnView`, `BacklogSprintPage`, and `BoardAutomationPage` without altering routes, STOMP sync, or `@dnd-kit/react` drag behavior. Verify targeted board Vitest suites pass.

## 4. Verification & Delivery

- [x] 4.1 Run full frontend gates (`cd frontend && npm run lint && npm test && npm run build`), verify backend boundaries/tests remain untouched (`cd backend && ./gradlew :verifyModuleBoundaries`), and run `openspec validate t-069-pr-2-board-ui --strict`.
- [ ] 4.2 Run local Playwright smoke across Kanban, List, Timeline, Calendar, Backlog/Sprint, and Reports (Light/Dark, VI/EN, desktop/mobile, axe checks, multi-assignee display, workload unassigned/overload, and `@dnd-kit/react` drag/keyboard move). Record redacted evidence under `docs/product-registry/evidence/pr-2/`.
- [x] 4.3 Complete independent read-only code review (UI/A11y/i18n/regression) and open the PR against `develop` (`gh pr create --base develop`) with verification and rollback notes. (https://github.com/N-Tien-L/DevFlow/pull/123; cross-family review waived while Codex quota is exhausted)
