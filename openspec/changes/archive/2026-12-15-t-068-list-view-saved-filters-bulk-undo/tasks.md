# Tasks

## 1. Schema and filter preset persistence

- [x] 1.1 Write Testcontainers PostgreSQL migration tests verifying `board_filter_presets` scope/name constraints, partial case-insensitive unique indexes (`USER` per-user vs `BOARD` shared), cascade delete on board removal, and GDPR cleanup in `AccountCleanupProcessor`.
- [x] 1.2 Add the next free number Flyway migration, `BoardFilterPresetEntity`, `BoardFilterPresetRepository`, and `AccountCleanupProcessor` updates (`USER` deletes personal presets and anonymizes `BOARD` preset creators). Verify Testcontainers migration tests pass.

## 2. Saved filter presets API

- [x] 2.1 Write H2 API integration tests covering `GET/POST/DELETE /api/v1/boards/{id}/filter-presets` and `GET /api/v1/boards/{id}/filters`: `USER` private visibility, `BOARD` shared visibility, `ADMIN`/`OWNER`-only mutation on `BOARD` scope (`403` for member), duplicate/invalid criteria/cap (`400`/`409`), archived board (`409`), foreign board (`404`), and rate limiting (`429` + `Retry-After`).
- [x] 2.2 Implement filter preset DTOs, `BoardFilterPresetService`, and `BoardFilterPresetController` with sanitization, strict criteria validation, audit, and Micrometer metrics. Verify backend tests pass.

## 3. Bulk task actions API

- [x] 3.1 Write H2 API integration tests covering `POST /api/v1/boards/{id}/bulk-actions` for `MOVE`, `ASSIGN`, `PRIORITY`, and `ARCHIVE` (archive & restore), partial per-item success/failure reporting, 50-task batch limit, invalid column/assignee rejection, archived board rejection, `TaskStatusChangedEvent` emission on moves, coalesced STOMP `BOARD_BULK_MUTATED`, and rate limiting.
- [x] 3.2 Implement bulk action DTOs, `BoardMutationType.BOARD_BULK_MUTATED`, `BoardBulkActionService`, and `BoardBulkActionController`. Verify backend tests pass.

## 4. Frontend List view, saved filters, bulk toolbar, and Undo toast

- [x] 4.1 Write Vitest tests covering `boardApi` preset/bulk calls, `BoardViewSwitcher` + `BoardListView` (column sorting, shared filtering, STOMP sync, multi-select checkboxes), `FilterPresetsBar` (save/apply/delete `USER` & `BOARD` presets, persistence across reload), `BulkActionToolbar` (bulk move/assign/priority/archive + partial failure reporting), and `UndoToast` (drag/archive undo within window, expiry dismissal, and server conflict rollback).
- [x] 4.2 Implement `BoardViewSwitcher.tsx`, `BoardListView.tsx`, `FilterPresetsBar.tsx`, `BulkActionToolbar.tsx`, and `UndoToast.tsx`, integrate them cleanly into `BoardPage.tsx`, and wire `BOARD_BULK_MUTATED` in `boardMutation.ts` / `boardSyncCoordinator.ts`. Verify Vitest tests pass.

## 5. Verification

- [x] 5.1 Run `./gradlew check` (including `:verifyModuleBoundaries` and Testcontainers) from `backend/`.
- [x] 5.2 Run `npm run lint`, `npm test`, and `npm run build` from `frontend/`.
- [x] 5.3 Run `openspec validate t-068-list-view-saved-filters-bulk-undo --strict` and verify all tasks are complete.
- [x] 5.4 Open the implementation PR targeting `develop` with test evidence and link it on Trello T-068 ([PR #84](https://github.com/N-Tien-L/DevFlow/pull/84) merged).

## Workflow follow-up

- Archive the change with `/openspec-archive-change` after the PR merges into `develop` and move Trello T-068 to `Done`.
