# Notification preferences and delivery

Open Account → Notification preferences. Choose in-app delivery and one email mode (off, immediate or daily) separately for assignments, comments, mentions, CI failures and deadline risk. Save before previewing. A mention takes precedence over a comment even if the mention channel is off. Other alerts and account verification email retain their existing behavior.

Use Board notifications or Task notifications to mute a scope. Unmuting a task leaves an inherited board mute intact. Mutes suppress new inbox and email delivery for the five categories and cancel pending messages. Messages already accepted by a relay cannot be recalled.

## Schedule

Select an IANA zone and local time. The digest covers the preceding local calendar day by intake time. It carries pending activity forward after downtime or a timezone change. Skipped spring clock times move to the first valid instant and repeated times use the earlier offset. A preview displays up to 50 items. Changes to visibility or preferences can remove items before delivery. Empty digests are skipped.

## API

All paths are relative to /api/v1/notifications and use the signed-in user's JWT. GET /preferences returns version, zoneId, digestTime and channels. PUT /preferences replaces the full object. On 409 reload the current version before saving. GET /mute accepts workspaceId, scope (BOARD or TASK) and targetId. POST /mute accepts the same fields and a muted boolean in the JSON body. GET /digest/preview leaves delivery state unchanged.

## Operations

Local Compose runs Mailpit at http://localhost:8025. A standalone local run needs NOTIFICATION_EMAIL_ENABLED=true, NOTIFICATION_ALLOW_INSECURE_LOCAL=true and MAIL_HOST=localhost with MAIL_PORT=1025. Use synthetic accounts. Confirm one immediate alert and one daily summary, then mute the board and verify later activity produces neither.

On a managed relay such as Resend or Brevo, provide MAIL_HOST, MAIL_PORT, MAIL_USERNAME, MAIL_PASSWORD and MAIL_FROM through deployment configuration. Startup requires a single valid MAIL_FROM address, optionally with a display name. Require MAIL_SMTP_AUTH=true and MAIL_STARTTLS=true. Keep NOTIFICATION_ALLOW_INSECURE_LOCAL=false and set FRONTEND_BASE_URL to the trusted HTTPS application origin. Enable NOTIFICATION_EMAIL_ENABLED only after checking sender verification, connection limits and TLS. No settings API accepts recipient addresses.

GitCI snapshots the attempt's linked task IDs at the first FAILED transition. A subsequent PR head update does not change which tasks receive alerts for that attempt. The snapshot follows the CI pipeline lifetime, and task deletion removes its links.

When a digest claim fails after a schedule is selected, the scheduler preserves its cutoff and defers that schedule for five minutes. Other due recipients can still be claimed. Monitor the `devflow.notification.email.digest.claim` counter for repeated deferrals.

Monitor devflow.notification.email outcomes, latency and breaker state. Inspect aggregate job counts and correlation IDs without copying addresses or message bodies. Verify connectivity, TLS, relay limits and sender policy before recovery. A transient failure backs off with jitter. Five unsuccessful attempts or a permanent error can end delivery. Avoid blind resends because a crash after SMTP acceptance can produce a duplicate. Disable dispatch to pause processing. Preserve the additive schema for recovery.

The receipt and outbox transaction starts at Notification intake. A process crash between upstream commit and event delivery can lose a signal. User deletion cascades delivery state, workspace removal purges scoped work, and retention removes completed work after 30 days and unreferenced receipts after 90 days.

## Workspace chat webhooks

Admins can push the same four alert families into a workspace's Slack, Discord or Microsoft Teams channel. This is workspace-level delivery and is **independent of user preferences, mutes and email settings**: a member who mutes a board or turns a channel off still causes the workspace webhook to fire, and a destination with no subscribed event family delivers nothing. The four families map onto the existing events `ci.task_failed` (`CI_FAILURE`), `git.pr_opened` (`PR_OPENED`), `git.pr_merged` (`PR_MERGED`) and `risk.deadline_flagged` (`DEADLINE_RISK`); no new `DevFlowEvent` is introduced.

Only an `OWNER` or `ADMIN` of the workspace can read or change destinations (a plain `MEMBER` gets `403 WORKSPACE_ADMIN_REQUIRED`, a non-member gets `404 WORKSPACE_NOT_FOUND`, and an Auth lookup failure fails closed with `503`). Every query is scoped by both workspace and destination id, so a destination id from another workspace returns `404 WEBHOOK_NOT_FOUND`. The REST surface lives under `/api/v1/workspaces/{workspaceId}/webhooks`: `GET` lists, `POST` creates (`201`), `PUT /{webhookId}` updates, `DELETE /{webhookId}` removes (`204`), and `POST /{webhookId}/test` sends one sample message and answers `200` with `success`, `outcome`, `httpStatus` and the destination's `circuitBreakerState`. Errors are RFC 7807 `ProblemDetail` bodies: `400 INVALID_WEBHOOK_REQUEST` (with an `errors` map of field messages), `400 WEBHOOK_TARGET_BLOCKED`, `403 WORKSPACE_ADMIN_REQUIRED`, `404 WORKSPACE_NOT_FOUND`, `404 WEBHOOK_NOT_FOUND`, `429 NOTIFICATION_RATE_LIMITED` with `Retry-After`, and `503 WEBHOOK_SECRET_STORAGE_UNAVAILABLE`.

**The URL is the credential.** Slack, Discord and Teams incoming webhooks authenticate through the unguessable path inside the URL, so DevFlow treats the whole URL as a secret. It is encrypted at rest with AES-256-GCM (96-bit random nonce, 128-bit tag, envelope `v1:<keyVersion>:<base64url(nonce||ciphertext)>`, associated data `workspaceId:webhookId` so a ciphertext cannot be replayed into another workspace or destination). Only a server-derived mask is ever stored alongside it and returned to clients, for example `https://hooks.slack.com/services/…/****abcd`; the raw URL never appears in a response, an exception message, a log line or a metric label. A `PUT` that omits `url` (rename, event change, enable/disable) keeps the stored ciphertext untouched and is not re-validated; a `PUT` that supplies a URL replaces the credential after full admission. If the deployment has no usable key, creates and replacements fail closed with `503 WEBHOOK_SECRET_STORAGE_UNAVAILABLE` and existing destinations keep serving their stored mask instead of being decrypted.

**SSRF policy (admission and connect time).** A URL must be HTTPS on port 443 (or with no explicit port), at most 2048 characters, without user-info, fragment, control characters or `.`/`..` path segments. Every resolved address must be globally routable: private, loopback, link-local, CGNAT (`100.64/10`), unique-local (`fc00::/7`, `fe80::/10`), multicast, unspecified, documentation, benchmark and cloud-metadata ranges (including `169.254.169.254` and the Alibaba/OCI metadata addresses) are rejected with `400 WEBHOOK_TARGET_BLOCKED`, and the rejection never echoes the URL, its path or its host. Delivery pins the validated addresses: the `httpclient5` transport resolves through a validating, deadline-bounded resolver and hands the validated address array to the connection manager, which does not perform a second lookup, so a DNS answer that changes after validation cannot redirect the connection (no DNS rebinding/TOCTOU). Redirects, automatic retries, cookie management and auth caching are disabled; connect timeout is 5 s and response timeout 10 s. Any `3xx` answer is recorded as `WEBHOOK_REDIRECT_BLOCKED` and is neither followed nor retried.

**Operator-extensible host allow-list.** By default (`true`) a destination host must also match the configured pattern list for its platform, so a public HTTPS host that is not Slack/Discord/Teams is refused with a `400` that names only the platform, never the allow-list. All patterns are deployment configuration, never Java constants, under `devflow.notification.webhooks`:

```yaml
devflow:
  notification:
    webhooks:
      key: ${NOTIFICATION_WEBHOOK_SECRET_KEY:}
      current-key-version: ${NOTIFICATION_WEBHOOK_SECRET_KEY_VERSION:1}
      host-allow-list-enabled: ${NOTIFICATION_WEBHOOKS_HOST_ALLOW_LIST_ENABLED:true}
      worker-enabled: ${NOTIFICATION_WEBHOOKS_WORKER_ENABLED:true}
      retention-days: ${NOTIFICATION_WEBHOOKS_RETENTION_DAYS:30}
      retention-cron: "${NOTIFICATION_WEBHOOKS_RETENTION_CRON:0 45 3 * * *}"
      allowed-hosts:
        slack:
          - hooks.slack.com
        discord:
          - discord.com
          - discordapp.com
          - ptb.discord.com
          - canary.discord.com
        teams:
          - "*.webhook.office.com"
          - "*.logic.azure.com"
          - "*.environment.api.powerplatform.com"
```

A `*.` entry matches any subdomain of that suffix; a bare entry must match the host exactly. Matching is case-insensitive. All three Teams host families ship by default because tenant webhooks moved between `*.webhook.office.com`, `*.logic.azure.com` and `*.environment.api.powerplatform.com`. **To add a host pattern without a code release**, append it to the relevant platform list in the deployment configuration (a config server, an externalized `application.yml` or the equivalent environment-specific override) and restart the backend so the bound properties pick it up; an empty list fails closed and refuses every host for that platform.

Setting `host-allow-list-enabled=false` is an explicit **security downgrade**: any public HTTPS host on port 443 becomes an admissible destination, so a workspace admin could point deliveries at a service they control. The non-public address matrix, DNS pinning and redirect refusal stay enforced, but the provider restriction is gone. Keep it `true` anywhere real users share workspaces.

**Configuration keys** (verbatim from `backend/app/src/main/resources/application.yml`; all are optional and default as shown):

| Environment variable | Property | Default |
|---|---|---|
| `NOTIFICATION_WEBHOOK_SECRET_KEY` | `devflow.notification.webhooks.key` | empty; writes fail closed until set |
| `NOTIFICATION_WEBHOOK_SECRET_KEY_VERSION` | `devflow.notification.webhooks.current-key-version` | `1` |
| `NOTIFICATION_WEBHOOKS_HOST_ALLOW_LIST_ENABLED` | `devflow.notification.webhooks.host-allow-list-enabled` | `true` |
| `NOTIFICATION_WEBHOOKS_WORKER_ENABLED` | `devflow.notification.webhooks.worker-enabled` | `true` |
| `NOTIFICATION_WEBHOOKS_RETENTION_DAYS` | `devflow.notification.webhooks.retention-days` | `30` |
| `NOTIFICATION_WEBHOOKS_RETENTION_CRON` | `devflow.notification.webhooks.retention-cron` | `0 45 3 * * *` |

`NOTIFICATION_WEBHOOK_SECRET_KEY` must be a base64-encoded 256-bit key (32 bytes); any standard or URL-safe base64 alphabet is accepted. Only the configured `current-key-version` can decrypt today: a ciphertext whose envelope names another version is reported as `WEBHOOK_SECRET_UNREADABLE`, so rotating the key or bumping the version requires re-saving each destination's URL. The stored `url_key_version` records which key encrypted each row for a future multi-key rotation. The worker also polls on the `devflow.notification.webhooks.poll-ms` property (default `5000`), which has no environment placeholder in `application.yml` today.

**Queued delivery and rollback.** Each matching event enqueues one durable row per destination (deduplicated by `(destination_id, event_id)`), rendered at enqueue time inside a short local transaction; no outbound call ever runs inside a transaction. The scheduler claims rows with a two-minute lease (`FOR UPDATE SKIP LOCKED` plus a claim token), retries transient failures with jittered exponential backoff (30 s doubling, capped at 1 hour, at most five attempts), and opens a per-destination circuit breaker after repeated failures so one broken endpoint cannot starve the others. To pause delivery without losing work, set `NOTIFICATION_WEBHOOKS_WORKER_ENABLED=false` and restart: the scheduler stops polling while `PENDING` and `PROCESSING` rows stay in `chat_webhook_deliveries`, so enabling it again resumes from the queue. Only terminal rows (`SENT`, `FAILED`, `CANCELLED`) are eligible for the retention sweep after `NOTIFICATION_WEBHOOKS_RETENTION_DAYS`, so pending work survives any retention run. Disabling a single destination instead cancels its queued work and clears its breaker.

The URL cipher intentionally duplicates `gitci-impl`'s `RepositorySecretCipher` as `ChatWebhookCipher` in `notification-impl`: module boundaries forbid importing another module's `internal` package, so the pattern is copied with a pointer between both classes and a follow-up ticket to extract a shared helper into `:common`. Both use the same envelope and AAD conventions, so a future extraction is mechanical.
