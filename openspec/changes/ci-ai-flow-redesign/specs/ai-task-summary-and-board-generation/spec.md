# Spec Delta

## MODIFIED Requirements

### Requirement: Review UI for summary and draft

The UI SHALL present the task summary as an action of the assistant opened on a task, not as a block in the task detail view, and a board-draft generator modal/panel on the workspace board view, both backed by `frontend/src/api/aiApi.ts` (`AI_REQUEST_TIMEOUT_MS`) with runtime response validation, explicit review/edit/regenerate/discard/save states, and zero automatic writes.

#### Scenario: Summary coverage banner is visible
- **WHEN** a summary is returned for a card thread
- **THEN** the UI displays coverage such as `"Tóm tắt dựa trên 12/18 bình luận, ưu tiên bình luận mới nhất"` (and an explicit partial-coverage notice whenever `truncated == true`), renders all sections as editable plain text, and shows whether Git/CI context was included.

#### Scenario: Editing columns and categories before saving
- **WHEN** a user edits a proposed board name, column name, column `statusCategory`, or task title/description/column assignment
- **THEN** the edited values (and a freshly generated `Idempotency-Key`) are sent to `POST /api/v1/workspaces/{workspaceId}/boards/from-draft`.

#### Scenario: Failure is recoverable without duplicating a save
- **WHEN** generation or save fails
- **THEN** the UI preserves the user's edits, shows an actionable `ProblemDetail` message, disables duplicate in-flight submits, and reuses the same `Idempotency-Key` on Retry for an unchanged draft.

#### Scenario: Stale results never cross scopes
- **WHEN** the user switches card or workspace while generation is in flight
- **THEN** the `AbortController` aborts the request, its result is discarded, and no draft is applied to the new scope.

#### Scenario: Successful save opens the created board
- **WHEN** the reviewed draft is saved successfully
- **THEN** the UI navigates to the created board and clears the draft state.
