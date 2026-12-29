# Proposal

## Why

Members who are away from DevFlow miss important activity. T-062 lets them choose immediate mail or one daily summary and silence noisy boards or tasks.

## What Changes

- Persist account preferences for assignment, comment, mention, CI failure and deadline risk, with scoped mutes and a private preview.
- Use a transactional outbox and asynchronous SMTP with retries, suppression checks, safe templates and delivery metrics.
- Complete task attribution where existing notifications lack the context to choose recipients safely.

## Capabilities

### New Capabilities

- `notification-email-delivery` covers email routing, preferences, suppression and daily digests.

### Modified Capabilities

- `task-comment-notifications` respects explicit in-app suppression while retaining mention precedence, feed and realtime semantics.
- `deadline-risk-detection` keeps flag publication independent of the recipient's delivery choices.

## Impact

Notification owns preferences, mutes, delivery and REST. Auth, Board and GitCI provide read-only context. App owns migrations and mail configuration. React exposes account and mute controls. Existing Mailpit supports local verification. T-059 clusters are not a prerequisite.
