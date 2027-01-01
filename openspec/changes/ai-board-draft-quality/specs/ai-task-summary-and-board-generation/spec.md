# Spec Delta

## ADDED Requirements

### Requirement: Starter tasks are ready to work on
A board draft SHALL give each starter task an optional priority and zero to five checklist items, SHALL let the member edit them, and SHALL save them together with the board or not at all.

#### Scenario: Saved with the board
- **WHEN** a member removes one checklist item and saves the draft
- **THEN** the board has the tasks with their priority and the remaining items

#### Scenario: Invalid item
- **WHEN** the saved draft holds a checklist item that is blank or too long
- **THEN** the answer is 400 and no board is created

#### Scenario: Older client
- **WHEN** a client saves a draft without priority and checklist
- **THEN** the board is created as before

### Requirement: No starter task is finished
A starter task SHALL NOT be proposed in a column of finished work.

#### Scenario: Model chooses the last column
- **WHEN** the model puts a task into the column "Done"
- **THEN** the draft shows it in the first column of work that is not started

### Requirement: Deadlines follow the member's day
The deadline of a draft SHALL be compared with today in the time zone of the member.

#### Scenario: Shortly after midnight
- **WHEN** it is 01:00 on 2 January in Asia/Ho_Chi_Minh and the member enters 1 January
- **THEN** the answer is 400 and no AI turn is used

### Requirement: Waiting for a draft is clear
While a draft is made the dialog SHALL show the time passed and a way to cancel, and SHALL keep the description.

#### Scenario: Cancelled
- **WHEN** the member cancels after five seconds
- **THEN** the form is shown with the description and a late answer is ignored

#### Scenario: Provider fails
- **WHEN** the model cannot be reached
- **THEN** the dialog says so, keeps the description and offers to try again
