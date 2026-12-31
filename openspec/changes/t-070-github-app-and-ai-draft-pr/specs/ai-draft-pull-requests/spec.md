# AI Draft Pull Requests

## Purpose

Lets workspace members preview an AI remediation patch for a linked CI failure and explicitly approve that exact change for publication as a GitHub draft pull request.

## ADDED Requirements

### Requirement: Draft PR previews require repository opt-in and an eligible member

The system SHALL default Draft PRs to off for every App-backed connection. A workspace owner or admin SHALL explicitly enable or disable the feature per repository. A preview SHALL require a signed-in workspace member who requests it for an eligible task and has GitHub write access to the connected repository.

#### Scenario: Member requests a preview after opt-in
- **WHEN** a manager enables Draft PRs and a member with GitHub write access requests a preview for a linked failed CI attempt on an active App-backed repository
- **THEN** the system checks current task, workspace, repository and installation scope before invoking AI and returns a preview or a safe reason it is unavailable

#### Scenario: Disabled or unauthorized access
- **WHEN** the caller lacks membership or GitHub write access, the connection is manual or disabled, or the task or pipeline belongs to another scope
- **THEN** the system rejects the request without invoking the draft-generation model or writing to GitHub
- **AND** a member without management permission cannot enable the setting

### Requirement: A preview shows the exact proposed change and target

A preview SHALL be short-lived and bound to its requester, workspace, task, linked CI attempt, repository, target branch and base revision. The system SHALL show the complete validated diff as plain text and the target repository, branch and revision. Preview and cancellation SHALL perform zero GitHub writes.

#### Scenario: Valid patch is ready for review
- **WHEN** AI returns a bounded patch that applies exactly to the selected base revision and passes the repository change policy
- **THEN** the UI displays the full canonical diff, target and expiry before offering confirmation, with any markup rendered as text

#### Scenario: Missing, unsafe or unusable patch
- **WHEN** the model returns no patch, the patch exceeds bounds, references an unsupported path, or cannot apply exactly
- **THEN** the UI explains why a draft cannot be created, offers the existing suggestion where available, and exposes no confirmable preview or partial diff

#### Scenario: Preview is cancelled
- **WHEN** a member dismisses the preview or leaves before anyone has submitted confirmation for it
- **THEN** no branch, commit or PR is created

### Requirement: Publishing requires explicit confirmation of the stored preview

The system SHALL accept a distinct confirmation from the original requester, recheck the current opt-in and authorization, and publish only the stored change. It SHALL use a new branch in the same repository and create a draft PR. The authorizing user SHALL receive the GitHub link after creation.

#### Scenario: User confirms the reviewed diff
- **WHEN** the requester confirms an unexpired preview and the repository, permissions, opt-in, task and base still match
- **THEN** the committed file changes match the reviewed diff exactly and GitHub receives a draft-only PR request
- **AND** the UI shows the verified GitHub link or an in-progress status tied to the same confirmation

#### Scenario: The reviewed change is stale or unauthorized
- **WHEN** confirmation is for an expired or foreign preview, a changed base or binding, a revoked permission, a disabled opt-in, or an archived task
- **THEN** the API rejects the request before any new provider mutation and the UI explains whether a fresh preview, access, or opt-in is needed

#### Scenario: Client attempts to substitute reviewed content
- **WHEN** a confirmation supplies a different digest or tries to submit replacement paths, diff, branch or repository
- **THEN** the request is rejected and no GitHub write occurs

### Requirement: One accepted confirmation creates at most one draft PR

The system SHALL deduplicate confirmation per preview, record progress, and reconcile uncertain provider results. Retries SHALL reuse the original operation and SHALL NOT publish different content or create a duplicate PR.

#### Scenario: Repeat click or response is lost
- **WHEN** a requester repeats confirmation after a double click, timeout, or lost response
- **THEN** the system returns the same pending operation or existing verified draft result

#### Scenario: GitHub accepted only part of publication or the outcome is unknown
- **WHEN** GitHub returns a failure after a branch or commit write, or the PR create response is lost
- **THEN** the UI displays a recoverable status and the system reconciles the actual branch, commit and PR before offering a safe resume
- **AND** it reports an unresolved conflict when the actual provider state cannot be verified

### Requirement: Draft PR errors are safe and actionable

Draft PR APIs SHALL use stable ProblemDetail codes for invalid input, missing scope, ineligible or stale preview, throttling and unavailable dependencies. The system SHALL limit generation and publication requests and SHALL exclude raw code, diffs, credentials and provider errors from logs and error bodies.

#### Scenario: Quota or dependency rejects an operation
- **WHEN** a request exceeds its quota or AI, GitHub or required authorization state is unavailable
- **THEN** the API returns a safe rate-limit or unavailable problem and the UI honors any retry guidance
- **AND** it performs no blind repeat of a GitHub write with an uncertain outcome

### Requirement: Consent and private patch responses are protected

The system SHALL prevent embedding of authenticated settings and confirmation pages and SHALL keep preview content out of persistent browser storage, caches and logs.

#### Scenario: Another site attempts to frame the confirmation screen
- **WHEN** an external page embeds a task or settings URL including a direct SPA deep link
- **THEN** the browser blocks the frame and a cross-site browser mutation is rejected without publishing

#### Scenario: A preview becomes unavailable
- **WHEN** the requester signs out or the preview expires, including during a pending fetch
- **THEN** the UI discards the diff, ignores late content and cannot restore it from persistent storage
- **AND** preview, diff and content-bearing status responses carry `Cache-Control: no-store`

#### Scenario: A provider rejects a patch or publish request
- **WHEN** a failure includes private content or authorization material
- **THEN** diagnostics retain the correlation ID and safe outcome without provider text, patch bytes, file contents or credentials

### Requirement: Cancellation and admission have a single winner

The system SHALL serialize explicit cancellation and publication admission for the same preview. Generated branch, commit and PR metadata SHALL contain no task references.

#### Scenario: Cancellation commits first
- **WHEN** confirmation races with a successful cancellation
- **THEN** confirmation returns 409 `DRAFT_PREVIEW_STALE` and no publish operation or GitHub write occurs

#### Scenario: Admission commits first
- **WHEN** the requester tries to cancel an admitted operation
- **THEN** cancellation returns 409 `DRAFT_PR_CONFLICT` and the UI shows operation status without claiming cancellation

#### Scenario: Publication events return through GitHub
- **WHEN** the generated branch, commit and draft PR trigger signed deliveries
- **THEN** their generated metadata causes no task transition

### Requirement: Preview limits and outcome retention are enforced

A preview SHALL cover at most 10 files and 100,000 UTF-8 bytes of canonical unified diff. It SHALL expire after 15 minutes or on earlier grant expiry. The system SHALL delete patch content at expiry and purge minimal publish outcome metadata after 30 days, subject to earlier erasure.

#### Scenario: Exact size limits
- **WHEN** an otherwise valid preview touches 10 files and contains exactly 100,000 bytes including headers
- **THEN** the complete diff is eligible for review

#### Scenario: One limit is exceeded
- **WHEN** a patch touches 11 files or exceeds 100,000 bytes even with fewer files
- **THEN** the service returns 422 `DRAFT_PATCH_UNUSABLE` without truncation, a confirmable preview or GitHub writes

#### Scenario: Expiry during recovery
- **WHEN** the preview reaches its deadline during an uncertain publish
- **THEN** the patch is deleted, no new writes are admitted and status checks cannot extend the deadline
- **AND** the remaining outcome metadata is purged 30 days after the resume window closes unless erased earlier

#### Scenario: A completed outcome ages out
- **WHEN** 30 days have passed since a terminal publish outcome
- **THEN** the outcome is purged and a stale confirmation cannot start another publish
