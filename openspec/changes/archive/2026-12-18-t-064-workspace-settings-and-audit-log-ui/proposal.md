# Proposal

## Why

Workspace owners and admins need a single place to manage workspace settings and investigate security-sensitive changes. The current Auth controller has workspace creation, ownership, member, and invitation operations, but no workspace settings read, rename, default-board configuration, or delete (`backend/auth-impl/src/main/java/io/devflow/auth/internal/WorkspaceController.java:31-126`). Board mutation and account erasure audits are stored separately (`docs/ARCHITECTURE.md:246`).

## What Changes

- Add `GET /api/v1/workspaces/{id}/settings`, `PATCH /api/v1/workspaces/{id}` (rename with Unicode NFC normalization and set/clear nullable soft `defaultBoardId`), and `DELETE /api/v1/workspaces/{id}` (exact NFC current-name confirmation). Settings read/write require live `OWNER` or `ADMIN` authorization; destructive `DELETE` is restricted to live `OWNER` (with matching `workspaces.owner_id`, aligned with T-064's technical note and T-084 Billing ownership). Record successful sensitive Auth mutations atomically in the owning transaction.
- Add workspace-scoped `GET /api/v1/audit-logs` and `GET /api/v1/audit-logs/export` (`OWNER` or `ADMIN`). Unify Auth workspace security events and the authorized Board audit projection under one `REPEATABLE_READ` transaction without exposing account erasure records or private activity metadata (`client_ip`, `correlation_id`, raw payloads). Support server-side pagination, URL-synced filters (`source` group filter `AUTH|BOARD` in MVP, `actor`, `action`, `from`, `to`), an explicit **Tải log mới nhất** refresh with **Dữ liệu đến [giờ]** indicator, and formula-safe CSV and JSON downloads.
- Add owner/admin settings and audit viewer screens (`/workspaces/:workspaceId/settings`, `/workspaces/:workspaceId/audit-logs`, with the Danger Zone delete control shown only to `OWNER`) plus safe archived-default fallback on member workspace entry. On workspace deletion, serialize writers with a PostgreSQL transaction-scoped workspace lifecycle lock, close access and STOMP presence, remove workspace data synchronously across Auth, Board (including `board_task_key_counters`), GitCI, AI (including migration cleanup of pre-V20 unservable `ai_ci_summaries` rows where `workspace_id IS NULL`), and Notification, and retain only the minimal 90-day anonymous `workspace_erasure_receipts` row plus durable `attachment_deletion_outbox` blob cleanup jobs until completion.
- Out of scope (Post-MVP): platform-wide audit access, raw activity payloads, migrating or replacing Board activity history, exposing account-deletion evidence, changing membership/ownership policy, reconstructing unrecorded historical events, realtime **"Có sự kiện mới"** push indicators, public opaque keyset cursors, asynchronous background export jobs, and SIEM streaming.

## Acceptance Criteria — [T-064](https://trello.com/c/SV1gebF6/91-t-064-build-workspace-settings-security-audit-log-viewer-export-ui)

- Owner/admin đổi tên workspace, đặt board mặc định và xoá workspace (có xác nhận + kiểm tra quyền) thành công.
- Audit log viewer phân trang và lọc theo actor/action/khoảng ngày, hiển thị đúng dữ liệu và giữ filter trên URL.
- Export CSV/JSON trả file đúng tập dữ liệu đang lọc và escape đúng ký tự nguy hiểm.
- User không có quyền admin nhận 403 khi xem audit log hoặc sửa cài đặt workspace.

**Owner-approved policy refinement (vs checklist wording above):** `OWNER` and `ADMIN` both manage settings (rename, default board) and audit log viewing/export, while destructive workspace deletion (`DELETE /api/v1/workspaces/{id}`) is tightened to live `OWNER`-only (matching the card's technical note and T-084 Billing ownership). All five pre-dispatch owner decisions are locked: `OWNER`-only delete, 90-day anonymous `workspace_erasure_receipts` retention, migration cleanup of pre-V20 null-workspace `ai_ci_summaries` (Option A), `board_task_key_counters` erasure with Board, and MVP `source=AUTH|BOARD` group filter.

## Capabilities

### New Capabilities

- `workspace-settings-and-audit-log`: Privileged workspace settings, confirmed erasure, and a workspace-scoped security audit viewer and export.

### Modified Capabilities

- None; existing routes and Board activity views keep their contracts.

## Impact

- `auth` (Tien Lam): REST authorization, workspace settings, `WorkspaceLifecycleLock`, Auth audit persistence, audit list/export orchestration, and workspace erasure orchestration (`AGENTS.md:17-21`).
- `board` (Xuan Le): read-only `board-api` audit projection contract (`BoardApi.findWorkspaceAuditSlice`), Board audit projection, synchronous workspace cleanup + `PENDING` dual-key attachment outbox enqueue, synchronous `user.account_deleted` audit actor anonymization under `UserWriteLock`, and `AFTER_COMMIT` `BoardPresenceService` eviction (`AGENTS.md:17-21`).
- `gitci` (Xuan Le), `ai` and `notification` (Tien Lam): synchronous `workspace.erasure_requested` cleanup (including `notifications` and `ai_ci_summaries`) and `workspace.write_access_requested` write-fence enforcement (`AGENTS.md:17-21`).
- Coordinator owns cross-module contracts in `:common` (events + `EventTypes` + fail-closed Pattern C contract), all `-api` edits (`auth-api`, `board-api`, and `ai-impl` `TestBoardDirectory` compatibility), `auth-impl/build.gradle.kts`, the single append-only Flyway migration (version resolved against `origin/develop` at apply time), and shared `:app` integration verification (`AGENTS.md:44-53`, `AGENTS.md:208-210`, `docs/IMPLEMENTATION_PLAN.md:339`).
- Frontend (Tien Lam): workspace settings and audit log viewer/export screens, `workspacePreference` cleanup, and archived-default fallback (`docs/IMPLEMENTATION_PLAN.md:339`).
