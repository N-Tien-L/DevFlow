# Spec Delta

## ADDED Requirements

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
