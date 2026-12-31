# Spec Delta

## ADDED Requirements

### Requirement: Accept a report about an answer
The API SHALL let a member report `ACCEPTED`, `CHANGED` or `REJECTED` for an answer of their workspace. The latest report SHALL count. A figure made from the reports SHALL be presented as a report of a person, not as proof that a fix worked. The web UI sends no reports, because the assistant replaced the forms that did.

#### Scenario: Answer is reported
- **WHEN** a client reports one of the three values for an answer of the workspace of the member
- **THEN** the answer is 204 and the record holds the value

#### Scenario: Report is repeated
- **WHEN** the same report arrives twice
- **THEN** both answers are 204 and one record exists

#### Scenario: Unknown value
- **WHEN** the report holds another value, `SHOWN` or no value
- **THEN** the answer is 400 and the record stays

#### Scenario: Foreign answer
- **WHEN** a user outside the workspace reports, or the ID belongs to another workspace or to nothing
- **THEN** the answer is 403 for the outsider, otherwise 404 `AI_ANSWER_NOT_FOUND`, and nothing changes

## REMOVED Requirements

### Requirement: Report what became of an answer
**Reason**: The assistant replaced the forms of the web UI that sent the reports. The API stays.
**Migration**: "Accept a report about an answer".
