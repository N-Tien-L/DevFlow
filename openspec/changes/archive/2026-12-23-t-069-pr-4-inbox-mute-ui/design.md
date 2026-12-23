# Design: PR-4 Inbox, Mute & ProblemDetail/Retry Alignment

## Decisions
- **Inbox filtering**: Client-side filter tabs (`Tất cả`, `Chưa đọc`, `Nhắc tên`, `CI / PR`) filter the loaded notification stream without mutating authoritative `unreadCount`.
- **STOMP replay dedupe**: Match existing notifications by `id` OR non-empty `eventId` in `addRealtimeNotification` so replayed events update in place idempotently.
- **Token alignment**: Use `--df-surface`, `--df-surface-subtle`, `--df-border`, `--df-ink`, `--df-ink-secondary`, `--df-ink-muted`, `--df-brand`, `--df-tint`, and `--destructive` across dropdown, items, and mute menu.
