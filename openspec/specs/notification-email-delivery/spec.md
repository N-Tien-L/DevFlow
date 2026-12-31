# notification-email-delivery Specification

## Purpose

Allow each member to control delivery of important workspace activity without exposing private information or delaying requests on mail delivery.

## Requirements

### Requirement: Persistent private controls
The system SHALL support independent in-app and email settings for assignment, comment, mention, CI failure and deadline risk, plus board and task mutes. In-app defaults on and email defaults off. Each email choice SHALL be off, immediate or daily.

#### Scenario: Save and sign in again
- **WHEN** a user selects daily mentions, immediate assignments, disables in-app comments and mutes one board and one task
- **THEN** the same choices appear after reload and reauthentication and do not affect another member

#### Scenario: Invalid scope or schedule
- **WHEN** a caller targets another account, an inaccessible resource or an invalid timezone or time
- **THEN** no state changes and no foreign data is disclosed

### Requirement: Correct recipients and suppression
The system SHALL exclude actors and former members, preserve mention precedence and enforce both mute scopes and channel choices independently at intake and again before email dispatch and preview.

#### Scenario: Assignment and linked failures
- **WHEN** a task is assigned on creation or reassigned individually or in bulk, or a CI attempt fails for linked tasks
- **THEN** eligible new assignees receive assignment alerts and each linked task's eligible assignee and watchers receive CI alerts without requiring an AI summary

#### Scenario: Muted or disabled after enqueue
- **WHEN** a member opts out, mutes the task or its board, loses access or the task moves to a muted board before a retry
- **THEN** the excluded item is absent from outgoing mail and preview and an empty digest is skipped

#### Scenario: Precedence and channel independence
- **WHEN** a mentioned watcher has disabled inbox mentions but enabled immediate mention email
- **THEN** only one mention email is queued with no inbox entry or additional comment email

### Requirement: Durable asynchronous delivery
The system SHALL commit eligible mail work atomically with notification processing, retry transient failures with bounded backoff and make outcomes observable without exposing recipient data.

#### Scenario: Slow mail server and duplicate events
- **WHEN** the server stalls and the same event is received twice
- **THEN** requests never wait for SMTP and only one logical mail intent exists per recipient and event

#### Scenario: Rollback or transient failure
- **WHEN** processing rolls back
- **THEN** no mail is sent and no inbox entry is pushed
- **WHEN** a committed send fails transiently
- **THEN** a correlated retry is scheduled and success or exhaustion is measurable

### Requirement: Local daily summary
The system SHALL send at most one logical nonempty digest for each recipient and scheduled local date, covering the previous local calendar day. Preview SHALL use the same eligibility rules without sending or consuming items.

#### Scenario: Daylight saving transition
- **WHEN** the configured time falls in a clock gap or repeats
- **THEN** the first valid time after the gap or the first occurrence triggers a single digest including the entire preceding local day

#### Scenario: Timezone change and concurrent schedulers
- **WHEN** two schedulers handle a due recipient after the recipient changes timezone
- **THEN** previously included items are never selected again, eligible pending items remain accounted for and immediate deliveries are excluded

### Requirement: Safe content
Email SHALL contain escaped HTML and a plain-text alternative with trusted application links only.

#### Scenario: Hostile content
- **WHEN** activity includes markup, suspicious links or control characters
- **THEN** no executable markup, injected header, raw log, private excerpt or untrusted link is sent and diagnostics contain no email address or message body

### Requirement: Emails use the recipient's language and name the task
The system SHALL store an email language, `vi` or `en` with `vi` as default, with each user's notification preferences, and SHALL render notification emails and digests in it. Each item SHALL name its task by title, escaped, without control characters and shortened. An unavailable title SHALL NOT delay or stop the email.

#### Scenario: English digest
- **WHEN** a member who chose English has eligible daily items
- **THEN** the digest is in English and each item names its task

#### Scenario: Older client
- **WHEN** a client saves preferences without a language
- **THEN** the stored language is kept

### Requirement: Account emails follow the page that asked for them
Verification and password reset emails SHALL use the language that the requesting page sent, and Vietnamese when it sent none or an unknown one. The answer to the request SHALL NOT depend on whether the account exists.

#### Scenario: Reset asked for in English
- **WHEN** a visitor asks for a password reset while the page is in English
- **THEN** the email is in English
