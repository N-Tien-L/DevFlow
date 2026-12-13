# Change: Complete Frontend Kanban Board, Column, and Task CRUD UI

- **Author:** Tien Lam (@tienlam15)
- **Status:** In Progress

## Why

The backend (`board-impl`) already implements full REST CRUD endpoints for boards (`POST/PATCH/DELETE /api/v1/boards`), columns (`POST/PATCH/DELETE /api/v1/boards/{boardId}/columns`, `/api/v1/columns/{columnId}`), and tasks (`POST /api/v1/columns/{columnId}/tasks`, `DELETE /api/v1/tasks/{taskId}`), along with workspace membership authorization, rate limiting, audit logging, and STOMP realtime broadcasts.

However, the React SPA currently has no UI to create or manage boards, no UI to create/edit/delete columns, no manual UI on Kanban columns to create tasks (only AI ChatPanel proposals can create tasks), and no delete button in `TaskDetailModal`. When a user creates a new workspace and opens `/boards`, they hit a dead-end empty screen with a misleading message telling them to wait for an administrator to create a board, even when they are the workspace `OWNER`.

## What Changes

- **Frontend API & Validation Foundation (Wave 0):**
  - Add `createBoard`, `updateBoard`, `deleteBoard`, `createColumn`, `updateColumn`, `deleteColumn`, and `deleteTask` to `frontend/src/api/boardApi.ts`, and extend `createTask` with optional `assigneeId` and `dueDate` fields matching `CreateTaskRequest`.
  - Add `frontend/src/board/boardValidation.ts` with backend-matching length limits, `DEFAULT_KANBAN_COLUMNS` preset, field validators, and RFC 7807 `ProblemDetail` code-based error mapping (`boardCrudErrorMessage`).
  - Add reusable SVG icons (`TrashIcon`, `SettingsIcon`, `RotateCcwIcon`) to `frontend/src/components/common/Icons.tsx`.
- **Board Lifecycle UI (Wave 1A & 1D):**
  - Add `CreateBoardModal` with optional default 4-column Kanban template (`Cần làm`, `Đang làm`, `Chờ duyệt`, `Hoàn thành`) or empty board, partial-failure resilience, and rate-limit countdown.
  - Add `BoardSettingsModal` for editing board name/description, archiving/restoring (`PATCH { archived }`), and permanently deleting a board with explicit name confirmation.
  - Add `+ Tạo board` triggers to `BoardTopBar` (desktop bar, mobile switcher strip, and account menu).
- **Column Lifecycle UI (Wave 1B):**
  - Add `ColumnModal` supporting create, rename, `statusCategory` update (guarded when column has tasks), and delete (guarded for empty columns).
  - Add column edit trigger in header and `+ Thêm công việc` button in footer of `BoardColumnView`.
- **Manual Task Create & Delete UI (Wave 1C):**
  - Add `CreateTaskModal` allowing workspace members to create tasks in any column with title, description, priority, assignee, and due date.
  - Add a two-step Delete Task confirmation action inside `TaskDetailModal`.
- **BoardPage Integration & Realtime Reconciliation (Wave 2):**
  - Wire all modals and actions into `BoardPage.tsx`, replacing dead-end empty states (empty workspace and empty board) with direct CTAs, adding trailing `+ Thêm cột` card on active boards, and keeping local state + `boards` list + workspace URL query consistent with idempotent STOMP realtime sync.

## Non-Goals

- No backend code changes, no new REST endpoints, and no Flyway database migrations.
- No changes to workspace RBAC rules (any authenticated workspace member can manage boards/columns/tasks, matching `BoardManagementService`).
