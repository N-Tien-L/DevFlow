# git-actor-attribution Specification

## Purpose

Identifies which DevFlow user opened or merged a pull request, using the GitHub identity the user linked and verified. Consumers of `git.pr_opened` and `git.pr_merged` can then attribute the action and skip notifying the person who performed it.

## Requirements

### Requirement: PR events carry the DevFlow actor when the GitHub sender is linked
When Git & CI publishes `git.pr_opened` or `git.pr_merged`, it SHALL set `actorId` to the DevFlow user linked to the webhook's GitHub sender, provided that user is a member of the event's workspace. Otherwise `actorId` SHALL stay null. The sender is the account that performed the action: it opened the PR, or merged it for `git.pr_merged`. The PR author is never used.

#### Scenario: Linked member merges a PR
- **WHEN** a workspace member whose GitHub account is linked merges a PR that references a task
- **THEN** the published `git.pr_merged` has `actorId` equal to that member's user id, and Notification does not notify them about their own merge

#### Scenario: Merger differs from author
- **WHEN** user A authored the PR and linked user B merged it
- **THEN** `git.pr_merged` carries B's user id, not A's

#### Scenario: Unlinked sender
- **WHEN** the GitHub sender is not linked to any DevFlow user
- **THEN** the event is published with `actorId` null, exactly as before this change

#### Scenario: Linked user outside the workspace
- **WHEN** the GitHub sender is linked to a DevFlow user who is not a member of the repository's workspace
- **THEN** the event is published with `actorId` null

#### Scenario: Bot sender
- **WHEN** the webhook sender is a GitHub bot or app account
- **THEN** the event is published with `actorId` null

### Requirement: Actor resolution never blocks or drops Git events
Resolving the actor SHALL happen when the outbox event is published, not while the webhook is received. A resolution failure SHALL publish the event with `actorId` null and SHALL NOT fail, delay past the outbox retry policy, or duplicate the event.

#### Scenario: Link created between receipt and publication
- **WHEN** a PR webhook is accepted before the sender links GitHub and the outbox publishes it after the link exists
- **THEN** the published event carries the newly linked user's id

#### Scenario: Lookup fails
- **WHEN** the identity lookup throws or times out while publishing
- **THEN** the event is published once with `actorId` null and a resolution-failure metric is incremented

#### Scenario: Malformed sender
- **WHEN** the webhook payload has no sender or a non-numeric sender id
- **THEN** the delivery is still accepted as before and the resulting event has `actorId` null

#### Scenario: Redelivery with a newly resolved actor
- **WHEN** a PR event is redelivered by the outbox and `actorId` resolves differently from an earlier delivery (e.g. after a transient lookup error or a newly linked GitHub account)
- **THEN** downstream Board receipt deduplication treats the redelivery as an idempotent duplicate rather than a conflict

### Requirement: Attribution exposes no additional personal data
PR events SHALL keep their existing payload fields. The GitHub sender id SHALL be stored only inside Git & CI's outbox and SHALL NOT be added to any event, API response or log line. Commit-linked events are not attributed.

#### Scenario: Event payload
- **WHEN** a `git.pr_opened` event is published with a resolved actor
- **THEN** its payload contains only the existing fields, with `actorId` set and no GitHub id, login or email

#### Scenario: Commit linked
- **WHEN** a push links a commit to a task
- **THEN** `git.commit_linked` is unchanged and carries no DevFlow actor
