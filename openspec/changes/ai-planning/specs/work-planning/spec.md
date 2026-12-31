## ADDED Requirements

### Requirement: Similar tasks first
The system SHALL look for tasks with nearly the same title before calling a model and SHALL let the user open one or plan anyway.

#### Scenario: Existing task
- **WHEN** a member plans "Thanh toán VNPay" and a task with that title exists in the workspace
- **THEN** the reply names that task and no AI turn is used

### Requirement: Vague requests are asked back
The system SHALL ask one to three questions when a request is too vague to plan, and SHALL plan once answers are given.

#### Scenario: Vague
- **WHEN** a member plans "Làm cho app tốt hơn"
- **THEN** questions are returned and no task is proposed

### Requirement: Reviewed tasks are created together once
The system SHALL create the chosen tasks of a plan with their checklist items in one transaction and SHALL return the existing tasks when the same plan is sent again.

#### Scenario: Retry
- **WHEN** the same plan is sent twice, also at the same time
- **THEN** its tasks exist once

#### Scenario: One task is refused
- **WHEN** one of the tasks is invalid
- **THEN** none is created

#### Scenario: No access
- **WHEN** somebody who is not a member of the workspace plans or creates
- **THEN** the request is refused and nothing about the workspace is disclosed

### Requirement: Off switch
With `devflow.ai.planning.enabled=false` planning SHALL answer 404 and the earlier breakdown SHALL be shown.

#### Scenario: Flag off
- **WHEN** the flag is off
- **THEN** a breakdown behaves as before this change
