## ADDED Requirements

### Requirement: Confirm how a failure was solved
A workspace member SHALL be able to store one text for a failed run that belongs to a failure group. The system MUST NOT create or change such a text without a request of a person. The text SHALL wait for approval and SHALL be visible only at its own failure until then.

#### Scenario: Member confirms
- **WHEN** a member sends a text of 10 to 1,000 characters for a grouped failure of the workspace
- **THEN** the answer holds the stored text with the state `PENDING`, its author, its time and its version

#### Scenario: Correct a waiting text
- **WHEN** the author, an owner or an admin sends a new text with the current version
- **THEN** the text is replaced, the sender becomes its author, the version is higher and it still waits for approval

#### Scenario: The same request arrives twice
- **WHEN** the author sends the stored text again
- **THEN** the answer is 200 and nothing changes

#### Scenario: Another member overwrites
- **WHEN** a member who is neither author, owner nor admin sends a text for a failure that has one
- **THEN** the answer is 403 `CI_RESOLUTION_NOT_YOURS` and the stored text stays

#### Scenario: Two people write at once
- **WHEN** a request carries an old version, or no version although a text exists
- **THEN** the answer is 409 `CI_RESOLUTION_CHANGED` and the stored text stays

#### Scenario: Failure without a group
- **WHEN** the failure has no group yet or cannot get one
- **THEN** the answer is 409 `CI_FAILURE_NOT_GROUPED` and nothing is stored

#### Scenario: Unusable text
- **WHEN** the text is missing, blank, too short, too long, or holds nothing but removed secrets
- **THEN** the answer is 400 `VALIDATION_FAILED` and nothing is stored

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

### Requirement: Approve a text for the workspace
Only an owner or admin SHALL approve a text. The approval SHALL name the version that the person has read. An approved text MUST NOT be changed. It can only be withdrawn.

#### Scenario: Owner approves
- **WHEN** an owner approves the current version
- **THEN** the state is `APPROVED` with the person and the time, and similar failures of the workspace show the text

#### Scenario: Text changed after reading
- **WHEN** the approval names an older version
- **THEN** the answer is 409 `CI_RESOLUTION_CHANGED` and the text still waits

#### Scenario: Text deleted and written again after reading
- **WHEN** an admin has read a text, its author deletes it and writes another one, and the admin approves the version they read
- **THEN** the answer is 409 `CI_RESOLUTION_CHANGED` and the new text still waits

#### Scenario: Text changes while it is approved
- **WHEN** an edit and an approval of the same text arrive at once
- **THEN** one waits for the other, and an approval that comes second answers 409 `CI_RESOLUTION_CHANGED`

#### Scenario: Member tries to approve
- **WHEN** a member without the role sends an approval
- **THEN** the answer is 403 `WORKSPACE_ADMIN_REQUIRED` and nothing changes

#### Scenario: Change an approved text
- **WHEN** anyone sends a new text for a failure with an approved text
- **THEN** the answer is 409 `CI_RESOLUTION_APPROVED` and the approved text stays

### Requirement: Withdraw a text
The author SHALL be able to delete a waiting text. An owner or admin SHALL be able to delete a waiting or approved one. The row SHALL be deleted, so that the text is gone and a new one can be written.

#### Scenario: Admin withdraws an approved text
- **WHEN** an admin withdraws it with the current version
- **THEN** the answer is 204 and no similar failure shows it on the next read

#### Scenario: Withdraw after another text was approved
- **WHEN** an admin has read an approved text, another admin withdraws it and approves a new one, and the first admin withdraws the version they read
- **THEN** the answer is 409 `CI_RESOLUTION_CHANGED` and the new text stays

#### Scenario: Member withdraws the text of somebody else
- **WHEN** a member without the role tries to delete another author's text
- **THEN** the answer is 403 `CI_RESOLUTION_NOT_YOURS` and the text stays

#### Scenario: Repeated withdrawal
- **WHEN** the text is already gone
- **THEN** the answer is 204

### Requirement: Show how a similar failure was solved
For a failure the system SHALL return at most three approved texts of other failures in the same group, the latest approval first. Each SHALL name its source: repository, run, attempt, commit, time, who confirmed and approved it and, when it still exists, a linked task. The result SHALL never leave the workspace or the repository.

#### Scenario: Next failure of the group
- **WHEN** a member opens a task whose latest failed run is in a group with an approved text
- **THEN** the detail of the page "Phân tích AI" and the task dialog show the text, its source and a label that a person confirmed it

#### Scenario: Waiting text
- **WHEN** the group has only texts that wait for approval
- **THEN** a similar failure shows none of them

#### Scenario: Same failure in another workspace
- **WHEN** two workspaces have a failure with the same signature and one has an approved text
- **THEN** the other workspace sees nothing of it

#### Scenario: Outsider asks
- **WHEN** a user outside the workspace reads, or a member names a failure of another workspace
- **THEN** the answer is 404 and does not tell whether the failure or a text exists

### Requirement: Fail in its own part only
The card SHALL not depend on the AI service. A failed read or write of the card SHALL leave the runs, the AI suggestion and the task usable and offer a retry. Reads and writes SHALL be rate limited.

#### Scenario: AI is down
- **WHEN** the AI service does not answer
- **THEN** the card still reads, confirms, approves and withdraws

#### Scenario: GitCI is down
- **WHEN** GitCI does not answer
- **THEN** the card shows an error with a retry, keeps a text that is being written, and the rest of the task stays usable

#### Scenario: Leaving with a changed text
- **WHEN** a person closes the task dialog, opens another task, leaves the detail of the page or reloads while a text is changed and not saved
- **THEN** the UI asks first, and the text stays when the person goes on editing

#### Scenario: Too many writes
- **WHEN** a user sends more than 20 writes in a minute
- **THEN** the answer is 429 with `Retry-After` and nothing is stored

#### Scenario: Archived task or board
- **WHEN** the task or its board is archived
- **THEN** the card shows texts and offers no change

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
- **THEN** the read answers `enabled: false` without a database query for texts, and the web UI shows no card

#### Scenario: Write while the flag is off
- **WHEN** a client confirms, approves or withdraws while the flag is off
- **THEN** the answer is 404 `CI_RESOLUTIONS_DISABLED` and nothing changes

### Requirement: List the texts that wait for approval
An owner or admin SHALL be able to list the waiting texts of the workspace, the oldest first and at most 50, with a sign that there are more.

#### Scenario: Owner opens the page
- **WHEN** an owner opens the page "Phân tích AI" and texts of the workspace wait
- **THEN** the page lists each with its source and lets the owner approve or withdraw it

#### Scenario: Member asks for the list
- **WHEN** a member without the role calls the list
- **THEN** the answer is 403 `WORKSPACE_ADMIN_REQUIRED`, and the web UI never sends that request
