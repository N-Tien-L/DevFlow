# workspace-settings-and-audit-log Specification

## Purpose

Let workspace owners and admins manage and erase their workspace and investigate its security-sensitive changes without exposing another workspace's data.

## Requirements

### Requirement: Workspace-scoped administrative authorization

Settings read/write (`GET /api/v1/workspaces/{id}/settings`, `PATCH /api/v1/workspaces/{id}`), audit listing (`GET /api/v1/audit-logs`), and audit export (`GET /api/v1/audit-logs/export`) SHALL require a live `OWNER` (with matching `workspaces.owner_id`) or `ADMIN` membership of the requested workspace. Destructive deletion (`DELETE /api/v1/workspaces/{id}`) SHALL require live `OWNER` membership with matching `workspaces.owner_id`. Both audit routes SHALL require an explicit `workspaceId`.

#### Scenario: Cross-workspace export is denied
- **WHEN** an admin of workspace A requests an audit export of workspace B where they hold neither role
- **THEN** the service returns `403` (`WORKSPACE_PERMISSION_DENIED`) before reading audit data and sends no download headers or body data from B.

#### Scenario: Old UI state does not authorize a write
- **WHEN** an admin is demoted while a settings screen is open and sends a valid PATCH after the demotion commits
- **THEN** the service returns `403` (`WORKSPACE_PERMISSION_DENIED`) and neither settings nor audit history changes.

#### Scenario: Missing session and rate limit are distinct
- **WHEN** a request has no valid JWT session (including a PAT presented outside MCP), or exceeds the endpoint's per-user rate limit
- **THEN** the service returns `401` for the missing/invalid session and `429` (`RATE_LIMIT_EXCEEDED`) with `Retry-After` for throttling, never `403`.

#### Scenario: Admin cannot delete a workspace
- **WHEN** a workspace `ADMIN` (who is not the live `OWNER`) calls `DELETE /api/v1/workspaces/{id}`
- **THEN** the service returns `403` (`WORKSPACE_PERMISSION_DENIED`) and deletes no data.

#### Scenario: Nonexistent and foreign workspaces are indistinguishable
- **WHEN** an otherwise valid caller targets a workspace they cannot administer, including one that does not exist
- **THEN** the response is the same `403` (`WORKSPACE_PERMISSION_DENIED`) shape with no existence or membership detail.

### Requirement: Edit workspace name and default board

`PATCH /api/v1/workspaces/{id}` SHALL atomically apply a supplied name and/or `defaultBoardId`, preserve omitted fields (even if an omitted default board is stale), and clear the default on explicit `null`. `GET /api/v1/workspaces/{id}/settings` SHALL return the current name and effective default board (`null` if missing, archived, or foreign). Workspace names SHALL be normalized to Unicode NFC and stripped of HTML, control characters, and `\p{Cf}` format characters to 1–100 visible characters.

#### Scenario: Owner saves both fields
- **WHEN** an owner submits a valid name of 1–100 visible characters (NFC-normalized) and an active board from the same workspace
- **THEN** both changes are saved together, the slug and workspace ID are unchanged, and the updated settings are returned.

#### Scenario: Invisible or format-only names are rejected
- **WHEN** an authorized caller submits a name consisting only of whitespace, HTML tags, control characters, or Unicode format characters (such as U+200B or U+FEFF)
- **THEN** the API returns `400` (`VALIDATION_FAILED`) on `name` and saves neither change.

#### Scenario: Invalid default board blocks rename too
- **WHEN** an authorized caller submits a valid name together with an archived, missing, or other-workspace board ID
- **THEN** the API returns the same `400` field error (`VALIDATION_FAILED` on `defaultBoardId`) for each invalid board case and saves neither change.

#### Scenario: Omitting a stale default still permits rename
- **WHEN** a workspace's previously saved default board has been archived or deleted and an admin sends a PATCH containing only `name`
- **THEN** the rename succeeds, the omitted `defaultBoardId` is not rejected, and the returned effective `defaultBoardId` is `null`.

#### Scenario: A stale default never grants access or opens an archived board
- **WHEN** the saved default board is later archived, deleted, or no longer visible to the caller
- **THEN** settings return effective `defaultBoardId: null`, member workspace entry verifies `archived === false` before navigating and otherwise uses its normal active board-list fallback, and no board access is granted by the setting.

### Requirement: Confirmed workspace erasure

`DELETE /api/v1/workspaces/{id}` SHALL require a JSON `confirmationName` matching the current stored workspace name under exact case-sensitive Unicode NFC comparison (no whitespace trimming) and SHALL return `204` only after required database cleanup across Auth, Board, GitCI, AI, and Notification, durable attachment-deletion work, and the minimal erasure receipt commit atomically.

#### Scenario: Confirm the current workspace name and erase
- **WHEN** an authorized live `OWNER` submits the exact NFC-equivalent current name (including Vietnamese diacritics in NFD or NFC form, matching case exactly) and required database cleanup and blob-job creation succeed
- **THEN** deletion returns `204`, access is closed immediately, active STOMP board presence for the workspace is evicted after commit, and physical object erasure can continue after a restart.

#### Scenario: Missing, stale, case-mismatched, or whitespace-padded confirmation
- **WHEN** `confirmationName` is absent or blank, or does not match the current NFC name (including case mismatch, extra leading/trailing spaces, or after a concurrent rename)
- **THEN** the API returns `400` (`VALIDATION_FAILED`) for absent/blank input or `409` (`WORKSPACE_NAME_MISMATCH`) for a mismatch, deleting no data and recording no receipt.

#### Scenario: Erasure removes the documented inventory
- **WHEN** deletion succeeds
- **THEN** the workspace, members, invitations, workspace security audit rows, boards, `board_task_key_counters`, columns, tasks, comments, attachment metadata, Board audit rows, workspace-scoped Git/CI records and children, workspace-scoped AI rows (`ai_deadline_risk_flags`, `ai_task_completions`, `ai_ci_summaries`), and workspace-scoped Notification rows (`notifications`, `notification_mutes`, `notification_email_outbox`, `chat_webhook_destinations`, `chat_webhook_destination_events`, `chat_webhook_deliveries`) are gone, while users, their other workspaces, and external Git repositories remain.

#### Scenario: Pending attachments remain safe against concurrent upload confirmation
- **WHEN** a workspace is deleted while a `PENDING` attachment upload or `confirmUpload` copy is in flight
- **THEN** Board records durable `attachment_deletion_outbox` entries for both the staging key and permanent object key before removing attachment metadata, preventing orphaned blobs after a crash or restart.

#### Scenario: A required cleanup participant fails or lock times out
- **WHEN** a required module cannot confirm database cleanup, returns a duplicate/missing acknowledgement, or hits a lock timeout or outbox enqueue failure
- **THEN** the operation returns `503` (`WORKSPACE_ERASURE_UNAVAILABLE`) with `Retry-After` and rolls back all database deletions, the receipt, and new outbox rows, leaving no partial deletion.

#### Scenario: Only a minimal 90-day receipt and pending blob cleanup survive
- **WHEN** an explicit deletion succeeds
- **THEN** the only retained security evidence is a 90-day `workspace_erasure_receipts` row without actor, workspace ID, workspace name, IP, or link to deleted data (purged on schedule after 90 days), alongside transient `attachment_deletion_outbox` rows that are deleted as soon as physical object removal completes.

### Requirement: Scoped and privacy-safe audit trail

Successful workspace settings, membership, ownership, and invitation changes SHALL write one Auth audit event in the same transaction. Listing and export SHALL merge those events with eligible Board mutation events for one workspace under a single `REPEATABLE_READ` read transaction.

#### Scenario: Updating two settings produces one understandable event
- **WHEN** an authorized admin successfully changes both the name and default board in one PATCH
- **THEN** the feed shows one `WORKSPACE_SETTINGS_UPDATED` event listing the changed field names (`["defaultBoardId", "name"]`), without their before/after values.

#### Scenario: The audit writer cannot persist an event
- **WHEN** persisting the audit event fails during a sensitive mutation
- **THEN** the mutation fails and rolls back with no partial change and no committed success event.

#### Scenario: Rejected and no-op changes leave no event
- **WHEN** a mutation is rejected, rolled back, or submits unchanged values
- **THEN** no success audit event is stored.

#### Scenario: Sensitive fields never reach the feed
- **WHEN** any audit page or export is read
- **THEN** it contains no user email, IP address (`client_ip`), `correlation_id`, raw changed values, invitation tokens/secrets, comment content, or `account_deletion_audit` rows.

#### Scenario: Actor and workspace erasure scrub history and preserve system attribution
- **WHEN** a user erases their account, a workspace is erased, or an automated Git transition was recorded
- **THEN** account erasure synchronously anonymizes Auth audit rows and Board audit actors under `UserWriteLock` (reporting `actorKind: DELETED_USER`, `actorId: 00000000-0000-0000-0000-000000000000`), workspace erasure deletes all workspace audit rows, and automated Git moves report `actorKind: SYSTEM_GIT` with `actorId: null`.

### Requirement: Server-paginated audit viewing with shareable filters

`GET /api/v1/audit-logs` SHALL filter by `workspaceId`, optional `source`, `actor` (UUID), allowlisted `action`, and UTC `from`/`to` inside one `REPEATABLE_READ` transaction, returning up to 50 rows with `hasNext`, `pageLimitReached`, and microsecond `cutoff` ordered deterministically by `(occurredAt DESC, source ASC, sourceLocalId DESC)`.

#### Scenario: Navigate through equal-time events
- **WHEN** a user opens adjacent pages using the same `cutoff` and several events share a timestamp across Auth and Board
- **THEN** each eligible event appears once at its deterministic position using unsigned UUID tie-breaking identical across Java, PostgreSQL 17, and H2, and new events after the cutoff do not shift pages.

#### Scenario: Filter bounds are validated
- **WHEN** the request carries a malformed UUID `actor`, unknown `action` or `source`, non-ISO-8601 instant `from`/`to`/`cutoff`, inverted range (`from > to` or `from > cutoff`), `cutoff` more than 5 seconds in the future, or `page` outside `0–199`
- **THEN** the API returns `400` (`INVALID_AUDIT_FILTER`) and the viewer shows a validation error instead of an unfiltered feed.

#### Scenario: Paging cap is reported distinctly
- **WHEN** matching events exist beyond page 199 (row 10,001+)
- **THEN** page 199 returns `hasNext: false` and `pageLimitReached: true` so the viewer tells the admin to narrow filters rather than claiming no more data exists.

#### Scenario: Cutoff is preserved on navigation/reload and reset on filter change or explicit refresh
- **WHEN** a user flips pages, reloads, shares the URL, or triggers an export
- **THEN** the URL filters, `page` (list only), and `cutoff` are reused without regenerating a new cutoff; AND **WHEN** the user changes any filter or clicks **Tải log mới nhất**
- **THEN** `page` resets to `0`, `cutoff` is cleared so the server mints a fresh cutoff, and the viewer displays **Dữ liệu đến [giờ]** reflecting the active cutoff.

#### Scenario: Retention and late commits are disclosed
- **WHEN** history changes between HTTP requests through erasure, retention, or a late commit with an older timestamp
- **THEN** the documented cutoff limitation applies and the UI displays the cutoff timestamp without claiming an immutable snapshot across requests.

### Requirement: Safe filtered audit exports

`GET /api/v1/audit-logs/export` SHALL buffer a UTF-8 attachment for the same `workspaceId`, filters, and `cutoff` (capped at 10,000 rows and 8 MiB) inside one `REPEATABLE_READ` transaction under a bounded export admission limit (max 4 concurrent exports globally, max 1 per user), close the DB transaction, recheck live workspace authorization in a fresh read, and stream the attachment with fixed filename and `Cache-Control: no-store`.

#### Scenario: Export the filtered set and reject `page`
- **WHEN** an owner downloads CSV or JSON while viewing a filtered page within limits
- **THEN** the UI omits `page` and the attachment contains all matching rows within the cutoff in viewer order; if a direct API caller supplies `page`, the API returns `400` (`INVALID_EXPORT_PARAMETER`) with no partial attachment.

#### Scenario: Formula-like and control-prefixed cells cannot execute
- **WHEN** a CSV cell begins with `=`, `+`, `-`, `@`, `\t`, `\r`, `\n`, `\u000B`, or `\u000C` — either at index 0 or after any leading Unicode whitespace, control, or format (`\p{Cf}`) characters — or contains NUL (`\0`), commas, quotes, or newlines
- **THEN** NUL is stripped, line breaks are normalized, an apostrophe (`'`) is prefixed before RFC 4180 quoting, embedded quotes are doubled, and JSON export preserves the raw projected values.

#### Scenario: Headers identify an attachment
- **WHEN** an export succeeds
- **THEN** the response uses `text/csv; charset=UTF-8` or `application/json; charset=UTF-8`, `Content-Disposition: attachment; filename="workspace-audit.csv"` (or `.json`), `X-Content-Type-Options: nosniff`, and `Cache-Control: no-store`.

#### Scenario: Invalid format, export too large, or admission saturated
- **WHEN** an authorized caller requests an unsupported format, the filtered set exceeds 10,000 rows or 8 MiB, or export admission slots are saturated
- **THEN** the API returns `400` (`INVALID_EXPORT_FORMAT`) for format, `422` (`AUDIT_EXPORT_LIMIT_EXCEEDED`) for size/row caps, `429` (`AUDIT_EXPORT_BUSY`) with `Retry-After` if the caller already has an export running (or exceeds per-user export rate limit), or `503` (`AUDIT_EXPORT_BUSY`) with `Retry-After` if all 4 global slots are busy — never sending a partial attachment.

### Requirement: Administrative settings and audit UI

The settings UI (`/workspaces/:workspaceId/settings`) and audit viewer (`/workspaces/:workspaceId/audit-logs`) SHALL expose rename, default board, audit view, **Tải log mới nhất** with **Dữ liệu đến [giờ]**, the `source` group filter (**Tất cả / Quản trị workspace / Hoạt động board**), and CSV/JSON export to owners and admins, render returned fields as inert text, and expose exact-NFC-confirmed deletion exclusively to the live `OWNER`.

#### Scenario: Wrong name or concurrent permission change
- **WHEN** a user enters the wrong name, or has lost authorization since opening the dialog
- **THEN** the delete control stays disabled for a mismatch or the server denial (`403`/`409`) is displayed, and the UI never assumes deletion succeeded.

#### Scenario: Duplicate submissions are prevented
- **WHEN** a user double-submits the delete confirmation or export
- **THEN** only one request is in flight and the control stays disabled until a result is known.

#### Scenario: Stale results are discarded
- **WHEN** the user switches workspace or session while a list or export is loading
- **THEN** the in-flight request is aborted, its result is discarded, and any blob object URL is revoked.

#### Scenario: Successful deletion cleans local state and returns to workspace selection
- **WHEN** deletion succeeds
- **THEN** the deleted workspace is cleared from `localStorage` (`workspacePreference`) and in-memory caches (`taskPullRequestCache`), and the user navigates to `/workspaces`.
