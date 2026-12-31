# ai-suggested-fix-and-checklist Specification

## Purpose

Turns a task's linked CI failure summary into a reviewable AI remediation suggestion and a reviewable checklist
proposal, and hands an IDE agent either the current task's MCP lookup command or the remediation Markdown in one click,
all from the task detail modal.

## Requirements

### Requirement: Suggested fix resolves a task's failed attempt through the shared task-failure resolver

`POST /api/v1/ai/tasks/{taskId}/suggested-fix` SHALL accept an optional `{ "pipelineId": "…" }` body and route both
branches through the same O2 task-failure resolver as `lookupTaskFailure`. Omitted `pipelineId` SHALL select the task's
newest linked failed attempt; supplied `pipelineId` SHALL be verified as linked to `{taskId}` in that workspace first.
The response SHALL echo `workspaceId`, `taskId`, `pipelineId`, `providerRunId` and `runAttempt` with no board writes.

#### Scenario: Omitted pipelineId resolves the newest summarized failed attempt

- **WHEN** a workspace member posts to `POST /api/v1/ai/tasks/{taskId}/suggested-fix` with an empty body or `{}` for a
  task whose newest linked failed CI attempt has a stored summary
- **THEN** the API returns HTTP 200 with a remediation for that exact attempt and echoes its identifiers
- **AND** no board row, checklist item or AI table row is written

#### Scenario: Explicit linked pipelineId resolves that exact linked run

- **WHEN** a workspace member posts `{ "pipelineId": "<linkedRunOrAttemptId>" }` for a failed attempt linked to
  `{taskId}` in their workspace with a stored summary
- **THEN** the API returns HTTP 200 with a remediation grounded in that exact linked attempt's summary

#### Scenario: Explicit pipelineId belongs to another task in the same workspace or does not exist

- **WHEN** a workspace member posts a `pipelineId` that belongs to a different task in the same workspace, belongs to
  another workspace, or does not exist
- **THEN** the API returns HTTP 404 with code `CI_SUMMARY_NOT_FOUND` and makes zero model calls

#### Scenario: Missing summary distinguishes no link, transient processing, and terminal failure

- **WHEN** the task has no `ci_failed_task_links` record (including pre-V39 pipelines with no backfill), or the selected
  attempt has no stored summary yet because log fetch is `PENDING`/`FETCHING`/`RETRY_WAIT`, log is `READY` awaiting
  summarization, or log capture ended in a terminal state (`FAILED`, `PERMISSION_DENIED`, `UNAVAILABLE`, `EXPIRED`,
  `LEGACY`)
- **THEN** the API returns HTTP 404 with code `CI_SUMMARY_NOT_FOUND` carrying fixed text distinguishing no linked
  failure (pre-V39 unbackfilled), retryable processing/summarizing, or a terminal reason stating a summary will not
  appear, and makes zero model calls

### Requirement: Bounded structured remediation payload

The remediation SHALL be structured rather than free-form Markdown: a `summary`, ordered steps, an optional unified
diff, a confidence value and optional caveats. Each field SHALL be capped, and an answer outside the caps SHALL be
rejected rather than truncated.

#### Scenario: Remediation with a patch

- **WHEN** the model returns a unified diff together with steps for a parsed failure
- **THEN** the response carries both the `diff` and the `steps`, and the modal renders the diff as the primary view
- **AND** the `summary` is at most 600 characters, the 1–8 `steps` are each at most 300 characters, the `diff` is at
  most 20,000 characters, `confidence` is one of `LOW`/`MEDIUM`/`HIGH` and the 0–5 `caveats` are each at most 200
  characters

#### Scenario: Remediation without a patch

- **WHEN** the model returns steps and no diff
- **THEN** the response has a null `diff` and the modal renders the numbered steps with the caveats and confidence

#### Scenario: Remediation in the language of the interface

- **WHEN** the request carries `language` as `vi`
- **THEN** the `summary`, `steps` and `caveats` are written in Vietnamese, with code, file names and error messages
  unchanged
- **AND** a request without `language` is answered in English, and any value other than `en` or `vi` returns HTTP 400

#### Scenario: Model answer outside the contract

- **WHEN** every attempt returns an answer that is empty, mis-shaped or over the size caps
- **THEN** the API returns HTTP 502 with code `AI_OUTPUT_INVALID`, no partial remediation, and the client offers retry

### Requirement: Checklist proposal never writes to the card

`POST /api/v1/ai/tasks/{taskId}/checklist` SHALL return a reviewable proposal of 1–10 checklist items, each 1–255
characters after trimming, and SHALL NOT create checklist rows. Only the existing Board endpoint
`POST /api/v1/tasks/{taskId}/checklist-items` SHALL persist items, one confirmed item per call, after the user
confirms the selection.

#### Scenario: Proposal is reviewed before anything is created

- **WHEN** a member requests an AI checklist for a task
- **THEN** the API returns the proposed items with no board change, and the modal shows them selected for review
- **AND** after the member confirms, the client persists confirmed items through the Board endpoint and the checklist
  list refreshes immediately

#### Scenario: Checklist follows the cause of the failure

- **WHEN** the task has a CI failure summary whose suggested fix contradicts the quoted error
- **THEN** the items address the value the error shows to be wrong, not the suggested fix of the summary
- **AND** with `language` as `vi` the items are in Vietnamese, and any value other than `en` or `vi` returns HTTP 400

#### Scenario: Card is already at the checklist cap

- **WHEN** the task already holds the maximum number of checklist items and the member confirms the proposal
- **THEN** the Board endpoint rejects the write with `409 CHECKLIST_LIMIT_REACHED`, no item is added, and the panel
  reports which items were created and which failed because the card is full

#### Scenario: Task or board archived

- **WHEN** the task's board context reports it archived or inactive
- **THEN** the checklist proposal endpoint returns HTTP 409 `TASK_ARCHIVED` and the modal disables the generate and
  confirm controls

### Requirement: Task and workspace scope are authorized before any model call

Both REST endpoints SHALL resolve the task's workspace via `BoardApi.findTaskContext` and require authenticated
workspace membership before any model call, GitCI read, or summary read. Workspace identifiers SHALL never come from
request data. REST SHALL return 403 for foreign-workspace tasks and 404 for unknown tasks, distinct from MCP
`lookupTaskFailure` which returns `NOT_FOUND` for foreign tasks without probing Board.

#### Scenario: Caller is not a workspace member on REST

- **WHEN** a user who does not belong to an existing task's workspace calls either REST endpoint
- **THEN** the API returns HTTP 403 `WORKSPACE_ACCESS_DENIED` and makes no model call, GitCI read, or summary read

#### Scenario: Membership decision is unavailable

- **WHEN** the membership decision returns no answer, several answers or an error
- **THEN** the API fails closed with HTTP 503 `MEMBERSHIP_CHECK_UNAVAILABLE` and makes no model call

#### Scenario: Unknown task identifier on REST

- **WHEN** the REST path carries a task id that does not resolve in Board
- **THEN** the API returns HTTP 404 `TASK_NOT_FOUND` without disclosing whether any workspace or summary exists

### Requirement: Rate limiting, client timeout and provider failures map to stable ProblemDetail codes

Both endpoints SHALL enforce the shared per-user AI rate limit (`429 AI_RATE_LIMITED` + `Retry-After`) and map provider
outages and invalid output to `503 AI_PROVIDER_UNAVAILABLE` (+ `Retry-After`) and `502 AI_OUTPUT_INVALID`. The SPA
SHALL apply a 65-second per-call timeout only to AI calls without changing the global 10-second timeout, so that it does
not give up before the 60-second deadline of the split gateway. No response or log SHALL expose prompts, keys, CI logs, or provider bodies.

#### Scenario: Per-user AI budget exhausted

- **WHEN** the caller has consumed the AI budget and calls either endpoint
- **THEN** the API returns HTTP 429 `AI_RATE_LIMITED` with `Retry-After`, makes no model call, and the modal tells the
  user how long to wait

#### Scenario: Provider times out, circuit is open, or client request times out

- **WHEN** the model provider exceeds its deadline, the circuit breaker is open, or the 65-second client timeout fires
  (status 0)
- **THEN** the server returns HTTP 503 `AI_PROVIDER_UNAVAILABLE` with `Retry-After` (or the client maps status 0) and
  the modal shows a retryable error without unmounting the task modal

#### Scenario: Failure body leaks nothing internal

- **WHEN** any of these failures is returned
- **THEN** the `ProblemDetail` carries only a stable `code`, a fixed message, the request path, a correlation id and a
  timestamp, and no exception type, stack trace, prompt fragment, key or CI log content

### Requirement: One-click MCP handoff command for the current task

The modal SHALL offer a copy control in the menu of the AI tab, not as a visible block, emitting
`lookupTaskFailure(workspaceId="<workspaceId>", taskId="<taskId>")` from the task's non-nullable identifiers using the
clipboard API with a `textarea`/`execCommand` fallback and a selectable manual field on refusal. UI copy SHALL present
the control as a quick handoff rather than a requirement, since agents can resolve task ids via `getMyTasks`.

#### Scenario: MCP command clipboard write succeeds

- **WHEN** the member clicks the MCP copy control with clipboard permission granted
- **THEN** `lookupTaskFailure(workspaceId="<workspaceId>", taskId="<taskId>")` is written verbatim to the clipboard and
  a confirmation is shown

#### Scenario: Clipboard is unavailable or refused

- **WHEN** the clipboard API and fallback are unavailable or reject
- **THEN** the panel reveals the exact command in a selectable read-only field stating it must be copied manually, and
  throws no error into the surrounding modal

#### Scenario: No failed run to hand off

- **WHEN** the task has no linked failed CI run
- **THEN** no MCP handoff copy control is rendered and the section shows the empty state

### Requirement: Untrusted remediation Markdown copy control

When a remediation is loaded, the menu of the AI tab SHALL offer a copy control that copies the remediation as plain-text
Markdown (`summary`, numbered `steps`, fenced `diff` when present, `caveats`). All model output SHALL be rendered and
copied strictly as untrusted plain text with no HTML injection, no `dangerouslySetInnerHTML`, and no automatic diff
execution.

#### Scenario: Remediation Markdown copy succeeds

- **WHEN** a remediation is displayed and the member clicks the copy-remediation control
- **THEN** the panel writes plain-text Markdown containing the summary, numbered steps, optional fenced diff and
  caveats to the clipboard (or manual selectable fallback on refusal)

#### Scenario: Model output contains HTML or script syntax

- **WHEN** any remediation field contains HTML tags, script payloads, or shell commands
- **THEN** the modal renders and copies them strictly as inert plain text with zero HTML interpretation, zero
  `dangerouslySetInnerHTML`, and zero automatic execution

### Requirement: TaskDetailModal surfaces loading, empty and error states

The AI tab of the task dialog SHALL show loading, the stored analysis or the team's fix, explicit empty states (no linked
failure, still processing, or no summary will come) and mapped errors with retry. A failed request SHALL never close the
dialog or discard unsaved task edits.

#### Scenario: Request in flight

- **WHEN** the member opens the AI tab of a task with a failed CI run
- **THEN** the tab shows a loading state where the analysis will appear

#### Scenario: Error then retry

- **WHEN** the first request fails and the member clicks retry
- **THEN** the tab reads once more, keeps the edited task and replaces the error with the result or a new mapped error

#### Scenario: Read-only archived card

- **WHEN** the board is archived or the dialog is read-only
- **THEN** the analysis can be read, while controls that save to the task are disabled

### Requirement: Opening a task spends no AI quota without a failed CI run
Opening a task SHALL NOT call the AI, whether or not the task has a failed CI run. The dialog SHALL only read what is stored.

#### Scenario: Task without a failed run
- **WHEN** a member opens a task that has no linked failed CI run
- **THEN** no analysis is requested and the AI tab says that there is no CI failure

#### Scenario: Task with a failed run
- **WHEN** a member opens a task with a failed CI run
- **THEN** the stored analysis is read and the personal AI limit does not change

#### Scenario: CI data cannot be loaded
- **WHEN** the CI state of the task is unavailable
- **THEN** no analysis is requested until the member asks for it
