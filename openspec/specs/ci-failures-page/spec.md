# ci-failures-page Specification

## Purpose

List the CI failures of a board once each, with the tasks they affect and what is already known about them.

## Requirements

### Requirement: One row per failure
The page "CI failures" SHALL list the failure groups of the repositories connected to the board, the latest first, each with its name, repository, number of runs, latest time, affected tasks and state: the team fixed it before, analysed by AI, or summary only. A failure without a task SHALL be listed too.

#### Scenario: Failure in three runs
- **WHEN** the same failure happened in three runs of two tasks
- **THEN** the page shows one row with three runs and both tasks

#### Scenario: Failure without a group
- **WHEN** a failed run has no group
- **THEN** it has a row of its own

#### Scenario: Board without a repository
- **WHEN** no repository is connected to the board
- **THEN** the page says so, and gives an owner or admin a link to connect one

#### Scenario: Analysis states cannot be read
- **WHEN** the failures load but the states of the AI do not
- **THEN** the rows stay, their AI state is shown as unknown and the page offers a retry

### Requirement: Filter by state
The page SHALL separate failing and fixed failures and SHALL load more rows on request.

#### Scenario: Failure is fixed
- **WHEN** a matching run passed for every affected task or branch
- **THEN** the failure moves from failing to fixed

### Requirement: Open the task
A row SHALL open the AI tab of its task. A row with several tasks SHALL let the member choose. The old address of a detail page SHALL lead to the list or to the task.

#### Scenario: Open a row
- **WHEN** a member opens the row of a failure with one task
- **THEN** the dialog of that task opens on the AI tab

#### Scenario: Failure without a task
- **WHEN** the failure has no task
- **THEN** the row shows the summary and a link to the run, and offers no analysis

#### Scenario: Outsider
- **WHEN** a person outside the workspace asks for the failures of a board
- **THEN** the answer is 404 and holds no data

### Requirement: Reach the settings
The page SHALL show whether automatic analyses are on. Owners and admins SHALL be able to open the settings there.

#### Scenario: Member without the role
- **WHEN** a member without the role opens the page
- **THEN** the member sees the state and cannot change it
