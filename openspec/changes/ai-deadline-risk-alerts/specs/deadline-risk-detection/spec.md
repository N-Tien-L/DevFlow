# Spec Delta

## MODIFIED Requirements

### Requirement: The event carries task, severity and a plain reason
After durable recording, each flag SHALL publish `risk.deadline_flagged` with task ID, null sprintId, severity, a list of reason codes with hours, and a short fixed-template reason, without task title, description or user data. Publication SHALL remain independent of channel settings and board/task mutes, which govern recipient delivery.

#### Scenario: Notification receives the flag
- **WHEN** a task is flagged HIGH and in-app deadline alerts are enabled and unmuted
- **THEN** after the flag is recorded, the task's assignee gets one "Deadline at risk" in-app notification

#### Scenario: Recording fails
- **WHEN** storing the flag fails
- **THEN** no event is published for that task in that run, and it is re-evaluated on the next run

#### Scenario: Muted deadline
- **WHEN** an assignee disables deadline alerts in-app or mutes the board or task
- **THEN** flag publication still occurs and the assignee receives no corresponding inbox or realtime alert

#### Scenario: Event without codes
- **WHEN** an event of an older sender arrives without reason codes
- **THEN** the alert is delivered with the general sentence

## ADDED Requirements

### Requirement: Size, priority, blocks and CI raise the risk
The scan SHALL treat a task in progress or in review with at least 5 points or the priority URGENT as at least MEDIUM when it is due within 3 calendar days, and SHALL raise an existing severity by one level, once, for an unfinished blocking task or a failed CI run. The values SHALL be configurable.

#### Scenario: Large urgent task
- **WHEN** an assigned urgent task of 8 points is in progress on 31 December and due on 3 January
- **THEN** it is flagged MEDIUM on 31 December

#### Scenario: Two causes
- **WHEN** a LOW task is blocked and its CI failed
- **THEN** it is flagged MEDIUM and both reasons are given

#### Scenario: CI cannot be read
- **WHEN** CI data cannot be read during a scan
- **THEN** the scan goes on with the other inputs

### Requirement: The alert says why
The inbox SHALL show the reasons of a deadline alert in the language of the reader.

#### Scenario: Vietnamese reader
- **WHEN** a reader with Vietnamese opens an alert for a blocked task due in 20 hours
- **THEN** the text names the hours left and the block in Vietnamese

### Requirement: Lower levels are collected once a day
A HIGH alert SHALL be sent at once. MEDIUM and LOW alerts SHALL be sent to each person in one alert a day, at the digest time and in the time zone of that person.

#### Scenario: Three tasks
- **WHEN** three tasks of one person become MEDIUM during a day
- **THEN** the person gets one alert that lists the three tasks

#### Scenario: Becomes high
- **WHEN** a collected task becomes HIGH before the digest
- **THEN** the HIGH alert is sent at once and the task is not in the digest

#### Scenario: No longer true
- **WHEN** a collected task is done, reassigned or has a new due date before the digest
- **THEN** it is left out, and no alert is sent when nothing is left

#### Scenario: Access lost
- **WHEN** the person left the workspace before the digest
- **THEN** nothing about its tasks is sent

#### Scenario: Two workers
- **WHEN** two instances run the digest at the same time
- **THEN** the person gets one alert
