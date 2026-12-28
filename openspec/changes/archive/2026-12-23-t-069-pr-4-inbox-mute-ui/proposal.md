# Proposal: PR-4 Inbox, Mute & ProblemDetail/Retry Alignment

## Why
The production notification inbox dropdown lacks category filter tabs (`Tất cả`, `Chưa đọc`, `Nhắc tên`, `CI / PR`), deduplicates realtime STOMP events only by `id` instead of also checking `eventId`, and retains hardcoded light-mode colors in `NotificationItem`, `NotificationDropdown`, and `NotificationMuteMenu`.

## What Changes
- Add accessible Inbox filter tabs (`all`, `unread`, `mention`, `ci`) in `NotificationDropdown` with a filtered empty-state reset action while preserving authoritative `unreadCount`.
- Deduplicate realtime notifications by both `id` and `eventId` in `notificationStore` so STOMP reconnect replays do not duplicate entries or inflate `unreadCount`.
- Align `NotificationDropdown`, `NotificationItem`, and `NotificationMuteMenu` to `--df-*` and `--destructive` semantic tokens for Light and Dark themes.
- Add unit tests for inbox filter tabs and `eventId` reconnect deduplication.

## Impact
- Frontend only (`NotificationDropdown.tsx`, `NotificationItem.tsx`, `NotificationMuteMenu.tsx`, `notificationStore.ts`, `NotificationBell.test.tsx`).
- No backend or DTO changes; existing REST/STOMP and ProblemDetail/Retry-After contracts remain intact.
