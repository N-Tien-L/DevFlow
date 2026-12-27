## ADDED Requirements

### Requirement: Default-deny restricted demo
Both gateway and service SHALL enforce design Appendix D by method and concrete path. Only verified required and explicitly approved optional routes SHALL open. Internal callers, jobs and alternate mutations SHALL obey the same restrictions.

#### Scenario: Approved scope
- **WHEN** two members list boards and move a task through the gateway
- **THEN** the correct owners authorize the calls and a stale version conflicts without overwriting newer state

#### Scenario: Closed capabilities
- **WHEN** a client attempts signup, verification, password recovery, account or workspace deletion, audit list or export, membership changes, invitations, web identity linking, identity unlinking, board or task deletion or any closed route
- **THEN** the gateway returns 404 and direct owner calls return 403 or 404 with no data leak, grant, partial write or outgoing effect

#### Scenario: Bypass
- **WHEN** an authorized owner tries an alias, encoded path, bulk command, background trigger or internal handler to perform a closed operation
- **THEN** no forbidden effect occurs and no service discloses protected content

#### Scenario: Closed features on web and mobile
- **WHEN** the SPA and Expo app start with optional and excluded routes unavailable
- **THEN** both clients support login and inbox access without retry loops or unusable mandatory screens

#### Scenario: Missing configuration
- **WHEN** the restricted policy is missing or mismatched
- **THEN** the candidate cannot become ready or expose a permissive fallback

### Requirement: Prebound identities and mobile sign-in
Web and Expo OAuth SHALL admit only prebound approved demo identities. The shared callback SHALL enforce web browser binding and isolated mobile PKCE S256, client state and exact redirect matching.

#### Scenario: Approved native flow
- **WHEN** a valid approved user signs in via the shared callback
- **THEN** the app receives a no-store redirect to devflow://oauth/github/callback with state and a one-use handoff, no cookies or credentials, and a valid exchange returns 200 or an MFA challenge with 202 and no tokens

#### Scenario: Unbound GitHub identity
- **WHEN** a web or mobile LOGIN callback resolves an unknown provider ID even with a matching or unverified email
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
- **WHEN** a required check fails or the report omits erasure, fencing, account cleanup or audit deferrals
- **THEN** hosted approval is withheld and no equivalent monolith or general production claim is made

#### Scenario: Incident
- **WHEN** a stop threshold in design §8 is met or the backup cannot be restored
- **THEN** operators close ingress, preserve writes and recover in isolation without connecting the monolith to split databases
