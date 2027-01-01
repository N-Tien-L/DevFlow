# Spec Delta

## ADDED Requirements

### Requirement: Every planning request reaches the same table
While planning is on, a planning request typed in the project panel SHALL open the planning table with the typed text, and SHALL NOT use an AI turn before the member submits it.

#### Scenario: Typed request
- **WHEN** a member types "Chia việc cho tính năng đăng nhập bằng Google" in the project panel
- **THEN** the planning table opens with that text and the AI allowance is unchanged

#### Scenario: Member changes their mind
- **WHEN** the member closes the table without submitting
- **THEN** the project panel is shown with the typed text still in the input

#### Scenario: Planning is off
- **WHEN** `devflow.ai.planning.enabled` is false
- **THEN** the typed request is answered by the earlier breakdown

### Requirement: Splitting a task uses its content
When a plan is asked for an existing task, the system SHALL give the model the title, description and checklist of that task, and SHALL NOT list that task among the tasks to avoid or among the similar tasks.

#### Scenario: Task with a description
- **WHEN** a member splits a task whose description names three parts
- **THEN** the model receives the description and the proposed tasks can cover the three parts

#### Scenario: Task of another workspace
- **WHEN** the request names a task that is not in the given workspace
- **THEN** the answer is 404 `TASK_NOT_FOUND` and no AI turn is used

#### Scenario: Archived task
- **WHEN** the task is archived
- **THEN** the answer is 409 `TASK_ARCHIVED` and no AI turn is used

#### Scenario: Content cannot be read
- **WHEN** the description or checklist cannot be read
- **THEN** the answer is 503, no AI turn is used and the request stays in the form

### Requirement: Only near tasks are given as context
The system SHALL give the model at most five existing tasks that pass a minimum similarity to the request, each with its status.

#### Scenario: Nothing is near
- **WHEN** no existing title passes the minimum
- **THEN** the model receives no existing task

#### Scenario: Large workspace
- **WHEN** the workspace has more tasks than were searched
- **THEN** the reply says that only part of the tasks was searched for similar ones

### Requirement: The use of a plan is counted
The system SHALL count the created, edited and dropped tasks of a reviewed plan once per plan, without storing text, a task or a user for it.

#### Scenario: Retry
- **WHEN** the same plan is sent twice
- **THEN** it is counted once

#### Scenario: Impossible numbers
- **WHEN** a count is negative or larger than six
- **THEN** the answer is 400 and no task is created
