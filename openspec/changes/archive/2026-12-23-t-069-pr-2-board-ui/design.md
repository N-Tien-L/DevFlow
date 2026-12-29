# Design

## Context

See `proposal.md` for motivation and historical T-069 acceptance criteria. On `origin/develop` (`a679d25a`), PR-0 (`#121`) established `--df-*` semantic status and `--df-chart-1..5` CSS variables, and PR `#120` shipped backend + partial Kanban support for multiple assignees (`assigneeIds[]`, `MAX_TASK_ASSIGNEES = 10`, and `BoardReportsService` active workload excluding `DONE` with separate `unassigned` totals).

Code inspection of `origin/develop@a679d25a` identified three concrete gaps for PR-2:
1. `BoardListView`, `BoardCalendarView`, `BoardTimelineView`, and `BacklogSprintPage` still read single `task.assigneeId`, dropping additional assignees from `#120`.
2. `AssigneeAvatarStack` hardcodes `ring-white` and Vietnamese strings (`"Chưa giao"`, `"Tôi"`, `"Người phụ trách:"`).
3. `ReportCharts` still uses hardcoded Tailwind utility fills (`bg-indigo-500`, `bg-violet-500`, `bg-rose-500`, `slate-*`) instead of `--df-chart-*` / `--df-*` tokens (`DEC-018`), and several board pages mix raw `slate-*` surfaces with `--df-*` tokens.

## Goals / Non-Goals

**Goals:**
- Normalize assignee extraction (`resolveTaskAssigneeIds(task)`) and render `AssigneeAvatarStack` across Kanban, List, Calendar, Timeline, and Backlog/Sprint views with full light/dark theme contrast and VI/EN localization.
- Migrate `ReportCharts` and `BoardReportsPage` to `--df-chart-*` and semantic status variables while preserving exact numeric/threshold/unassigned semantics from `#120`.
- Keep `@dnd-kit/react` (`DEC-022`), existing routes, STOMP subscriptions, filter presets, bulk actions, and undo flows intact.

**Non-Goals:**
- Zero backend changes: no new or modified REST endpoints, DTOs, `DevFlowEvent` classes, or Flyway migrations.
- No `TaskDetailModal` redesign (PR-3), Notification Inbox redesign (PR-4), or AI/CI panel changes (PR-5).
- No mock/fixture fallback paths or persona switchers in production frontend.

## Decisions

1. **Retain `@dnd-kit/react` (`DEC-022`)**: Keep the production Kanban DnD provider and existing drag/drop/keyboard handlers instead of adopting Gallery's `@dnd-kit/core`. *Alternative considered:* migrating to `@dnd-kit/core` — rejected to avoid duplicate DnD dependencies and regressions in WIP/optimistic-move/undo flows.
2. **Shared assignee resolver & localized `AssigneeAvatarStack`**: Extract a small helper (`task.assigneeIds?.length ? task.assigneeIds : (task.assigneeId ? [task.assigneeId] : [])`) so List, Calendar, Timeline, and Backlog/Sprint views all handle both `assigneeIds` and legacy single-assignee fixtures consistently, while replacing `ring-white` with `ring-[var(--df-surface)]` and wiring `useI18n()`. *Alternative considered:* duplicating avatar loops per view — rejected as error-prone.
3. **CSS-variable-driven `ReportCharts` (`DEC-018`)**: Map Burndown, CFD, Histogram, and Workload series fills to `--df-chart-1..5` and semantic status tokens (`--df-danger`, `--df-warning`, `--df-success`) so charts automatically adapt to Light and Dark themes without duplicating color palettes in JS.
4. **Contract & boundary invariants**:
   - **DevFlowEvents**: None added or modified; existing STOMP invalidations (`CARD_UPDATED`, `BOARD_UPDATED`, etc.) continue to drive live view refreshes.
   - **Database schema**: None — zero Flyway migrations; all table ownership remains unchanged.
   - **Security, observability, resilience**: Existing JWT auth, workspace membership checks, IDOR protections, RFC 7807 `ProblemDetail` parsing, `AbortController` stale-response cancellation on `BoardReportsPage`, and `Retry-After` handling on `429`/`503` are preserved; no tokens or PII are logged.

## Risks / Trade-offs

- [BoardListView sorting/filtering by assignee with multiple assignees] → Preserve existing `boardFilters.ts` multi-assignee matching (`#120`) and sort by primary resolved assignee name deterministically so existing unit tests and UX remain stable.
- [Dark-mode contrast regressions in SVG charts and avatar stacks] → Use PR-0 `--df-chart-*`, `--df-surface`, `--df-border`, and `--df-ink*` tokens and verify Light/Dark + VI/EN with Vitest and Playwright axe checks.
- [Large page files (`BoardPage.tsx` 3.1k LOC, `BacklogSprintPage.tsx` 1.3k LOC)] → Keep edits surgical and confined to assignee rendering, surface/heading tokens, and i18n keys without refactoring unrelated state logic.

## Migration Plan

- Single production frontend PR (`feature/T-069-pr-2-board-ui` → `develop`) after `npm run lint && npm test && npm run build`, `openspec validate t-069-pr-2-board-ui --strict`, and local Playwright smoke (Light/Dark, VI/EN, desktop/mobile).
- **Rollback**: Revert the single frontend PR cleanly; backend `#120` schema and APIs are untouched.
