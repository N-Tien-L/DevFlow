# Spec Delta

## MODIFIED Requirements

### Requirement: The event carries task, severity and a plain reason
After durable recording, each flag SHALL publish `risk.deadline_flagged` with task ID, null sprintId, severity and a short fixed-template reason without task title, description or user data. Publication SHALL remain independent of channel settings and board/task mutes, which govern recipient delivery.

#### Scenario: Notification receives the flag
- **WHEN** a task is flagged HIGH and in-app deadline alerts are enabled and unmuted
- **THEN** after the flag is recorded, the task's assignee gets one "Deadline at risk" in-app notification

#### Scenario: Recording fails
- **WHEN** storing the flag fails
- **THEN** no event is published for that task in that run, and it is re-evaluated on the next run

#### Scenario: Muted deadline
- **WHEN** an assignee disables deadline alerts in-app or mutes the board or task
- **THEN** flag publication still occurs and the assignee receives no corresponding inbox or realtime alert
