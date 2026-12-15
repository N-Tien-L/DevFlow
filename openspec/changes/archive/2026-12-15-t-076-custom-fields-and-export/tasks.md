# Tasks

## 1. Schema and GDPR persistence

- [x] 1.1 Write Testcontainers PostgreSQL migration tests verifying `board_custom_fields` type/name constraints & case-insensitive unique index, `task_custom_field_values` unique `(task_id, field_id)` constraint, cascade deletes on board/task/field removal, and GDPR cleanup in `AccountCleanupProcessor`.
- [x] 1.2 Add the next free number Flyway migration, `BoardCustomFieldEntity`/`Repository`, `TaskCustomFieldValueEntity`/`Repository` with H2/PostgreSQL parity, and `AccountCleanupProcessor` / `BoardManagementService` updates. Verify Testcontainers migration tests pass.

## 2. Custom fields CRUD and typed value validation API

- [x] 2.1 Write H2 API integration tests covering definition CRUD (`ADMIN`/`OWNER` vs `MEMBER` `403` vs foreign `404`, `TEXT`/`NUMBER`/`SELECT`/`DATE`, 20-field cap, duplicate name `409`, immutable type `409`) and `GET/PUT /tasks/{id}/custom-fields` (strict type mismatch rejection, unlisted `SELECT` option, invalid ISO date, `required` field enforcement, foreign field ID rejection, archived task `409`, STOMP `CARD_UPDATED`, rate limiting `429`).
- [x] 2.2 Implement `:board-api` DTOs, strict Jackson deserializers in `BoardJacksonConfiguration`, `TaskRequestSizeLimitFilter` coverage, `BoardCustomFieldService`, and `BoardCustomFieldController` with Micrometer metrics. Verify backend tests pass.

## 3. Hardened CSV and PDF export API

- [x] 3.1 Write unit tests for `CsvExportSanitizer` (formula-injection prefixes `=`, `+`, `-`, `@`, `\t`, `\r`, leading whitespace + formula, RFC 4180 quotes/newlines/commas, UTF-8 BOM) and `BoardPdfExporter` (valid `%PDF-` structure, control-character sanitization, progress + custom fields text presence).
- [x] 3.2 Write H2/PostgreSQL integration tests covering `GET /boards/{id}/export/csv` and `GET /boards/{id}/export/pdf` (200 headers `Content-Type`, `Content-Disposition`, `X-Content-Type-Options: nosniff`, sanitized task/progress/custom-field output, foreign board `404`, invalid `days` `400`, rate limit `429` + `Retry-After`).
- [x] 3.3 Add OpenPDF dependency to `:board-impl`, implement `CsvExportSanitizer`, `BoardPdfExporter`, `BoardExportService` (rendering outside read-only 5s TX), and `BoardExportController`. Verify backend tests pass.

## 4. Frontend Custom Fields and Export UI

- [x] 4.1 Write Vitest tests covering `boardApi` custom field & Blob export helpers, `BoardCustomFieldsModal` (create/edit/delete `TEXT`/`NUMBER`/`SELECT`/`DATE`, non-admin read-only), `TaskCustomFieldsSection` (typed validation, save, `taskId`-switch guard), and `BoardExportMenu` (CSV & PDF authenticated Blob download + error handling).
- [x] 4.2 Implement `BoardCustomFieldsModal.tsx`, `TaskCustomFieldsSection.tsx`, `BoardExportMenu.tsx`, integrate into `TaskDetailModal.tsx` and `BoardPage.tsx`, and wire `boardApi.ts` / `types/board.ts`. Verify Vitest tests pass.

## 5. Verification

- [x] 5.1 Run `./gradlew check` (including `:verifyModuleBoundaries` and Testcontainers) from `backend/`.
- [x] 5.2 Run `npm run lint`, `npm test`, and `npm run build` from `frontend/`.
- [x] 5.3 Run `openspec validate t-076-custom-fields-and-export --strict` and verify all tasks are complete.
- [x] 5.4 Open the implementation PR targeting `develop` with test evidence and link it on Trello T-076 ([PR #88](https://github.com/N-Tien-L/DevFlow/pull/88) merged).

## Workflow follow-up

- Archive the change with `/openspec-archive-change` after the PR merges into `develop` and move Trello T-076 to `Done`.
