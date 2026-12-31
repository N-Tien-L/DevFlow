# Spec Delta

## MODIFIED Requirements

### Requirement: Off by default
The feature SHALL be off unless an operator turns it on. While it is off the system SHALL store and show no text, and erasure SHALL still work.

#### Scenario: Flag is off
- **WHEN** a member opens a failed task while the flag is off
- **THEN** the read answers `enabled: false` without a database query for texts, and the web UI shows no fix

#### Scenario: Write while the flag is off
- **WHEN** a client saves or deletes a fix while the flag is off
- **THEN** the answer is 404 `CI_RESOLUTIONS_DISABLED` and nothing changes

## ADDED Requirements

### Requirement: Keep fixes independent of the AI service
Reading, saving and deleting a fix SHALL not depend on the AI service. A failed read or write of a fix SHALL leave the runs and the task usable and offer a retry. Reads and writes SHALL be rate limited.

#### Scenario: AI is down
- **WHEN** the AI service does not answer
- **THEN** a saved fix can still be read, changed and deleted

#### Scenario: GitCI is down
- **WHEN** GitCI does not answer
- **THEN** the AI tab shows an error with a retry, and the rest of the task stays usable

#### Scenario: Too many writes
- **WHEN** a user sends more than 20 writes in a minute
- **THEN** the answer is 429 with `Retry-After` and nothing is stored

#### Scenario: Archived task or board
- **WHEN** the task or its board is archived
- **THEN** the fix is shown and the web UI offers no change

## REMOVED Requirements

### Requirement: Fail in its own part only
**Reason**: The separate card with its own form no longer exists. The assistant holds the draft of a fix.
**Migration**: "Keep fixes independent of the AI service".

### Requirement: Confirm how a failure was solved
**Reason**: A fix no longer waits for approval.
**Migration**: "Save a fix without approval" and "One fix per failure group" in `ci-team-fixes`.

### Requirement: Approve a text for the workspace
**Reason**: A fix is usable at once, and its label tells whether CI proved it.
**Migration**: "Tell whether CI proved the fix" in `ci-team-fixes`.

### Requirement: Withdraw a text
**Reason**: There are no waiting or approved texts to tell apart.
**Migration**: "Edit and delete" in `ci-team-fixes`.

### Requirement: Show how a similar failure was solved
**Reason**: A group has one current fix instead of up to three approved texts.
**Migration**: "One fix per failure group" and "Stay within repository and workspace" in `ci-team-fixes`.

### Requirement: List the texts that wait for approval
**Reason**: Nothing waits for approval.
**Migration**: The page in `ci-failures-page` lists the failure groups.
