## ADDED Requirements

### Requirement: Lookups are answered by code
A question that the rules understand completely SHALL be answered with the matching tasks, their exact number and the conditions used, without calling a model and without using an AI turn.

#### Scenario: Conditions for a person
- **WHEN** a member asks "Việc ưu tiên cao của Minh Anh chưa xong"
- **THEN** the answer lists exactly the unfinished high and urgent tasks of Minh Anh, and the AI allowance is unchanged

#### Scenario: Not fully understood
- **WHEN** a question contains a word that no rule uses
- **THEN** no rule answer is given, and the model receives the question and the field list but no task

#### Scenario: No AI available
- **WHEN** the model fails, is too slow, or the AI allowance is used up
- **THEN** the panel says so, and lookups still work

### Requirement: Follow-ups change the previous conditions
A follow-up SHALL keep the conditions of the previous answer that it does not mention, and SHALL mark the changed ones.

#### Scenario: Another person
- **WHEN** a member asks "Thế còn Quốc Bảo?" after a list for Minh Anh
- **THEN** only the person changes and is marked

### Requirement: Judgements rest on figures
For a question about whether the sprint will finish, the figures and the tasks at risk SHALL be shown before and without the model. The model's explanation SHALL name the tasks it was given and SHALL be stoppable.

#### Scenario: Stopped
- **WHEN** the member stops the explanation
- **THEN** the figures and tasks stay

### Requirement: The panel says why it cannot answer
The panel SHALL offer choices for an ambiguous name, name the data DevFlow does not have, and for an empty list offer the conditions whose removal gives a result.

#### Scenario: Review requests
- **WHEN** a member asks which pull requests wait for their review
- **THEN** the answer says that DevFlow does not store reviewers and offers the open pull requests

#### Scenario: Two people share a name
- **WHEN** a member asks for the tasks of "Bảo" and two people are called that
- **THEN** both are offered and no answer is guessed

### Requirement: The panel opens with what matters
Opening the panel SHALL show the overdue, CI-failing, blocked and unassigned tasks of the chosen scope and the changes since yesterday, without a model call.

#### Scenario: Empty project
- **WHEN** the board has no task
- **THEN** the panel says that nothing needs attention

### Requirement: Scope and access
Answers SHALL cover the board in view unless the member chooses the workspace. Only members of the workspace SHALL get an answer, and a board of another workspace SHALL be refused.

#### Scenario: Outsider
- **WHEN** somebody who is not a member asks
- **THEN** the request is refused before any project data is read

#### Scenario: Foreign board
- **WHEN** a member names a board of another workspace
- **THEN** the answer is 404

### Requirement: The feature can be switched off
With `devflow.ai.project-ask.enabled=false` the ask routes SHALL answer 404 and the previous chat panel SHALL be shown.

#### Scenario: Switched off
- **WHEN** the flag is off
- **THEN** a project question takes the same path as before this change
