# assistant-context-actions Specification

## Purpose

Let a member discuss a task or its CI failure in the existing assistant and turn the discussion into something that is saved after a confirmation.

## Requirements

### Requirement: Open the assistant with context
"Discuss with AI" SHALL open the existing chat panel and name the task and the analysis it is about. The server SHALL load that context itself after checking membership. The browser SHALL send only the ID of the task.

#### Scenario: Discuss an analysis
- **WHEN** a member uses the button in the AI tab
- **THEN** the panel opens, names the task and the failure, and answers use the stored analysis

#### Scenario: Remove the context
- **WHEN** the member removes the context
- **THEN** later questions are answered as normal project questions

#### Scenario: Task of another workspace
- **WHEN** a request names a task outside the workspaces of the member
- **THEN** it is refused with the same code as the other AI routes and the AI is not called

### Requirement: Offer actions that fit the state
The panel SHALL offer at most three actions that fit the state of the task. With a failing CI these are a checklist, a longer explanation and saving the fix. After recovery these are saving the fix and a summary of the changes. Without a failure these are a checklist, what still blocks the task and a draft of an update comment.

#### Scenario: CI is failing
- **WHEN** the panel opens for a task with a failing run
- **THEN** it offers the checklist, the explanation and saving the fix

#### Scenario: State cannot be read
- **WHEN** the CI state of the task cannot be read
- **THEN** the panel offers the actions of a task without a failure and says that CI data is missing

### Requirement: Prompts stay on the server
An action request SHALL carry the name of the action, the task and optionally previous turns within the limits of the chat. The server SHALL own the instruction for each action and SHALL refuse an unknown name.

#### Scenario: Unknown action
- **WHEN** a request names an action that does not exist
- **THEN** the answer is 400 `AI_ACTION_INVALID` and the AI is not called

#### Scenario: Personal limit reached
- **WHEN** the member has no AI requests left
- **THEN** the answer is 429 `AI_RATE_LIMITED` with `Retry-After`

### Requirement: A person confirms every result
A checklist, a fix or a comment SHALL appear as a card that the member can edit, and SHALL be saved only when the member confirms it. The AI MUST NOT write to a task, a fix or a comment by itself.

#### Scenario: Save a checklist
- **WHEN** the member unticks two of five items and confirms
- **THEN** the three other items are added to the checklist of the task

#### Scenario: Discard
- **WHEN** the member closes the card
- **THEN** nothing is stored

#### Scenario: Saving fails in the middle
- **WHEN** some items were added and one fails
- **THEN** the card tells which were added and a retry adds only the rest

#### Scenario: Archived task
- **WHEN** the task or its board is read-only
- **THEN** the card can be read and copied, and the button to save is disabled

### Requirement: Conversations stay private
The server SHALL store neither the questions nor the answers of a conversation. Only what a member confirms SHALL be shared.

#### Scenario: Another member opens the assistant
- **WHEN** another member opens the assistant on the same task
- **THEN** the member sees the analysis but no message of anybody else
