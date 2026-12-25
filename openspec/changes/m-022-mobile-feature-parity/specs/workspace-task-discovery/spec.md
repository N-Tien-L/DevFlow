## ADDED Requirements

### Requirement: My Tasks reports and filters blocked cards
Every item of `GET /api/v1/tasks/me` SHALL carry `blocked`, true while at least one unarchived task outside a `DONE` column blocks it. An optional `blocked=true|false` filter SHALL apply on the server together with the other filters, so totals and pages describe the filtered result.

#### Scenario: Only blocked cards
- **WHEN** the caller requests `blocked=true`
- **THEN** only their cards with an active blocker are returned, and `totalElements` counts only those

#### Scenario: Blocker finished or archived
- **WHEN** every blocker of a card is done or archived
- **THEN** the card has `blocked` false and appears under `blocked=false`

#### Scenario: Invalid value
- **WHEN** `blocked` is neither `true` nor `false`
- **THEN** the response is 400 with code `INVALID_BLOCKED`
