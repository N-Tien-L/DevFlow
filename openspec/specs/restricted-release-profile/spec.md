# restricted-release-profile Specification

## Purpose

State which routes, identities and side effects the split release opens, and require everything else to be refused at the gateway and in the owning service.

## Requirements

### Requirement: Default-deny restricted demo
Both gateway and service SHALL enforce design Appendix D by method and concrete path. A route SHALL open only after its design §9 parity wave is verified. Routes not yet opened SHALL stay denied. Internal callers, jobs and alternate mutations SHALL obey the same restrictions.

#### Scenario: Approved scope
- **WHEN** two members list boards and move a task through the gateway
- **THEN** the correct owners authorize the calls and a stale version conflicts without overwriting newer state

#### Scenario: Closed capabilities
- **WHEN** a client calls any route that Appendix D lists as Closed or Optional, including account, workspace, board or task deletion and audit list or export while they are deferred
- **THEN** the gateway returns 404 and direct owner calls return 403 or 404 with no data leak, grant, partial write or outgoing effect

#### Scenario: Bypass
- **WHEN** an authorized owner tries an alias, encoded path, bulk command, background trigger or internal handler to perform a closed operation
- **THEN** no forbidden effect occurs and no service discloses protected content

#### Scenario: Closed features on web and mobile
- **WHEN** the SPA and Expo app start with some routes still closed
- **THEN** both clients support login and inbox access without retry loops or unusable mandatory screens

#### Scenario: Missing configuration
- **WHEN** the restricted policy is missing or mismatched
- **THEN** the candidate cannot become ready or expose a permissive fallback

### Requirement: Feature parity with the monolith
Every monolith feature outside the deferrable group in design §9 SHALL work on the five-service stack through the gateway and the web UI, including its events, realtime updates and background jobs. The comparison app SHALL NOT serve any part of the demonstrated system.

#### Scenario: Feature moved
- **WHEN** a member uses a feature whose wave has passed
- **THEN** the owning service applies the same authorization, validation and result as the main specs, and dependent services receive its events once

#### Scenario: Realtime update
- **WHEN** one member changes a board while another authorized member has it open
- **THEN** the second browser shows the change without a manual reload, and a user without access receives nothing

#### Scenario: One service stopped
- **WHEN** a service other than Auth is stopped
- **THEN** features owned by the other services keep working, affected features show an unavailable state, and pending events are processed once after it restarts

#### Scenario: Route without its consumer
- **WHEN** a route is proposed for opening but its event has no bound consumer or its job does not run in the owning service
- **THEN** the route stays closed and the wave is not reported as done

#### Scenario: Unfinished feature
- **WHEN** a feature is not verified at the feature freeze
- **THEN** its routes stay closed, clients hide or disable its controls, and the report lists it as a known limitation

### Requirement: Column deletion on the split stack
Once its Appendix D row is Required, `DELETE /api/v1/columns/{columnId}` SHALL let a current workspace member delete a column that holds no active or archived card on an active board. Board SHALL delete the column and its recurring tasks, close the position gap and write the audit row in one transaction, and SHALL publish no domain event. It SHALL NOT commit without an unexpired Auth decision.

#### Scenario: Empty column
- **WHEN** a member deletes an empty column of an active board
- **THEN** the response is 204, the remaining columns have consecutive positions, one audit row exists, no outbox row is added, and other browsers on the board receive one `COLUMN_DELETED` hint after the commit

#### Scenario: Column with cards
- **WHEN** the column holds an active or archived card
- **THEN** the response is 409 `COLUMN_NOT_EMPTY`, nothing changes, and the web UI tells the member that archived cards also count

#### Scenario: Archived board
- **WHEN** a member deletes a column of an archived board
- **THEN** the response is 409 `BOARD_ARCHIVED` and nothing changes

#### Scenario: No access
- **WHEN** the caller has no session, or the column is missing or belongs to a workspace of others
- **THEN** the response is 401 without a session and the same 404 in the other cases, and nothing changes

#### Scenario: Auth unavailable or late
- **WHEN** Auth gives no decision, or the decision expires while the request waits for the board lock
- **THEN** the response is 503 and the column, its recurring tasks, the audit log and the realtime channel are unchanged

#### Scenario: Concurrent Git move
- **WHEN** a Git event moves a card into the column while a member deletes it
- **THEN** either the move commits first and the deletion answers 409, or the deletion commits first and the card stays in its column, and no card is lost

### Requirement: Task deletion on the split stack
Once its Appendix D row is Required, `DELETE /api/v1/tasks/{taskId}` SHALL let a current workspace member delete an active card of an active board. A committed deletion SHALL be final. It SHALL NOT wait for GitCI, AI or object storage.

#### Scenario: Card deleted
- **WHEN** a member deletes an active card
- **THEN** the response is 204, the card and its comments, checklist, links and watchers are gone, positions are consecutive, one audit row exists, its files are queued for deletion, and other browsers receive one `CARD_DELETED` hint

#### Scenario: Archived card or board
- **WHEN** the card or its board is archived
- **THEN** the response is 409 `TASK_ARCHIVED` or `BOARD_ARCHIVED` and nothing changes

#### Scenario: Refused
- **WHEN** the caller has no session, has no access to the card, or Auth gives no decision in time
- **THEN** the response is 401, 404 or 503, and the card, audit log, outbox and files are unchanged

#### Scenario: Old notifications
- **WHEN** a recipient has notifications about a deleted card
- **THEN** they stay in the inbox

### Requirement: Board deletion on the split stack
Once its Appendix D row is Required, `DELETE /api/v1/boards/{boardId}` SHALL let a current workspace member delete an active or archived board with everything on it. The deletion, its audit row, file deletion records and events SHALL commit together or not at all.

#### Scenario: Board deleted
- **WHEN** a member deletes a board with active and archived cards
- **THEN** the response is 204, no Board data of it remains except its audit rows, its files are queued for deletion, and other browsers receive one `BOARD_DELETED` hint and leave the board

#### Scenario: Large board
- **WHEN** a member deletes a board with 2,000 cards and attachments
- **THEN** the deletion completes within the budget of the route, or the response is 503 and the board, its files and the outbox are unchanged

#### Scenario: Refused
- **WHEN** the caller has no session, has no access to the board, or Auth gives no decision in time
- **THEN** the response is 401, 404 or 503 and nothing changes

#### Scenario: Board still named elsewhere
- **WHEN** the deleted board was the default board of the workspace or the board of a repository
- **THEN** the workspace and repository pages still open and let the member choose another board

### Requirement: Workspace deletion on the split stack
Once its Appendix D row is Required, `DELETE /api/v1/workspaces/{workspaceId}` SHALL let only the current owner delete a workspace, after typing its exact name. Auth SHALL delete its own rows and store an erasure job in one transaction, and access SHALL end with that commit. Board, GitCI, AI and Notification SHALL each erase their data in two passes, and a job SHALL stay open until all of them have confirmed both. A committed deletion SHALL be final.

#### Scenario: Workspace deleted
- **WHEN** the owner sends the exact name
- **THEN** the response is 202 without a body, no member can open the workspace any more, and other workspaces are unchanged

#### Scenario: Refused
- **WHEN** the caller has no session, is not the owner, or sends another name
- **THEN** the response is 401, 403 or 409, a missing workspace answers 403 like one of others, nothing changes and no job exists

#### Scenario: Data of the other services
- **WHEN** all four services have confirmed their second pass, which starts three minutes after their own first one
- **THEN** no row of any table with a workspace column names the workspace except the marker of each service, its files are gone from storage, and one receipt without a name or ID exists for 90 days

#### Scenario: Service stopped
- **WHEN** a service is stopped, or Auth restarts, while a job is open
- **THEN** the other services finish, the job stays open and visible in the metrics, and it completes after the restart without an operator

#### Scenario: Large workspace
- **WHEN** the data of a workspace needs more time than one call or statement may take
- **THEN** what was erased stays erased, and the next call continues with the rest

#### Scenario: Late write
- **WHEN** a request, webhook, scan or event that started before the deletion arrives while a service erases or afterwards
- **THEN** it has no effect or the second pass removes what it wrote, and it blocks no event of another workspace

#### Scenario: Forged erase call
- **WHEN** a private erase call has a wrong signature, names a caller other than Auth, or names a workspace that Auth still has
- **THEN** the service refuses it and erases nothing

### Requirement: Account deletion on the split stack
Once its Appendix D row is Required, `DELETE /api/v1/auth/me` SHALL let a user delete their own account after a password or GitHub reauthentication. Workspaces that only this user belongs to SHALL be deleted with it, each with its own job. Board and Notification SHALL erase the personal rows of the user by the rules of workspace deletion. Content that belongs to a team SHALL stay without naming the user, except for what the limitations document lists.

#### Scenario: Account deleted
- **WHEN** the user confirms with a valid proof
- **THEN** the response is 202, every session, token, personal access token, MCP connection and open socket ends, and the same address can register again

#### Scenario: Refused
- **WHEN** the proof is wrong or missing, or the user owns a workspace with other members
- **THEN** the account, its workspaces and its sessions are unchanged and no job exists

#### Scenario: Other people
- **WHEN** the erasure is complete
- **THEN** the cards, comments and notifications of every other user are still there, and no personal row of the deleted user is left in Board or Notification

### Requirement: Combined audit log on the split stack
Once their Appendix D rows are Required, the audit list and export routes SHALL merge the audit rows of Auth and Board with the filters, order, limits and access rules of the monolith. Auth SHALL hold no database transaction while it waits for Board. An incomplete result SHALL NOT be presented as complete.

#### Scenario: Merged page
- **WHEN** an owner or admin opens the audit log after a role change and a card change
- **THEN** both rows appear once in the order of the monolith, and paging with the same cutoff repeats or skips no row that was committed before the first page

#### Scenario: No access
- **WHEN** a member without an admin role or an outsider requests the list or an export
- **THEN** the response is 403 and Board receives no read

#### Scenario: Board unavailable
- **WHEN** Board is stopped, too slow or answers with a wrong signature
- **THEN** a request that needs Board rows answers 503 `AUDIT_SOURCE_UNAVAILABLE` without rows, the UI offers the workspace administration filter, and that filter still works

#### Scenario: Private read
- **WHEN** a service other than Auth calls the audit read of Board, or an argument is invalid
- **THEN** Board refuses it and returns no row

#### Scenario: Access lost during an export
- **WHEN** the caller loses the admin role while the export is prepared
- **THEN** the response is 403 and contains no file

### Requirement: Account registration on the split stack
Registration, email verification, password recovery and invitations SHALL follow the main specs once the account wave opens. They SHALL keep bot verification, rate limits and responses that do not reveal whether an account exists. A hosted target SHALL NOT open registration without owner approval.

#### Scenario: New member
- **WHEN** a visitor registers, verifies the email address and accepts an invitation through the gateway
- **THEN** the account becomes active and the member can open the workspace in every service without operator action

#### Scenario: Member removed
- **WHEN** an owner removes a member or lowers a role
- **THEN** the next protected request, socket action and delivery in every service uses the new access

#### Scenario: Registration abuse
- **WHEN** a request fails bot verification, exceeds the limit or reuses an expired or used token
- **THEN** no account, membership or session is created and the response reveals no account state

### Requirement: Prebound identities and mobile sign-in
While registration is closed, web and Expo OAuth SHALL admit only prebound approved demo identities. After it opens, GitHub sign-in SHALL follow the main `github-identity` spec. The shared callback SHALL enforce web browser binding and isolated mobile PKCE S256, client state and exact redirect matching.

#### Scenario: Approved native flow
- **WHEN** a valid approved user signs in via the shared callback
- **THEN** the app receives a no-store redirect to devflow://oauth/github/callback with state and a one-use handoff, no cookies or credentials, and a valid exchange returns 200 or an MFA challenge with 202 and no tokens

#### Scenario: Unbound GitHub identity
- **WHEN** registration is closed and a web or mobile LOGIN callback resolves an unknown provider ID even with a matching or unverified email
- **THEN** sign-in fails generically before creating, replacing, activating or linking an account or issuing any grant or session

#### Scenario: Mobile link or reauthentication
- **WHEN** a signed-in app completes a mobile LINK or REAUTH
- **THEN** it applies once, only for the live session that started it, and a new link requires a GitHub verified email equal to the account email

#### Scenario: Refused mobile link
- **WHEN** another session, a revoked session or a wrong verifier completes the flow, or a new LINK uses a GitHub account without the matching verified email
- **THEN** no identity is linked and no reauthentication grant is issued

#### Scenario: Wrong channel or verifier
- **WHEN** a caller swaps channels, omits web binding, changes redirect or state, uses a wrong verifier, replays a code or exchanges after 60 seconds
- **THEN** the flow fails without tokens or redirection to an untrusted target

#### Scenario: Login abuse
- **WHEN** a login fails bot verification or exceeds the configured limit
- **THEN** no grant is issued and throttling returns 429

### Requirement: Expo devices and notification controls
The hosted demo SHALL support live device management, inbox, preferences, workspace mutes and session controls. Expo dispatch SHALL be opt-in and respect ownership, mute, channel and DND policy.

#### Scenario: Device transfer
- **WHEN** another approved user registers the same valid token
- **THEN** only the new owner has an active masked device and the previous owner receives no further pushes on it

#### Scenario: Invalid device access
- **WHEN** a user supplies a malformed token or deletes a foreign device
- **THEN** the requests fail with 400 or masked 404 respectively and no other registration changes

#### Scenario: Preferences and mutes
- **WHEN** a user saves a workspace mute and updates legacy preference fields
- **THEN** child board and task lookups report effective muting and omitted push and DND fields retain their values

#### Scenario: Suppression
- **WHEN** quiet hours including overnight or snooze apply
- **THEN** only an enabled critical bypass for CI_FAILURE or HIGH DEADLINE_RISK can bypass DND and disabled push or effective mutes still suppress delivery

#### Scenario: Provider unavailable
- **WHEN** Expo times out or returns DeviceNotRegistered after inbox commit
- **THEN** delivery retries are bounded, invalid devices are revoked and the committed inbox item stays available without duplicate creation

### Requirement: Controlled synthetic bootstrap
A restricted operator job SHALL create synthetic owner, member and outsider accounts across two workspaces with an assigned task, disposable repository binding and preferences. It SHALL expose no public bootstrap route. Seed operations SHALL leave the business event stream, AI jobs and user deliveries unchanged.

#### Scenario: Restart and repeat
- **WHEN** an interrupted run resumes after a local commit and the same fixture runs twice
- **THEN** the same IDs, Board-assigned key, encrypted binding and preferences remain without duplicate rows, grants, preloaded failures or fake push tokens

#### Scenario: No delayed seed effects
- **WHEN** the job runs twice with Notification available and again in a fresh environment with Notification stopped and then restarted
- **THEN** each environment retains stable IDs and task key, and bootstrap adds zero business outbox rows, broker messages, delivery receipts, AI jobs, inbox items, emails or pushes, including after backlog drain

#### Scenario: Suppression cannot escape bootstrap
- **WHEN** a business request tries to suppress events using a fixture flag
- **THEN** the request is rejected or the flag is ignored, and every committed business operation still emits its required events

#### Scenario: Unsafe target
- **WHEN** the caller lacks authority, selects general production or encounters an ownership conflict
- **THEN** the job refuses the unsafe step without overwriting data or exposing credentials

### Requirement: Signed Git and CI flow
The exact GitHub webhook SHALL preserve original bytes and validate the delivery against the bound repository. A signed workflow failure SHALL drive durable AI summary and inbox processing without waiting for AI on acknowledgement.

#### Scenario: Successful flow
- **WHEN** a valid push references the captured task key and its workflow fails
- **THEN** one allowed transition occurs, the stored result is traceable across the five services and web and Expo show the same single eligible CI notification containing the matching sanitized AI summary

#### Scenario: Missing visible summary at Gate B
- **WHEN** the successful summary flow stores a result but either client shows only a generic failure message, the wrong run, or duplicate alerts
- **THEN** Gate B fails even if the database and broker checks pass

#### Scenario: Invalid or repeated input
- **WHEN** the body changes after signing, the repository differs, the delivery repeats or references are outside the board
- **THEN** unauthorized events are rejected, duplicates produce no repeat effects and no foreign task changes

### Requirement: Release evidence and recovery
Hosted access SHALL require all mandatory gates, a signed open and closed matrix, measured resource limits, process recovery, isolated restore and rollback evidence. The report SHALL distinguish real, simulated, disabled and deferred behavior.

#### Scenario: Eligible release
- **WHEN** a pinned candidate passes the matrix, resource checks, outage exercises and five-store restore with outbound effects disabled
- **THEN** the report records image IDs, identities, traces, test results, limits, delivery lag, recovery evidence, GET-only checks and at least 30 minutes of observation

#### Scenario: Expo candidate fails
- **WHEN** the pinned Expo build fails, evidence is missing, or a cold start with excluded routes closed causes a retry loop or breaks login, inbox, summary display or authenticated WSS
- **THEN** promotion remains blocked until the affected checks pass on the recorded candidate

#### Scenario: False parity or missing proof
- **WHEN** a required check fails or the report omits a closed feature or an unfinished deletion or audit item
- **THEN** hosted approval is withheld and no equivalent monolith or general production claim is made

#### Scenario: Incident
- **WHEN** a stop threshold in design §8 is met or the backup cannot be restored
- **THEN** operators close ingress, preserve writes and recover in isolation without connecting the monolith to split databases
