# Spec Delta

## MODIFIED Requirements

### Requirement: Accept a report about an answer
The API SHALL let a member report `ACCEPTED`, `CHANGED` or `REJECTED` for an answer of their workspace. The latest report SHALL count. A figure made from the reports SHALL be presented as a report of a person, not as proof that a fix worked. The web UI SHALL report what became of a checklist that carries an `answerId`: saved as proposed, saved with changes, or discarded. It sends no report about a suggested fix.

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

#### Scenario: Checklist saved with changes
- **WHEN** a member unticks one proposed item in the assistant and saves the rest
- **THEN** the items are saved and the web reports `CHANGED`

#### Scenario: Report fails
- **WHEN** the report cannot be sent
- **THEN** the saved items stay and the member sees no error
