# deadline-risk-detection Specification

## Purpose

Warns task assignees, before it is too late, that an open task will probably miss its due date. The judgement uses the time left, the task's progress and the workspace's recent completion pace, and the result is published as `risk.deadline_flagged` for delivery by Notification.

## Requirements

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

### Requirement: Severity is the highest matching rule
The system SHALL assign each evaluated task the highest severity whose rule matches (HIGH, then MEDIUM, then LOW). A task that matches no rule SHALL NOT be at risk. Every time threshold SHALL be configurable; the defaults appear in the rules below.

#### Scenario: Several rules match
- **WHEN** a task matches both the MEDIUM and the LOW rule
- **THEN** it is evaluated as MEDIUM only

#### Scenario: No rule matches
- **WHEN** an assigned IN_PROGRESS task is due in 5 days
- **THEN** it is not at risk and nothing is published

### Requirement: HIGH severity rule
A task SHALL be HIGH when it is overdue, or when it is due within 24 hours and still in the TODO status category.

#### Scenario: Overdue task
- **WHEN** an assigned task in an IN_PROGRESS column passed its due date 2 hours ago
- **THEN** it is flagged HIGH

#### Scenario: Due tomorrow and not started
- **WHEN** an assigned task in a TODO column is due in 20 hours
- **THEN** it is flagged HIGH

### Requirement: MEDIUM severity rule
A task SHALL be MEDIUM when it is due within 24 hours and in IN_PROGRESS or IN_REVIEW, or when it is due within 72 hours and still in TODO.

#### Scenario: Due tomorrow and in progress
- **WHEN** an assigned task in an IN_REVIEW column is due in 20 hours
- **THEN** it is flagged MEDIUM

#### Scenario: Due in three days and not started
- **WHEN** an assigned task in a TODO column is due in 60 hours
- **THEN** it is flagged MEDIUM

### Requirement: LOW severity rule
A task SHALL be LOW when it is due within 7 days, still in TODO, and the workspace's expected completions for that period are fewer than its open tasks due in that period. The expected completions are the trailing 14-day completions × 7/14.

The open tasks counted SHALL be the workspace's assigned open tasks due between now and the look-ahead among the tasks read in the same scan run (at most the per-run task limit). This can undercount, which makes LOW less likely, never more likely.

#### Scenario: Slow workspace pace
- **WHEN** an assigned TODO task is due in 5 days, the workspace has 12 open tasks due within 7 days, and it completed 4 tasks in the last 14 days (expected 2 in the next 7)
- **THEN** it is flagged LOW

#### Scenario: Healthy pace
- **WHEN** the same TODO task is due in 5 days but the workspace completed 30 tasks in the last 14 days
- **THEN** it is not flagged

### Requirement: Workspace completion pace comes from observed task transitions
The system SHALL compute a workspace's pace as the number of tasks that entered the DONE status category in the trailing 14 days. A task that leaves DONE SHALL stop counting. Only transitions observed from `task.status_changed` events SHALL count, and pace data older than 30 days SHALL be deleted.

#### Scenario: Reopened task stops counting
- **WHEN** a task moves to DONE and later back to IN_PROGRESS within the window
- **THEN** it no longer counts toward the workspace's pace

#### Scenario: No pace history
- **WHEN** a workspace has no recorded completions in the trailing 14 days, for example right after deployment
- **THEN** the pace-based LOW rule is skipped for its tasks (not enough data), while HIGH and MEDIUM still apply

### Requirement: Each task is flagged at most once per assignee, severity and due date
The system SHALL publish `risk.deadline_flagged` for a task only when its severity is higher than any severity already flagged for the same task, due date and assignee. A lower or equal severity SHALL not publish again. A changed due date or a new assignee SHALL be evaluated afresh, and concurrent scans SHALL publish at most once.

#### Scenario: Repeated scans
- **WHEN** a task stays HIGH across ten hourly scans
- **THEN** exactly one HIGH event is published

#### Scenario: Escalation
- **WHEN** a task flagged LOW two days ago now matches HIGH
- **THEN** one HIGH event is published

#### Scenario: No de-escalation alert
- **WHEN** a task flagged HIGH later matches only MEDIUM because it moved to IN_REVIEW
- **THEN** no event is published

#### Scenario: Due date moved
- **WHEN** a task flagged HIGH gets a new due date and then matches MEDIUM for the new date
- **THEN** one MEDIUM event is published for the new due date

#### Scenario: Task reassigned
- **WHEN** a task flagged HIGH for its assignee is reassigned to a teammate and still matches HIGH
- **THEN** one HIGH event is published, so the teammate is alerted once
- **AND** if it is later reassigned back to the first assignee, no event is published

#### Scenario: Two scans race
- **WHEN** two scans evaluate the same task at the same moment
- **THEN** only one event is published for that task and severity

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

### Requirement: Scans are bounded and observable
The system SHALL stop a scan run once it reaches the per-run task limit (default 500) or the time budget (default 30 seconds), and leave the remaining tasks for the next run.

Each run SHALL record:
- its outcome (`success`, `partial`, `failure`, or `skipped` when the previous run is still going)
- its duration
- each flag published, by severity, as `devflow.ai.risk_flagged{severity}`

Logs SHALL carry no task titles or user data.

#### Scenario: Time budget reached
- **WHEN** a run reaches its time budget with tasks left
- **THEN** the run stops, records outcome `partial`, and the next run starts again from the most urgent tasks

#### Scenario: Board data unavailable
- **WHEN** the task read fails
- **THEN** the run publishes nothing, records outcome `failure` and is retried on the next schedule

### Requirement: Risk data follows task and workspace deletion
The system SHALL delete its stored flags and pace records for deleted tasks and deleted workspaces. A deleted task SHALL never be flagged later. A flag whose due date is older than the overdue lookback SHALL be deleted, because the scan never evaluates that task and due date again.

#### Scenario: Task deleted
- **WHEN** board removes a task that had been flagged
- **THEN** its flag and pace records are deleted in the same transaction as the task removal

#### Scenario: Workspace deleted
- **WHEN** a workspace is deleted
- **THEN** all its pace records and flags are deleted

#### Scenario: Expired flag purged
- **WHEN** the daily purge runs and a flag's due date is more than 4 days in the past (the 3-day scan window plus a one-day margin)
- **THEN** that flag is deleted, while flags with later due dates are kept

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
