# mcp-server Specification

## Purpose

Lets AI coding agents (Claude Code, Cursor) query DevFlow project data over the Model Context Protocol on behalf of the authenticated user. An agent only ever sees data from workspaces that user belongs to.

## Requirements

### Requirement: MCP endpoint requires a personal access token
The MCP event stream (`/sse`) and the message endpoint (`/mcp/message`) SHALL accept only requests that carry a valid, unexpired, unrevoked personal access token of an active user. The system SHALL answer every other request with 401 before any MCP processing. The response SHALL not reveal why the token was rejected.

#### Scenario: Agent connects with a valid token
- **WHEN** an MCP client opens `/sse` with `Authorization: Bearer <valid PAT>`
- **THEN** the server opens the event stream and announces the message endpoint for a new session

#### Scenario: Missing, expired or revoked token
- **WHEN** an MCP client calls `/sse` or `/mcp/message` with no token, an expired token, a revoked token or a malformed token
- **THEN** the server responds 401 with the same problem body in every case, and opens no session

### Requirement: Every tool call runs as the token owner
The system SHALL execute each MCP tool as the user who owns the presenting token, using only that identity for authorization. If the identity cannot be resolved where the tool executes, the call SHALL fail with an unauthenticated tool error. It SHALL never run anonymously or as another user.

#### Scenario: Tool sees the caller's identity
- **WHEN** user A calls `getMyTasks` with A's token
- **THEN** the result lists A's tasks only

#### Scenario: Identity missing on the execution thread
- **WHEN** a tool executes and no authenticated user is available to it
- **THEN** the tool returns the `UNAUTHENTICATED` error and reads no project data

### Requirement: MCP sessions are bound to the user who opened them
The system SHALL reject a message posted to an MCP session when the token's owner is not the user who opened that session. The rejection SHALL look the same as for an unknown session.

#### Scenario: Another user posts to a foreign session
- **WHEN** user B posts a JSON-RPC message with B's valid token to a session id opened by user A
- **THEN** the server rejects it exactly as it would for an unknown session id, and no tool runs

#### Scenario: Owner posts to the own session
- **WHEN** user A posts a message with A's token to the session A opened
- **THEN** the message is processed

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

### Requirement: lookupCiFailure returns recorded summaries of member workspaces
`lookupCiFailure(workspaceId, pipelineId)` SHALL return the stored failure summary for that pipeline, if it was recorded for that workspace and the caller is a member. It SHALL never start a new summarization, and SHALL never return a summary recorded without a workspace.

#### Scenario: Member looks up a summarized failure
- **WHEN** a member calls `lookupCiFailure` with the workspace id and the id of a failed pipeline already summarized for that workspace
- **THEN** the tool returns the summary markdown

#### Scenario: Pipeline belongs to another workspace
- **WHEN** a member of workspace W1 calls `lookupCiFailure(W1, p)` where `p` was recorded for workspace W2
- **THEN** the tool returns `NOT_FOUND`, the same result as for a pipeline id that does not exist

#### Scenario: Caller is not a member
- **WHEN** a user calls `lookupCiFailure` for a workspace they do not belong to
- **THEN** the tool returns the `FORBIDDEN` error

#### Scenario: Summary not ready yet
- **WHEN** the failure exists but no summary has been stored yet
- **THEN** the tool returns `NOT_FOUND` with a hint to retry later, and no model call is made

### Requirement: lookupCiFailure accepts the CI provider's run id
The `pipelineId` of `lookupCiFailure` SHALL accept the CI provider's run id, the GitHub Actions run id an agent sees in `gh run list` or the run URL. For that id the tool SHALL return the summary of the run's latest failed attempt in the workspace. DevFlow's internal attempt id SHALL keep working.

#### Scenario: Agent passes the GitHub run id
- **WHEN** a member calls `lookupCiFailure` with the workspace id and the GitHub Actions run id of a summarized failed run
- **THEN** the tool returns that run's summary

#### Scenario: Run failed more than once
- **WHEN** a member calls `lookupCiFailure` with the provider run id of a run whose attempts 1 and 2 both failed and were summarized
- **THEN** the tool returns the summary of attempt 2 and names the attempt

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

### Requirement: Tool errors are coded and leak nothing
Every tool failure SHALL be an MCP tool error result carrying one stable code (`UNAUTHENTICATED`, `FORBIDDEN`, `NOT_FOUND`, `INVALID_INPUT`, `RATE_LIMITED`, `UNAVAILABLE`) and a short generic message. Messages SHALL contain no stack trace, exception class, SQL, prompt or another user's data.

#### Scenario: Model provider is down
- **WHEN** the LLM provider times out during `queryProject`
- **THEN** the tool returns `UNAVAILABLE` with a generic message, and the agent session stays open

#### Scenario: Unexpected internal failure
- **WHEN** a tool throws an unexpected exception
- **THEN** the tool returns `UNAVAILABLE`, and the details go only to server logs without user content

### Requirement: MCP usage is rate limited per token
The system SHALL limit MCP requests per personal access token, and SHALL answer requests over the limit with 429 and `Retry-After` before any tool runs.

#### Scenario: Token floods the endpoint
- **WHEN** one token sends more MCP requests than its per-minute budget
- **THEN** further requests get 429 with `Retry-After` until the budget refills, while other tokens are unaffected

### Requirement: lookupTaskFailure resolves a task's newest failed CI attempt in a member workspace

`lookupTaskFailure(workspaceId, taskId)` SHALL require both `workspaceId` and `taskId` as UUIDs, verify caller
membership in `workspaceId` first, resolve the task's newest linked failed CI attempt by chronology (never global
`run_attempt DESC`), and read the stored summary by exact internal attempt id without falling back to an older attempt.
It SHALL never trigger summarization or probe Board for task existence, and SHALL leave `lookupCiFailure` unchanged.

#### Scenario: Member looks up a task with a summarized failure

- **WHEN** a workspace member calls `lookupTaskFailure` with their `workspaceId` and a `taskId` whose newest linked
  failed CI attempt has a stored summary
- **THEN** the tool returns that exact attempt's stored summary with its provider run id and attempt number
- **AND** no model call is made

#### Scenario: Newer failed run supersedes an older higher-attempt run

- **WHEN** a task is linked to an older failed run at attempt 2 (summarized) and a newer failed run at attempt 1
  (summarized)
- **THEN** `lookupTaskFailure` selects the newer run's attempt 1 by `COALESCE(finished_at, started_at, created_at) DESC`
  and returns its summary rather than the older attempt 2

#### Scenario: Rerun without a summary never falls back to an older attempt's summary

- **WHEN** attempt 1 of a provider run has a stored summary and a newer failed attempt 2 of the same run has no stored
  summary yet
- **THEN** `lookupTaskFailure` does not return attempt 1's summary and instead returns `NOT_FOUND` classified from
  attempt 2's log status

#### Scenario: Task belongs to another workspace or has no linked failure

- **WHEN** a member of workspace W1 calls `lookupTaskFailure(W1, taskId)` where `taskId` belongs to workspace W2, does
  not exist, or only had CI failures prior to V39 with no `ci_failed_task_links` record
- **THEN** the tool returns `NOT_FOUND` without calling Board or disclosing whether the task exists in another
  workspace, stating that no linked CI failure is recorded for the task (noting pre-V39 pipelines are not backfilled)

#### Scenario: Non-member, invalid input, or unavailable dependency

- **WHEN** a user who is not a member of `workspaceId` calls `lookupTaskFailure`, or either parameter is missing or not
  a UUID, or the membership check or GitCI read fails
- **THEN** the tool returns `FORBIDDEN` for a non-member, `INVALID_INPUT` for malformed or missing parameters, and
  `UNAVAILABLE` on dependency failure without leaking internal details

### Requirement: lookupTaskFailure distinguishes transient and terminal missing summaries

When the newest linked failed CI attempt has a stored summary, `lookupTaskFailure` SHALL return that stored summary
even if the raw log later expired. When no stored summary exists for that exact internal attempt, `lookupTaskFailure`
SHALL classify the missing state from the attempt's aggregate failure log status (`workflow-run`) and return
`NOT_FOUND` stating whether the caller should retry or whether a summary will never appear.

#### Scenario: Raw log is still being fetched or retried

- **WHEN** the newest linked failed attempt has no stored summary and its log status is `PENDING`, `FETCHING` or
  `RETRY_WAIT`
- **THEN** the tool returns `NOT_FOUND` stating that the failure log is still being processed and the caller should
  retry shortly

#### Scenario: Raw log is ready and awaiting summarization

- **WHEN** the newest linked failed attempt has no stored summary and its log status is `READY`
- **THEN** the tool returns `NOT_FOUND` stating that the failure is being summarized and the caller should retry shortly

#### Scenario: Log capture ended in a terminal state

- **WHEN** the newest linked failed attempt has no stored summary and its log status is `FAILED`, `PERMISSION_DENIED`,
  `UNAVAILABLE`, `EXPIRED`, `LEGACY`, or has no aggregate failure row
- **THEN** the tool returns `NOT_FOUND` naming the terminal reason and stating that a summary will not appear

#### Scenario: Stored summary stays readable after raw log expiry

- **WHEN** the newest linked failed attempt already has a stored summary and its raw log later transitioned to
  `EXPIRED`
- **THEN** `lookupTaskFailure` returns the stored summary rather than reporting an expired log error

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
