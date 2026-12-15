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
