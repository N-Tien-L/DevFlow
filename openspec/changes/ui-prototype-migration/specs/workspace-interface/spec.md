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
- **AND** the assistant and the AI board draft buttons stand with their names below the page instead of covering it

#### Scenario: Account menu beside the sidebar
- **WHEN** the account menu opens at 1024 px or wider
- **THEN** it does not repeat workspace pages that the sidebar lists
- **AND** below 1024 px, and wherever the sidebar does not list such a page, the menu keeps it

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

#### Scenario: AI analysis in the task detail
- **WHEN** a member opens a task whose CI failed
- **THEN** the detail offers the AI analysis and sends no AI request before the member asks for it

#### Scenario: Releasing a card outside the board

- **WHEN** a person drags a card or a column with a pointer and releases it where the board is not visible, however quickly
- **THEN** the card or column returns to its place and no move is sent

#### Scenario: Ctrl+Enter while an input method is composing

- **WHEN** a person presses Ctrl+Enter in a comment while an input method is still composing
- **THEN** the comment is not sent and the text stays

#### Scenario: Board opens in Kanban
- **WHEN** a person opens `/boards` or a board address without a view
- **THEN** the Kanban view is shown
- **AND** an address that names the list, timeline or calendar opens that view

#### Scenario: Returning to the last workspace
- **WHEN** a person opens `/boards` without a workspace after using one
- **THEN** a board of that workspace opens, if they still belong to it
- **AND** another account in the same browser does not inherit that workspace

#### Scenario: Four columns on a laptop
- **WHEN** a board with four columns is shown at a width of 1440 px
- **THEN** all four are visible without horizontal scrolling, and adding a column takes no column's width

#### Scenario: Dragging a card by its body
- **WHEN** a person drags a card by its body or its move button, by touch or with the keyboard
- **THEN** the card moves and no text is selected
- **AND** a click without movement opens the task

#### Scenario: The landing place is visible
- **WHEN** a person lifts a card and moves it over the board
- **THEN** a block as high as the card marks the place where the card lands, from the moment it is lifted, and the column below it is outlined
- **AND** the middle of the dragged card decides the place
- **AND** a finger in the narrow margin beside the board still counts as over the board
- **AND** after the drop the card stands exactly there at once, and nothing else on the board moves while the server answers
- **AND** the block returns to the card's own place when the card cannot land or the board changed in the meantime

#### Scenario: A second finger during a drag
- **WHEN** a person holds a card with one finger and taps, moves or lifts another finger anywhere on the screen
- **THEN** the card stays held and its landing place does not change
- **AND** only the finger that lifted the card decides where and when it lands

#### Scenario: Moving with the keyboard and a screen reader
- **WHEN** a person lifts a card or a column with the keyboard, moves it, drops it or cancels
- **THEN** each step is read out in the chosen language with the position, and for a card also the column
- **AND** a card is named by its task key and a column by its name, never by an internal ID

#### Scenario: A refused move
- **WHEN** the server refuses the move of a card or a column
- **THEN** it returns to its place and the reason stays on the screen until the next move or until the person closes it

#### Scenario: Card signals
- **WHEN** a task has points, a checklist, a pull request or a CI result
- **THEN** its card shows a small mark whose full words are in the tooltip and the accessible name
- **AND** a task without them shows no empty mark

#### Scenario: Task detail opens for reading
- **WHEN** a person opens a task
- **THEN** title, labels, properties and description are shown as text, each with an edit button if they may edit
- **AND** the acceptance criteria stand under the description and can be ticked there
- **AND** the discussion stands beside pull requests, CI runs and commits
- **AND** an unfinished task whose deadline has passed is marked as overdue in words

#### Scenario: Saving one part of a task
- **WHEN** a person has unfinished edits in the title, the description and the properties and saves one of them, by its button or with Enter in its field
- **THEN** only that part is sent, also after a version conflict was merged
- **AND** the other edits stay in their editors as unsaved

#### Scenario: Leaving a task with unsaved text
- **WHEN** a person has unsaved text in a task, including a checklist item that is not added yet, and closes it, steps to another task, follows a link or uses Back or Forward
- **THEN** the product asks first, and "keep editing" leaves the address and the text as they were
- **AND** without unsaved text, Back closes a task that was opened by its address

#### Scenario: Selecting tasks across pages
- **WHEN** a person selects tasks on several pages of the list and starts a bulk action
- **THEN** a dialog names the action and the tasks, and only confirming it changes exactly those tasks
- **AND** when the selected tasks disappear, the next selection needs a new preview

#### Scenario: Undoing a bulk move
- **WHEN** a person undoes a bulk move of any size
- **THEN** the tasks return to their columns and to the order they had there
- **AND** if the order cannot be restored, a message says so

#### Scenario: Task list layout
- **WHEN** a person sorts by a column header, hides a column or changes the page size
- **THEN** the table changes, and the columns and the page size are kept for the next visit in the same browser

#### Scenario: Stepping through the task list
- **WHEN** a person opens a task from the list
- **THEN** the detail offers the previous and the next task in the order of the table
- **AND** an unsaved draft is not left without asking
- **AND** the order follows the table while the detail is open, so a task that was deleted or filtered out is not offered

#### Scenario: Filters and progress over the board
- **WHEN** a person opens the filters or the progress of a board
- **THEN** they appear in a dialog, the columns keep their place, and closing it returns the focus to the button

#### Scenario: Editing dates below the timeline
- **WHEN** a person chooses a task in the timeline
- **THEN** a panel below the chart edits its dates and saves them with the version that was read
- **AND** choosing another task with an unsaved change asks first

#### Scenario: Somebody else changes the same date
- **WHEN** a date is changed on the server while a person edits the same date in the timeline or sets a due date in the calendar
- **THEN** the other value is not overwritten silently: the timeline shows it and asks which one to keep, the calendar saves nothing and names it
- **AND** a date that is only partly typed is refused and never clears the saved date

#### Scenario: Tasks without a due date
- **WHEN** the timeline or the calendar is open and the board has tasks without a due date
- **THEN** a section lists them and a person who may edit can give each a due date

#### Scenario: Calendar days
- **WHEN** the month calendar is shown
- **THEN** each day shows the tasks due that day, and a day with more tasks than fit offers the rest
- **AND** the upcoming deadlines name the period they cover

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
- **THEN** it has no overview dashboard, AI triage page, review queue, failure ownership or demo entry

#### Scenario: Sidebar entries of a board
- **WHEN** a board is open
- **THEN** the sidebar groups My tasks, Kanban, task list and sprint planning as work, timeline, calendar and reports as planning, and automation, notifications and settings as operations
- **AND** exactly one entry is marked as the current page
