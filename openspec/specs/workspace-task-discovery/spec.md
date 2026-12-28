# workspace-task-discovery Specification

## Purpose

Lets a user find active cards across a workspace and view their own assignments across accessible boards.

## Requirements

### Requirement: Workspace search matches task keys and text
`GET /api/v1/workspaces/{workspaceId}/tasks/search` SHALL return active tasks on active boards in the requested workspace. Search SHALL accept a trimmed query of 3–120 characters and match case-insensitive literal substrings of title or description, or an exact task key case-insensitively. Exact key matches SHALL precede text matches, followed by most recently updated and task ID ascending.

#### Scenario: Search finds cards across boards
- **WHEN** a workspace member searches for a task key, a word in a title or text in a description
- **THEN** matching active cards across its boards appear with task, board and workspace IDs, task key, title, board name, status, priority and due date

#### Scenario: Invalid or foreign query
- **WHEN** the caller submits an invalid query length or searches an inaccessible workspace
- **THEN** the API returns 400 or generic 404 respectively
- **AND** results and pagination metadata never expose inaccessible resources

#### Scenario: Archived matches are absent
- **WHEN** a matching card or its board is archived
- **THEN** neither the result rows nor the result count includes that card

### Requirement: My Tasks returns the caller’s assignments
`GET /api/v1/tasks/me` SHALL derive the assignee from authentication and list the caller’s active assignments on active boards in workspaces they can access. It SHALL support optional workspace, priority, status and due-date range filters and ordering by due date, priority or status. Absent filters SHALL include all statuses, with due date ascending by default.

#### Scenario: An assignment view spans accessible workspaces
- **WHEN** a user with assignments in multiple workspaces requests My Tasks
- **THEN** the response shows their eligible tasks and identifies each task's board and workspace
- **AND** undated cards sort last and equal sort values are ordered by ascending task ID

#### Scenario: Access or input prevents a complete answer
- **WHEN** the caller supplies a foreign workspace, unsupported sort or filter, or the membership read fails
- **THEN** the API returns generic 404, 400 or 503 respectively without partial results
- **AND** a previously revoked membership grants no access on a subsequent request

#### Scenario: Due-date and priority filters compose
- **WHEN** the caller provides a calendar date range, priority and status
- **THEN** the result satisfies all filters and omits undated tasks

### Requirement: My Tasks due-date filters use the caller’s time zone
`GET /api/v1/tasks/me` SHALL interpret due-date range filters as whole calendar days in the optional `timeZone` (IANA name), defaulting to UTC when absent, and SHALL return 400 for an unknown zone. The web client SHALL send the browser's zone, matching displayed due dates.

#### Scenario: Due dates near local midnight
- **WHEN** a user in Asia/Ho_Chi_Minh filters a single day and has a task due at 00:30 local time that day
- **THEN** the task is included, and a task due at 00:00 the next local day is not

#### Scenario: Unknown time zone is rejected
- **WHEN** a caller passes an unrecognized `timeZone` value to `GET /api/v1/tasks/me`
- **THEN** the API returns 400 `INVALID_TIME_ZONE`

### Requirement: Discovery endpoints enforce request budgets
Both endpoints SHALL require authentication and return pagination metadata for authorized results. Page size SHALL be 1–50 with default 20 and offset SHALL be at most 10,000. Invalid controls SHALL return 400, abuse SHALL return 429 with Retry-After, and storage timeouts SHALL return safe 503 responses.

#### Scenario: Paging is deterministic
- **WHEN** a caller pages through an unchanged result set
- **THEN** stable ordering gives a consistent page sequence, with authorized total counts and an empty page beyond the results within the offset window

#### Scenario: Too many requests or excessive offset
- **WHEN** a caller exceeds an endpoint's rate limit or queries outside the allowed page window
- **THEN** the API rejects the request with the corresponding ProblemDetail before running the task query

### Requirement: Search and My Tasks support authorized card navigation
The authenticated UI SHALL open workspace search via Ctrl/Cmd+K or an on-screen control, and provide a `/my-tasks` page with paging and filter controls. Selecting a result SHALL open its card through the normal authorized board flow. Both surfaces SHALL show loading, empty and recoverable error states.

#### Scenario: Result selection opens a card
- **WHEN** a user selects a search result with the keyboard or opens an assignment from My Tasks
- **THEN** the app navigates to the correct board and opens that card even if its column page has not loaded

#### Scenario: Search context changes or a result becomes inaccessible
- **WHEN** a workspace switch, sign-out or new query supersedes an old request, or opening a result fails authorization
- **THEN** stale responses cannot reappear and a failed card open shows a safe unavailable state

### Requirement: My Tasks reports and filters blocked cards
Every item of `GET /api/v1/tasks/me` SHALL carry `blocked`, true while at least one unarchived task outside a `DONE` column blocks it. An optional `blocked=true|false` filter SHALL apply on the server together with the other filters, so totals and pages describe the filtered result.

#### Scenario: Only blocked cards
- **WHEN** the caller requests `blocked=true`
- **THEN** only their cards with an active blocker are returned, and `totalElements` counts only those

#### Scenario: Blocker finished or archived
- **WHEN** every blocker of a card is done or archived
- **THEN** the card has `blocked` false and appears under `blocked=false`

#### Scenario: Invalid value
- **WHEN** `blocked` is neither `true` nor `false`
- **THEN** the response is 400 with code `INVALID_BLOCKED`
