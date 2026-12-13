# Proposal

Trello: [T-068](https://trello.com/c/e1xiZiGG/95-t-068-build-list-table-view-saved-filters-bulk-actions-undo) (Backlog)

## Why

Tech leads and board members managing dozens of tasks need a dense sortable list/table view, reusable saved filter presets across sessions and devices, multi-select bulk updates, and an immediate undo safety net for accidental drag-and-drop moves or archives. Today users must edit and drag cards one by one and recreate recurring filter combinations after every page reload.

### Acceptance criteria from Trello

> List/table view displays the same board data in tabular form, supporting sorting and filtering by column.
>
> Save/apply/delete filter presets per user and per board works and persists across page reloads.
>
> Multi-select bulk move/assign/priority/archive handles tasks correctly and returns per-task results.
>
> Undo toast restores drag/archive actions within the allowed window and handles expiration and server errors properly.

## What Changes

- Add server-persisted filter presets scoped to either the individual user (`USER`) or shared across the board (`BOARD`, managed by workspace admins/owners) via `GET/POST/DELETE /api/v1/boards/{id}/filter-presets` and `GET /api/v1/boards/{id}/filters`.
- Add bounded bulk task mutations (`POST /api/v1/boards/{id}/bulk-actions`) supporting `MOVE`, `ASSIGN`, `PRIORITY`, and `ARCHIVE`/`RESTORE` across up to 50 tasks per request, returning per-item outcomes and publishing domain events and STOMP invalidations after commit.
- Introduce an extensible `BoardViewSwitcher` (`Kanban | List`) in `BoardPage` with a sortable/filterable `BoardListView` table sharing live board state and STOMP sync, `FilterPresetsBar`, `BulkActionToolbar`, and an optimistic `UndoToast` with countdown rollback for drag/move and archive actions.

## Capabilities

### New Capabilities

- `board-list-view-and-bulk-operations`: covers the synchronized list/table view, persistent user and board filter presets, bounded bulk task mutations with per-item outcomes, and timed undo rollback.

### Modified Capabilities

None.

## Impact

| Area | Owner | Impact |
|---|---|---|
| `board-api` | Xuan Le | Filter preset DTOs, bulk action request/response contracts, and `BoardMutationType` additions |
| `board-impl` | Xuan Le | `board_filter_presets` persistence, `BoardFilterPresetController` / `Service`, `BoardBulkActionController` / `Service`, audit, rate limiting, and GDPR account cleanup |
| Frontend | Xuan Le | `BoardViewSwitcher`, `BoardListView`, `FilterPresetsBar`, `BulkActionToolbar`, `UndoToast`, `BoardPage` wiring, and `boardApi` clients |
| Board schema via `app` | Xuan Le | Append-only Flyway migration adding `board_filter_presets` |

Timeline/Gantt and Calendar views (T-074), board automation rules (T-075), and CSV/PDF export (T-076) are out of scope (though `BoardViewSwitcher` is structured so T-074 plugs in cleanly).
