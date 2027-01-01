# Spec Delta

## ADDED Requirements

### Requirement: lookupTaskFailure returns the evidence of the attempt

When unexpired evidence of that exact attempt is stored, `lookupTaskFailure` SHALL add it after the summary, or return it alone when there is
no summary. Each value SHALL be on one line and marked as data from a log.

#### Scenario: Summary and evidence

- **WHEN** the newest linked failed attempt has a stored summary and evidence
- **THEN** the tool returns the summary, then the errors, failed tests and their places, and states that DevFlow did not
  read the diff or the source code

#### Scenario: Evidence without a summary

- **WHEN** the attempt has evidence but no stored summary, for example because the AI provider is down
- **THEN** the tool returns the evidence and states that no summary exists yet

#### Scenario: Evidence cannot be read

- **WHEN** the read of the evidence fails
- **THEN** the tool answers as if there was none

## MODIFIED Requirements

### Requirement: lookupTaskFailure distinguishes transient and terminal missing summaries

When the newest linked failed CI attempt has a stored summary, `lookupTaskFailure` SHALL return that stored summary
even if the raw log later expired. When no stored summary exists for that exact internal attempt, `lookupTaskFailure`
SHALL classify the missing state from the attempt's aggregate failure log status (`workflow-run`) and return
`NOT_FOUND` stating whether the caller should retry or whether a summary will never appear.

#### Scenario: Raw log is still being fetched or retried

- **WHEN** the newest linked failed attempt has no stored summary and its log status is `PENDING`, `FETCHING` or
  `RETRY_WAIT`
- **THEN** the tool returns `NOT_FOUND` stating that the failure log is still being processed and the caller should
  retry shortly

#### Scenario: Raw log is ready and awaiting summarization

- **WHEN** the newest linked failed attempt has no stored summary and no evidence, and its log status is `READY`
- **THEN** the tool returns `NOT_FOUND` stating that the failure is being summarized and the caller should retry shortly

#### Scenario: Log capture ended in a terminal state

- **WHEN** the newest linked failed attempt has no stored summary and its log status is `FAILED`, `PERMISSION_DENIED`,
  `UNAVAILABLE`, `EXPIRED`, `LEGACY`, or has no aggregate failure row
- **THEN** the tool returns `NOT_FOUND` naming the terminal reason and stating that a summary will not appear

#### Scenario: Stored summary stays readable after raw log expiry

- **WHEN** the newest linked failed attempt already has a stored summary and its raw log later transitioned to
  `EXPIRED`
- **THEN** `lookupTaskFailure` returns the stored summary rather than reporting an expired log error
