# Spec Delta

## ADDED Requirements

### Requirement: A greeting does not change how questions are answered
The project panel SHALL answer a greeting itself, without a model and without reading project data, and SHALL treat the next question as if there had been no greeting.

#### Scenario: Question after a greeting
- **WHEN** a member types "xin chào" and then "việc nào quá hạn?"
- **THEN** the second answer is the same list as without the greeting and no AI turn is used

#### Scenario: Outsider
- **WHEN** somebody who is not a member of the workspace sends a greeting to it
- **THEN** the request is refused

### Requirement: A message goes to the scope in view
A message sent for the board or the workspace SHALL NOT be answered about the task that was open before.

#### Scenario: Scope was widened
- **WHEN** a member opens a task, chooses the board and types a planning request
- **THEN** the request is handled for the board and the open task is not used
