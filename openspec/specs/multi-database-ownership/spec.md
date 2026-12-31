# multi-database-ownership Specification

## Purpose

Give each of the five services its own PostgreSQL database, credentials and migrations, so that no service can read or change the data of another one.

## Requirements

### Requirement: Five fresh logical databases with separate roles
Each owner SHALL use one PostgreSQL 17 database with distinct runtime and migration identities. Neither identity SHALL access another service database.

#### Scenario: Own database
- **WHEN** each owner runs the reviewed migration job and starts its service
- **THEN** the migration succeeds and runtime business reads and permitted writes work without migration secrets

#### Scenario: Cross-database attempts
- **WHEN** each of five runtime and five migration roles attempts all four foreign connections
- **THEN** all 20 runtime and all 20 migration attempts fail

#### Scenario: Runtime escalation
- **WHEN** a runtime user attempts schema creation, migration history edits, role escalation or extension installation
- **THEN** every attempt fails with no change

### Requirement: Reproducible isolated histories
The release SHALL preserve V1–V49 byte-for-byte, initialize five independent Flyway histories without automatic baselining and match design Appendix B before transport additions.

#### Scenario: Fresh starts and restart
- **WHEN** the five empty databases are provisioned twice independently and each installation is restarted
- **THEN** both produce the same 77 domain tables, 79 local FKs, 281 domain indexes (282 with vector) and four user triggers with validated histories and no duplicate effects

#### Scenario: Trigger behavior
- **WHEN** Board key allocation and Auth session operations exercise the V15 and V46 triggers
- **THEN** results match the isolated reference including conflicts and rollback

#### Scenario: Unsafe history
- **WHEN** a change rewrites a protected migration, reuses a version across locations or skips an owned baseline
- **THEN** CI or startup fails before the release can accept traffic

### Requirement: Soft references and deferred cascades
Notification SHALL retain user identifiers without any of the six cross-database cascades. No service SHALL use foreign database joins or foreign tables.

#### Scenario: Scoped recipient
- **WHEN** a permitted notification targets an eligible member
- **THEN** only that member sees the notification in the intended workspace

#### Scenario: Unverified recipient
- **WHEN** a user reference is missing, out of scope or cannot be verified
- **THEN** delivery is withheld and no cross-store cleanup or unauthorized disclosure occurs

#### Scenario: Deferred erasure
- **WHEN** a caller attempts to delete an account or workspace before the deletion wave is verified
- **THEN** the request is denied and all five databases retain their domain state

### Requirement: Workspace erasure over five databases
Once its Appendix D row is Required, `DELETE /api/v1/workspaces/{workspaceId}` SHALL let the live owner delete a workspace after confirming its exact name. Auth SHALL end all access and store a durable erasure job in one transaction. Board, GitCI, AI and Notification SHALL then erase the documented inventory of `workspace-settings-and-audit-log` and confirm it, and Auth SHALL retry until all have confirmed a pass that started after every earlier request had expired.

#### Scenario: Accepted
- **WHEN** the owner confirms the exact name
- **THEN** the response is 202, no member can read or change the workspace from the next access decision on, open board and inbox subscriptions of it end, and other workspaces of the same users are unchanged

#### Scenario: Refused
- **WHEN** the caller is not the owner, the name is wrong or missing, or Auth cannot commit
- **THEN** the response is the one of the monolith, no data is deleted and no job exists

#### Scenario: Participant stopped
- **WHEN** any one participant is stopped during the deletion
- **THEN** the owner still gets 202, the others erase their data, and the stopped one erases its data after it restarts without operator action

#### Scenario: Coordinator interrupted
- **WHEN** Auth stops before, during or after a participant call
- **THEN** the job continues after the restart, and a repeated call has no further effect

#### Scenario: Late write or event
- **WHEN** a request that was authorized before the deletion writes after the first pass, or an old event of the workspace arrives later
- **THEN** no row of the workspace remains after the second pass, and the event is acknowledged without effect

#### Scenario: Pending GitCI events
- **WHEN** GitCI erases a workspace with unsent events
- **THEN** their deliveries are removed too, and events of other workspaces are still sent

#### Scenario: Receipt
- **WHEN** all participants have confirmed the second pass
- **THEN** one 90-day receipt without actor, workspace, name or address exists and the job is gone, and before that no receipt exists

#### Scenario: Forged call
- **WHEN** a service other than Auth, or a call with a wrong signature, asks a participant to erase
- **THEN** the participant refuses it and deletes nothing

### Requirement: Account erasure over five databases
Once its Appendix D row is Required, `DELETE /api/v1/auth/me` SHALL erase the account in Auth and store the jobs for its remaining data in one transaction. Board and Notification SHALL then remove or anonymize every reference to the user, and Auth SHALL retry under the rules of workspace erasure.

#### Scenario: Account deleted
- **WHEN** a user with cards, comments, notifications and devices deletes the account
- **THEN** the response is 202, every session, access token and socket of the user is refused from the next access decision on, Board shows the comments with a deleted author and the cards without that assignee, and Notification holds no row with the user ID

#### Scenario: Sole-owned workspaces
- **WHEN** the user is the only member of two workspaces
- **THEN** both are erased as in workspace deletion, and other workspaces keep their data

#### Scenario: Refused
- **WHEN** the reauthentication fails or the user owns a workspace with other members
- **THEN** the response is the one of the monolith, nothing is deleted and no job exists

#### Scenario: Board or Notification stopped
- **WHEN** one of them is stopped during the deletion
- **THEN** the user still gets 202 and the cleanup completes after its restart without operator action

#### Scenario: Comment in flight
- **WHEN** a comment that was authorized before the deletion commits after the first pass
- **THEN** its author is anonymized after the second pass

#### Scenario: Same address again
- **WHEN** somebody registers with the email of the deleted account
- **THEN** a new account is created at once and sees no data of the old one

### Requirement: Extensions and clustering ownership
All five databases SHALL support pgcrypto, Board SHALL support pg_trgm and GitCI SHALL own failure clustering with and without optional vector support.

#### Scenario: Full extensions
- **WHEN** all required extensions and vector are installed
- **THEN** Board search and GitCI clustering pass their PostgreSQL tests

#### Scenario: Missing required extension
- **WHEN** pgcrypto is absent or Board lacks pg_trgm
- **THEN** provisioning or readiness fails and traffic stays closed

#### Scenario: Optional dependency absent
- **WHEN** vector or the embedding provider is unavailable
- **THEN** GitCI uses the deterministic fallback without blocking signed ingestion
