# board-custom-fields-and-export Specification

## Purpose

Adds admin-defined typed custom fields (`TEXT`, `NUMBER`, `SELECT`, `DATE`) for board tasks with strict server-side type validation, plus formula-safe CSV and printable PDF exports of board tasks and progress metrics.

## Requirements

### Requirement: Workspace admins manage typed board custom field definitions
Workspace `ADMIN` and `OWNER` roles SHALL create, update, and delete up to 20 custom field definitions per board (`TEXT`, `NUMBER`, `SELECT`, `DATE`) via `/api/v1/boards/{boardId}/custom-fields`, while all board members SHALL list definitions. Field names SHALL be unique case-insensitively per board, `SELECT` fields SHALL define 1 to 30 unique non-blank options, and non-admin writes SHALL return `403`.

#### Scenario: Admin defines Text, Number, Select, and Date fields on an active board
- **WHEN** a workspace admin creates four custom fields (`TEXT`, `NUMBER`, `SELECT` with options, and `DATE`) and lists board custom fields
- **THEN** all four definitions persist in order, keep names/options as typed, and are visible to every board member

#### Scenario: Non-admin write, duplicate name, empty select options, cap, or foreign board is rejected
- **WHEN** a regular `MEMBER` mutates definitions, an admin creates a duplicate name, omits `SELECT` options, exceeds 20 fields, targets an archived board, or accesses a foreign workspace
- **THEN** the API returns safe RFC 7807 `ProblemDetail` (`403`, `400`, `409`, or generic `404`) without mutating definitions

### Requirement: Task custom field values are strictly validated against field definitions
Board members SHALL read and update task custom field values via `GET` and `PUT /api/v1/tasks/{taskId}/custom-fields`. The backend SHALL enforce exact type matching (`TEXT` max 500 chars, stored as typed, finite `NUMBER`, configured `SELECT` option, ISO `DATE` year `1..9999`), enforce `required` fields on non-null validation, reject foreign field IDs, and emit STOMP `CARD_UPDATED` frames.

#### Scenario: Updating valid typed custom field values persists and reloads cleanly
- **WHEN** a member saves valid `TEXT`, `NUMBER`, `SELECT`, and `DATE` values on an active task and reloads task detail
- **THEN** the API persists all typed values, increments audit/STOMP updates, and returns the exact stored values

#### Scenario: Mismatched type, unknown select option, bad date, or foreign field ID is rejected
- **WHEN** a caller submits a string for a `NUMBER` field, an unlisted `SELECT` option, an invalid ISO date, clears a `required` field, references another board's field ID, or targets an archived task
- **THEN** the API returns `400`, `409`, or generic `404` with safe `ProblemDetail` and leaves existing values unchanged

### Requirement: Members export board tasks and progress as formula-safe CSV
Board members SHALL download `GET /api/v1/boards/{boardId}/export/csv` returning `text/csv; charset=UTF-8` (with UTF-8 BOM and `X-Content-Type-Options: nosniff`) containing board progress metrics, active tasks, and custom field columns. Every cell SHALL be RFC 4180 encoded and neutralized against spreadsheet formula injection (`=`, `+`, `-`, `@`, `\t`, `\r`), strictly outside the read-only DB transaction.

#### Scenario: CSV export neutralizes spreadsheet formulas and encodes special characters safely
- **WHEN** a board contains tasks and custom fields whose text begins with `=HYPERLINK(...)`, `+1+1`, `-2`, `@SUM`, or contains quotes/commas/newlines and a member exports CSV
- **THEN** the response returns `200 text/csv`, properly quotes fields, prefixes dangerous leading characters to prevent formula execution, and includes progress summary and custom field values

#### Scenario: Foreign board export or rate limit breach is rejected
- **WHEN** a non-member requests CSV export or a member exceeds the export/analytics rate limit
- **THEN** the API returns generic `404` or `429` with `Retry-After` and safe `ProblemDetail`

### Requirement: Members export board tasks and progress as sanitized PDF
Board members SHALL download `GET /api/v1/boards/{boardId}/export/pdf` returning a valid `application/pdf` document (`%PDF-` header, `Content-Disposition: attachment`, `X-Content-Type-Options: nosniff`) summarizing board progress metrics, column breakdown, task rows, and custom field values. Rendering SHALL sanitize control characters, enforce row/size caps, run outside the DB transaction, and honor rate limits.

#### Scenario: PDF export generates a valid readable report for an active board
- **WHEN** a member clicks Export PDF on a board with tasks, progress stats, and custom fields
- **THEN** the API returns `200 application/pdf` with valid PDF structure containing the board name, progress metrics, and sanitized task table

#### Scenario: Foreign board PDF export, invalid params, or rate limit is rejected
- **WHEN** an unauthorized user requests PDF export, passes invalid query parameters (`days` outside `7..90`), or exceeds the rate limit
- **THEN** the API returns generic `404`, `400`, or `429` with `Retry-After` and safe `ProblemDetail`
