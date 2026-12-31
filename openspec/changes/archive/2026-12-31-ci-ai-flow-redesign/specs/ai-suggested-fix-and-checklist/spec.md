# Spec Delta

## MODIFIED Requirements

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
