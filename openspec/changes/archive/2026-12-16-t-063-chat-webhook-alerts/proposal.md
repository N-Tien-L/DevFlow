# Proposal

## Why

Incidents that DevFlow already detects — a CI failure, a pull request opening or merging, a deadline slipping — are
only visible to members who open DevFlow and read their inbox. Teams coordinate in chat, so a workspace admin should
be able to push those alerts into the team's Slack, Discord or Teams channel and have the whole team see them at once.

Trello card: T-063 "Add Slack / Discord / Teams Webhook Alerts for CI, PR & Deadline Risk"
(`6b1cd83c41404c0a6c9145ac`).

Acceptance criteria, verbatim:

1. Workspace admin cấu hình được webhook Slack/Discord/Teams và nút "Test" gửi message mẫu thành công tới URL hợp lệ.
2. CI fail, PR update và deadline risk tạo message đúng format của từng provider và đúng nội dung sự kiện.
3. URL webhook được validate chống SSRF (chặn localhost, IP private và metadata endpoint) với lỗi 4xx rõ ràng.
4. Retry + circuit breaker hoạt động: endpoint lỗi liên tục thì mạch mở, có metric và luồng chính không bị chặn.

## What Changes

- Add a workspace-scoped chat webhook destination resource: `POST`/`GET`/`PUT`/`DELETE`
  `/api/v1/workspaces/{workspaceId}/webhooks` and `POST /api/v1/workspaces/{workspaceId}/webhooks/{webhookId}/test`,
  restricted to workspace `OWNER`/`ADMIN` via existing `AuthApi.findWorkspacesForUser` (no `auth-api`/`auth-impl`
  change).
- Store the incoming webhook URL as the credential itself: encrypted at rest with AES-GCM (AAD `workspaceId:webhookId`,
  module-local cipher mirroring `RepositorySecretCipher`), never returned in plaintext by any response, masked in every
  API response, log and UI. `PUT` omitting the URL keeps the stored credential intact; missing key fails closed with
  `503 WEBHOOK_SECRET_STORAGE_UNAVAILABLE` on write while reads continue serving the mask.
- Validate every new or replaced URL against SSRF at admission and connect time using Apache `httpclient5`
  (one coordinator-owned BOM-managed line in `notification-impl/build.gradle.kts`) with DNS pinning (`PublicDns` +
  connection manager), HTTPS on port 443 only, no redirects (`WEBHOOK_REDIRECT_BLOCKED`), no localhost/private/
  link-local/CGNAT/ULA/metadata targets, and a **strict configurable provider host allow-list** (default ON, with all
  three Teams host families shipped in configuration and operator-extensible without a release).
- Deliver three existing event families to every enabled destination: CI failure (`ci.task_failed`), PR opened/merged
  (`git.pr_opened`, `git.pr_merged` — no `git.pr_updated` event), and deadline risk (`risk.deadline_flagged`),
  formatted per provider (Slack Block Kit, Discord embeds, Teams MessageCard).
- Deliver asynchronously through a dedicated durable Notification-owned outbox (`chat_webhook_destinations`,
  `chat_webhook_destination_events`, `chat_webhook_deliveries`) with leases, bounded exponential backoff, and a
  **per-destination** Resilience4j circuit breaker (bounded-cardinality metrics, zero destination UUID tags), so a dead
  endpoint neither blocks the publishing transaction nor starves other destinations.
- Add a dedicated workspace webhook settings screen (`WorkspaceWebhookSettingsPage.tsx` at
  `/workspaces/:workspaceId/webhooks`, routed next to `/workspaces/:workspaceId/repositories` and linked from
  `BoardTopBar`), keeping T-062's user-level `NotificationSettingsSection` untouched.
- **Not breaking**: no existing event contract, notification preference, inbox or email behaviour changes.

## Capabilities

### New Capabilities

- `chat-webhook-alerts`: workspace chat webhook destinations — administration contract, credential protection, SSRF
  admission and configurable host allow-list, event-to-message mapping, per-provider formatting, retry and
  per-destination circuit-breaker behaviour, bounded-cardinality observability and lifecycle cleanup.

### Modified Capabilities

None. No existing capability's requirement changes: `notification-email-delivery` describes per-user in-app and email
choices and is untouched; chat webhooks are a workspace-level channel that does not read, gate on or modify a user's
preferences or mutes, and that independence is stated as a requirement inside the new capability instead of rewriting
an archived spec. `deadline-risk-detection` already promises that flags are published independently of delivery
choices, and stays true. `task-pull-request-details` covers reading PR detail, not alerting.

## Impact

Modules and ownership (AGENTS.md section 1.1):

- **Notification — Tien Lam.** Owns webhook destinations, cipher, SSRF validator + pinned `httpclient5` transport
  (1-line BOM-managed `httpclient5` build dependency applied by coordinator; Resilience4j is already present in
  `notification-impl/build.gradle.kts:8`), event mapping, provider formatting, dedicated outbox worker and
  per-destination breaker, REST contract, rate limiting and cleanup. New tables belong to Notification.
- **App — Tien Lam (shared, merge owner).** Owns the single new Flyway migration (next free version — `V40` against
  current base `V39`, re-verified at integration time) and new configuration keys (including configurable host
  allow-lists).
- **Frontend — Tien Lam.** New `WorkspaceWebhookSettingsPage.tsx`, route in `App.tsx`, menu entry in `BoardTopBar.tsx`,
  API client, types and Vitest coverage.
- **Auth (Tien Lam), Git & CI (Xuan Le), Board (Xuan Le), AI (Tien Lam): read-only, no change.** Reuses existing
  `AuthApi.findWorkspacesForUser`, `BoardApi.findTask`/`findTaskContext`, and the four existing events. No new
  `DevFlowEvent` is introduced (D9 Option A).

Consumed contracts today: `CiTaskFailedEvent`, `GitPrOpenedEvent`, `GitPrMergedEvent`, `RiskDeadlineFlaggedEvent`,
`WorkspaceDeletedEvent` (`:common`), `AuthApi.findWorkspacesForUser` (`:auth-api`),
`BoardApi.findTask`/`findTaskContext` (`:board-api`).

**Effort correction:** Real effort is **L (5–6 days)** rather than the `M (3d)` currently shown on Trello card T-063:
the scope spans ~29 tasks across an AES-GCM credential cipher, a validating DNS resolver with pinned `httpclient5`,
three provider formatters, a durable outbox worker with per-destination circuit breakers, the REST admin contract, a
dedicated workspace settings page, documentation, and a security pass. Updating the Trello card's effort estimate from
`M (3d)` to `L (5–6d)` is **proposed to the owner** and is **not** performed automatically in this planning pass.

Out of scope:

- Inbound chat slash commands or bot accounts; only outbound incoming webhooks.
- Per-user chat subscriptions, channel routing by board or by mention, and thread replies.
- Arbitrary HTTP methods, custom headers, request signing or URL templates (the URL itself is the credential).
- A new `git.pr_updated` event family, PR review-state alerts and commit-level alerts.
- SMTP, inbox and email preference changes (owned by T-062 and untouched).
- Backfilling historical events; delivery starts from the first event after a destination is enabled.
