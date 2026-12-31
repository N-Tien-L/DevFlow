# ci-team-fixes Specification

## Purpose

Keep how a team solved a CI failure, so that the next person with the same failure in the same repository starts from it.

## Requirements

### Requirement: Save a fix without approval
A member SHALL be able to save how a failure was solved: its sign, its cause, the fix and an optional commit or pull request. The fix SHALL be usable by the workspace at once. The system MUST NOT save or change a fix without a request of a person.

#### Scenario: Member saves a fix
- **WHEN** a member confirms a fix of 10 to 1,000 characters for a grouped failure
- **THEN** it is stored with author and time, and the next failure of the group shows it

#### Scenario: Unusable text
- **WHEN** the fix is missing, too short, too long or holds nothing but removed secrets
- **THEN** the answer is 400 `VALIDATION_FAILED` and nothing is stored

#### Scenario: Failure without a group
- **WHEN** the failure has no group
- **THEN** the answer is 409 `CI_FAILURE_NOT_GROUPED` and nothing is stored

### Requirement: One fix per failure group
A failure group SHALL have at most one current fix. Saving for a group that has one SHALL update it, and the request SHALL name the version that the person has read.

#### Scenario: Update a known fix
- **WHEN** a member saves a fix for another run of the same group with the current version
- **THEN** the existing fix is replaced, the member becomes its author and no second fix exists

#### Scenario: Two people save at once
- **WHEN** a request names an old version, or none although a fix exists
- **THEN** the answer is 409 `CI_RESOLUTION_CHANGED` and the stored fix stays

### Requirement: Tell whether CI proved the fix
The system SHALL label a fix as verified only when a run of the same repository and workflow passed for a task or branch of the failure after the failure. Otherwise the label SHALL say that it is not verified yet, and it SHALL change by itself when such a run passes.

#### Scenario: Saved after CI passed
- **WHEN** a fix is saved and a matching run has passed since the failure
- **THEN** its label tells that CI passed after the fix

#### Scenario: Saved while CI fails
- **WHEN** a fix is saved before a matching run passed
- **THEN** it is usable with the label "not verified", and becomes verified when such a run passes

#### Scenario: Another workflow passes
- **WHEN** only a run of another workflow passes, or the workflow of the failure is unknown
- **THEN** the fix stays not verified

### Requirement: Edit and delete
The author, an owner or an admin SHALL be able to delete a fix. A deleted fix SHALL no longer be shown.

#### Scenario: Admin deletes a wrong fix
- **WHEN** an admin deletes a fix with its current version
- **THEN** the answer is 204 and the next failure of the group is analysed as a new one

#### Scenario: Member deletes the fix of somebody else
- **WHEN** a member without the role deletes the fix of another author
- **THEN** the answer is 403 `CI_RESOLUTION_NOT_YOURS` and the fix stays

### Requirement: Stay within repository and workspace
A fix SHALL be shown only for failures of the same group, which belongs to one repository of one workspace. Secrets SHALL be removed before it is stored, and the author's ID SHALL be removed when the account is deleted.

#### Scenario: Same failure in another workspace
- **WHEN** another workspace has a failure with the same text
- **THEN** it sees nothing of the fix

#### Scenario: Outsider asks
- **WHEN** a person outside the workspace reads or writes a fix
- **THEN** the answer is 404 and does not tell whether the failure or a fix exists

### Requirement: Ask once after recovery
When a matching run passes after a failure of a task, the system SHALL report the failure as fixed and SHALL offer once to save the fix. Saving or skipping SHALL end the offer for everybody.

#### Scenario: CI passes again
- **WHEN** a matching run passes and the group has no fix
- **THEN** the AI tab collapses the analysis and asks whether to save the fix for the team

#### Scenario: Skip
- **WHEN** a member skips the question
- **THEN** nobody is asked again for that failure, and saving stays possible from the assistant

#### Scenario: Team already has a fix
- **WHEN** a matching run passes and the group has a fix
- **THEN** the fix becomes verified and no question is shown

#### Scenario: Recovery is unknown
- **WHEN** the workflow of the failed run was not recorded
- **THEN** the failure is not reported as fixed on the strength of any other run of the repository
