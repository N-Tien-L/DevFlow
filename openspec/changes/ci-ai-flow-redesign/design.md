# Design

## Context

See proposal.md for the motivation. Read at `9924b196`. Both runners, the monolith `backend/app` and the five services, use
the same `*-impl` code. Facts that shape the design:

- The summary of a failed run is stored once (`ai_ci_summaries`). The suggested fix is not stored at all.
- In the split, `AiCiSummaryJobs` writes the summary and GitCI is read through `ScopedReads`. The monolith uses Spring events.
- Groups are assigned by a worker of GitCI, some time after the failure is recorded.
- `ci.task_failed` creates the inbox item at once, and `ci.failure_summarized` adds the summary to it later.
- GitCI does not store which workflow a run belongs to. A passed run therefore proves nothing today.
- `repositories.board_id` already links a repository to a board.

## Goals / Non-Goals

**Goals:** one implementation of the analysis for both runners, no AI call while a person only reads, bounded cost, and
contracts that let the backend modules and the frontend be built side by side.

**Non-Goals:** streaming of an analysis, a queue per workspace, a new broker topology, and a new design for the summary job.

## Decisions

### D1. The analysis is a row with a state, worked on by one poller in `ai-impl`

Storing a summary also inserts a row in `ai_ci_analyses` with state `WAITING` and a due time of 45 seconds later. A poller
claims due rows with `FOR UPDATE SKIP LOCKED` and a lease. The same class runs in both runners. An after-commit listener that
calls the model was rejected: it loses work on a restart and cannot wait for the group. In the monolith on H2 the poller is off.

For a claimed row the poller asks GitCI one question (D2) and takes the first rule that matches:

| Order | Condition | Resulting state |
|---|---|---|
| 1 | No linked task | `SKIPPED`, `NO_TASK` |
| 2 | A newer run replaces this one (D2) | `SKIPPED`, `SUPERSEDED` |
| 3 | Grouping is not finished and the row is younger than 2 minutes | `WAITING` again, 10 seconds later |
| 4 | The group has a team fix that has not failed for this task | `TEAM_FIX` |
| 5 | The group has a `READY` analysis in this workspace | `READY`, points to that row |
| 6 | Operator flag or workspace setting is off | `SKIPPED`, `OFF` |
| 7 | The daily count is used up | `SKIPPED`, `LIMIT` |
| 8 | Otherwise | `RUNNING`, then `READY` or `FAILED` |

GitCI unavailable: the row waits with a growing delay for at most 15 minutes, then becomes `FAILED`. A lease that ends without
a result makes the row `FAILED` and never calls the model again by itself, because the first call may have been paid for.

A request of a person sets the row to `RUNNING` if it is not running already, skips rules 2 to 7 and calls the model after the
answer 202. It writes to the source row of a shared analysis, so everybody sees the new text.

### D2. GitCI answers one question about a failed run

`GitCiApi.findFailureContext(workspaceId, pipelineId)` returns `Optional<CiFailureContext>`. GitCI owns runs, groups, task
links and fixes, so it decides `superseded`, `teamFixFailed` and `repeated`. In the split, this is the private read
`failure-context`, as `task-attempt` is today. The AI module holds no copy of these facts.

- `superseded`: a newer run of the same repository and workflow failed for a common task, or passed on the same branch. Other
  tasks that push to the same branch do not count.
- `teamFixFailed`: an earlier failed run of the same task is in the same group and is newer than the fix.
- `repeated`: the previous run of the same task and workflow failed in the same group.

### D3. Recovery needs the workflow

`ci_pipelines` gets `workflow_id` from `workflow_run.workflow_id`, null for older rows. A run fixes a failure when it has the
same repository and workflow, a later start, the result `SUCCESS`, and the same branch or a common linked task. An unknown
workflow never proves recovery. The state is computed on read, so no event is needed. The fix becomes verified on read by the
same rule, and `verified_at` is stored the first time that it is seen by a write.

The state of a group on the board is decided by the latest failure of each repository, workflow and branch: the group is fixed
when all of those are fixed. A run without a workflow is left out when a newer run of the group has one, so a group with
only such runs stays failing.

The current failure of a task is chosen once, for `ci-status` and for `findLatestFailedAttemptForTask` (analysis, assistant,
summaries): the latest failure of each workflow, and of those a failing one before a fixed one. An attempt without a failure
record is not shown by `ci-status`; only the lookup returns it, the latest by time.

### D4. Fixes stay in the table of #206, without approval

`ci_failure_resolutions` gets `sign`, `cause`, `reference`. `summary` holds the fix. The columns for approval stay but are not
read, so that a rollback works; a later change drops them. A write locks the group and replaces the row of the group when there
is one. The unique rule is kept by that lock, because a group can merge or change. If a group holds several older texts, the
latest is the current one. The routes for approval and for the waiting list are removed.

Risk accepted by the owner: a wrong text reaches the team without a check. It is shown to people only and never enters a prompt.

### D5. Settings and count belong to AI

`ai_ci_analysis_settings` has one row per workspace. Without a row the values are on, `vi`, 50 per day. `ai_ci_analysis_days`
counts per workspace and UTC day with an atomic update that refuses to pass the limit. The number 50 is a guess until real
costs are known. The operator flag `DEVFLOW_AI_AUTO_ANALYSIS_ENABLED` is off by default and on in the demo stack.

### D6. Actions of the assistant use HTTP, questions keep STOMP

An action returns one structured card, so streaming brings nothing. Free questions keep the chat route with one more optional
field, `contextTaskId`. The server loads the context and appends it to the prompt as marked untrusted data, using the helpers
that the other prompts use. Each action has its own prompt and validator.

### D7. Notification waits for the result

`ci.task_failed` no longer creates an item at once. It stores a held alert that is due 5 minutes later.
`ci.analysis_finished` makes it due at once, or deletes it when the failure is a repetition. A sweep sends due alerts through
the existing path for recipients and channels. Whichever event comes first wins, in either order: when the result is first, a
marker is stored and the later `ci.task_failed` is sent at once. When AI is down, people are told after 5 minutes.

### D8. Files get an optional comment

`task_attachments.comment_id` is null for older files. The existing upload stays as it is; creating a comment then names up to
ten confirmed files of the same person, and one transaction links them. Deleting a comment uses the existing deletion of files.

### D9. Frontend

`TaskDetailModal` keeps the data and splits its body into one component per tab. The AI tab reads D-contract 2 and refetches
every 5 seconds while the state is `WAITING` or `RUNNING`, for at most 5 minutes. The chat panel gets its context from a store.
Text is added to `vi` and `en`.

## Events

| Event | Producer | Consumers | Pattern |
|---|---|---|---|
| `ci.analysis_finished` (new) | AI | Notification | Durable outbox in the split, after commit in the monolith |
| `ci.failure_summarized` | AI | Notification | Unchanged. It fills the summary of a held or sent item |
| `ci.task_failed` | GitCI | Notification | Unchanged on the wire. The consumer holds it |

`CiAnalysisFinishedEvent(UUID workspaceId, UUID pipelineId, List<UUID> taskIds, String result, boolean repeated, Instant
occurredAt)`. `result` is the state or the reason of a skip. It is not sent for `NO_TASK`. The aggregate is the pipeline.

## Contracts (frozen)

Errors are `ProblemDetail`. IDs are UUIDs. Times are ISO-8601.

**1. GitCI**

```
CiFailureContext { pipelineId, failureId, repositoryId, groupId?, groupingFinished, label, taskIds[],
                   superseded, teamFixFailureId?, teamFixFailed, repeated }

GET  /api/v1/gitci/workspaces/{workspaceId}/tasks/{taskId}/ci-status
     { state: "NONE"|"FAILING"|"FIXED", failureId?, pipelineId?, label?, repositoryName?, branch?, commitSha?, runId?,
       runAttempt?, runUrl?, failedAt?, fixedAt?, fixedCommitSha?, fixedRunUrl?, askToSave }
POST /api/v1/gitci/workspaces/{workspaceId}/failures/{failureId}/fix-prompt/dismissal            204
GET  /api/v1/gitci/workspaces/{workspaceId}/boards/{boardId}/failure-groups?state=FAILING|FIXED&page=0&size=20
     { items: [{ groupId?, failureId, pipelineId, label, repositoryName, count, latestAt, runUrl, branch, taskIds[],
                 hasTeamFix, fixedAt? }], hasMore, repositoryCount }
GET  /api/v1/gitci/workspaces/{workspaceId}/failures/{failureId}/resolution
     { enabled, grouped, fix?: Fix }
     Fix { failureId, sign?, cause?, summary, reference?, version, verified, confirmedBy?, confirmedAt, canDelete, source }
PUT  .../resolution   { sign? <=200, cause? <=500, summary 10..1000, reference? <=200, version? }   200 Fix
DELETE .../resolution?version=                                                                     204
```

**2. AI**

```
GET  /api/v1/ai/tasks/{taskId}/ci-analysis
POST /api/v1/ai/tasks/{taskId}/ci-analysis                                                          202, same body
     { state: "NONE"|"WAITING"|"RUNNING"|"READY"|"TEAM_FIX"|"SKIPPED"|"FAILED", reason?, pipelineId?, failureId?,
       summaryMarkdown?, shared, updatedAt?, lastAttemptFailed,
       analysis?: { summary, steps[], diff?, confidence, caveats[] } }
GET  /api/v1/ai/workspaces/{workspaceId}/ci-analysis-states?pipelineIds=a,b (at most 50)
     { items: [{ pipelineId, state, reason?, summaryMarkdown? }] }
GET  /api/v1/ai/workspaces/{workspaceId}/ci-analysis-settings
PUT  same path { enabled, dailyLimit 1..500, language "vi"|"en" }
     { available, enabled, dailyLimit, language, usedToday, canEdit }
POST /api/v1/ai/tasks/{taskId}/assistant-actions { action, language?, history?: ChatTurn[], revision?: ChatTurn }
     action: CREATE_CHECKLIST | EXPLAIN_MORE | DRAFT_FIX | SUMMARIZE_CHANGES | SUMMARIZE_TASK | WHAT_BLOCKS | DRAFT_COMMENT
     { action, kind: "CHECKLIST"|"TEXT"|"FIX"|"COMMENT", text?, items?: string[], fix?: { sign, cause, summary, reference? } }
ChatMessageRequest + contextTaskId?
```

**3. Board**

```
CreateTaskCommentRequest  + attachmentIds?: UUID[] (<=10); content may be blank when attachmentIds is not empty
TaskCommentResponse       + attachments: TaskAttachmentResponse[]
TaskAttachmentResponse    + commentId?
```

**4. Links.** `/boards/{boardId}?task={taskId}&tab=ai|comments|git|activity`, or the parameter the board already uses for a task.

## Data

Every table is added to the monolith and to its owner, each with the next free migration number.

| Table | Owner | Change |
|---|---|---|
| `ci_pipelines` | GitCI | `workflow_id BIGINT` |
| `ci_failure_resolutions` | GitCI | `sign`, `cause`, `reference`, `verified_at` |
| `ci_fix_prompt_dismissals` | GitCI | `failure_id` key, `dismissed_at`. No user ID |
| `ai_ci_analyses` | AI | `pipeline_id` key, workspace, failure, group, state, reason, source row, content, due time, lease |
| `ai_ci_analysis_settings`, `ai_ci_analysis_days` | AI | See D5 |
| `task_attachments` | Board | `comment_id`, index |
| `ci_held_alerts` | Notification | See D7 |

## Security, observability, resilience

- Every read checks membership first, and a task is resolved to its workspace by the server. Changing settings needs owner or admin.
- Logs, task text, chat turns and earlier answers are untrusted. They are sanitized, marked and rendered as plain text.
- Writes keep the limits of their module. Actions and new analyses use the personal AI limit.
- Metrics without IDs: `devflow.ai.ci_analysis{result}`, `devflow.ai.assistant_action{action,result}`,
  `devflow.notification.held_alert{result}`. Logs hold IDs and counts, never prompts or texts.
- The model call keeps the existing timeouts and circuit breaker. One call runs at a time per instance.
- Erasure of a workspace deletes all new rows, and a late result checks the fence before it is stored.

## Risks / Trade-offs

- [Cost grows with each failure] → operator flag, workspace setting, daily limit, one analysis per group, team fix first.
- [A group joins different causes] → the analysis names its source and a member can ask for a new one.
- [Notification comes later than today] → at most 5 minutes, also when AI is down.
- [Old runs have no workflow] → they are never reported as fixed. New runs replace them within days.
- [`TaskDetailModal` has 2,500 lines] → first move the parts without changes, then change them.
- [Conflict with the un-archived change `closed-loop-ci-memory`] → archive it before this one.

## Migration Plan

All schema changes add. Deploy GitCI and Board, then AI, Notification, gateway and frontend. With the operator flag off, the
new dialog shows the summary and the button. To roll back, deploy the earlier version; new columns and tables are ignored.

## Open Questions

- The right daily limit. It is a setting, so real costs can change it without code.
