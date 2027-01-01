# Spec Delta

## Purpose

Shows members which open tasks may miss their due date and why, computed by fixed rules from current data and without a model.

## ADDED Requirements

### Requirement: Risk is computed from current facts
The system SHALL compute a severity for every open task with a due date from the time left, status, points, priority, unfinished blocking tasks, failed CI and the pace of the workspace, without a model and without an AI turn.

#### Scenario: Large urgent task
- **WHEN** an urgent task of 8 points is in progress on 31 December and due on 3 January
- **THEN** it is at risk with at least MEDIUM and the reasons name its size and priority

#### Scenario: Blocked
- **WHEN** a task that would be MEDIUM is blocked by an unfinished task
- **THEN** it is HIGH and the reasons include the block

#### Scenario: On time
- **WHEN** a blocked task is due in 20 days
- **THEN** it has no label

#### Scenario: Git unavailable
- **WHEN** CI cannot be read
- **THEN** the other reasons still apply and the answer says that CI is unknown

### Requirement: The label explains itself and goes away
The task card SHALL show the severity and the reason in the reader's language, and the label SHALL be gone once the risk no longer applies.

#### Scenario: Finished
- **WHEN** a task at risk is moved to done
- **THEN** its label is gone after the next refresh of the board, at most 30 seconds after the change is seen

#### Scenario: Unassigned
- **WHEN** a task at risk has no assignee
- **THEN** it has a label and nobody is notified

#### Scenario: Labels cannot be loaded
- **WHEN** the risk answer fails
- **THEN** the board works without labels and shows no error

### Requirement: The project panel lists tasks at risk
The project panel SHALL show the number of tasks at risk in the chosen scope and up to five of them with their reason, without a model call.

#### Scenario: Nothing at risk
- **WHEN** no task is at risk
- **THEN** the panel shows no risk entry

### Requirement: Access to risks
Only members of the workspace SHALL get its risks.

#### Scenario: Outsider
- **WHEN** somebody who is not a member asks for the risks
- **THEN** the answer is 403 and no project data is read

#### Scenario: Foreign board
- **WHEN** a member names a board of another workspace
- **THEN** the answer is 404

#### Scenario: Too many requests
- **WHEN** a member exceeds the lookup limit
- **THEN** the answer is 429 with `Retry-After` and questions in the panel still work

### Requirement: Off switch
With `devflow.ai.risk-labels.enabled=false` the route SHALL answer 404 and neither the board nor the panel SHALL show risks.

#### Scenario: Flag off
- **WHEN** the flag is off
- **THEN** the board and the panel look as before this change
