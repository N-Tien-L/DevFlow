## ADDED Requirements

### Requirement: List the CI results of a board
The page SHALL list the tasks of the board that have a CI run, with tabs for failed, passed and all runs and a count in each tab. It SHALL read tasks in the pages that the board uses and SHALL say how many tasks were read when some are not.

#### Scenario: Open the page
- **WHEN** a member opens the page of a board with failed and passed runs
- **THEN** the failed tab is open and each row shows the title, the task key, the pull request or commit, the repository, and the latest run with its result

#### Scenario: More tasks than one page
- **WHEN** a column has tasks that were not read
- **THEN** the page states how many of the tasks were read and offers to read more

#### Scenario: One column fails
- **WHEN** the tasks or CI results of one column cannot be read
- **THEN** the other rows stay, the page names the column and offers a retry, and it does not claim to be complete

### Requirement: Show the evidence and analysis of one task
A row SHALL open a detail with an address of its own that shows the runs of the task and, for a failed run, the AI suggestion. The page MUST NOT ask the AI for a task without a failed run.

#### Scenario: Failed task
- **WHEN** a member opens a task with a failed run
- **THEN** the page shows its pull requests, runs and commits, the AI suggestion or the reason why there is none, and a link to the task

#### Scenario: Task of another board
- **WHEN** the address names a task that is not on this board
- **THEN** the page says that the task was not found and shows none of its data

### Requirement: Show the failure groups of a repository
The page SHALL show the CI failure groups of a chosen repository. An owner or admin SHALL choose among the repositories connected to the board and those with runs in the tasks read; another member SHALL choose among the latter only, without a request that the server refuses.

#### Scenario: Member without the right to list connections
- **WHEN** a member who is neither owner nor admin opens the page
- **THEN** the repositories come from the runs of the tasks and the page says so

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
- **THEN** its results stay readable and the page offers no change
