# Spec Delta

## MODIFIED Requirements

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
