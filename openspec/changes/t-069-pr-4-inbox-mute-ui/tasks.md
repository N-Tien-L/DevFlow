## 1. Inbox, Mute & Dedupe Alignment

- [x] 1.1 Add `Tất cả` / `Chưa đọc` / `Nhắc tên` / `CI / PR` filter tabs and filtered empty state to `NotificationDropdown`
- [x] 1.2 Deduplicate realtime notifications by `eventId` in `notificationStore`
- [x] 1.3 Align `NotificationDropdown`, `NotificationItem`, and `NotificationMuteMenu` to `--df-*` semantic tokens

## 2. Verification & Delivery

- [x] 2.1 Add unit tests for inbox filtering and `eventId` deduplication in `NotificationBell.test.tsx`
- [x] 2.2 Run `openspec validate`, `npm run lint`, notification/retry tests, and `npm run build`
- [ ] 2.3 Push branch and open PR-4 against `develop`
