## ADDED Requirements

### Requirement: Shared workspace shell
Signed-in pages SHALL share one sidebar and one sticky header that provides the current location, search, notifications, account menu, language and theme.

#### Scenario: Board uses the shared header
- **WHEN** a signed-in user opens a board
- **THEN** the workspace and board pickers and the synchronization state appear in the shared header
- **AND** the page has exactly one account menu and one notification bell
- **AND** no header control covers another at any width from 320 px

#### Scenario: Menu open while a board loads
- **WHEN** the account menu is open and the board finishes loading
- **THEN** the menu stays open and keeps its focused item

#### Scenario: Sign out with unsaved workspace settings
- **WHEN** a user with unsaved workspace settings activates sign out, with or without a modifier key
- **THEN** the product asks before the draft is lost

#### Scenario: Navigation follows the role
- **WHEN** a workspace member who is not an owner or admin opens a workspace page
- **THEN** the sidebar and the account menu omit settings, audit log and webhook links

#### Scenario: Narrow screen
- **WHEN** the viewport is narrower than 1024 px
- **THEN** the sidebar is replaced by a drawer that closes on Escape and returns focus to its button
- **AND** the page has no horizontal overflow at 320 px

#### Scenario: Menu by keyboard
- **WHEN** a user opens the account or workspace menu by keyboard
- **THEN** focus moves to the first item, arrow keys move between items and Escape returns focus to the menu button

### Requirement: Approved public and onboarding pages
Sign-in, registration, password, verification, invitation and workspace onboarding pages SHALL use the approved prototype layout and SHALL keep their existing validation, bot protection, rate limit and recovery behaviour.

#### Scenario: Language before sign-in
- **WHEN** a signed-out visitor switches the language on a public page
- **THEN** the page changes language immediately, including an error already shown, and keeps the choice after a reload

#### Scenario: Password rules
- **WHEN** a user types a new password during registration, verification or reset
- **THEN** each rule shows whether it is met in text that assistive technology can read

### Requirement: Approved administration and personal pages
Account, workspace settings, members, repositories, webhooks, notifications, My tasks, reports and automation SHALL use the approved prototype layout with their existing data and permissions.

#### Scenario: Repository connection actions
- **WHEN** an owner or admin opens a connected repository
- **THEN** they can test the connection and, after confirming, disconnect it through the existing API

### Requirement: Approved board and task pages
Board, list, calendar, timeline, backlog, task detail, AI, CI and chat views SHALL use the approved prototype layout and SHALL keep drag and drop, keyboard shortcuts, drafts, version conflict handling and realtime updates.

#### Scenario: Unsaved draft during a remote update
- **WHEN** another user changes a task while its detail view has unsaved edits
- **THEN** the draft is kept and the existing conflict choices are offered

### Requirement: No unsupported prototype features
The product SHALL NOT show prototype features that have no backend, or demo controls.

#### Scenario: Signed-in navigation
- **WHEN** a signed-in user opens the sidebar
- **THEN** it has no overview dashboard, review queue, failure ownership or demo entry
