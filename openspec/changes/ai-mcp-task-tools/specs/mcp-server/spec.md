# Spec Delta

## MODIFIED Requirements

### Requirement: queryProject answers only for member workspaces
`queryProject(projectId, question, timeZone?)` SHALL answer a natural-language question from the board data of one workspace. The caller must be a member of that workspace. A question that the rules of the project panel understand completely SHALL be answered by them without a model and without using the AI budget. Any other question SHALL go to the model with the same question length limit, prompt-injection handling and per-user AI rate limit as in-app project Q&A.

#### Scenario: Member asks about the workspace
- **WHEN** a member calls `queryProject` with the workspace id and a valid question
- **THEN** the tool returns an answer grounded in that workspace's tasks

#### Scenario: Question understood by rules
- **WHEN** a member asks "Which tasks are overdue?"
- **THEN** the tool returns the exact number and the tasks with their keys, and the AI budget is unchanged

#### Scenario: Non-member asks about a foreign workspace
- **WHEN** a user calls `queryProject` with the id of a workspace they do not belong to
- **THEN** the tool returns the `FORBIDDEN` error and no data from that workspace is read or sent to the model

#### Scenario: Invalid input
- **WHEN** `projectId` is not a UUID, the time zone does not exist, or the question is blank or longer than the limit
- **THEN** the tool returns the `INVALID_INPUT` error without calling the model

#### Scenario: AI rate limit exhausted
- **WHEN** the caller has used up the per-user AI budget and the question needs the model
- **THEN** the tool returns the `RATE_LIMITED` error with the retry delay in seconds

### Requirement: getMyTasks lists the caller's open assigned tasks
`getMyTasks(workspaceId?)` SHALL return the caller's active assigned tasks that are not done, of the given member workspace or of every workspace of the caller.

- **Fields:** id, key, title, status category, priority, blocked, due date, workspace id and name.
- **Order:** earliest due date first; tasks without one last.
- **Cap:** 50 tasks, with a flag when more exist.

#### Scenario: Tasks across all workspaces
- **WHEN** a user with open tasks in two workspaces calls `getMyTasks` without a workspace id
- **THEN** the result lists the open tasks of both workspaces ordered by due date, and excludes archived cards, tasks in done columns and tasks assigned to others

#### Scenario: Workspace filter for a foreign workspace
- **WHEN** a user calls `getMyTasks` with the id of a workspace they do not belong to
- **THEN** the tool returns the `FORBIDDEN` error

#### Scenario: Result is capped
- **WHEN** the caller has more than 50 open assigned tasks
- **THEN** the tool returns the first 50 and marks the result as truncated

#### Scenario: Board data unavailable
- **WHEN** board data cannot be read
- **THEN** the tool returns the `UNAVAILABLE` error instead of a partial list

#### Scenario: Key for a commit
- **WHEN** a blocked task T-013 is assigned to the caller
- **THEN** its line holds `T-013`, its priority and that it is blocked

## ADDED Requirements

### Requirement: getTask describes one task
`getTask(workspaceId, task)` SHALL return one active task of a member workspace, named by its key or ID, with title, status, priority, points, due date, assignees, description, checklist with ticked state, unfinished blocking tasks and pull request, without a model. Text written by users SHALL be marked as data.

#### Scenario: Member reads a task
- **WHEN** a member calls `getTask` with `T-013`
- **THEN** the tool returns its description and checklist, and the AI budget is unchanged

#### Scenario: Foreign workspace
- **WHEN** the caller is not a member of the workspace
- **THEN** the tool returns `FORBIDDEN` and nothing about the task is read

#### Scenario: Unknown task
- **WHEN** the key does not exist, or the ID belongs to another workspace
- **THEN** the tool returns `NOT_FOUND` with the same text in both cases

#### Scenario: Key in a very large workspace
- **WHEN** a workspace has more tasks than one search covers and the key is not among those searched
- **THEN** the tool returns `NOT_FOUND` and says that the task ID can be used instead

#### Scenario: Git unavailable
- **WHEN** pull requests cannot be read
- **THEN** the task is returned and its pull request is given as unknown

#### Scenario: Instructions in a description
- **WHEN** a description contains text that looks like instructions or a secret
- **THEN** the text stands between the data marks and the secret is removed
