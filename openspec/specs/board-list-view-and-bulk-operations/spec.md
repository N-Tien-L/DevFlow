# board-list-view-and-bulk-operations Specification

## Purpose

Lets workspace members view boards as a synchronized sortable table, persist personal and shared board filter presets server-side, apply multi-select bulk updates with per-task outcomes, and safely undo recent drag or archive actions.

## Requirements

### Requirement: Board list view renders synchronized board tasks with column sorting and filtering
The board UI SHALL expose a view switcher toggling between Kanban and List/Table views over the same loaded board state, filter predicate, and STOMP real-time subscription. The table SHALL support sorting by task key, title, column, priority, assignee, issue type, story points, and due date, and SHALL reflect remote STOMP changes without losing active sort or filter state.

#### Scenario: Switching to List view sorts and filters live board tasks
- **WHEN** a member switches from Kanban to List view, applies a priority filter, and sorts ascending by due date
- **THEN** the table displays the exact matching active tasks in sorted order, updates immediately on STOMP mutations, and preserves filters when switching back to Kanban

#### Scenario: Partially hydrated board indicates incomplete results cleanly
- **WHEN** a column page fails to load or reaches the hydration cap in List view
- **THEN** the view displays the existing incomplete-data banner with retry controls instead of claiming empty matches

### Requirement: Members persist personal and board-scoped filter presets server-side
Workspace members SHALL list, create, and delete `USER` and `BOARD` filter presets via `GET /api/v1/boards/{boardId}/filter-presets` (alias `/filters`), `POST /api/v1/boards/{boardId}/filter-presets`, and `DELETE /api/v1/boards/{boardId}/filter-presets/{presetId}`. `USER` presets SHALL be private to the creator, `BOARD` presets SHALL be visible to all members with mutations restricted to `ADMIN`/`OWNER`, and presets SHALL persist server-side within per-scope caps.

#### Scenario: Creating, applying, and deleting user and board presets persists across reloads
- **WHEN** a member saves a `USER` preset and an admin saves a `BOARD` preset, reloads the page, applies a preset, and deletes it
- **THEN** both presets reload from the server, applying restores all filter criteria accurately, and deleting returns `204` and removes the preset

#### Scenario: Non-admin board preset mutation, invalid criteria, cap, or foreign board is rejected
- **WHEN** a regular member tries to create/delete a `BOARD` preset, a caller submits blank name/invalid criteria, exceeds 25 presets per scope, targets an archived board, or accesses a foreign workspace
- **THEN** the API returns safe RFC 7807 `ProblemDetail` (`403`, `400`, `409`, or generic `404` respectively) and makes no persisted change

### Requirement: Multi-select bulk actions mutate bounded task sets with per-item outcomes
Workspace members SHALL execute bulk `MOVE`, `ASSIGN`, `PRIORITY`, and `ARCHIVE` actions via `POST /api/v1/boards/{boardId}/bulk-actions` for 1 to 50 distinct task IDs on an active board. The response SHALL report `succeededCount`, `failedCount`, and per-task outcomes (`SUCCEEDED` or `FAILED` with stable error code), emit `TaskStatusChangedEvent` for column moves, record audit history, and broadcast after-commit STOMP invalidation.

#### Scenario: Bulk move, assign, priority, and archive return per-task results
- **WHEN** a member selects 3 tasks where 2 are active on the board and 1 is already archived or missing, and submits a bulk priority update
- **THEN** the API returns `200` with `succeededCount: 2`, `failedCount: 1`, per-task statuses/codes, updates the 2 valid tasks, and broadcasts STOMP updates for affected columns

#### Scenario: Excess batch size, invalid target, archived board, or rate limit is rejected
- **WHEN** a caller submits 0 or 51 task IDs, a target column/assignee outside scope, targets an archived board, or exceeds the mutation rate budget
- **THEN** the API returns `400`, `404`, `409`, or `429` with `Retry-After` and safe `ProblemDetail`, leaving all tasks unchanged

### Requirement: Undo toast reverses recent drag and archive actions safely
After a manual drag/move or archive action (including supported bulk move/archive), the UI SHALL display an accessible countdown Undo toast (default 6 seconds). Triggering Undo before expiration SHALL revert the action via the server API; once expired, Undo SHALL no longer execute; if the server rejects Undo (e.g., `412` conflict or network failure), the UI SHALL reconcile with authoritative board state and show a localized error.

#### Scenario: Clicking Undo within the window restores the previous card state
- **WHEN** a member drags a task from `TODO` to `IN_PROGRESS` (or archives a task) and clicks Undo before the countdown finishes
- **THEN** the client invokes the inverse server mutation, restores the card to its original column/position (or restores it from archive), and dismisses the toast

#### Scenario: Expired toast or server conflict during Undo is handled cleanly
- **WHEN** the Undo window elapses or another user modifies the task concurrently so Undo returns `412` or `409`
- **THEN** an expired toast auto-dismisses without firing requests, and a failed Undo triggers board resync and displays a clear Vietnamese error banner
