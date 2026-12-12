# Tasks: board-crud-ui

## Wave 0 — Foundation (API Client, Validation/Errors, Icons)
- [x] 0.1 Add `createBoard`, `updateBoard`, `deleteBoard`, `createColumn`, `updateColumn`, `deleteColumn`, `deleteTask`, and extend `createTask` in `frontend/src/api/boardApi.ts`
- [x] 0.2 Add unit tests in `frontend/src/api/boardApi.test.ts` covering endpoints, HTTP methods, PATCH payload omission, and 204 responses
- [x] 0.3 Create `frontend/src/board/boardValidation.ts` and `frontend/src/board/boardValidation.test.ts` (length constants, `DEFAULT_KANBAN_COLUMNS`, validators, RFC 7807 `boardCrudErrorMessage`)
- [x] 0.4 Add `TrashIcon`, `SettingsIcon`, `RotateCcwIcon` to `frontend/src/components/common/Icons.tsx`

## Wave 1A — Board Modals (Workhorse 1A)
- [x] 1A.1 Create `frontend/src/components/board/CreateBoardModal.tsx` with default 4-column template / empty board option, sequential column creation with partial-failure resilience, validation, and 429 countdown
- [x] 1A.2 Create `frontend/src/components/board/CreateBoardModal.test.tsx`
- [x] 1A.3 Create `frontend/src/components/board/BoardSettingsModal.tsx` with rename/description, archive/restore (single-field `{ archived: false }` on restore), and typed-name delete confirmation
- [x] 1A.4 Create `frontend/src/components/board/BoardSettingsModal.test.tsx`

## Wave 1B — Column Management UI (Workhorse 1B)
- [x] 1B.1 Create `frontend/src/components/board/ColumnModal.tsx` supporting create, rename, statusCategory change (guarded when column non-empty), and empty-column delete confirmation
- [x] 1B.2 Create `frontend/src/components/board/ColumnModal.test.tsx`
- [x] 1B.3 Update `frontend/src/components/board/BoardColumnView.tsx` with optional `canManage`, `onAddTask`, `onEditColumn` (header edit button + footer `+ Thêm công việc` button)
- [x] 1B.4 Create `frontend/src/components/board/BoardColumnView.test.tsx`

## Wave 1C — Task Creation & Deletion UI (Workhorse 1C)
- [x] 1C.1 Create `frontend/src/components/board/CreateTaskModal.tsx` with title, column selector, priority, assignee, dueDate, description, validation, and RFC 7807 error/countdown handling
- [x] 1C.2 Create `frontend/src/components/board/CreateTaskModal.test.tsx`
- [x] 1C.3 Update `frontend/src/components/board/TaskDetailModal.tsx` to add optional `onDeleted` prop and two-step Delete Task confirmation calling `deleteTask`
- [x] 1C.4 Extend `frontend/src/components/board/TaskDetailModal.test.tsx` with delete task confirmation, cancel, read-only hiding, and error tests

## Wave 1D — TopBar Trigger (Workhorse 1D)
- [x] 1D.1 Update `frontend/src/components/layout/BoardTopBar.tsx` with optional `onCreateBoard` trigger on desktop bar, mobile switcher strip, and account dropdown menu
- [x] 1D.2 Extend `frontend/src/components/layout/BoardTopBar.test.tsx` covering `+ Tạo board` trigger visibility and click handling

## Wave 2 — Integration, Verification Gates & Fresh Review
- [x] 2.1 Integrate all modals, empty-workspace CTA, empty-board column CTAs (including 1-click 4-column preset), trailing `+ Thêm cột` card, board settings trigger, and idempotent state/realtime updates in `frontend/src/pages/BoardPage.tsx`
- [x] 2.2 Create `frontend/src/pages/BoardPage.crud.test.tsx` testing end-to-end mocked CRUD flows
- [x] 2.3 Run full Node 22 frontend CI gate (`docker compose -f docker-compose.test.yml run --rm frontend-check`) and `openspec validate board-crud-ui --strict`
- [x] 2.4 Rebuild local Docker frontend (`http://localhost:3000`) and complete fresh pre-PR review (`devflow-reviewer` checklist) with all blockers/warnings resolved
