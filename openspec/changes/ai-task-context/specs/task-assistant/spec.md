# Spec Delta

## ADDED Requirements

### Requirement: Questions about a task use its facts
For a free question about a task the system SHALL give the model its status, assignees, priority, points, sprint, due date, checklist with ticked state and unfinished blocking tasks by key and title.

#### Scenario: Who works on it
- **WHEN** a member asks "ai đang làm thẻ này?" for a task assigned to Minh Anh
- **THEN** the data given to the model names Minh Anh

#### Scenario: Blocking task
- **WHEN** the task is blocked by the unfinished T-013
- **THEN** the data names T-013 with its title, as the blocker card does

#### Scenario: No access
- **WHEN** somebody who is not a member of the workspace asks
- **THEN** the request is refused before anything about the task is read for the model

### Requirement: Times are those of the reader
Due dates and the current time SHALL be given in the time zone of the reader.

#### Scenario: Early in the morning
- **WHEN** a reader in Asia/Ho_Chi_Minh asks about a task due at 06:00 on 3 January local time
- **THEN** the data says 3 January, 06:00

#### Scenario: Invalid zone
- **WHEN** the request holds a time zone that does not exist
- **THEN** the answer is 400 and no AI turn is used

### Requirement: Missing data is named
When comments, the checklist, blocking tasks, pull requests or CI cannot be read, the question SHALL still be answered and the model SHALL be told which of them are unknown.

#### Scenario: Git unavailable
- **WHEN** pull requests cannot be read and a member asks whether the task has one
- **THEN** the data says that pull requests are unknown and not that there is none

### Requirement: Answers name only what was given
An answer to a free question or a drafted comment SHALL NOT name a task key or pull request number that is in neither the data nor the conversation.

#### Scenario: Invented task
- **WHEN** the model names T-999, which was not given
- **THEN** that answer is not shown, and after a second such answer the reader gets an error with a retry button
