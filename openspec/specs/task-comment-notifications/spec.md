# task-comment-notifications Specification

## Purpose

Enables workspace members to address collaborators in task comments and receive reliable, appropriately scoped notifications when a comment is relevant to them.

## Requirements

### Requirement: Comment mentions are bounded and workspace-scoped
Creating a comment SHALL accept at most 10 distinct mentioned user IDs, and every ID SHALL identify a current member of the task's workspace. The saved comment SHALL retain enough mention metadata to render the selected mentions without changing the sanitized plain-text content.

#### Scenario: Comment names current workspace members
- **WHEN** a member creates a comment with one or more valid mention selections
- **THEN** the comment is saved with the selected mention references and returned comment data identifies those mentions

#### Scenario: Mention limit or membership check fails
- **WHEN** a comment contains more than 10 mentions, duplicate or malformed mention references, or a reference to a non-member
- **THEN** the request is rejected without saving the comment or publishing an event, using an error that does not reveal whether a referenced account exists

#### Scenario: Membership service is unavailable
- **WHEN** the server cannot confirm that every mentioned user is a workspace member
- **THEN** the mention-bearing comment fails closed and no comment, mention record, or event is committed

### Requirement: Mention metadata is bound to the displayed comment text
The comment response SHALL include each selected mention's user ID and a validated text range so the client can highlight the intended `@name` without trusting client-supplied display labels.

#### Scenario: Comment is rendered with a highlighted mention
- **WHEN** the client displays a saved comment with valid mention ranges
- **THEN** it highlights only those ranges as mentions and renders all other content as sanitized plain text

#### Scenario: Mention range is invalid
- **WHEN** a submitted mention range is out of bounds, overlaps another range, or does not identify a valid `@` token in the comment
- **THEN** the comment is rejected without persistence

### Requirement: Committed comments publish a stable domain event
After a comment transaction commits, the system SHALL publish one `TaskCommentedEvent` with a stable `eventId`, workspace, board, task ID and key, comment ID, actor ID, current assignee ID, validated mention IDs, and a bounded plain-text excerpt.

#### Scenario: Comment commits
- **WHEN** a valid comment transaction commits
- **THEN** one event carrying the committed comment context is published after commit

#### Scenario: Comment transaction rolls back
- **WHEN** comment creation fails or its transaction rolls back
- **THEN** no `TaskCommentedEvent` is published

### Requirement: Comment alerts target collaborators and distinguish mentions
The system SHALL select each current member once per comment in priority order of mention, assignee, then watcher, excluding the actor. Mentions receive mention alerts and others receive task-comment alerts. Apply the selected type's channel settings and board/task mutes after selection. Replay SHALL produce at most one alert per recipient per channel. Delivery scenarios assume defaults unless specified.

#### Scenario: Mention recipients and assignee receive distinct alerts
- **WHEN** a committed comment mentions a member and has a different assignee
- **THEN** the member receives a mention notification and the assignee receives a task-comment notification

#### Scenario: Watchers receive comment alerts without duplicating mention or assignee alerts
- **WHEN** user W watches a task where user M is mentioned, user A is assigned, and user C posts a comment (with C != W, M, A)
- **THEN** M receives a mention alert, A and W each receive one task-comment alert, and if W is also mentioned or assigned then W receives at most one alert with mention wording taking precedence

#### Scenario: Assignee is also mentioned or authored the comment
- **WHEN** the assignee is mentioned, or the actor is the assignee, a watcher, or a mention recipient
- **THEN** the assignee receives at most one notification, mention wording takes precedence, and the actor receives none

#### Scenario: Duplicate event or stale membership
- **WHEN** the same event is delivered more than once or a recipient is no longer a workspace member at delivery
- **THEN** no duplicate is stored and no notification is sent to the former member

#### Scenario: Mention inbox disabled
- **WHEN** a mentioned assignee disables in-app mentions but enables in-app comments
- **THEN** no inbox entry or realtime alert is created for that comment and email follows the mention setting alone

### Requirement: Comment notifications are available in-app and in real time
Each stored comment notification SHALL use the existing notification feed and `/user/queue/notifications` channel, identify the task as its reference, and carry only the bounded excerpt needed for display.

#### Scenario: Recipient is connected
- **WHEN** a comment notification is committed while its recipient has an authorized realtime session
- **THEN** the same notification is available in the feed and delivered to that user's notification queue

#### Scenario: Realtime delivery is unavailable
- **WHEN** the realtime channel is disconnected or send fails
- **THEN** the committed notification remains available in the feed and the send failure does not roll back comment creation

### Requirement: Selecting a comment notification opens its task
Selecting a comment notification SHALL navigate to its referenced task and show its comment context when that task remains visible to the recipient.

#### Scenario: Task is still accessible
- **WHEN** a recipient selects a task-comment or mention notification
- **THEN** the board opens the referenced task detail

#### Scenario: Task is deleted or no longer accessible
- **WHEN** a recipient selects a notification whose task is unavailable or outside their workspace access
- **THEN** the client shows the existing not-found or authorization state and does not expose task data
