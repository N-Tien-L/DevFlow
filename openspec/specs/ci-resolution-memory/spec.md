# ci-resolution-memory Specification

## Purpose

Keep the stored fixes of CI failures safe: clean text, versioned writes, limits, erasure and an operator flag. What a fix is and who may change it is in `ci-team-fixes`.

## Requirements

### Requirement: Act only on the text that was read
Every write SHALL give the text a version that no earlier text of this failure has had, also after a text was deleted and a new one written. A request that names a version MUST NOT act on any other text than the one with that version.

#### Scenario: Edit after another text was written
- **WHEN** an admin has read a text, the text is deleted, another member writes a new one, and the admin sends an edit with the version they read
- **THEN** the answer is 409 `CI_RESOLUTION_CHANGED` and the new text stays

### Requirement: Clean the text before it is stored
The system SHALL remove credentials, tokens, private keys, email addresses, signed URLs and control characters from the text with the rules used for CI logs, before it is stored, returned or logged. It SHALL also remove them when Markdown stands around the name or the value, after the Vietnamese "Mật khẩu:", and SHALL remove webhook addresses of Slack and Discord. The web UI SHALL show the text as plain text.

#### Scenario: Pasted token
- **WHEN** a member confirms with a text that holds a GitHub token and a password assignment
- **THEN** the stored and the returned text hold a placeholder instead, and neither value is in the database or the logs

#### Scenario: Password with Markdown or in Vietnamese
- **WHEN** the text holds `**Password:** x1`, `` `DB_PASSWORD`: x1 `` or `Mật khẩu: x1`, and the value has a digit or a symbol
- **THEN** the stored text holds a placeholder instead of the value

#### Scenario: Ordinary sentence about a password
- **WHEN** the text holds `Lỗi do mật khẩu hết hạn: đổi secret trong GitHub`
- **THEN** the stored text is the same

#### Scenario: Markup in the text
- **WHEN** the text holds HTML, Markdown or a link
- **THEN** the browser shows the characters and runs, loads or links nothing

### Requirement: Erase with the workspace, the account and the source
Deleting a workspace SHALL delete its texts. Deleting an account SHALL remove the person from every text and keep the text. Deleting a task SHALL remove the link to it and keep the text. Disconnecting a repository SHALL keep its texts, as it keeps its runs.

#### Scenario: Workspace is deleted
- **WHEN** the erasure of a workspace has finished in GitCI
- **THEN** no text of it is left, and a repeated call changes nothing

#### Scenario: Account is deleted
- **WHEN** the erasure of an account has finished in GitCI
- **THEN** no text names the person, the web UI shows a former member, and texts of others are unchanged

#### Scenario: Write that commits late
- **WHEN** a confirmation that was allowed before the deletion commits after the first erasure pass
- **THEN** the second pass removes it or the person in it

#### Scenario: Task event is delivered twice
- **WHEN** `task.references_removed` arrives twice for the linked task
- **THEN** the source shows no task and the text stays

### Requirement: Off by default
The feature SHALL be off unless an operator turns it on. While it is off the system SHALL store and show no text, and erasure SHALL still work.

#### Scenario: Flag is off
- **WHEN** a member opens a failed task while the flag is off
- **THEN** the read answers `enabled: false` without a database query for texts, and the web UI shows no fix

#### Scenario: Write while the flag is off
- **WHEN** a client saves or deletes a fix while the flag is off
- **THEN** the answer is 404 `CI_RESOLUTIONS_DISABLED` and nothing changes

### Requirement: Keep fixes independent of the AI service
Reading, saving and deleting a fix SHALL not depend on the AI service. A failed read or write of a fix SHALL leave the runs and the task usable and offer a retry. Reads and writes SHALL be rate limited.

#### Scenario: AI is down
- **WHEN** the AI service does not answer
- **THEN** a saved fix can still be read, changed and deleted

#### Scenario: GitCI is down
- **WHEN** GitCI does not answer
- **THEN** the AI tab shows an error with a retry, and the rest of the task stays usable

#### Scenario: Too many writes
- **WHEN** a user sends more than 20 writes in a minute
- **THEN** the answer is 429 with `Retry-After` and nothing is stored

#### Scenario: Archived task or board
- **WHEN** the task or its board is archived
- **THEN** the fix is shown and the web UI offers no change
