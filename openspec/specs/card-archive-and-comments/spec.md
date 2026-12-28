# card-archive-and-comments Specification

## Purpose

Lets workspace members archive and restore cards while preserving task history, and manage comments with accountable edits and deletions.

## Requirements

### Requirement: Members can archive and restore cards safely
Workspace members SHALL use `PUT` to archive and `DELETE` to restore at `/api/v1/tasks/{taskId}/archive`, with the task's version in `If-Match`. Successful requests SHALL return the current task and ETag. Archive SHALL record the time and actor, and restore SHALL clear them and append the task to its original column's active cards.

#### Scenario: Archive and restore preserve task history
- **WHEN** a member archives and later restores an active card using current versions
- **THEN** its ID, key, column, assignee, due date, comments and linked data are preserved
- **AND** visible positions are contiguous after each operation

#### Scenario: Retry after a successful archive or restore
- **WHEN** the member repeats an otherwise valid request for a state the task already has
- **THEN** it returns the current state without changing metadata, versions or history

#### Scenario: Stale or unauthorized state change
- **WHEN** a state-changing request supplies a stale version, targets an archived parent board, or comes from a nonmember
- **THEN** the API returns 412, 409 or generic 404 respectively and makes no change
- **AND** missing or malformed preconditions return 428 or 400 respectively for authorized requests

### Requirement: Active and archived lists have distinct visibility
Default board and column views SHALL omit archived cards from rows and counts. Members SHALL be able to read archived cards through a paginated `GET /api/v1/boards/{boardId}/tasks/archived` and open their read-only detail. Ordinary card and comment writes SHALL be blocked while a card is archived. Existing explicit board deletion and retention policies SHALL still apply.

#### Scenario: Find archived cards
- **WHEN** a member opens the archive drawer
- **THEN** it lists archived cards newest first with a stable tie-break and enables restore on active parent boards

#### Scenario: Invalid or unauthorized archive access
- **WHEN** a caller uses invalid pagination, is outside the board workspace, or tries to move or comment on an archived card
- **THEN** the API returns 400, generic 404 or 409 respectively with safe ProblemDetail
- **AND** a failed drawer load shows a retry state rather than an empty archive

#### Scenario: A column still contains archived cards
- **WHEN** a member attempts to delete a column containing an archived card
- **THEN** the existing non-empty column conflict still applies

### Requirement: Only a comment author can edit its content
`PATCH /api/v1/tasks/{taskId}/comments/{commentId}` SHALL require current workspace membership, the original author and the comment's current ETag in `If-Match`. A successful edit SHALL return the plain text as typed, a new version and a server-generated `editedAt`. Comments SHALL preserve creation order and display an edited marker.

#### Scenario: An author edits a comment
- **WHEN** an author provides valid changed content and the current version
- **THEN** the response returns 200 with the updated text, edit timestamp and ETag

#### Scenario: Moderator edit, invalid content or stale version
- **WHEN** a different workspace member attempts an edit, the author submits content without visible text, or concurrent changes make the author's version stale
- **THEN** the API returns 403, 400 or 412 respectively and leaves the stored content unchanged
- **AND** the author can reload the current comment and recover their draft

### Requirement: Comment deletion requires an author or workspace moderator
`DELETE /api/v1/tasks/{taskId}/comments/{commentId}` SHALL require current workspace membership, the current comment version, and either authorship or the workspace ADMIN or OWNER role. A successful deletion SHALL return 204 and remove the comment from subsequent responses. Missing and malformed preconditions SHALL return 428 and 400 for authorized edits and deletes.

#### Scenario: Moderation removes a comment
- **WHEN** an admin or owner deletes another member's comment at the current version
- **THEN** it disappears from task detail and the audit history records the delete without storing the comment body

#### Scenario: Wrong comment, revoked role or concurrent edit
- **WHEN** the comment belongs to another task, the caller is no longer a member, an unrelated member attempts deletion, or the version is stale
- **THEN** the API returns generic 404 for wrong scope, 403 for insufficient role or 412 for a stale version
- **AND** it performs no deletion

### Requirement: Archive and comment mutations are audited and synchronized
Successful state changes SHALL persist actor, action, resource and time in the Board audit history and publish authorized STOMP invalidation after commit. Comment bodies SHALL be absent from audit and STOMP payloads. Invalidations SHALL update active lists, the archive drawer or comments as applicable.

#### Scenario: A second viewer sees committed changes
- **WHEN** a card is archived or restored, or a comment is edited or deleted
- **THEN** another authorized viewer refreshes the affected view and sees the committed state

#### Scenario: Throttling and rollback suppress side effects
- **WHEN** a read or mutation is throttled or a write rolls back
- **THEN** a throttled request returns 429 with Retry-After, and a failed write leaves neither a committed audit entry nor an invalidation
