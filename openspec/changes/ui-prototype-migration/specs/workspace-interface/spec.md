## ADDED Requirements

### Requirement: Shared workspace shell
Signed-in pages SHALL share one sidebar and one sticky header that provides the current location, search, notifications, account menu, language and theme.

#### Scenario: Board uses the shared header
- **WHEN** a signed-in user opens a board
- **THEN** the shared header names the workspace and the board and shows the synchronization state
- **AND** the sidebar offers the menus to change workspace or board and to create a board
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
- **WHEN** a workspace owner opens the repositories page
- **THEN** they can test each connection and, after confirming, disconnect it through the existing API
- **AND** an admin, whom the API does not allow to do either, is not offered these actions

#### Scenario: Unknown result of a disconnect
- **WHEN** the answer to a disconnect is lost and the repository list cannot be read again
- **THEN** the page keeps saying that the result is unknown and offers to reload the list

#### Scenario: Limited repository actions
- **WHEN** the API limits a repository action
- **THEN** the page shows the remaining wait and offers no further repository action until it ends

#### Scenario: Late notification answers
- **WHEN** a notification request ends after its user signed out or while newer notifications arrive
- **THEN** nothing of it reaches the next user's inbox
- **AND** within the same session arrivals, loaded pages and confirmed reads are kept

#### Scenario: Rotating a repository secret
- **WHEN** an owner or admin chooses to rotate a secret
- **THEN** the product explains that the old secret stops working and rotates it only after confirmation

#### Scenario: Disconnect with an unknown result
- **WHEN** the connection fails before the disconnect is answered
- **THEN** the product reloads the list instead of claiming success or failure

#### Scenario: Notifications page
- **WHEN** a signed-in user opens the notifications page
- **THEN** they can filter the list, read an item in full, mark it or all items as read, mute its task and open the task
- **AND** the page and the notification bell show the same read state

### Requirement: Approved board and task pages
Board, list, calendar, timeline, backlog, task detail, AI, CI and chat views SHALL use the approved prototype layout and SHALL keep drag and drop, keyboard shortcuts, drafts, version conflict handling and realtime updates.

#### Scenario: Unsaved draft during a remote update
- **WHEN** another user changes a task while its detail view has unsaved edits
- **THEN** the draft is kept and the existing conflict choices are offered

#### Scenario: Opening a task from its card

- **WHEN** a person clicks an empty part of a task card
- **THEN** the task detail opens, and closing it returns the focus to the card
- **AND** dragging the card or using its controls does not open the detail

#### Scenario: Releasing a card outside the board

- **WHEN** a person drags a card or a column with a pointer and releases it where the board is not visible, however quickly
- **THEN** the card or column returns to its place and no move is sent

#### Scenario: Ctrl+Enter while an input method is composing

- **WHEN** a person presses Ctrl+Enter in a comment while an input method is still composing
- **THEN** the comment is not sent and the text stays

#### Scenario: Choosing a calendar day

- **WHEN** a person chooses a day in the month calendar with the pointer or the arrow keys
- **THEN** the panel beside the month lists every loaded task whose dates include that day
- **AND** the upcoming deadlines stay within the loaded period

#### Scenario: Full task table

- **WHEN** a person turns off the preview of the task list on a wide screen
- **THEN** the table shows its status and other columns, and choosing a task title opens the detail

#### Scenario: Failed task save
- **WHEN** a save from a scrolled task dialog fails or meets a newer version
- **THEN** the message scrolls into view and the draft is kept
- **AND** the same happens on every attempt that the form itself refuses, without a request

#### Scenario: Deletion event reaches an open board
- **WHEN** the board a user is viewing is deleted, the deletion event reaches the page and another board opens
- **THEN** a notice names the deleted board and stays until the user dismisses it or chooses another board
- **AND** after that, or after a sign-out or an account switch, going back, going forward or reloading does not show the name again

#### Scenario: Open board can no longer be read
- **WHEN** a board that the page has shown answers 403 or 404 without a deletion event, as for viewers on the split stack or for a removed member
- **THEN** the page moves on and one notice says that the board no longer exists or the user has no access, without its name or a cause
- **AND** the notice ends in the same ways as the named one, and the two never appear together
- **AND** the person who deletes the board, a manual switch to another board and a first visit with a wrong link do not cause it

#### Scenario: Board beyond the first page of boards
- **WHEN** the open board is not among the first boards that the workspace returns
- **THEN** the breadcrumb and the board menu name it, and the menu can load the remaining boards

### Requirement: No unsupported prototype features
The product SHALL NOT show prototype features that have no backend, or demo controls.

#### Scenario: Signed-in navigation
- **WHEN** a signed-in user opens the sidebar
- **THEN** it has no overview dashboard, review queue, failure ownership or demo entry
