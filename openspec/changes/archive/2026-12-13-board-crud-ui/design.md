# Design: board-crud-ui

## 1. Frozen Backend REST Contracts (Read-Only — Do Not Modify Backend)

| Operation | Method & Path | Request JSON | Success Response | Key Error Codes (`ProblemDetail.code`) |
|---|---|---|---|---|
| Create Board | `POST /api/v1/boards` | `{ workspaceId: string, name: string, description?: string \| null }` | `201 BoardResponse` (`columns: []`) | `WORKSPACE_ACCESS_DENIED` (403), `FIELD_REQUIRED` / `FIELD_TOO_LONG` / `DESCRIPTION_TOO_LONG` / `VALIDATION_FAILED` (400), `RATE_LIMIT_EXCEEDED` (429) |
| Update/Archive/Restore Board | `PATCH /api/v1/boards/{boardId}` | Subset of `{ name?, description?, archived? }` (omit unchanged keys; restore MUST send only `{ archived: false }`) | `200 BoardResponse` | `BOARD_ARCHIVED` (409), `BOARD_BUSY` (409), `RESOURCE_NOT_FOUND` (404), `RATE_LIMIT_EXCEEDED` (429) |
| Delete Board | `DELETE /api/v1/boards/{boardId}` | none | `204 No Content` | `RESOURCE_NOT_FOUND` (404), `BOARD_BUSY` (409), `RATE_LIMIT_EXCEEDED` (429) |
| Create Column | `POST /api/v1/boards/{boardId}/columns` | `{ name: string, statusCategory: ColumnStatusCategory }` | `201 ColumnResponse` | `BOARD_ARCHIVED` (409), `COLUMN_LIMIT_REACHED` (409), `FIELD_REQUIRED` / `FIELD_TOO_LONG` (400), `RATE_LIMIT_EXCEEDED` (429) |
| Update Column | `PATCH /api/v1/columns/{columnId}` | Subset of `{ name?, statusCategory? }` | `200 ColumnResponse` | `BOARD_ARCHIVED` (409), `COLUMN_NOT_EMPTY` (409), `RESOURCE_NOT_FOUND` (404), `RATE_LIMIT_EXCEEDED` (429) |
| Delete Column | `DELETE /api/v1/columns/{columnId}` | none | `204 No Content` | `BOARD_ARCHIVED` (409), `COLUMN_NOT_EMPTY` (409), `RESOURCE_NOT_FOUND` (404), `RATE_LIMIT_EXCEEDED` (429) |
| Create Task | `POST /api/v1/columns/{columnId}/tasks` | `{ title: string, description?: string \| null, priority?: TaskPriority, assigneeId?: string \| null, dueDate?: string \| null }` | `201 TaskListItem` | `BOARD_ARCHIVED` (409), `TASK_LIMIT_REACHED` (409), `TASK_KEY_RANGE_EXHAUSTED` (409), `INVALID_ASSIGNEE` (400), `INVALID_DUE_DATE` (400), `RATE_LIMIT_EXCEEDED` (429) |
| Delete Task | `DELETE /api/v1/tasks/{taskId}` | none | `204 No Content` | `BOARD_ARCHIVED` (409), `RESOURCE_NOT_FOUND` (404), `RATE_LIMIT_EXCEEDED` (429) |

## 2. Frozen Frontend Module Contracts (Wave 0 -> Wave 1 -> Wave 2)

### 2.1 `frontend/src/api/boardApi.ts`
```ts
export function createBoard(
  request: ApiRequest,
  input: { workspaceId: string; name: string; description?: string | null },
): Promise<BoardResponse>;

export function updateBoard(
  request: ApiRequest,
  boardId: string,
  patch: { name?: string; description?: string | null; archived?: boolean },
): Promise<BoardResponse>;

export function deleteBoard(request: ApiRequest, boardId: string): Promise<void>;

export function createColumn(
  request: ApiRequest,
  boardId: string,
  input: { name: string; statusCategory: ColumnStatusCategory },
): Promise<ColumnResponse>;

export function updateColumn(
  request: ApiRequest,
  columnId: string,
  patch: { name?: string; statusCategory?: ColumnStatusCategory },
): Promise<ColumnResponse>;

export function deleteColumn(request: ApiRequest, columnId: string): Promise<void>;

export function createTask(
  request: ApiRequest,
  columnId: string,
  input: {
    title: string;
    description?: string | null;
    priority?: TaskPriority;
    assigneeId?: string | null;
    dueDate?: string | null;
  },
): Promise<TaskListItem>;

export function deleteTask(request: ApiRequest, taskId: string): Promise<void>;
```

### 2.2 `frontend/src/board/boardValidation.ts`
```ts
export const BOARD_NAME_MAX_LENGTH = 255;
export const BOARD_DESCRIPTION_MAX_LENGTH = 10_000;
export const COLUMN_NAME_MAX_LENGTH = 100;
export const TASK_TITLE_MAX_LENGTH = 255;
export const TASK_DESCRIPTION_MAX_LENGTH = 10_000;

export const DEFAULT_KANBAN_COLUMNS: ReadonlyArray<{
  name: string;
  statusCategory: ColumnStatusCategory;
}> = [
  { name: 'Cần làm', statusCategory: 'TODO' },
  { name: 'Đang làm', statusCategory: 'IN_PROGRESS' },
  { name: 'Chờ duyệt', statusCategory: 'IN_REVIEW' },
  { name: 'Hoàn thành', statusCategory: 'DONE' },
];

export function validateBoardName(value: string): string | undefined;
export function validateBoardDescription(value: string): string | undefined;
export function validateColumnName(value: string): string | undefined;
export function validateTaskTitle(value: string): string | undefined;
export function validateTaskDescription(value: string): string | undefined;
export function boardCrudErrorMessage(reason: unknown, fallback?: string): string;
```

### 2.3 Shared Icons (`frontend/src/components/common/Icons.tsx`)
Add `TrashIcon`, `SettingsIcon`, `RotateCcwIcon` using the exact `IconProps` + `clsx` + `aria-hidden="true"` conventions already in `Icons.tsx`.

### 2.4 Component Prop Contracts (Wave 1 -> Wave 2)
- `CreateBoardModalProps`:
  `{ workspaceId: string; workspaceName: string; onClose(): void; onCreated(board: BoardResponse, partialWarning?: string): void }`
- `BoardSettingsModalProps`:
  `{ board: BoardState; onClose(): void; onUpdated(board: BoardResponse): void; onDeleted(boardId: string): void }`
- `ColumnModalProps`:
  `({ mode: 'create'; boardId: string; onClose(): void; onSaved(column: ColumnResponse): void } | { mode: 'edit'; column: BoardColumn; onClose(): void; onSaved(column: ColumnResponse): void; onDeleted(columnId: string): void })`
- `BoardColumnViewProps` additions (all optional):
  `canManage?: boolean; onAddTask?(columnId: string): void; onEditColumn?(column: BoardColumn): void;`
- `CreateTaskModalProps`:
  `{ columns: ColumnResponse[]; initialColumnId: string; workspaceMembers: WorkspaceMember[]; onClose(): void; onCreated(task: TaskListItem): void }`
- `TaskDetailModalProps` addition (optional):
  `onDeleted?(taskId: string): void;`
- `BoardTopBarProps` addition (optional):
  `onCreateBoard?(): void;`

## 3. Accessibility & UX Conventions

- All new modals use native `<dialog>` with `dialogRef.current.showModal()`, `className="devflow-dialog ..."`, `onCancel` handling (`Escape`), backdrop click closing when not submitting, `aria-labelledby`, and `useCountdown()` for 429 rate-limit feedback.
- Tests run in Vitest + jsdom (`// @vitest-environment jsdom`). Note: jsdom does not implement `HTMLDialogElement.prototype.showModal`/`close` natively in all environments, so components MUST guard `dialogRef.current?.showModal?.()` (falling back cleanly to setting `open` attribute when `showModal` is absent in jsdom, matching `TaskDetailModal.tsx`!).
- Vietnamese UI copy matching existing screens (`BoardPage.tsx`, `WorkspaceCreatePage.tsx`, `TaskDetailModal.tsx`).
