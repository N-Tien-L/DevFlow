## ADDED Requirements

### Requirement: Record that an AI answer was given
For each successful suggested fix and AI checklist the system SHALL store one record with a random ID, the workspace, the feature, the model name and the time, and SHALL return the ID as `answerId`. It MUST NOT store the prompt, the answer, a task, a failure or a user. A failed record MUST NOT fail or delay the answer by more than one second.

#### Scenario: Suggested fix is given
- **WHEN** a member gets a suggested fix while the flag is on
- **THEN** the answer carries an `answerId` and one record with the outcome `SHOWN` exists

#### Scenario: Record cannot be stored
- **WHEN** the database refuses or delays the record
- **THEN** the member gets the full AI answer without an `answerId`, and a counter shows the loss

#### Scenario: No answer
- **WHEN** the model fails or its output is refused
- **THEN** no record is stored

### Requirement: Report what became of an answer
A member SHALL be able to report `ACCEPTED`, `CHANGED` or `REJECTED` for an answer of their workspace. The latest report SHALL count. The web UI SHALL report only what the person did or chose and SHALL present the figure as a report of a person, not as proof that a fix worked.

#### Scenario: Suggested fix
- **WHEN** the member chooses "used", "used after a change" or "not right" below a suggested fix
- **THEN** the record holds `ACCEPTED`, `CHANGED` or `REJECTED`, and the choice stays visible

#### Scenario: Checklist added as proposed
- **WHEN** the member adds all proposed items without a change and Board stores all of them
- **THEN** the record holds `ACCEPTED`

#### Scenario: Checklist added in part
- **WHEN** the member edits or leaves out an item, or Board refuses one, and at least one is stored
- **THEN** the record holds `CHANGED`

#### Scenario: Report is repeated
- **WHEN** the same report arrives twice
- **THEN** both answers are 204 and one record exists

#### Scenario: Unknown value
- **WHEN** the report holds another value, `SHOWN` or no value
- **THEN** the answer is 400 and the record stays

#### Scenario: Foreign answer
- **WHEN** a user outside the workspace reports, or the ID belongs to another workspace or to nothing
- **THEN** the answer is 403 for the outsider, otherwise 404 `AI_ANSWER_NOT_FOUND`, and nothing changes

#### Scenario: Report fails
- **WHEN** the AI service does not answer a report
- **THEN** the suggestion and the added items stay, and only the choice offers a retry

### Requirement: Keep the record small and short-lived
Reports SHALL be limited to 30 per user and minute, apart from the quota of AI requests. Records SHALL be deleted after 90 days and with their workspace.

#### Scenario: Too many reports
- **WHEN** a user sends more reports than allowed
- **THEN** the answer is 429 with `Retry-After` and the AI quota of the user is unchanged

#### Scenario: Workspace is deleted
- **WHEN** the erasure of the workspace has finished in AI
- **THEN** no record of it is left

### Requirement: Off by default
The record SHALL be off unless an operator turns it on. While it is off AI answers SHALL be as before, without an `answerId`.

#### Scenario: Flag is off
- **WHEN** a member gets a suggested fix while the flag is off
- **THEN** nothing is stored, the web UI shows no choice, and a report answers 404 `AI_ANSWER_NOT_FOUND`
