## ADDED Requirements

### Requirement: List the CI results of a board
The page SHALL list the tasks of the board that have a CI run, with tabs for failed, passed and all runs and a count in each tab. It SHALL read tasks in the pages that the board uses and SHALL say how many tasks were read when some are not.

#### Scenario: Open the page
- **WHEN** a member opens the page of a board with failed and passed runs
- **THEN** the failed tab is open and each row shows the title, the task key, the pull request or commit, the repository of the task's pull request, and the latest run with its result, its own repository and its commit

#### Scenario: Run and pull request in different repositories
- **WHEN** the latest run belongs to another repository than the primary pull request
- **THEN** the run is named by its own repository and commit, and the pull request is labelled apart with its repository

#### Scenario: Tasks move while the list is read
- **WHEN** the pages repeat a task or hold fewer different tasks than the column reports
- **THEN** the page does not claim to be complete and offers a fresh read

#### Scenario: Return from a detail
- **WHEN** the user goes back from a detail to the list
- **THEN** the chosen tab is kept and the focus is on the row of that task, or on the title when the row is gone

#### Scenario: More tasks than one page
- **WHEN** a column has tasks that were not read
- **THEN** the page states how many of the tasks were read and offers to read more

#### Scenario: One column fails
- **WHEN** the tasks or CI results of one column cannot be read
- **THEN** the other rows stay, the page names the column and offers a retry, and it does not claim to be complete

### Requirement: Show the evidence and analysis of one task
A row SHALL open a detail with an address of its own that shows the runs of the task and, for a failed run, the AI suggestion. The page MUST NOT send an AI request before the user asks for it, and offers none for a task without a failed run.

#### Scenario: Failed task
- **WHEN** a member opens a task with a failed run
- **THEN** the page shows its pull requests, runs and commits, a button that asks for the AI analysis, and a link to the task

#### Scenario: Ask for the analysis
- **WHEN** the member uses the button
- **THEN** one request is sent and the page shows the suggestion or the reason why there is none

#### Scenario: Task of another board
- **WHEN** the address names a task that is not on this board
- **THEN** the page says that the task was not found and shows none of its data

### Requirement: Show the failure groups of a repository
The page SHALL show the CI failure groups of a chosen repository. An owner or admin SHALL choose among the repositories connected to the board and those with runs in the tasks read; another member SHALL choose among the latter only, without a request that the server refuses. The page SHALL look for repositories in the tasks in bounded batches and SHALL say how far its search and the histories it read go.

#### Scenario: Member without the right to list connections
- **WHEN** a member who is neither owner nor admin opens the page
- **THEN** the repositories come from the runs of the tasks and the page says so

#### Scenario: Many repositories in the tasks
- **WHEN** the tasks name more repositories than one batch covers
- **THEN** the page states how many were looked for and searches further only when asked

#### Scenario: History longer than one answer
- **WHEN** a task has more runs than the answer holds
- **THEN** the page names the task with both numbers and links to it

#### Scenario: Role cannot be read
- **WHEN** the role of the user cannot be read
- **THEN** the page goes on as for a member, says so, and reads the role again on retry or refresh

#### Scenario: Board without a repository
- **WHEN** no repository is connected and no task has a run
- **THEN** an owner or admin gets a link to connect one and another member is told who can

#### Scenario: Send a failed run to grouping
- **WHEN** the API names a failure for a run and the board is not archived
- **THEN** the member can send it to grouping and sees the answer

### Requirement: Stay honest in degraded states
A failed request SHALL affect only its own part of the page and offer a retry. The page SHALL say when the browser is offline and when the board is archived, and SHALL cancel its requests when the user leaves.

#### Scenario: Archived board
- **WHEN** the board is archived
- **THEN** its results stay readable and neither the list nor a detail offers a change

#### Scenario: Access ends while a detail is open
- **WHEN** the user returns to the list
- **THEN** the page confirms the access to the board before it shows any row, and shows none when the server refuses
