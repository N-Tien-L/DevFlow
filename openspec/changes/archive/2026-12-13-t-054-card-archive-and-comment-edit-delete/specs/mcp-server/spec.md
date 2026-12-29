# Spec Delta

## MODIFIED Requirements

### Requirement: getMyTasks lists the caller's open assigned tasks
`getMyTasks(workspaceId?)` SHALL return the caller's active assigned tasks that are not done, with the same fields and limits as below.

- **Scope:** the given workspace (caller must be a member), or else every workspace the caller belongs to.
- **Fields:** task id, title, status category, due date, workspace id and workspace name.
- **Order:** earliest due date first; tasks without a due date last.
- **Cap:** at most 50 tasks, with a flag when more exist.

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
