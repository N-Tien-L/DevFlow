## ADDED Requirements

### Requirement: Transport classification and provenance
All 23 types in design Appendix C SHALL have one declared pattern and an allowed producer and consumer set. Distributed records SHALL carry an immutable event identity, schema version, tenant, aggregate, correlation, time and minimal payload.

#### Scenario: Valid routing
- **WHEN** the catalog is checked against the running contracts
- **THEN** five scoped decisions, four disabled lifecycle types, one GitCI-local type and thirteen distributed types are accounted for with no unclassified event

#### Scenario: Invalid replay
- **WHEN** a deferred cleanup event, unknown version, wrong producer or mismatched tenant arrives
- **THEN** the consumer rejects or quarantines it without applying business effects or exposing raw payloads

#### Scenario: Missing decision
- **WHEN** the owner cannot confirm membership, task scope or log access
- **THEN** the caller withholds the action and does not infer approval from delivery

### Requirement: Commit and publish to every required destination
Every distributed state-changing producer SHALL record durable intent with its business change and retain it through confirmed routing to each required recipient. The isolated offline fixture job initializes data outside the business event stream. No public or internal business request SHALL be able to opt out of publication.

#### Scenario: Producer interrupted
- **WHEN** Board task writes, GitCI links including late failed-task links, or AI results commit immediately before process death
- **THEN** restart delivers every required event with the original ID and a rolled-back write produces none

#### Scenario: Missing binding
- **WHEN** one recipient confirms while a second is unroutable, times out or rejects delivery
- **THEN** the second remains pending, the parent is incomplete and restoring the binding completes delivery without repeating visible effects

#### Scenario: Lost confirmation
- **WHEN** a publisher dies after delivery but before recording confirmation
- **THEN** the lease is recovered and the same logical delivery can be retried without loss

### Requirement: Ordered consumption and controlled replay
A durable stream SHALL have a gap-detectable order per producer, tenant, aggregate and destination. Consumers SHALL acknowledge only after committing a deduplicated effect, job or recoverable parked record.

#### Scenario: Duplicate delivery
- **WHEN** the consumer dies after local commit before acknowledging and receives the same ID twice more
- **THEN** the visible result and downstream intents exist once

#### Scenario: Out of order
- **WHEN** a later sequence arrives first and an older PR-open arrives after merge
- **THEN** the gap is held for reconciliation, contiguous records drain once and neither merged nor manual progress regresses

#### Scenario: Poison or outage
- **WHEN** transient retries exhaust or the message is invalid
- **THEN** operators can see a quarantined or pending record with reason and lag, unauthorized replay is denied and audited authorized replay preserves identity and order

### Requirement: One CI notification per eligible recipient and logical failure
The failed-task and summary paths SHALL converge by recipient, pipeline and task independently of transport IDs. AI SHALL protect excerpts and recover uncertain provider work.

#### Scenario: Both arrival orders
- **WHEN** a signed failed workflow and its summary are delivered in either order including duplicates
- **THEN** each eligible recipient sees one CI failure item with the stored summary when available and no duplicate delivery on enrichment

#### Scenario: Summary without a task ID
- **WHEN** a summary with a null relatedTaskId arrives before, during or after GitCI links the same internal pipeline UUID to a task in that workspace
- **THEN** the summary alone creates no recipient, the matched item shows the sanitized summary on web and Expo, and replay preserves the item ID and read state without another alert

#### Scenario: Wrong run or workspace
- **WHEN** a summary has the same external run number but another internal attempt UUID or workspace
- **THEN** it cannot enrich the original item or reveal another tenant's text

#### Scenario: Provider failure
- **WHEN** a job times out after a potentially billable call or its scoped excerpt expires
- **THEN** the attempt is reconciled before paid retry, expired data is withheld and the inbox remains usable without a fabricated summary

#### Scenario: Partial fanout or unresolved link
- **WHEN** a task link arrives late or one recipient lookup fails while another succeeds
- **THEN** pending work is recoverable, no foreign recipient is guessed and replay does not duplicate the successful delivery

#### Scenario: Authorization lost
- **WHEN** a member loses access before delivery
- **THEN** the item, log and push are withheld from that user

### Requirement: Lossy refresh hints
Only non-authoritative refresh hints MAY be lost. Clients SHALL recover state by authorized reads.

#### Scenario: Reconnect
- **WHEN** a client reconnects after missing activity hints
- **THEN** a refetch shows current authorized state without another domain transition

#### Scenario: Gap with lost access
- **WHEN** a refetch follows membership loss
- **THEN** the client clears inaccessible data and receives no protected state
