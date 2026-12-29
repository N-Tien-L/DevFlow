# Proposal: T-076 — Lightweight Custom Fields & CSV/PDF Board Export

## Why

Teams frequently need domain-specific metadata on tasks (such as Environment, Release Version, Severity Code, or Target Deploy Date) that does not warrant hardcoding new global columns into DevFlow's core schema. Stakeholders and course advisors also need offline snapshots of board state and progress reports in spreadsheet (CSV) and printable document (PDF) formats without risking spreadsheet formula injection or leaking private workspace data.

## What Changes

- Add board-scoped **Custom Field Definitions** (`board_custom_fields`): `ADMIN`/`OWNER` CRUD supporting four strongly typed primitives (`TEXT`, `NUMBER`, `SELECT`, `DATE`), capped at 20 fields per board with case-insensitive unique names and ordered display positions.
- Add **Task Custom Field Values** (`task_custom_field_values`): `GET /api/v1/tasks/{taskId}/custom-fields` and `PUT /api/v1/tasks/{taskId}/custom-fields` validating every submitted value strictly against its field definition type, option list, bounds, and `required` flag, emitting STOMP `CARD_UPDATED` frames.
- Add **Board & Progress Export** endpoints:
  - `GET /api/v1/boards/{boardId}/export/csv` returning UTF-8 (with BOM) RFC 4180 CSV containing board progress summary, task rows, and custom field columns, strictly sanitized against CSV/spreadsheet formula injection (`=`, `+`, `-`, `@`, `\t`, `\r`).
  - `GET /api/v1/boards/{boardId}/export/pdf` returning a valid, sanitized `application/pdf` board & progress summary report rendered outside the database transaction.
- Add frontend `BoardCustomFieldsModal` (admin field management), `TaskCustomFieldsSection` inside `TaskDetailModal` (typed value editing), and `BoardExportMenu` (authenticated CSV & PDF download with loading and localized error feedback).

## Capabilities

### New Capabilities
- `board-custom-fields-and-export`: Typed per-board custom fields (`TEXT`, `NUMBER`, `SELECT`, `DATE`) with strict value validation and injection-hardened CSV/PDF board and progress exports.

### Modified Capabilities
- None. Existing board, task, and report endpoints remain unchanged and backward-compatible.

## Impact

- **Backend:** `:board-api` (custom field definition & task value DTOs), `:board-impl` (Flyway migration, `BoardCustomFieldEntity`, `TaskCustomFieldValueEntity`, `BoardCustomFieldService`/`Controller`, `BoardExportService`/`Controller`, `CsvExportSanitizer`, `BoardPdfExporter`, OpenPDF dependency in `:board-impl`, `BoardJacksonConfiguration`, `TaskRequestSizeLimitFilter`, `AccountCleanupProcessor` GDPR update), `:app` (H2 + Testcontainers PostgreSQL 17 integration, CSV-injection, and PDF verification tests).
- **Frontend:** `BoardCustomFieldsModal.tsx`, `TaskCustomFieldsSection.tsx`, `BoardExportMenu.tsx`, `TaskDetailModal.tsx`, `BoardPage.tsx`, `boardApi.ts`, `types/board.ts`, and Vitest coverage.
- **Database:** One append-only Board-owned Flyway migration (next free number) adding `board_custom_fields` and `task_custom_field_values`.
