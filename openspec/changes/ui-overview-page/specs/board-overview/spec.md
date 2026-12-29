## ADDED Requirements

### Requirement: Overview page of a board
The application SHALL offer an overview of a board at `/boards/:boardId/overview` and as the first entry of the sidebar group "Công việc". Signing in SHALL still open the Kanban board.

#### Scenario: Open the overview
- **WHEN** a member opens the entry "Tổng quan" of a board
- **THEN** the page shows their work, the progress, the people and the activity of that board

#### Scenario: No access
- **WHEN** the board does not exist or the person is not a member
- **THEN** the page says that the board cannot be opened and shows no data of it

#### Scenario: Archived board
- **WHEN** the board is archived
- **THEN** the page marks it as archived and read-only

### Requirement: Numbers from one set of tasks
All task numbers of the page SHALL come from the tasks of the board that are not archived. Each card SHALL say whether it covers the board or the sprint, and a number that opens a list SHALL equal the length of that list.

#### Scenario: Active sprint
- **WHEN** a sprint is active
- **THEN** the progress and the tasks per person cover the tasks of that sprint, with its name and dates, and "Mở kế hoạch" opens the calendar of the board

#### Scenario: No active sprint
- **WHEN** no sprint is active
- **THEN** the progress and the tasks per person cover the whole board, and the card says so

#### Scenario: Choose a status or a person
- **WHEN** the user chooses a status or a person
- **THEN** the list shows exactly the tasks that were counted, with a button to clear the filter

#### Scenario: Own work
- **WHEN** the signed-in person has open tasks on the board
- **THEN** they are listed by due date in the time zone of the browser, with a link to each task

### Requirement: Failed CI
The page SHALL show a red bar only while the Git summary of a task of the board reports failed CI for its newest commit.

#### Scenario: Several failures
- **WHEN** more than one task has failed CI
- **THEN** the bar shows how many and links to the task with the latest failure

#### Scenario: Open the analysis
- **WHEN** the user chooses "Phân tích bằng AI"
- **THEN** the CI analysis page opens at the task with one failure, and at its list of failed runs with several

#### Scenario: Failure of an earlier commit
- **WHEN** the bar is shown and another task has a failed run of an earlier commit only
- **THEN** the bar leaves that task out of its count and says that the list of failed runs includes it

#### Scenario: Name of the failed run
- **WHEN** the bar shows one failed run
- **THEN** it names the run by its number, its own repository and its commit, and the pull request of the task apart from it

#### Scenario: Unknown CI status
- **WHEN** the Git summaries cannot be loaded
- **THEN** the page says that the CI status is unknown and offers a retry

### Requirement: Independent loading
A failed request SHALL affect only the cards that need it. Requests SHALL run in parallel, stop when the user leaves the page and not repeat on a timer.

#### Scenario: One request fails
- **WHEN** the activity cannot be loaded
- **THEN** its card shows the error and a retry button, and the other cards stay

#### Scenario: Offline
- **WHEN** the network is lost
- **THEN** the page says so, keeps the last numbers and reloads when the network is back
