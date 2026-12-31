# ci-failure-analysis Specification

## Purpose

Create one analysis for a failed CI run without a click, share it with everybody who may see the task, and bound what it costs.

## Requirements

### Requirement: Analyse a failed run without a request
After the summary of a failed run is stored, the system SHALL create one analysis with the cause, the steps and the caveats when the run is linked to a task, no newer run of the same task and workflow exists, the workspace has the setting on and the daily limit is not reached. The system SHALL wait a short time first, so that quick pushes lead to one analysis.

#### Scenario: Linked run fails
- **WHEN** a run that is linked to a task fails and its summary is stored
- **THEN** one analysis is stored without a request of a person

#### Scenario: Several pushes in a row
- **WHEN** a newer run of the same task and workflow starts or fails before the analysis begins
- **THEN** no analysis is made for the older run and its state tells that a newer run exists

#### Scenario: Run without a task
- **WHEN** a failed run is linked to no task
- **THEN** only the summary is stored and the AI is not called for an analysis

#### Scenario: AI provider fails
- **WHEN** the provider is unavailable or its output stays invalid after the allowed attempts
- **THEN** the state is failed, the summary stays readable and a member can ask again

#### Scenario: Only the fallback summary exists
- **WHEN** an analysis starts and the stored summary is only the fallback text of a provider failure
- **THEN** the split AI service reads the log again and replaces the text, and without a real summary the state is failed, no analysis is requested from the AI and the fallback text is not shown

### Requirement: Share one analysis
The system SHALL store the analysis on the server and return the same text to every member who may see the task. Failed runs of the same failure group SHALL use the analysis that the group already has.

#### Scenario: Second member opens the task
- **WHEN** another member of the workspace opens the task
- **THEN** the member reads the stored analysis and the AI is not called

#### Scenario: Same failure in another task
- **WHEN** a run of another task fails and its group has an analysis
- **THEN** that analysis is shown with its source and the AI is not called

#### Scenario: Person outside the workspace
- **WHEN** a person outside the workspace reads the analysis of a task
- **THEN** the answer is 403 or 404 as for the other AI routes, and holds no part of the analysis

### Requirement: Put the team's fix first
When the group of a failed run has a saved fix, the system SHALL show the fix and SHALL NOT call the AI. When the same task fails again in the same group after that fix was shown, the system SHALL create an analysis.

#### Scenario: Known failure
- **WHEN** a failed run belongs to a group with a saved fix
- **THEN** the state names the team's fix, and the AI is not called

#### Scenario: The fix did not help
- **WHEN** the fix was shown for a task and the next run of that task fails in the same group
- **THEN** the system creates an analysis under the same conditions as for a new failure

#### Scenario: Fixes cannot be read
- **WHEN** the saved fixes cannot be read
- **THEN** the system tries again later and does not call the AI in the meantime

### Requirement: Ask for a new analysis
A member SHALL be able to ask for a new analysis. It SHALL replace the stored one for everybody. Such a request SHALL count against the personal AI limit, not against the daily limit of the workspace.

#### Scenario: Analyse again
- **WHEN** a member asks for a new analysis
- **THEN** the state is running for everybody and the new text replaces the old one when it is ready

#### Scenario: Two requests at once
- **WHEN** a second request arrives while an analysis is running
- **THEN** the AI is called once and both people see the same result

#### Scenario: New analysis fails
- **WHEN** the new analysis cannot be created
- **THEN** the previous text stays and the state tells that the last attempt failed

#### Scenario: Personal limit reached
- **WHEN** the member has no AI requests left
- **THEN** the answer is 429 `AI_RATE_LIMITED` with `Retry-After` and nothing changes

### Requirement: Settings of the workspace
Every member SHALL be able to read, and an owner or admin SHALL be able to change, whether analyses are automatic, their language and how many are made per day. The day SHALL be counted in UTC.

#### Scenario: Admin sets a limit
- **WHEN** an owner or admin saves a limit from 1 to 500
- **THEN** it applies from the next analysis on

#### Scenario: Member tries to change it
- **WHEN** a member without the role sends new settings
- **THEN** the answer is 403 `WORKSPACE_ADMIN_REQUIRED` and nothing changes

#### Scenario: Invalid limit
- **WHEN** the limit is missing or outside 1 to 500
- **THEN** the answer is 400 and nothing changes

#### Scenario: Limit reached or turned off
- **WHEN** the setting is off or the limit of the day is reached
- **THEN** the task shows the summary, the reason and a button to ask for the analysis

### Requirement: One notification per failure
The system SHALL send one notification to the assignee and the watchers of a linked task when the analysis is ready, when the team's fix is found or when it is known that no analysis will come. It SHALL open the AI tab. A failure that repeats on the same task without a passed run in between SHALL NOT notify again.

#### Scenario: Analysis is ready
- **WHEN** the analysis of a linked failure is stored
- **THEN** each assignee and watcher gets one notification that opens the AI tab of the task

#### Scenario: Same failure again
- **WHEN** the next run of the task fails in the same group and no run passed in between
- **THEN** nobody is notified again

#### Scenario: Analysis takes too long
- **WHEN** no result arrives within a few minutes
- **THEN** the notification is sent without it, and a later result sends no second one

### Requirement: Safe content and removal
The input of an analysis SHALL be the sanitized log excerpt or summary and the text of the task, treated as untrusted data. The UI SHALL render the result as plain text and SHALL state that the AI did not read the source code. An analysis SHALL be deleted with its workspace.

#### Scenario: Log with instructions
- **WHEN** a log or a task holds text that addresses the model
- **THEN** it is passed as marked data and has no effect on the rules of the analysis

#### Scenario: Workspace is deleted
- **WHEN** a workspace is erased
- **THEN** its analyses, settings and counts are deleted, and a late result is not stored

### Requirement: Off by default for operators
An operator SHALL be able to turn automatic analyses off for the whole installation, and the default SHALL be off.

#### Scenario: Operator flag is off
- **WHEN** the flag is off and a linked run fails
- **THEN** no analysis is made by itself, and a member can still ask for one
