# task-pull-request-details Specification

## Purpose

Let workspace members see reviewer decisions and individual CI checks for linked pull requests from the task modal.

## Requirements

### Requirement: Workspace and task scoped pull request reads

GitCI SHALL authorize both read endpoints against the authenticated actor, requested workspace and task. A detail request SHALL resolve the PR through its link to that task and a repository in that workspace before contacting GitHub.

#### Scenario: Member reads a task with no linked pull request
- **WHEN** an authenticated member opens the Pull Request tab of a task in their workspace with no linked PR
- **THEN** the metadata endpoint returns HTTP 200 with an empty list and the tab shows an empty state without a detail request or a provider call

#### Scenario: Workspace member supplies an unrelated PR
- **WHEN** a member requests details for a PR linked only to another task or workspace
- **THEN** the API returns a 404 ProblemDetail without contacting GitHub

#### Scenario: Invalid or unauthorized request
- **WHEN** the path or pagination inputs are malformed, the actor is unauthenticated, or the actor lacks access to the workspace or task
- **THEN** the API returns 400, 401 or 404 respectively and skips GitHub

#### Scenario: Read quota exhausted
- **WHEN** an actor exceeds the GitCI read quota
- **THEN** the API returns 429 with a retry hint and skips GitHub

### Requirement: Provider-derived reviewer decisions

The selected PR SHALL show one row per individual reviewer with an effective decision of approved, changes requested or pending. Current requests and submitted decisions SHALL come from GitHub. A dismissed decision or a draft SHALL supply no active vote.

#### Scenario: Reviewer votes and requests
- **WHEN** GitHub reports an approval followed by a comment for one user, a later changes-requested decision for another, and an outstanding request for a third
- **THEN** the panel shows Approved, Changes requested and Pending respectively
- **AND** a current request for a reviewer with an older decision displays Pending

#### Scenario: Review metadata is unavailable
- **WHEN** GitHub denies access, times out or review history exceeds the safe fetch limit
- **THEN** the panel shows a review-specific unavailable state instead of reporting an empty list or claiming a pending decision

### Requirement: Head commit check runs and safe provider links

GitCI SHALL show individual latest check runs for the selected PR's current head commit from its connected GitHub repository. Each row SHALL show the check name, status and conclusion where supplied, and duration when both timestamps form a valid interval. Log links SHALL identify the exact job and pass the GitHub URL policy.

#### Scenario: Checks have different statuses, conclusions and logs
- **WHEN** GitHub returns completed checks with different conclusions and a running check for the selected head
- **THEN** the panel shows separate rows with the provider status and conclusion
- **AND** completed checks with valid timestamps show duration and the running check has an unknown duration
- **AND** an eligible GitHub Actions job link opens that exact job

#### Scenario: Unsafe or unavailable log link
- **WHEN** the provider supplies a link outside the allowlist, an ambiguous job ID or no job log URL
- **THEN** the panel omits the log link and can show a separately labeled GitHub check page if its exact check URL passes validation

#### Scenario: Unsupported ref or provider outage
- **WHEN** the check source is unavailable, the ref is a fork, or the provider request fails
- **THEN** the panel displays unavailable checks while retaining any successful review result
- **AND** a successful empty check list displays a distinct empty state

### Requirement: Lazy loading and task-scoped caching

The Pull Request tab SHALL start its reads on first activation. The session cache SHALL reuse fresh metadata and detail results across modal reopens, deduplicate concurrent reads, and isolate entries by session, workspace, task and PR where applicable.

#### Scenario: Open, switch PRs and reopen
- **WHEN** a user opens the modal, activates the tab, changes the selected linked PR, and repeatedly reopens the modal within the 60-second freshness window
- **THEN** the modal opening alone triggers zero T-061 reads
- **AND** each fresh metadata page and PR detail is fetched at most once until explicit refresh, Git activity invalidation or expiration

#### Scenario: Error, invalidation and session change
- **WHEN** a fetch fails, a task changes, or the user changes sessions during an in-flight request
- **THEN** the failed fetch can be retried, Git activity expires only the affected task's entries, and the stale response cannot overwrite another task or session

### Requirement: Provider credentials are ready before a read
The system SHALL fetch the GitHub App installation token of each configured repository after startup and before its expiry, without a user request. A failed fetch SHALL NOT stop the service, and the next read or refresh tries again.

#### Scenario: First pull request after a restart
- **WHEN** a member opens a pull request after the scheduled fetch succeeded
- **THEN** the read needs no token exchange
