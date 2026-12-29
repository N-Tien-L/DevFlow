# ci-failure-clustering Specification

## Purpose

Help workspace members prioritize recurring CI failures without exposing log content or requiring an online AI service.

## Requirements

### Requirement: Automatic and explicit grouping
The system SHALL process committed, readable failures asynchronously and count each failure once within its workspace and repository.

#### Scenario: Replay races with manual submission
- **WHEN** the same failure arrives through automatic delivery and two authorized submissions
- **THEN** only one membership is stored and its occurrence time is unchanged by retries

#### Scenario: Missing evidence
- **WHEN** an unassigned failure has expired or lacks a usable signature
- **THEN** it remains ungrouped and no generic empty group is created

### Requirement: Similarity and stable fallback
The system SHALL group comparable sanitized signatures and top frames by cosine similarity when configured, and SHALL use deterministic normalized trace matching when embeddings or vector search are unavailable.

#### Scenario: Comparable embeddings
- **WHEN** two failures in one repository meet the configured threshold using the same model
- **THEN** the later match joins the best eligible group and reports its measured similarity

#### Scenario: Threshold and model isolation
- **WHEN** different normalized traces score below threshold or use incompatible models
- **THEN** they do not merge on vector similarity

#### Scenario: Offline or degraded operation
- **WHEN** a key is absent, a provider fails or vector support is unavailable and only paths or line numbers differ
- **THEN** repeated runs resolve to the same group across restarts and hash matches expose no invented cosine score

### Requirement: Authorized cluster browsing
Members SHALL be able to browse paginated groups, counts, most recent occurrence, match method and related attempts. Responses SHALL exclude logs, embeddings, hashes and credentials.

#### Scenario: Triage repeated failures
- **WHEN** a member opens the cluster list for a repository
- **THEN** groups appear newest first with occurrence count, latest time, nullable similarity and related runs

#### Scenario: Forged scope
- **WHEN** an outsider reads a list or submits a failure belonging to another repository
- **THEN** the request discloses no foreign records and triggers no processing

### Requirement: Safe operations
The system SHALL report committed new groups and fallback outcomes with bounded metrics and correlated diagnostic logs.

#### Scenario: Provider timeout
- **WHEN** the provider exceeds its deadline
- **THEN** the fallback reason is observable without exposing the request or response body
