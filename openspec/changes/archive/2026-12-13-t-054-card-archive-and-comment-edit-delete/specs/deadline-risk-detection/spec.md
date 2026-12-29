# Spec Delta

## MODIFIED Requirements

### Requirement: Open assigned tasks near their due date are evaluated periodically
The system SHALL periodically evaluate every task that meets all of these conditions:
- It has a due date.
- It has an assignee.
- Its column is not in the DONE status category.
- Its board and the task itself are both active.
- Its due date falls between `now − overdue-lookback` (default 3 days) and `now + look-ahead` (default 7 days).

It SHALL evaluate the most urgent tasks (earliest due date) first. It SHALL ignore all other tasks.

#### Scenario: Task inside the window is evaluated
- **WHEN** an assigned task in a TODO column is due in 2 days and the scan runs
- **THEN** the task is evaluated against the risk rules

#### Scenario: Tasks outside the scope are ignored
- **WHEN** a task is unassigned, has no due date, is in a DONE column, is archived, is on an archived board, is due in 30 days, or has been overdue for 10 days
- **THEN** the scan does not flag it

#### Scenario: Scan disabled
- **WHEN** risk detection is disabled by configuration
- **THEN** no scan runs and no event is published
