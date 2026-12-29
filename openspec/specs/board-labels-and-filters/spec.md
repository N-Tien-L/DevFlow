# board-labels-and-filters Specification

## Purpose

Lets workspace members organize cards with board labels and find relevant cards with composable filters.

## Requirements

### Requirement: Board members can manage a scoped label catalog
A signed-in workspace member SHALL list labels using `GET /api/v1/boards/{boardId}/labels` and create, update or delete them using `POST` on that collection and `PATCH` or `DELETE` on its label resources. Labels SHALL have a trimmed visible name of 1–50 characters, a six-digit hex color with a leading hash, and a case-insensitively unique name per board. A board SHALL have at most 50 labels.

#### Scenario: A label is shared on its board
- **WHEN** a member creates a valid label and another member lists the board's labels
- **THEN** the create response is 201 and the list contains its ID, name and color

#### Scenario: Invalid, duplicate and excess labels are rejected
- **WHEN** a caller submits invalid text or color, a name taken on that board, or a 51st label
- **THEN** the API returns ProblemDetail with 400 for invalid fields or 409 for a duplicate or exhausted capacity and leaves the catalog unchanged

#### Scenario: The caller or label is outside the board scope
- **WHEN** a nonmember requests the catalog or a member supplies a label ID from a different board
- **THEN** the API returns a generic 404 without label details

### Requirement: Task label membership is idempotent and bounded
Workspace members SHALL attach and detach a same-board label using `PUT` and `DELETE /api/v1/tasks/{taskId}/labels/{labelId}`. A task SHALL have at most 10 labels. The board snapshot, column task pages and task detail SHALL return label IDs, names and colors, with empty arrays for unlabeled tasks.

#### Scenario: Assignment and removal are visible
- **WHEN** a member attaches a label twice, detaches it twice or deletes a label from the catalog
- **THEN** each valid assignment operation returns 204, and subsequent reads show at most one assignment and omit links to the deleted label

#### Scenario: Capacity and board boundaries are enforced
- **WHEN** a member attaches an 11th distinct label or a label from another board
- **THEN** the API returns ProblemDetail with 409 for capacity or generic 404 for the foreign ID and leaves the task unchanged

### Requirement: Label changes refresh authorized board subscribers
The system SHALL send a board-scoped STOMP invalidation after each committed catalog or assignment change. Receiving clients SHALL refresh affected labels, cards and open task details. Catalog deletion SHALL remove the deleted label from active filters.

#### Scenario: A second browser sees a rename
- **WHEN** a label is renamed successfully while another member views the board
- **THEN** its list, visible chips and open task detail display the new name after refresh

#### Scenario: Failed and repeated mutations have no invalidation
- **WHEN** a transaction rolls back or an assignment request repeats the existing state
- **THEN** no label invalidation is emitted for that request

### Requirement: Board filters compose without changing card order
The board SHALL offer label, due-date and unassigned filters alongside existing filters. Labels SHALL match any selected label and distinct filter types SHALL combine with AND. Due-date choices SHALL use the browser’s local calendar and exclude undated cards. Filtering SHALL preserve column and relative card order.

#### Scenario: Dates and assignments are evaluated locally
- **WHEN** the viewer selects labels, an unassigned filter and a due-date filter
- **THEN** the board shows cards satisfying all three conditions
- **AND** Overdue means before today for cards outside DONE, Today means the current local day, and This week means local Monday through Sunday inclusive

#### Scenario: Page loads fail before filtering completes
- **WHEN** a board page cannot be loaded or the automatic load cap is reached
- **THEN** the board identifies matches as incomplete and offers retry or continued paging as applicable
- **AND** it does not show a definitive no-match state

#### Scenario: Changing boards clears board-specific label selections
- **WHEN** the viewer navigates to another board while a label filter and its requests are active
- **THEN** stale selections and responses cannot change the destination board

### Requirement: Label actions enforce access and abuse limits
Label requests SHALL require authentication, use separate bounded per-actor read and write budgets, and return safe ProblemDetail responses. An archived board SHALL allow authorized label reads and reject label writes. Failed writes SHALL leave the UI able to retry.

#### Scenario: A burst or archived board blocks mutation
- **WHEN** a member exhausts their mutation budget or attempts to write to an archived board
- **THEN** the API returns 429 with Retry-After or 409 respectively, with no persisted mutation
- **AND** the UI shows the reason and retains the current catalog and assignments
