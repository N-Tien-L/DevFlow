# GitHub Repository Onboarding

## MODIFIED Requirements

### Requirement: Managers can inspect connection health without seeing secrets

An owner or admin SHALL be able to view the connection mode, callback URL, setup status, last verified delivery time, verification state, and count of verified processing failures within the recent 24-hour window. App connections SHALL distinguish active access from suspended, removed or otherwise unavailable access.

#### Scenario: Manager views connection health
- **WHEN** an authorized manager opens a repository connection
- **THEN** the UI shows setup instructions, the mode, verification or access state, last verified delivery time, and the recent failure count without showing any stored secret

#### Scenario: Health is requested without permission or while unavailable
- **WHEN** a non-manager requests connection health or the health store is unavailable
- **THEN** the server returns a safe authorization or unavailable problem without returning connection secrets or data from another workspace

### Requirement: The connection setup flow explains GitHub webhook configuration

For a manual connection, the UI SHALL show the exact callback URL and instructions to configure a GitHub webhook using JSON content, the one-time secret, and the supported event set. For an App connection, the UI SHALL show the App setup path and its delivery status without asking the user to create a separate repository webhook.

#### Scenario: Manager completes webhook setup
- **WHEN** a manager opens a newly registered manual connection
- **THEN** the UI identifies the URL, secret, JSON content type, and supported ping, push, pull-request, and workflow-run events

#### Scenario: Callback URL cannot be configured
- **WHEN** the server has no valid externally configured callback base URL
- **THEN** registration is unavailable and the UI does not present an unusable or locally guessed public URL

## ADDED Requirements

### Requirement: A workspace owner or admin can complete GitHub App installation

The repository settings SHALL let a workspace owner or admin initiate App installation and continue through verified GitHub authorization. Linking SHALL require a matching unexpired callback flow, the initiating DevFlow user and browser, current workspace permission, and GitHub confirmation that the authorizing user has access to the installation.

#### Scenario: Verified callback returns to repository selection
- **WHEN** a manager completes the install or selects an existing installation, authorizes the App, and returns to DevFlow with a valid flow
- **THEN** the manager can select repositories administered by the GitHub user and accessible to the installation

#### Scenario: Callback is forged, replayed or belongs to another session
- **WHEN** the callback has missing, expired or reused state, the browser or initiating user differs, access is revoked, or the claimed installation is inaccessible
- **THEN** onboarding stops with a safe restart or authorization message and creates no workspace association

#### Scenario: Installation needs organization approval or authorization is cancelled
- **WHEN** GitHub has no authorized active installation to offer, the request is still awaiting approval, or the user cancels
- **THEN** the UI explains the next available action and writes no repository binding

### Requirement: App repository selection is scoped to the workspace and board

The system SHALL recheck the manager, the selected same-workspace board, and current GitHub installation access and the GitHub user's repository administration permission when saving. An explicit manual upgrade SHALL keep the same internal repository and linked data, and atomically switch the accepted delivery mode.

#### Scenario: Manager selects a new repository or upgrades an existing connection
- **WHEN** a manager saves an accessible GitHub repository and valid board, with explicit upgrade confirmation for an existing manual connection
- **THEN** the system records the installation and stable GitHub repository identity, accepts signed App deliveries and preserves the upgraded connection's links and history
- **AND** the UI explains when to retire the existing manual webhook

#### Scenario: Duplicate selection or access changed before save
- **WHEN** a duplicate or cross-workspace App binding conflicts, the target board is inaccessible, or GitHub installation access or the manager's GitHub repository administration permission is removed between list and save
- **THEN** the server returns a safe conflict or authorization problem without exposing another workspace or partially changing the connection

### Requirement: Production App webhooks require a valid HTTPS configuration and signature

The system SHALL expose a dedicated App webhook on its configured production HTTPS origin and verify the GitHub signature over the exact raw request bytes before parsing or routing. A supported repository event SHALL be ingested only for an active App binding matching both installation and repository identities.

#### Scenario: Authentic deliverable event
- **WHEN** GitHub sends a valid subscribed delivery for an active binding
- **THEN** the event reaches the existing Git/CI processing and authenticated redelivery does not duplicate its effects

#### Scenario: Forged, unrelated or malformed delivery
- **WHEN** signature validation fails, the body exceeds its limit, headers are invalid, or the validated payload cannot be routed to an active binding
- **THEN** no unrelated repository gets data or health updates and no alternate secret or ingress mode is tried
- **AND** invalid requests receive a bounded safe failure and valid unbound events are ignored without revealing binding state

#### Scenario: HTTPS configuration is incomplete
- **WHEN** App onboarding is enabled without valid production webhook or callback configuration
- **THEN** deployment validation fails closed and the UI does not advertise App onboarding in an invalid environment

### Requirement: Installation access changes invalidate affected bindings

The system SHALL process authenticated suspension, removal, deletion and repository-access changes. Lost access SHALL block affected App ingestion and new Draft PR writes. Restoring access SHALL require current GitHub verification and SHALL leave draft opt-in off if access was lost.

#### Scenario: GitHub removes access to a connected repository
- **WHEN** a verified lifecycle event removes repository or installation access
- **THEN** the affected connection becomes unavailable, outstanding previews cannot authorize new writes and manual connections are unaffected

#### Scenario: Stale event or GitHub outage during recovery
- **WHEN** GitHub reports a reinstatement but current access cannot be verified
- **THEN** the affected binding stays unavailable and the UI offers recovery when verification is possible

### Requirement: App rollback distinguishes local shutdown from permission removal

The system SHALL disable the binding locally and SHALL report residual GitHub access until repository removal is verified. Webhook diagnostics SHALL exclude signatures, credentials and raw payloads.

#### Scenario: Access cannot be verified during rollback
- **WHEN** a manager starts rollback and GitHub is unreachable or still grants access
- **THEN** the App route and new writes stop, cached binding tokens are evicted and the manager sees a persistent removal warning even after manual webhook verification

#### Scenario: Verified manual delivery resumes before GitHub removal
- **WHEN** the manager verifies a fresh manual webhook while App removal is pending
- **THEN** valid manual deliveries resume, the App route stays disabled and the residual-access warning remains visible

#### Scenario: Removal is verified
- **WHEN** authoritative evidence confirms removal for the exact installation and repository
- **THEN** the warning clears without affecting other repositories or enabling draft creation

#### Scenario: Delivery signature fails verification
- **WHEN** a webhook fails signature verification
- **THEN** a correlated rejection is recorded without logging the signature or body
