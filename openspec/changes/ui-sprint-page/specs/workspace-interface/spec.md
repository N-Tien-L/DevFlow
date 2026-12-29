## ADDED Requirements

### Requirement: Sprint schedule by day

The application SHALL show the tasks of one sprint by day at `/boards/:boardId/sprint`, from the data of that board only.

#### Scenario: Default sprint

- **WHEN** a member opens the page without choosing a sprint
- **THEN** it shows the active sprint, or else the planned sprint that starts first
- **AND** without either it says so and links to sprint planning

#### Scenario: Choosing a sprint

- **WHEN** the board has more than one sprint and the user chooses another
- **THEN** the page shows that sprint and keeps the choice in the address

#### Scenario: Rows and bars

- **WHEN** a sprint is shown
- **THEN** each of its tasks has a row with its key, status and dates in text, and a bar in the colour of its status for the days on screen
- **AND** weekends are shaded, today is marked, and a task without a deadline says so instead of having a bar

#### Scenario: Editing dates

- **WHEN** a member edits the dates of a task on an active board
- **THEN** the page reads the task version when the editor opens and saves with that version
- **AND** if the dates are no longer those of the row, it says so before anything can be saved
- **AND** a half-typed date is refused and never deletes the date
- **AND** a start after the deadline is refused before any request

#### Scenario: Conflict or failure while saving

- **WHEN** someone else changed the task, or saving fails
- **THEN** the typed dates stay and the page explains what happened
- **AND** after a conflict it shows the current dates and saves only when the user asks again

#### Scenario: Leaving with unsaved dates

- **WHEN** typed dates are not saved and a link inside the app, Back or Forward would leave the page
- **THEN** the page asks first, and keeping the edit leaves the page, the typed dates and the address as they were
- **AND** a task cannot be opened over typed dates; the form says they must be finished first

#### Scenario: Read-only and failed states

- **WHEN** the board is archived or the browser is offline
- **THEN** loaded tasks stay readable and their dates cannot be edited
- **AND** a failed request affects only the part that needs it and offers a retry
