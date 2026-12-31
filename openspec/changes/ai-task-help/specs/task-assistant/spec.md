## ADDED Requirements

### Requirement: What blocks a task is computed
The system SHALL answer what blocks a task from task links, CI, pull requests, the due date and the assignee without calling a model.

#### Scenario: Blocked by another task
- **WHEN** a member asks what blocks a task that an unfinished task blocks
- **THEN** the answer names that task with a link and no AI turn is used

#### Scenario: Git unavailable
- **WHEN** pull requests and CI cannot be read
- **THEN** the answer says that they are unknown and still lists the other causes

### Requirement: A summary is shared and made once
The system SHALL store one summary for each task and language and SHALL call the model only when a member asks for a summary and none exists for the current content.

#### Scenario: Second reader
- **WHEN** another member opens the summary of an unchanged task
- **THEN** the stored text is shown and no AI turn is used

#### Scenario: Task changed
- **WHEN** the content of the task changed after the summary was made
- **THEN** the text is shown as old and is made again only after a member asks

#### Scenario: Two requests at the same time
- **WHEN** two members ask for the first summary at the same time
- **THEN** the model is called once and both get the same text

#### Scenario: No access
- **WHEN** somebody who is not a member of the workspace asks for a stored summary
- **THEN** the request is refused and nothing about the task is disclosed

#### Scenario: Deletion
- **WHEN** the task or its workspace is deleted, also while a summary is being made
- **THEN** no summary of it remains

#### Scenario: Only a description
- **WHEN** a task has a description and neither comments nor Git activity
- **THEN** it can be summarized

### Requirement: A checklist proposal knows the task
The system SHALL give the model the description, comments and existing checklist items, and SHALL remove proposed items that repeat an existing one.

#### Scenario: Existing items
- **WHEN** a proposed item equals an existing item except for case, accents or punctuation
- **THEN** it is not proposed

### Requirement: The scope of a question is visible
The panel SHALL show whether a question is about the open task, the board or the workspace, and SHALL let the reader change it.

#### Scenario: Project question in a task
- **WHEN** the reader asks about the project while the task scope is chosen
- **THEN** the answer is about the project or says that it is about the task and offers the other scope

### Requirement: Off switch
With `devflow.ai.task-help.enabled=false` the new routes SHALL answer 404 and the earlier assistant SHALL be shown.

#### Scenario: Flag off
- **WHEN** the flag is off
- **THEN** the assistant behaves as before this change
