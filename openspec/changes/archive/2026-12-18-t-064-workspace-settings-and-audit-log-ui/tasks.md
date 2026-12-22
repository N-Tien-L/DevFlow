# Tasks

## Lane Plan & Dependency Map

| Lane | Owner | Task IDs | Depends on | Allowed edit globs | Parallelizable? |
|---|---|---|---|---|---|
| **L0 — Coordinator (Approval, Contracts, `:common`, `-api`, Build, Migration)** | Coordinator (Tien Lam) | `1.1–1.4` | Owner approval (`1.1`) | `backend/common/**`, `backend/auth-api/**`, `backend/board-api/**`, `backend/auth-impl/build.gradle.kts`, `backend/app/src/main/resources/db/migration/V*__workspace_settings_and_audit_log.sql`, `backend/app/src/test/java/io/devflow/auth/schema/**`, `backend/ai-impl/src/test/java/io/devflow/ai/internal/support/TestBoardDirectory.java`, `docs/ARCHITECTURE.md` | Must finish first (serial) |
| **L1 — Auth Settings, Audit Writer, Audit List/Export & Delete Orchestration** | Tien Lam | `2.1–2.4` | `L0` | `backend/auth-impl/src/**` | Parallel with `L2`, `L3`, `L4`, `L5`, `L6` |
| **L2 — Board Audit Projection, Erasure, Presence & Write Fence** | Xuan Le | `3.1–3.3` | `L0` | `backend/board-impl/src/**` | Parallel with `L1`, `L3`, `L4`, `L5`, `L6` |
| **L3 — GitCI Erasure & Write Fence** | Xuan Le | `4.1–4.2` | `L0` | `backend/gitci-impl/src/**` | Parallel with `L1`, `L2`, `L4`, `L5`, `L6` |
| **L4 — AI Erasure & Write Fence** | Tien Lam | `5.1–5.2` | `L0` | `backend/ai-impl/src/main/**`, `backend/ai-impl/src/test/**` (excl. coordinator-updated `TestBoardDirectory.java`) | Parallel with `L1`, `L2`, `L3`, `L5`, `L6` |
| **L5 — Notification Erasure & Write Fence** | Tien Lam | `6.1–6.2` | `L0` | `backend/notification-impl/src/**` | Parallel with `L1`, `L2`, `L3`, `L4`, `L6` |
| **L6 — Frontend Workspace Settings, Audit Viewer & Export UI** | Tien Lam | `7.1–7.2` | `L0` (frozen REST/DTO contract) | `frontend/src/**` | Parallel with `L1–L5` |
| **L7 — Coordinator Cross-Module Integration, Gates & Fresh Review** | Coordinator (Tien Lam) | `8.1–8.4` | `L1–L6` | `backend/app/src/test/**`, `openspec/changes/t-064-workspace-settings-and-audit-log-ui/**` | Serial after all worker lanes integrate |

**Worker scope rules (`devflow-apply`):**
- Workers MUST NOT edit build files (`*.gradle.kts`, `package.json`, lockfiles), Flyway migrations, `:common`, Pattern C request/decision listeners owned by Coordinator, or any foreign `-api`. Report contract gaps to Coordinator instead of working around them.
- **Cross-ticket overlap with T-073 (`feature/T-073-ai-summarizer-and-board-generator`):** Both tickets live in separate worktrees and touch `BoardApi` (`board-api`), `BoardService` (`board-impl`), `TestBoardDirectory` (`ai-impl` tests), `backend/app/src/test/**`, and potentially Flyway migrations (`V<next free>`). **Recommended integration order:** merge T-073's smaller additive `BoardApi`/`BoardService` changes first (or T-064 first) and rebase the second branch on `origin/develop` before L7, renumbering the second Flyway migration if both branches add one and reconciling `BoardApi` + `TestBoardDirectory` cleanly.
- **Local port constraint:** Run only one local Docker Compose / `bootRun` stack at a time (ports 8080/5432).
- **Model selection policy (`AGENTS.md` Section 8):** Recommend per-lane models at dispatch time based on risk/complexity (high-reasoning model for L0/L1/L2/L7 lock graph, erasure, security & fresh reviewer; mid-tier model for bounded L3/L4/L5/L6 slices) and record actual runtime model IDs only when workers are dispatched.

---

## L0 — Coordinator Only: Owner Approval, Frozen Contracts, `:common`, `-api`, Build & Migration

- **Owner:** Coordinator (Tien Lam) | **Depends on:** Owner sign-off (`1.1`)
- **Input contracts:** `proposal.md`, `specs/workspace-settings-and-audit-log/spec.md`, `design.md`
- **Allowed globs:** `backend/common/**`, `backend/auth-api/**`, `backend/board-api/**`, `backend/auth-impl/build.gradle.kts`, `backend/app/src/main/resources/db/migration/**`, `backend/app/src/test/java/io/devflow/auth/schema/**`, `backend/ai-impl/src/test/java/io/devflow/ai/internal/support/TestBoardDirectory.java`, `docs/ARCHITECTURE.md`
- **Narrow check:** `cd backend && ./gradlew :verifyModuleBoundaries :common:test :auth-api:test :board-api:test :ai-impl:compileTestJava` + PG17 migration test
- **Done criteria:** Owner approval logged against artifact hashes; all contracts compile cleanly across every module including `TestBoardDirectory`; migration passes clean install and upgrade on PG17.

- [x] 1.1 **Owner final sign-off gate (blocking before dispatch):** Record final owner sign-off against the updated artifact hashes locking all 5 resolved decisions: (a) `DELETE /api/v1/workspaces/{id}` restricted to live `OWNER`-only (settings & audit stay `OWNER` + `ADMIN`), (b) 90-day anonymous `workspace_erasure_receipts` retention + scheduled purge, (c) pre-V20 `ai_ci_summaries` where `workspace_id IS NULL` purged in T-064's migration (Option A), (d) `board_task_key_counters` deleted synchronously with Board workspace cleanup, and (e) `source=AUTH|BOARD` group filter included in MVP.
- [x] 1.2 **Freeze contracts & lock-graph inventory:** Finalize all REST DTOs, error codes, 7 Auth + 20 Board allowlisted audit actions, CSV column order, export concurrency/rate-limit bounds, and the 7-level global lock order (`users -> 0x7064 WorkspaceLifecycleLock -> workspaces/workspace_members -> 0x7009 UserWriteLock -> 0x7067/GitCI locks -> boards id ASC -> audit id ASC`). Complete the per-writer inventory across Board/GitCI/AI/Notification (including T-063 webhooks) and update the event catalog (`docs/ARCHITECTURE.md:93-120,274-275`).
- [x] 1.3 **Implement `:common`, `-api`, Pattern C contract, and Gradle wiring:** Add `WorkspaceErasureRequestedEvent` and `WorkspaceWriteAccessRequestedEvent` (plus `EventTypes` constants and fail-closed contract tests) in `:common`; add `WorkspaceSettingsResponse`, `PatchWorkspaceSettingsRequest`, `DeleteWorkspaceRequest`, `AuditLogPageResponse`, `AuditLogItem`, `AuditEventSource`, `AuditActorKind`, and backward-compatible 5-arg constructor + `defaultBoardId` on `WorkspaceSummary` in `:auth-api`; add `BoardApi.findWorkspaceAuditSlice(WorkspaceAuditSliceQuery)` and `WorkspaceAuditSlice` DTOs in `:board-api`; update `backend/ai-impl/src/test/java/io/devflow/ai/internal/support/TestBoardDirectory.java`; add `implementation(project(":board-api"))` to `backend/auth-impl/build.gradle.kts:1-6`. Verify with `./gradlew :verifyModuleBoundaries` (`AGENTS.md:44-53`).
- [x] 1.4 **Add single append-only Flyway migration & PG17 schema test:** Check `max(origin/develop)` at apply time (never hardcode a version in code/docs; currently `V41__chat_webhook_alerts.sql` on `e6ad9ea`) and add `V<next free>__workspace_settings_and_audit_log.sql` with nullable `workspaces.default_board_id`, `workspace_security_audit_events` + `(workspace_id, created_at DESC, id DESC)` index, `workspace_erasure_receipts` + `expires_at` index, Board's `idx_board_audit_workspace_created_id` on `board_audit_events(workspace_id, created_at DESC, id DESC)`, Notification's `idx_notifications_workspace` partial index on `notifications(workspace_id) WHERE workspace_id IS NOT NULL`, and one-time cleanup `DELETE FROM ai_ci_summaries WHERE workspace_id IS NULL` (Option A). Add PG17 Testcontainers migration test covering clean install, upgrade with pre-existing rows (including null-workspace `ai_ci_summaries`), constraints, and indexes (`AGENTS.md:208-210`, `backend/app/src/test/resources/application.yml:8-23`).

---

## L1 — Auth Settings, Audit Writer, Audit List/Export & Delete Orchestration

- **Owner:** Tien Lam | **Depends on:** `L0`
- **Input contracts:** Frozen `:common` events, `:auth-api` & `:board-api` DTOs, 7-level lock hierarchy, `RateLimitProperties` policies, `CsvExportSanitizer` parity rules
- **Allowed globs:** `backend/auth-impl/src/**`
- **Narrow check:** `cd backend && ./gradlew :auth-impl:test`
- **Done criteria:** All unit and H2 slice tests pass; NFC name normalization, `\p{Cf}` rejection, `REPEATABLE_READ` merge, full OWASP CSV neutralization, `page` rejection on export, two-tier admission control, `WorkspaceLifecycleLock` (`0x7064`), and explicit `workspace_members` H2-safe deletion verified.

- [x] 2.1 **TDD — Settings & Auth audit writer tests:** Write failing tests covering live OWNER/ADMIN vs MEMBER/outsider/nonexistent (`403 WORKSPACE_PERMISSION_DENIED`), `401` (missing JWT or PAT), `429` + `Retry-After`, NFC normalization + invisible `\p{Cf}` name rejection, uniform `400` on archived/missing/foreign `defaultBoardId`, omitting stale `defaultBoardId` on rename, explicit `null` clear, unchanged slug, no `BoardApi.findBoard` call before authorization, no-op/rejected writes leaving zero audit events, transactional rollback when audit write fails, and zero PII/tokens/IPs in stored Auth audit rows.
- [x] 2.2 **Implement Auth settings, `WorkspaceLifecycleLock`, Pattern C lease listener, and Auth audit writer:** Implement `GET /api/v1/workspaces/{id}/settings`, `PATCH /api/v1/workspaces/{id}`, `WorkspaceSummary.defaultBoardId` hint, `WorkspaceLifecycleLock` (`0x7064`, shared/exclusive), Pattern C `@EventListener` for `WorkspaceWriteAccessRequestedEvent` (shared `0x7064` + plain `existsById` check, fail-closed), NFC + `\p{Cf}` visible-name validation, and transactional audit recording across settings, `WorkspaceService` (role/remove/transfer), and `WorkspaceInvitationService` (create/revoke/accept). Wire shared `0x7064` into Auth workspace mutations and `AccountDeletionService` (sole workspaces sorted by `workspaceId ASC`, plus synchronous `workspace_security_audit_events` anonymization in `id ASC` order).
- [x] 2.3 **TDD & implement Auth audit list and export:** Write failing tests and implement `GET /api/v1/audit-logs` and `GET /api/v1/audit-logs/export`: scope denial before querying either source, `REPEATABLE_READ` read transaction, microsecond `cutoff` with 5 s future tolerance, optional `source` filter, UUID `actor` (including `DeletedUser.ID` and `SYSTEM_GIT` exclusion), 27-action allowlist, unsigned 128-bit UUID tie-breaking (`occurredAt DESC, source ASC, sourceLocalId DESC`), 500-row internal batch fetch, `pageLimitReached` on page 199, `400 INVALID_EXPORT_PARAMETER` if `page` is passed to export, `422 AUDIT_EXPORT_LIMIT_EXCEEDED` at 10,000 rows / 8 MiB, per-user (`1`) + global (`4`) admission control (`429`/`503 AUDIT_EXPORT_BUSY` + `Retry-After`), fresh `READ COMMITTED` auth recheck after closing `REPEATABLE_READ` TX and before streaming headers, full OWASP CSV neutralization (matching `CsvExportSanitizer.java:26-53,80-134`), JSON raw projected values, and `no-store`/`nosniff`/fixed filename headers.
- [x] 2.4 **TDD & implement `DELETE /api/v1/workspaces/{id}` and receipt purge:** Write failing tests and implement `DELETE` requiring live `OWNER` with matching `workspaces.owner_id` (`ADMIN` returns `403 WORKSPACE_PERMISSION_DENIED`), exact lock order (`0x7064` exclusive -> `workspaces` -> `workspace_members`), NFC exact-case `confirmationName` check (`400` absent/blank, `409 WORKSPACE_NAME_MISMATCH` on mismatch, Vietnamese NFC vs NFD test), `WorkspaceErasureRequestedEvent` 4-participant ack verification (`503 WORKSPACE_ERASURE_UNAVAILABLE` + full rollback on missing/duplicate/failed ack), explicit `workspace_members` delete before `workspaces` (H2 parity), 90-day `workspace_erasure_receipts` insert, and bounded scheduled receipt expiry purge.

---

## L2 — Board Audit Projection, Erasure, Presence & Write Fence

- **Owner:** Xuan Le | **Depends on:** `L0`
- **Input contracts:** Frozen `BoardApi.findWorkspaceAuditSlice`, 20 Board action mappings, `WorkspaceErasureRequestedEvent`, `WorkspaceWriteAccessRequestedEvent`, 7-level lock order
- **Allowed globs:** `backend/board-impl/src/**`
- **Narrow check:** `cd backend && ./gradlew :board-impl:test`
- **Done criteria:** Board audit slice passes PG17 & H2 unsigned UUID tie tests without altering `GET /boards/{id}/activity`; synchronous workspace erasure cleans full Board inventory, enqueues dual keys for `PENDING` attachments, evicts `BoardPresenceService` after commit, anonymizes `board_audit_events` synchronously under `UserWriteLock`, and fences Board writers with shared `0x7064`.

- [x] 3.1 **TDD & implement Board audit projection:** Write failing tests (two workspaces, privacy-filtered projection stripping `client_ip`/`correlation_id`/`source_event_id`, 20 action mappings including `TASK_MOVED` / `TASK_LINK_*` / `TASK_COMMENT_*`, `DeletedUser.ID` and `SYSTEM_GIT` `actor_id IS NULL`, equal-timestamp keyset continuation, unsigned UUID tie order on PG17 and H2) and implement `BoardService.findWorkspaceAuditSlice` without changing existing Board activity output (`backend/board-impl/src/main/java/io/devflow/board/internal/repository/BoardAuditRepository.java:12-28`, `docs/ARCHITECTURE.md:155`).
- [x] 3.2 **TDD & implement Board synchronous workspace erasure, dual-key outbox & presence eviction:** Refactor Board's workspace cleanup (`AccountCleanupProcessor.java:266-289`) into a shared transactional cleanup called by `@EventListener @Transactional(MANDATORY)` on `WorkspaceErasureRequestedEvent`: acquire `WorkspaceAttachmentLock(0x7067)` -> `boards (id ASC)` -> `board_audit_events (id ASC)`; update `AttachmentDeletionWorker.enqueueForWorkspaceAndDeleteMetadata` to enqueue **both** `staging/<objectKey>` and permanent `<objectKey>` for `PENDING` attachments (`AttachmentDeletionWorker.java:299-313`, `TaskAttachmentService.java:283-345`); purge full Board inventory (including `board_account_cleanup_jobs` and `board_task_key_counters`), acknowledge `BOARD` once, and register `AFTER_COMMIT` `BoardPresenceService.evictWorkspace(workspaceId)` + outbox dispatch. Keep existing `WorkspaceDeletedEvent` flow working for account deletion.
- [x] 3.3 **TDD & implement Board write fence & synchronous `user.account_deleted` audit anonymization:** Wire Pattern C `WorkspaceWriteAccessRequestedEvent` (Level 2) before `UserWriteLock(0x7009)` / board locks across all Board write paths (HTTP mutations, `GitTaskTransitionService`, recurring/automation workers, attachment confirm/presign); add synchronous `@EventListener @Transactional(MANDATORY)` on `UserAccountDeletedEvent` acquiring `UserWriteLock.lockExclusive(userId)` (Level 4) and anonymizing `board_audit_events` in `id ASC` order (Level 7) alongside existing durable `AccountCleanupProcessor` user cleanup.

---

## L3 — GitCI Erasure & Write Fence

- **Owner:** Xuan Le | **Depends on:** `L0`
- **Input contracts:** `WorkspaceErasureRequestedEvent`, `WorkspaceWriteAccessRequestedEvent`, 7-level lock order
- **Allowed globs:** `backend/gitci-impl/src/**`
- **Narrow check:** `cd backend && ./gradlew :gitci-impl:test`
- **Done criteria:** GitCI synchronously deletes all workspace repositories (cascading commits, PRs, links, pipelines, failures, clusters, receipts, jobs, outboxes), clears any legacy cross-workspace soft references safely, acknowledges `GITCI` once, and fences GitCI writers with shared `0x7064`.

- [x] 4.1 **TDD — GitCI erasure & write-fence tests:** Write failing tests verifying two-workspace isolation, repository cascade deletion, legacy cross-workspace soft-link safety, single `GITCI` ack, rollback on failure, and write rejection when `WorkspaceWriteAccessRequestedEvent` is denied.
- [x] 4.2 **Implement GitCI erasure handler & write fence:** Add `@EventListener @Transactional(MANDATORY)` for `WorkspaceErasureRequestedEvent` in `GitTaskReferenceCleanup` (alongside existing `WorkspaceDeletedEvent` listener) and wire Pattern C `WorkspaceWriteAccessRequestedEvent` before GitCI advisory locks (`13724375`/`13724376`) and repository/webhook/outbox/clustering writes (`backend/gitci-impl/src/main/java/io/devflow/gitci/internal/GitTaskReferenceCleanup.java:19-35`).

---

## L4 — AI Erasure & Write Fence

- **Owner:** Tien Lam | **Depends on:** `L0`
- **Input contracts:** `WorkspaceErasureRequestedEvent`, `WorkspaceWriteAccessRequestedEvent` (legacy `ai_ci_summaries` with `workspace_id IS NULL` purged in L0 migration Option A)
- **Allowed globs:** `backend/ai-impl/src/main/**`, `backend/ai-impl/src/test/**` (excluding coordinator-owned `TestBoardDirectory.java`)
- **Narrow check:** `cd backend && ./gradlew :ai-impl:test`
- **Done criteria:** AI synchronously deletes `ai_deadline_risk_flags`, `ai_task_completions`, and `ai_ci_summaries` for `workspaceId`, acknowledges `AI` once, and fences AI writers (`DeadlineRiskFlagger`, `TaskCompletionTracker`, `CiFailureSummarizerService`) with shared `0x7064`.

- [x] 5.1 **TDD — AI erasure & write-fence tests:** Write failing tests verifying deletion of `ai_deadline_risk_flags`, `ai_task_completions`, and `ai_ci_summaries` for target workspace only, single `AI` ack, rollback on failure, and denied writes on `WorkspaceWriteAccessRequestedEvent`.
- [x] 5.2 **Implement AI erasure handler & write fence:** Extend `RiskDataCleanupListeners` / `RiskDataEraser` and `CiSummaryRepository` to handle `WorkspaceErasureRequestedEvent` (`@Transactional(MANDATORY)`) and fence AI workspace persistence paths with Pattern C `WorkspaceWriteAccessRequestedEvent`.

---

## L5 — Notification Erasure & Write Fence

- **Owner:** Tien Lam | **Depends on:** `L0`
- **Input contracts:** `WorkspaceErasureRequestedEvent`, `WorkspaceWriteAccessRequestedEvent`, new `idx_notifications_workspace`
- **Allowed globs:** `backend/notification-impl/src/**`
- **Narrow check:** `cd backend && ./gradlew :notification-impl:test`
- **Done criteria:** Notification synchronously deletes `notifications`, `notification_mutes`, `notification_email_outbox`, `chat_webhook_deliveries`, and `chat_webhook_destinations` (cascading events), evicts webhook breakers, keeps global user preferences intact, acknowledges `NOTIFICATION` once, and fences writers with shared `0x7064`.

- [x] 6.1 **TDD — Notification erasure & write-fence tests:** Write failing tests covering full Notification workspace inventory (`notifications`, mutes, email outbox, T-063 webhook destinations/events/deliveries), preservation of user global preferences and other workspaces, single `NOTIFICATION` ack, rollback on failure, and denied writes on `WorkspaceWriteAccessRequestedEvent`.
- [x] 6.2 **Implement Notification erasure handler & write fence:** Add unified `@EventListener @Transactional(MANDATORY)` for `WorkspaceErasureRequestedEvent` covering `NotificationEmailCleanup` + `NotificationRepository` (`DELETE FROM notifications WHERE workspace_id = ?`) + `ChatWebhookCleanup` (`backend/notification-impl/src/main/java/io/devflow/notification/internal/ChatWebhookCleanup.java:49-59`), and wire Pattern C `WorkspaceWriteAccessRequestedEvent` into inbox/email/mute/webhook write paths.

---

## L6 — Frontend Workspace Settings, Audit Viewer & Export UI

- **Owner:** Tien Lam | **Depends on:** `L0` (frozen REST/DTO/error contracts; can run in parallel with `L1–L5` using mocked API responses)
- **Input contracts:** Frozen REST routes, DTOs, error codes, cutoff/refresh UX, archived-default fallback rules
- **Allowed globs:** `frontend/src/**`
- **Narrow check:** `cd frontend && npx vitest run src/pages/WorkspaceSettingsPage.test.tsx src/pages/WorkspaceAuditLogPage.test.tsx && npm run lint && npm run build`
- **Done criteria:** All Vitest, ESLint, and TypeScript build checks pass; inert text rendering, URL filter/cutoff sync, **Tải log mới nhất** + **Dữ liệu đến [giờ]**, paging-cap banner, CSV/JSON blob downloads without `page`, NFC exact-name delete confirmation, `workspacePreference`/`taskPullRequestCache` cleanup, and archived-default member fallback verified.

- [x] 7.1 **TDD — Frontend Vitest suite:** Add failing Vitest cases for `OWNER` vs `ADMIN` (Danger Zone delete hidden/disabled for `ADMIN`, allowed for `OWNER`) vs non-admin `403`, rename + default board settings, archived-default member entry fallback (`archived === false` check), URL deep-link/reload/back restoration, invalid filter errors, cutoff preservation on page flip/export vs cutoff reset + `page=0` on filter change or **Tải log mới nhất**, **Dữ liệu đến [giờ]** and `pageLimitReached` banner, **Tất cả / Quản trị workspace / Hoạt động board** `source` filter, CSV/JSON download omitting `page` and handling `400`/`403`/`422`/`429`/`503` ProblemDetail, exact-name confirmation (duplicate submit guard, keyboard/focus accessible `<dialog>`), session/workspace switch abort + object URL revocation, and post-delete local-state cleanup + redirect to `/workspaces`.
- [x] 7.2 **Implement settings/audit pages, API clients, routing & entry fallback:** Implement `/workspaces/:workspaceId/settings` and `/workspaces/:workspaceId/audit-logs` routes and workspace navigation links (`frontend/src/App.tsx:105-107,114-115`, `frontend/src/pages/WorkspaceManagementPage.tsx:66-67`, `.agents/skills/frontend-dev/SKILL.md:37-49`), authenticated settings/audit/export clients (`AbortSignal`, `parseProblemDetail`, blob download + URL revocation), `clearWorkspacePreference()` in `frontend/src/board/workspacePreference.ts:1-19`, `taskPullRequestCache` cleanup on deletion, and active-board check on `WorkspaceSelectionPage` / `BoardPage` entry (`frontend/src/pages/BoardPage.tsx:555-567`).

---

## L7 — Coordinator Cross-Module Integration, Verification Gates & Fresh Review

- **Owner:** Coordinator (Tien Lam) | **Depends on:** `L1–L6` merged and diff-reviewed in worktree
- **Allowed globs:** `backend/app/src/test/**`, `openspec/changes/t-064-workspace-settings-and-audit-log-ui/**`
- **Done criteria:** Every PG17/H2/frontend/OpenSpec gate passes with observed output, fresh `devflow-reviewer` and `differential-review` security pass have zero unresolved blockers, and all 4 Trello acceptance criteria are verified.

- [x] 8.1 **Cross-module PG17 & H2 integration tests (`backend/app/src/test/**`):** Add PG17 Testcontainers tests proving: (a) both arrival orders between concurrent writers (Board/GitCI/AI/Notification/Auth) and `DELETE` without deadlock or row resurrection, (b) `AccountDeletionService` synchronous Board audit anonymization racing with Board writes and `DELETE`, (c) `REPEATABLE_READ` cross-source merge consistency and unsigned UUID tie order, (d) rollback injection for each of the 4 erasure participants plus missing/duplicate acks, (e) `PENDING` attachment dual-key outbox cleanup across restart (MinIO/storage test), and (f) H2 API integration tests covering settings, audit list/export headers/bytes, and Auth invariants.
- [x] 8.2 **Backend & frontend full gates:** Run `cd backend && ./gradlew check` (includes `:verifyModuleBoundaries` and all H2 + PG17 tests) and `cd frontend && npm run lint && npm test && npm run build`; verify positive and forbidden (`403`) flows, copied filter URLs, **Tải log mới nhất**, CSV/JSON downloads, and exact-name deletion in a real browser (single local stack on ports 8080/5432).
- [x] 8.3 **Fresh independent review & security review (`devflow-apply` Step 5):** Run a fresh `devflow-reviewer` against `git diff origin/develop...HEAD` plus a `differential-review` security pass covering Auth authorization, lock/erasure fences, audit redaction, and CSV formula escaping; triage and resolve all BLOCKER/WARNING findings and re-run gates.
- [x] 8.4 **OpenSpec & acceptance validation:** Run `openspec validate t-064-workspace-settings-and-audit-log-ui --strict` and `openspec instructions apply --change t-064-workspace-settings-and-audit-log-ui --json`; confirm all tasks are complete, Flyway version has no collision with `origin/develop`, and all four Trello acceptance criteria hold.

## Workflow Follow-up (Out of Task Checkbox Scope)

- Commit, push, `gh pr create --base develop`, merge, `openspec-archive-change`, and Trello card updates are separate owner-authorized coordinator actions after approval and verification.
