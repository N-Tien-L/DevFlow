# Spec Delta

## ADDED Requirements

### Requirement: A task without content is not guessed
When a task has neither a description, comments, checklist items nor a failed CI run, the system SHALL ask for more before proposing a checklist, and SHALL go on with the title when the member says so.

#### Scenario: Title only
- **WHEN** a member asks for a checklist of such a task
- **THEN** the panel offers to add a description or to use the title, and no AI turn is used

#### Scenario: Go on
- **WHEN** the member chooses to use the title
- **THEN** a checklist is proposed and one AI turn is used

#### Scenario: Comments cannot be read
- **WHEN** the comments of the task cannot be read
- **THEN** the task is not treated as empty

### Requirement: A refused checklist costs nothing
A checklist request for a task that does not exist, is archived or belongs to a foreign workspace SHALL NOT use an AI turn.

#### Scenario: Archived
- **WHEN** a member asks for a checklist of an archived task
- **THEN** the answer is 409 `TASK_ARCHIVED` and the AI allowance is unchanged

### Requirement: A summary knows what is done and what is in the way
The shared summary SHALL be made from the checklist with ticked state, the due date and the unfinished blocking tasks as well, and SHALL NOT list a ticked item as a next action.

#### Scenario: Ticked item
- **WHEN** the checklist item "Viết test" is ticked and a summary is made
- **THEN** "Viết test" is not a next action

#### Scenario: Item ticked later
- **WHEN** an item is ticked after the summary was made
- **THEN** the summary is shown as old and no AI turn is used until a member asks

#### Scenario: Checklist cannot be read
- **WHEN** the checklist cannot be read while a summary is asked for
- **THEN** the answer is 503, no AI turn is used and a stored summary can still be read
