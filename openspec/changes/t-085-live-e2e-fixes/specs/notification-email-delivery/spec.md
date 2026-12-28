## ADDED Requirements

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
