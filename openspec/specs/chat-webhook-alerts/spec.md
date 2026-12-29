# chat-webhook-alerts Specification

## Purpose

Let a workspace push CI failure, pull request and deadline risk alerts into its team chat channels on Slack, Discord
or Teams, so the whole team sees an incident without opening DevFlow, while the webhook credential stays secret and an
untrusted URL can never make the server call an internal address.

## Requirements

### Requirement: Workspace-scoped webhook administration

The system SHALL expose `GET` and `POST /api/v1/workspaces/{workspaceId}/webhooks`, `PUT` and `DELETE
/api/v1/workspaces/{workspaceId}/webhooks/{webhookId}`, and `POST
/api/v1/workspaces/{workspaceId}/webhooks/{webhookId}/test`. A destination SHALL carry a label, a platform
(`SLACK`, `DISCORD`, `TEAMS`), an enabled flag, and a set of subscribed event families. Only `OWNER` and `ADMIN`
members of that workspace SHALL succeed; the list SHALL contain that workspace's destinations only.

#### Scenario: Admin manages destinations
- **WHEN** an OWNER or ADMIN lists, creates, updates, disables and deletes webhooks on their workspace
- **THEN** every call succeeds, a create answers 201 and the list reflects the change on the next read

#### Scenario: Member without the manager role
- **WHEN** a plain MEMBER or a signed-in non-member calls any of these endpoints
- **THEN** no destination is read, created, changed, deleted or tested, and the response is a 404 ProblemDetail
  (`WORKSPACE_NOT_FOUND`) for a non-member and a 403 ProblemDetail (`WORKSPACE_ADMIN_REQUIRED`) for a MEMBER

#### Scenario: Webhook of another workspace
- **WHEN** an admin of workspace A addresses a webhook id that belongs to workspace B
- **THEN** the response is a 404 ProblemDetail and workspace B's destination is unchanged

#### Scenario: Malformed request
- **WHEN** a request omits a required field, includes an unknown field, uses an unknown platform or event family, sends
  an over-long label or exceeds the per-workspace destination cap
- **THEN** the response is a 400 ProblemDetail naming the rejected field and nothing is persisted

#### Scenario: Abuse and unauthenticated access
- **WHEN** the actor exceeds the workspace webhook management quota, or no session is presented
- **THEN** the response is 429 with a `Retry-After` hint, or 401, and no upstream call is made

### Requirement: Webhook URL is the secret

The destination URL SHALL be stored encrypted and SHALL NEVER be returned in plaintext by any response, template, log
line or metric label. Every read SHALL return a masked display value that reveals the provider host and at most the
last four characters of the path. An update that omits the URL SHALL keep the stored credential unchanged.

#### Scenario: Credential never leaves the server
- **WHEN** an admin lists destinations or reopens the settings screen
- **THEN** each item shows a masked value such as `https://hooks.slack.com/services/…/****abcd` and the stored
  ciphertext is not reversible from anything the client received

#### Scenario: Metadata-only update
- **WHEN** an admin renames a destination or toggles events and enabled without supplying the URL
- **THEN** delivery keeps working against the previously stored URL and the credential is not re-validated or reset

#### Scenario: Storage key unavailable
- **WHEN** the deployment has no valid encryption key configured
- **THEN** creating or replacing a destination fails closed with HTTP 503 `WEBHOOK_SECRET_STORAGE_UNAVAILABLE` instead
  of storing plaintext, existing destinations are neither decrypted nor delivered, and list reads continue serving the
  stored masked URL

### Requirement: Unsafe URLs are rejected at admission and connect time

Before storage and again at connect time, the system SHALL validate the URL and reject with HTTP 400 every URL that is
not HTTPS on port 443, carries user-info, a fragment, or control characters, exceeds the length cap, fails DNS
resolution, or resolves to any private, loopback, link-local, CGNAT, unique-local, multicast, unspecified, or
cloud-metadata address. Delivery SHALL pin the validated DNS address and SHALL never follow 3xx redirects.

#### Scenario: Internal target
- **WHEN** an admin submits `https://localhost/…`, `https://127.0.0.1/…`, `https://10.0.0.5/…`,
  `https://169.254.169.254/latest/meta-data/…`, an IPv6 loopback or an IPv6 unique-local address
- **THEN** the response is 400 with `WEBHOOK_TARGET_BLOCKED`, no destination is stored and no request leaves the server

#### Scenario: Plain HTTP, DNS rebinding, or a redirecting endpoint
- **WHEN** an admin submits an `http://` URL, a URL with embedded credentials or a non-443 port, or a host whose
  endpoint answers with a 3xx redirect
- **THEN** invalid URLs are rejected with 400 before storage, outbound connections pin the validated DNS address
  without re-resolving, and a 3xx response is recorded as failed (`WEBHOOK_REDIRECT_BLOCKED`) without following the
  redirect or retrying

#### Scenario: Revalidation on replace
- **WHEN** an admin replaces a stored URL with a new one that fails validation
- **THEN** the previously stored destination and its delivered history stay intact

### Requirement: Strict configurable platform host allow-list

Admission and delivery SHALL enforce a platform host allow-list enabled by default via configuration (never hard-coded
patterns), shipping Slack, Discord, and all three Teams host families as configurable defaults extensible without a
release. Rejections SHALL return HTTP 400 naming only the selected platform without disclosing the allowed host list.

#### Scenario: Disallowed platform host without allow-list disclosure
- **WHEN** the strict host allow-list is enabled (default) and an admin submits a public HTTPS URL whose host does not
  match the configured allow-list for the selected platform
- **THEN** the response is 400 naming the selected platform without listing the allowed host patterns, and no
  destination is stored

#### Scenario: Operator extends Teams host patterns in configuration
- **WHEN** an operator adds an additional Teams host pattern via deployment configuration without changing code and an
  admin registers a Teams URL matching that pattern that resolves to public addresses
- **THEN** admission accepts the destination without requiring a new release

#### Scenario: Operator disables host allow-list explicitly
- **WHEN** an operator sets `host-allow-list-enabled=false` (documented security downgrade)
- **THEN** public HTTPS URLs on port 443 are permitted while all non-public IP, DNS pinning, and redirect rules remain
  enforced

### Requirement: Provider-correct message formatting

Each delivery SHALL render the event into the platform's own native structure: Slack Block Kit blocks, Discord embeds
or a Teams MessageCard. Each message SHALL name the workspace, event family, task title, a stable task identifier, the
repository or pull request link when the event carries one, a reason or summary, and a DevFlow link.

#### Scenario: No secrets or private content
- **WHEN** any event family renders for any platform
- **THEN** the message contains no webhook URL, token, raw CI log, comment body or user email address

#### Scenario: CI failure arrives in each platform
- **WHEN** a CI pipeline linked to a task fails and three destinations, one per platform, are enabled
- **THEN** each destination receives exactly one message in its own schema carrying the task identifier, the repository
  and a DevFlow link, and a receiving platform accepts the payload without a schema error

#### Scenario: Hostile task text
- **WHEN** a task title or PR title contains markup, a chat mention sequence such as `@channel`, or an over-long value
- **THEN** the rendered message neutralises the mention, truncates the value to a bounded length and remains valid
  provider JSON

#### Scenario: Unrenderable event
- **WHEN** the event no longer resolves to an accessible task or board
- **THEN** no message is sent and the attempt is recorded as skipped, not as a provider failure

### Requirement: Subscribed event families

A destination SHALL receive only the families it subscribes to, from this closed set: CI failure (`ci.task_failed`),
pull request opened (`git.pr_opened`), pull request merged (`git.pr_merged`) and deadline risk
(`risk.deadline_flagged`). The scope of "PR update" SHALL be exactly the opened and merged transitions; PR edits, review
changes and other non-transition updates are out of scope. Webhook delivery SHALL NOT depend on or modify any user's
notification preferences, mutes or email settings.

#### Scenario: Family not subscribed
- **WHEN** a destination subscribes to CI failure only and a pull request merges
- **THEN** that destination receives no message for the merge and no delivery row is created for it

#### Scenario: Non-transition PR update
- **WHEN** a linked pull request is edited, reopened, closed without merging or synchronised with new commits
- **THEN** no chat webhook message is produced for it

#### Scenario: Member mutes or opts out
- **WHEN** an individual member mutes a board, disables a category or turns off email
- **THEN** an enabled workspace destination still receives the matching alert, and no user's preference changes

#### Scenario: Disabled destination
- **WHEN** an admin disables a destination that still has queued attempts
- **THEN** those attempts stop being delivered, queued work is cancelled rather than retried, and re-enabling does not
  replay the cancelled messages

### Requirement: Test message

`POST …/webhooks/{webhookId}/test` SHALL send one clearly marked sample message to the stored URL using the same
validation, rendering and transport path as a real alert, and SHALL NOT require a business event.

#### Scenario: Successful test
- **WHEN** an admin presses Test on a valid, enabled-or-disabled destination whose endpoint accepts the payload
- **THEN** the endpoint receives one sample message marked as a DevFlow test and the response reports success

#### Scenario: Test against a failing endpoint
- **WHEN** the endpoint answers with an error status, times out or is unreachable
- **THEN** the response reports that attempt's outcome with the destination's current breaker state, and the failure
  never surfaces as an unhandled server error

#### Scenario: Test flood
- **WHEN** an admin triggers Test more often than the test quota allows
- **THEN** the response is 429 with `Retry-After` and no upstream request is made

### Requirement: Durable, isolated delivery

Delivery SHALL run asynchronously from a durable queue committed with the triggering event's handling, SHALL NOT block
or fail the business transaction that produced the event, and SHALL isolate each destination from the others and from
the inbox and email channels.

#### Scenario: Endpoint is down during an event
- **WHEN** a CI failure occurs while every destination endpoint is unreachable
- **THEN** the CI failure still persists, the inbox entry is still created and the publishing request or worker
  completes without waiting on the destination

#### Scenario: One destination fails, another succeeds
- **WHEN** a workspace has two destinations and only the first is down
- **THEN** the second receives its message for the same event and the first accumulates only its own failed attempts

#### Scenario: Worker stops mid-attempt
- **WHEN** the process dies after claiming work but before recording an outcome
- **THEN** the claim expires and the work becomes claimable again without sending a duplicate for an attempt that was
  already recorded as finished

### Requirement: Bounded retry and per-destination circuit breaker

A destination whose attempts fail transiently SHALL be retried with exponential backoff and jitter up to a bounded
attempt count, after which the attempt becomes terminally failed. A circuit breaker tracked per destination SHALL open
after repeated failures, refuse further calls while open, and permit a single probe in the half-open state. A rejected
call SHALL leave the work queued for a later attempt rather than consuming the attempt budget.

#### Scenario: Transient failures then recovery
- **WHEN** an endpoint fails with 5xx or a timeout for several attempts and then starts accepting messages
- **THEN** retries back off with growing, jittered delays and a later attempt succeeds without operator action

#### Scenario: Breaker opens
- **WHEN** one destination keeps failing past the configured threshold while other destinations stay healthy
- **THEN** that destination's breaker reports open, its attempts are recorded with a distinct breaker-open outcome and
  reach no upstream call, and the other destinations keep delivering

#### Scenario: Attempt budget exhausted
- **WHEN** a destination fails more times than the configured maximum attempts
- **THEN** the attempt is recorded terminally failed, no further automatic retry is scheduled, and the failure is
  observable as a count and a log line

#### Scenario: Permanent rejection
- **WHEN** the endpoint answers with a client error that a retry cannot fix, such as 404 or 410 for a removed webhook
- **THEN** the attempt is recorded terminally failed without further retries and without touching other destinations

### Requirement: Observability without disclosure

The system SHALL record bounded-cardinality metrics (delivery counts, attempt latency, admission rejections, and
open-breaker count) without unbounded destination identifiers as metric tags. Admin read/test responses and structured
logs SHALL expose each destination's breaker state, outcome, attempt number, event family and correlation id. Logs,
metrics and ProblemDetail bodies SHALL NOT contain the webhook URL, path, ciphertext, message body or task title.

#### Scenario: Investigating a failing destination
- **WHEN** an operator inspects metrics, admin responses and logs for a destination that keeps failing
- **THEN** metrics show bounded delivery counts, outcomes, latency and open-breaker counts, the admin API and structured
  logs identify the destination's breaker state and correlate by correlation id, and neither metrics nor logs expose the
  URL or any message content

#### Scenario: Failure response body
- **WHEN** a client causes a delivery or validation error
- **THEN** the ProblemDetail carries a stable code and a generic detail, and no URL fragment, upstream status text or
  stack trace

### Requirement: Lifecycle and retention

Webhook destinations and delivery work SHALL be removed when their workspace is deleted, in the same deletion flow
other modules use, and terminal delivery work SHALL be purged after a bounded retention window. Removing a user SHALL
not remove workspace destinations.

#### Scenario: Workspace deletion
- **WHEN** a workspace is deleted and its rows are cleaned up
- **THEN** its destinations and their queued and historical delivery work are gone, and no delivery is attempted
  afterwards

#### Scenario: Retention sweep
- **WHEN** terminal delivery rows are older than the retention window
- **THEN** a scheduled sweep removes them in bounded batches without deleting rows still awaiting an attempt

#### Scenario: Account erasure
- **WHEN** one member erases their account while the workspace survives
- **THEN** the workspace's destinations and queued alerts remain intact
