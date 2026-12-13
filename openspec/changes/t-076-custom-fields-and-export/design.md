# Design

## Context

See `proposal.md` for motivation. DevFlow's Board module already computes board progress (`BoardAnalyticsService`), lists active tasks with labels/estimation/checklist/attachments, enforces `ADMIN`/`OWNER` workspace role checks via `AuthApi` / `WorkspaceMembershipPermissionService`, and protects analytics queries with `BoardAnalyticsRateLimiter` and 5s read-only transactions. This change adds strongly typed per-board custom fields and hardened CSV/PDF exports cleanly inside `board-impl` + `board-api` + `frontend`.

## Goals / Non-Goals

**Goals:**
- Store typed custom field values in strongly typed columns (`text_value`, `number_value`, `select_value`, `date_value`) with database-level check constraints so invalid mixed types cannot exist in PostgreSQL.
- Neutralize CSV/Excel formula injection (OWASP CSV injection defense) and control-character/PDF-syntax edge cases deterministically with dedicated unit & integration tests.
- Load export snapshots inside a bounded 5s read-only transaction (with membership verified first) and render CSV/PDF bytes strictly **outside** the transaction so DB connections are never held during document generation (T-050 virtual-thread safe).

**Non-Goals:**
- User-defined formula/computed custom fields, file-type custom fields, or custom field indexing across global workspace search.
- Asynchronous background export jobs or emailed export links (synchronous bounded streaming covers up to 5,000 tasks in milliseconds).

## Decisions

### D1. Custom field definitions and typed value storage

Add two Board-owned tables:
1. `board_custom_fields (id UUID PRIMARY KEY, board_id UUID NOT NULL REFERENCES boards(id) ON DELETE CASCADE, name VARCHAR(80) NOT NULL, field_type VARCHAR(16) NOT NULL, options_json TEXT NULL, required BOOLEAN NOT NULL DEFAULT FALSE, position INTEGER NOT NULL DEFAULT 0, created_by UUID NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP)`:
   - `CHECK (field_type IN ('TEXT', 'NUMBER', 'SELECT', 'DATE'))`, `CHECK (length(btrim(name)) > 0)`.
   - Case-insensitive unique name index `uq_board_custom_fields_board_name ON board_custom_fields (board_id, lower(name))`.
   - Cap: max 20 fields per board. Changing `field_type` after creation is rejected (`409 FIELD_TYPE_IMMUTABLE`) to prevent corrupting stored values; updating `SELECT` options cleans or rejects removed-option conflicts cleanly (or keeps historical values readable while validating new writes against active options — let's validate new writes against active options and allow removing an option cleanly without crashing reads!).
2. `task_custom_field_values (id UUID PRIMARY KEY, task_id UUID NOT NULL REFERENCES tasks(id) ON DELETE CASCADE, field_id UUID NOT NULL REFERENCES board_custom_fields(id) ON DELETE CASCADE, text_value VARCHAR(500) NULL, number_value NUMERIC(18, 4) NULL, select_value VARCHAR(100) NULL, date_value DATE NULL, updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, CONSTRAINT uq_task_custom_field_value UNIQUE (task_id, field_id))`:
   - Strict type validation in `BoardCustomFieldService.putTaskValues`:
     - `TEXT`: string only, Jsoup-sanitized plain text, trimmed max 500 chars.
     - `NUMBER`: JSON numeric value only (strict Jackson deserializer rejecting strings/booleans/NaN/Infinity), finite `BigDecimal` within `[-999999999999.9999, 999999999999.9999]`.
     - `SELECT`: string matching one of the field's configured options exactly.
     - `DATE`: strict ISO `YYYY-MM-DD` string with year `1..9999` (rejecting numeric/array coercion).
     - `null` value deletes the row unless `field.isRequired()` (which rejects clearing with `400 CUSTOM_FIELD_REQUIRED`).
     - Any `fieldId` not belonging to the task's board returns `404` or `400 INVALID_CUSTOM_FIELD` (never leaking foreign board field IDs!).

### D2. Hardened CSV & PDF export pipeline

- **Snapshot loading (`BoardExportService`):**
  1. Authenticate caller, verify workspace membership BEFORE opening DB transaction (generic `404` for non-members/foreign boards), validate `days` (`7..90`, default `14`), and enforce `BoardAnalyticsRateLimiter` (`429` + `Retry-After`).
  2. Inside a single read-only 5s `TransactionTemplate`: load board metadata, columns, active tasks (up to `MAX_EXPORT_TASKS = 5_000`, ordered by column position then task position), custom field definitions & values (batch query, zero N+1), labels, and board progress aggregates (`BoardAnalyticsService` read helper).
  3. **Outside the DB transaction:** batch-resolve assignee names via `AuthApi.findUsers(...)` (single query, zero N+1) and render bytes in memory.
- **CSV sanitization (`CsvExportSanitizer`):**
  - Prepend UTF-8 BOM (`\uFEFF`) so Excel renders Vietnamese diacritics cleanly.
  - Strip NUL (`\0`) and normalize `\r\n`/`\r` inside cell text; detect formula-injection prefixes on BOTH raw leading char and whitespace-trimmed leading char (`=`, `+`, `-`, `@`, `\t`, `\r`, or Unicode tab/newline trickery) — prefix neutralized cells with `'` and apply strict RFC 4180 double-quote escaping.
  - Sanitize `Content-Disposition` filename slug to `[a-zA-Z0-9_-]` (fallback `board`).
- **PDF generation (`BoardPdfExporter`):**
  - Add lightweight `com.github.librepdf:openpdf:2.0.3` to `backend/board-impl/build.gradle.kts` (pure Java, zero native/network dependencies, virtual-thread safe).
  - Strip non-printable control chars, render clean A4/Landscape structured report: Board Header & Export Timestamp, Progress KPI Summary (total/done/in-progress/overdue/completion rate), Column Breakdown table, and Task + Custom Fields table with wrapped cells and page numbering. Use built-in Unicode-capable or ASCII-safe/embedded font handling cleanly tested to verify non-empty valid `%PDF-` output and readable extracted text!

### D3. Schema, GDPR, Security, Observability, Resilience

- **Flyway migration (next free number, append-only, Board-owned):** adds `board_custom_fields` and `task_custom_field_values` with `@ColumnDefault` H2/PostgreSQL parity. Zero hardcoded version numbers.
- **GDPR (`AccountCleanupProcessor`):** `USER` deletion anonymizes `board_custom_fields.created_by` to `DeletedUser.ID`; `WORKSPACE` deletion cascades cleanly (plus explicit cleanup in `BoardManagementService.deleteBoard` for H2 parity).
- **Security:** `ADMIN`/`OWNER` check (`403` for `MEMBER`, generic `404` for outsiders) on field definition CRUD; strict Jackson deserializers in `BoardJacksonConfiguration` (`:board-api` stays Jackson-free); `TaskRequestSizeLimitFilter` coverage on `POST`/`PATCH /boards/{id}/custom-fields` and `PUT /tasks/{id}/custom-fields`; `TaskMutationRequestGuard` on writes and `BoardAnalyticsRateLimiter` on exports (`429` + `Retry-After`); `X-Content-Type-Options: nosniff` on downloads; zero PII/task titles in logs.
- **Observability:** Micrometer counters `devflow.board.custom_fields{action,outcome}` and `devflow.board.exports{format,outcome}` + export render timer.
- **Resilience:** Bounded 5s read / 6s write TX timeouts, 5,000-task export cap, rendering strictly outside DB TX, T-050 virtual-thread safe.

### D4. Frontend Architecture

- `BoardCustomFieldsModal.tsx`: Accessible modal launched from Board header / settings for `ADMIN`/`OWNER` to create/edit/delete `TEXT`, `NUMBER`, `SELECT` (add/remove options), and `DATE` fields (members see read-only list).
- `TaskCustomFieldsSection.tsx`: Embedded in `TaskDetailModal.tsx` rendering typed inputs (text input, numeric input, select dropdown, date picker) with inline Vietnamese validation, `AbortController` / `taskId`-switch guards, and STOMP refresh compatibility.
- `BoardExportMenu.tsx`: Compact export dropdown in `BoardPage` top bar ("Xuất CSV" / "Xuất PDF") using authenticated `fetch` with JWT header -> `Blob` download (`URL.createObjectURL` + immediate cleanup revoke), busy spinner, and localized Vietnamese error notice (never opening an unauthenticated direct link that drops the JWT!).

## Risks / Trade-offs

- **Vietnamese diacritics in PDF fonts** -> OpenPDF's default Type-1 Helvetica covers WinAnsi (Latin-1) only; bundle or load a compact Unicode TTF font (or verify Liberation/DejaVu/Noto subset on classpath) with graceful fallback so Vietnamese board/task titles render crisply without garbled glyphs.
- **Large CSV/PDF exports** -> Cap at 5,000 tasks and render strictly outside the read-only DB transaction to prevent memory spikes or Hikari pool starvation.

## Migration Plan

Apply append-only Flyway migration adding `board_custom_fields` and `task_custom_field_values`, deploy backend, then deploy frontend custom field controls and export menu. Rollback leaves additive tables unused without impacting existing features.
