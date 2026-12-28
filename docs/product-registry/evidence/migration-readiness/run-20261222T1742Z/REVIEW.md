# Migration Readiness Review — Round 2 (Post Multiple Assignees `#120`)

- **Run ID:** `run-20261222T1742Z`
- **Timestamp (UTC):** `2026-12-22T17:42:59Z` (deadline `2026-12-22T17:57:51Z`)
- **Mode:** Inline, 0 workers (Batch 7 running in parallel — snapshot recorded without waiting)
- **Model verified:** `Gemini Helium (Medium)`
- **Previous Run:** [run-20261222T1724Z](../run-20261222T1724Z/REVIEW.md)

## 1. Snapshot & Drift (Round 1 → Round 2)

| Metric | Round 1 (`1882cb94` / `91d6d5c1`) | Round 2 (`8640b8d4` / `e9cb0b39`) |
| --- | --- | --- |
| `HEAD` | `1882cb94066bdf7a251b9a5e0447ef9c1e0a0770` | `8640b8d46e5ec6d4320ca647125d7c1d1d9de1f2` (merges `e9cb0b39`) |
| `origin/develop` | `91d6d5c1f8c4d4921d3f214111c8d407b7891747` | `e9cb0b396ec20572ac8d09a737fdb4fc4e831821` (`feat(board,frontend): support multiple assignees per task (#120)`) |
| Worktree dirty count | `97` | `100` (Batch 7 running in parallel) |
| `check-stale.mjs` revision fields changed | `0` | **`2`** (`head` + `originDevelop`) |
| Production paths changed | `0` | **`54`** (`+2017 / -241` from PR #120) |
| Preview paths changed | `33` | **`42`** |
| Evidence stale records | `72` | `72` |
| Affected counts | `S:12 C:26 I:29 D:10 G:29 R:30 U:6` | **`S:17 C:34 I:34 D:16 G:31 R:58 U:11`** |
| `test.mjs:64` | FAIL (`TaskDetail.tsx`: `96f7c375...` vs `b8c928c9...`) | FAIL (same file & hash) |

Exact SHA-256 checksums of all 8 canonical JSON files are stored in [checksums.txt](checksums.txt). Raw stale report is stored in [check-stale.json](check-stale.json).

> **Parallel note:** Agent Batch 7 is editing the worktree concurrently. Any conclusion referencing preview files (`docs/component-gallery/src/**`) must be re-run after Batch 7 settles and the Registry baseline is refreshed.

## 2. Multiple Assignees Status on `origin/develop` (`e9cb0b39`) — **MERGED**

PR `#120` resolved the production contract blocker identified in Round 1:

- **Database:** `backend/app/src/main/resources/db/migration/V49__add_task_assignees.sql` creates `task_assignees(task_id, user_id, position, assigned_at)`, index `idx_task_assignees_user_id`, and backfills from `tasks.assignee_id`.
- **Backend contract:** `TaskAssigneeReader.java:23` defines `MAX_TASK_ASSIGNEES = 10`; `BoardApiException.java:100,104,108` defines `INVALID_ASSIGNEE`, `ASSIGNEE_LIMIT_EXCEEDED`, `BOARD_ARCHIVED`. All board/task/backlog/schedule/bulk DTOs, `BoardExportService`, `BoardCsvExporter`, `BoardPdfExporter`, `BoardReportsService`, `MyTasksService`, `BoardAutomationEngine`, `AccountCleanupProcessor`, and `NotificationEventListeners` updated, with `TaskAssigneeReaderTest` and `TaskMultiAssigneeApiH2IntegrationTest`.
- **Frontend contract:** `frontend/src/types/board.ts:52,145` (`assigneeIds`), `boardValidation.ts:11,184,204,206` (`MAX_TASK_ASSIGNEES = 10`), `TaskAssigneeMultiPicker.tsx` (+ tests), `AssigneeAvatarStack.tsx`, wired into `CreateTaskModal`, `TaskDetailModal`, `TaskCard`, `BoardColumnView`, `BulkActionToolbar`, `BoardPage`, and `boardFilters.ts`.
- **Remaining Prototype-only gaps (NOT production blockers):**
  - `docs/component-gallery/src/product/board-review/model.ts:219` bulk `assign` still only sets `task.owner` (leaving stale `assigneeIds`).
  - `docs/component-gallery/src/product/board-review/reports.ts:114` workload still groups only by `task.owner`.

## 3. Updated Blockers & Decision Gates

- **Registry readiness (unchanged):** `0/73` `READY`, `8` `BLOCKED` (`CAP-AUTH-001`, `CAP-TASK-001`, `CAP-TASK-003`, `CAP-GITCI-003`, `CAP-AI-001/002/004`, `CAP-RT-004`), `65` `NOT_ASSESSED`.
- **`DEC-018` (`NEEDS_REVIEW`):** Semantic CSS tokens (`--df-success`/`warning`/`destructive`) parity — **blocks PR #1**.
- **`DEC-022` (`NEEDS_REVIEW`):** Production keeps **`@dnd-kit/react` `^0.5.0`**; do NOT bring in Gallery Kibo Kanban's `@dnd-kit/core` `^6.3.1`.
- **`DEC-023` / `GAP-060` (`MISMATCH`):** Gallery `docs/component-gallery/src/sections/TaskDetail.tsx` still has `maxLength={160}` (line 258) / `maxLength={1500}` (line 384) vs production `TaskDetailModal.tsx` `255` (line 1394) / `10_000` desc (line 1440) / `5000` comment (line 1690).
- **`DEC-024`:** Workspace Settings (`CAP-WORK-002` / `GAP-013`) and Audit (`CAP-WORK-007` / `GAP-014`) approval in `OWNER_APPROVALS.md` is still mock-preview only.
- **Registry hygiene:** `test.mjs:64` mismatch (`TaskDetail.tsx`) and 2-field baseline drift (`head` + `originDevelop`) need a fresh baseline snapshot after Batch 7 finishes.

## 4. Updated First PR Proposal & Sequence

- **PR #1 (unchanged — smallest, safest):** CSS token & semantic color alignment in `frontend/src/index.css` only (zero behavior/dep/DnD changes, keep `devflow.appearance` and `/fonts/manrope-*.woff2`). **Start gate:** Owner approves `DEC-018`.
- **Subsequent PRs:**
  1. **PR #2:** `WorkspaceSettingsPage` visual layout (`CAP-WORK-002`, after `GAP-013` parity + `DEC-024` prod scope).
  2. **PR #3:** `WorkspaceAuditLogPage` visual layout (`CAP-WORK-007`, after `GAP-014` parity + `DEC-024` prod scope).
  3. **PR #4:** Shell polish (`CAP-SHELL-001/003/004`).
  4. **PR #5:** Board Card & Column visual skin **on existing `@dnd-kit/react`** — **MUST preserve `AssigneeAvatarStack` and `assigneeIds` from PR #120**.
  5. **PR #6:** Task Detail read-only layout — **MUST preserve `TaskAssigneeMultiPicker`, `assigneeIds`, and `255`/`10_000`/`5000` limits** (after `DEC-023` / `GAP-060` resolved and Batch 6 `GAP-035` persistence checked).

> **Note:** Separate Multiple Assignees production track from Round 1 is **closed** (shipped in `e9cb0b39`). Re-run `check-stale.mjs` and Registry baseline update after Batch 7 completes.
