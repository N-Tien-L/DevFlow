## ADDED Requirements

### Requirement: Opening a task spends no AI quota without a failed CI run
The task view SHALL request a suggested fix on its own only when the task has a linked failed CI run.

#### Scenario: Task without a failed run
- **WHEN** a member opens a task that has no linked failed CI run
- **THEN** no suggested-fix request is sent and the panel says that there is no CI failure

#### Scenario: CI data cannot be loaded
- **WHEN** the task's Git and CI activity is unavailable
- **THEN** no request is sent until the member asks for it
