# board-crud-ui Specification

## Purpose

Provides complete frontend CRUD modals and controls for creating, updating, archiving, restoring, and deleting boards, columns, and tasks while handling RFC 7807 ProblemDetail errors and realtime synchronization safely.

## Requirements

### Requirement: Workspace members can create boards from empty workspaces and the top bar
Any authenticated member of an active workspace SHALL be able to open a Create Board modal from the empty-workspace panel on `/boards` and from `BoardTopBar`. Submitting a valid board name and optional description SHALL call `POST /api/v1/boards`, optionally create the 4 standard Kanban columns sequentially, update the workspace board list, and navigate to `/boards/:boardId`.

#### Scenario: Creating a board with the default 4-column template
- **WHEN** a workspace member opens the Create Board modal, enters a valid name, keeps the default Kanban template selected, and submits
- **THEN** the client calls `POST /api/v1/boards` followed sequentially by `POST /api/v1/boards/{boardId}/columns` for the 4 default columns (`TODO`, `IN_PROGRESS`, `IN_REVIEW`, `DONE`), updates the board list, and navigates to the new board

#### Scenario: Partial column creation failure never duplicates the board
- **WHEN** `POST /api/v1/boards` succeeds but one of the subsequent default `POST /api/v1/boards/{boardId}/columns` calls fails
- **THEN** the modal closes, calls `onCreated` with the created board and a warning notice, and navigates to the created board without leaving a retry state that would create a second board

#### Scenario: Empty workspace empty-state copy and CTA
- **WHEN** a user opens a workspace with zero boards
- **THEN** the empty state displays a primary `+ Tạo board mới` button alongside workspace switcher links and does not instruct the user to wait for an administrator

### Requirement: Workspace members can update, archive, restore, and delete boards
Members viewing a board SHALL be able to open `BoardSettingsModal` to update board name/description (`PATCH /api/v1/boards/{boardId}`), archive or restore the board (`PATCH /api/v1/boards/{boardId}` with only `{ archived }`), or permanently delete the board (`DELETE /api/v1/boards/{boardId}`) after typing the exact board name to confirm.

#### Scenario: Restoring an archived board sends only the archived flag
- **WHEN** a user opens settings for an archived board
- **THEN** name and description inputs are disabled, and clicking Restore sends `PATCH /api/v1/boards/{boardId}` with body `{ "archived": false }` and no other fields

#### Scenario: Deleting a board requires exact name confirmation and keeps workspace context
- **WHEN** a user deletes the current board after typing its exact name
- **THEN** the client calls `DELETE /api/v1/boards/{boardId}`, removes the board from the switcher list, and navigates to another board in the same workspace or `/boards?workspace=<workspaceId>`

### Requirement: Workspace members can create, edit, and delete columns on active boards
On an active (non-archived) board, members SHALL be able to create columns from the zero-columns empty state (including a 1-click 4-column preset action) or from a trailing `+ Thêm cột` button in the Kanban lane track, edit a column's name or `statusCategory` (`PATCH /api/v1/columns/{columnId}`), and delete an empty column (`DELETE /api/v1/columns/{columnId}`).

#### Scenario: Editing or deleting a non-empty column enforces backend invariants
- **WHEN** a user opens `ColumnModal` for a column containing at least one task (`totalElements > 0`)
- **THEN** changing `statusCategory` and deleting the column are disabled with explanatory Vietnamese guidance, and any server `409 COLUMN_NOT_EMPTY` response renders a clear localized error

#### Scenario: Archived boards lock column mutations
- **WHEN** the active board has `archived === true`
- **THEN** `+ Thêm cột`, column edit triggers, and `+ Thêm công việc` buttons are hidden or disabled

### Requirement: Workspace members can manually create tasks from columns and delete tasks from task details
On an active board, each `BoardColumnView` SHALL expose a `+ Thêm công việc` button opening `CreateTaskModal` pre-targeted at that column (`POST /api/v1/columns/{columnId}/tasks` with title, optional description, priority, assignee, and due date). `TaskDetailModal` SHALL expose a two-step Delete Task confirmation calling `DELETE /api/v1/tasks/{taskId}` when editable and non-archived.

#### Scenario: Creating a task updates the column idempotently alongside STOMP realtime sync
- **WHEN** a user submits `CreateTaskModal` and receives the created `TaskListItem`
- **THEN** the task is reflected in the target column without duplicating when the STOMP `CARD_CREATED` echo arrives, and board progress insights refresh

#### Scenario: Deleting a task requires two-step confirmation
- **WHEN** a user clicks Delete in `TaskDetailModal`
- **THEN** an inline confirmation step is shown before calling `DELETE /api/v1/tasks/{taskId}`, and confirming closes the modal and removes the task from the board

### Requirement: All board, column, and task mutations handle RFC 7807 ProblemDetail errors safely
All new modals and actions SHALL branch on `problemCode(reason)` and `fieldErrors(reason)` from `api/problemDetail.ts`, honor `retryAfterSeconds` with countdown feedback on `429 RATE_LIMIT_EXCEEDED`, report uncertain network failures (`ApiError.uncertain`) cleanly, and never display raw stack traces or leak secrets.

#### Scenario: Rate-limited mutation disables submit with countdown
- **WHEN** any create, update, or delete endpoint returns `429` with `RATE_LIMIT_EXCEEDED` and `retryAfterSeconds`
- **THEN** the form displays a localized wait message and disables submission until the countdown finishes
