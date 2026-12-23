# workspace-administration-navigation Specification

## Purpose

Give workspace managers consistent access to administration tools while protecting data across route, role and session changes.

## Requirements

### Requirement: Responsive workspace navigation

The authenticated shell SHALL expose the current workspace and active section to sighted and screen reader users, retain existing deep links, and offer keyboard access to permitted sections in the rail and mobile drawer.

#### Scenario: Keyboard navigation

- **WHEN** a manager selects Audit from mobile navigation
- **THEN** the drawer closes, focus reaches the audit page heading and the selected section is announced as current

#### Scenario: Cancel navigation

- **WHEN** the user presses Escape in the drawer without selecting a link
- **THEN** focus returns to the opener and the current URL and draft remain unchanged

#### Scenario: Access lost while switching workspaces

- **WHEN** workspace A returns a late response after navigation to B or a protected request returns 403
- **THEN** no stale protected content, download or secret is presented and the user can return to an accessible workspace

### Requirement: Safe workspace settings

The settings view SHALL show permitted actions for the live workspace, distinguish pending and saved changes, and restrict confirmed deletion to the owner.

#### Scenario: Partial edit

- **WHEN** an admin clears the default board without editing the workspace name
- **THEN** only defaultBoardId set to null is patched and the saved state reflects the server response

#### Scenario: Destructive confirmation

- **WHEN** an owner submits the exact current name and deletion succeeds
- **THEN** the workspace is removed from the active context and navigation returns to workspace selection

#### Scenario: Invalid confirmation or role

- **WHEN** the confirmation mismatches or the user is an admin
- **THEN** deletion cannot be submitted and the admin has no delete control

#### Scenario: Keep a draft

- **WHEN** a manager cancels navigation after changing the workspace name
- **THEN** the original route and unsaved edits remain visible

### Requirement: Consistent audit results and downloads

The audit view SHALL retain URL filters, server pagination, a visible cutoff and explicit refresh. CSV and JSON downloads SHALL use the same filter scope and cutoff across all pages.

#### Scenario: Return to filtered results

- **WHEN** a manager revisits a filtered audit URL and exports from page two
- **THEN** the restored source, actor, action and date range apply to both the visible results and the download, with no page parameter in the export

#### Scenario: Export unavailable

- **WHEN** an export receives 503 or 429
- **THEN** results and filters remain available, no file is created and retry respects the server wait time

#### Scenario: Refresh the audit snapshot

- **WHEN** a manager explicitly refreshes a result set at the server page limit
- **THEN** the viewer requests a fresh snapshot from the first page, displays its returned cutoff and respects the new page limit

### Requirement: Confidential integration controls

Integration pages SHALL separate chat destinations from repository registration and rotation, gate actions by role and prevent stored credentials from appearing in normal lists or edit forms.

#### Scenario: Edit a chat destination

- **WHEN** an admin changes a label or enabled state without replacing the URL
- **THEN** only the masked address is displayed and the update omits the url field

#### Scenario: Register or rotate a repository

- **WHEN** registration or rotation succeeds
- **THEN** the returned secret appears only in the current one-time panel and cannot be recovered by reopening the page after dismissal

#### Scenario: Test delivery fails

- **WHEN** a test fails or the destination circuit is open
- **THEN** a safe failure state identifies the affected destination without exposing provider payloads, echoing credentials or retrying automatically

#### Scenario: Rotation overlap

- **WHEN** GitHub rotation returns previousValidUntil
- **THEN** the one-time panel shows the previous secret expiry without revealing the old value

### Requirement: Personal notification context

The account preferences panel SHALL identify settings as personal, preserve channel and digest controls, and distinguish preview from persisted state.

#### Scenario: Save personal preferences

- **WHEN** the user saves changed channels, zone and digest time
- **THEN** the request uses the current preference version and success reflects the returned preferences independently of workspace selection

#### Scenario: Concurrent update

- **WHEN** saving returns 409
- **THEN** the panel requests a reload and blocks further saves until current preferences are loaded

#### Scenario: Invalid schedule

- **WHEN** a personal schedule fails field validation
- **THEN** the invalid fields are identified and edits remain available

#### Scenario: Save throttled or uncertain

- **WHEN** preference saving is throttled or its outcome cannot be confirmed
- **THEN** the panel respects Retry-After for throttling and requires a reload before resubmitting an uncertain write
