# Spec Delta

## Purpose

Keep the errors, failed tests and their places from the full log of a failed CI run, so that people and coding agents know where to look.

## ADDED Requirements

### Requirement: Take evidence from the full log
When the switch is on and the log of a failed run is read, the system SHALL take errors and failed tests from the whole redacted log before it
is cut, and SHALL store them with the failure. It SHALL NOT call the AI and SHALL NOT store the full log.

#### Scenario: First compiler error is far from the end
- **WHEN** a log holds a compiler error followed by more lines than the stored excerpt keeps
- **THEN** the evidence names the file, the line and the message of that first error

#### Scenario: Failed test
- **WHEN** a test fails with an assertion
- **THEN** the evidence names the test, the message and the first place in project code

#### Scenario: Unknown tool
- **WHEN** no rule knows the output of a failed job
- **THEN** the first and the last error line of the job are kept

#### Scenario: Many errors
- **WHEN** a log holds more errors than the limit
- **THEN** the first ones are kept and the total is stored

#### Scenario: Secret in an error
- **WHEN** an error line holds a secret that the log redaction knows
- **THEN** the secret is not in the evidence

### Requirement: Evidence never costs the log
An error or a timeout of the rules SHALL leave the log, its events and the summary as they are without evidence.

#### Scenario: Rules fail
- **WHEN** the rules end with an error
- **THEN** the log is stored, no evidence is stored and the error is counted

### Requirement: Reading and removal
Evidence SHALL be readable only for the workspace of its repository, and only while the log has not expired. It SHALL be removed when the
log expires and with its repository or workspace.

#### Scenario: Other workspace
- **WHEN** the evidence of a run is asked for with another workspace
- **THEN** nothing is returned

#### Scenario: Log expired
- **WHEN** the log of the failure has expired
- **THEN** no evidence is returned

### Requirement: Off by default
The switch SHALL be off by default. With the switch off the system SHALL neither store nor return evidence.

#### Scenario: Switch is off
- **WHEN** a run fails and the switch is off
- **THEN** the stored failure and the answers of all tools are as before this change
