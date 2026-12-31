# inbox-and-mute-ui Specification

## Purpose

Let users filter inbox notifications and manage mute settings with accessible controls while keeping duplicate realtime events out of the inbox.

## Requirements

### Requirement: Inbox dropdown provides accessible filter tabs
`NotificationDropdown` MUST render a `tablist` with filters for `all`, `unread`, `mention`, and `ci` notifications, and MUST preserve the authoritative server `unreadCount` badge.

#### Scenario: User filters inbox to mentions or CI/PR
- **WHEN** the user selects the `Nhắc tên` or `CI / PR` tab in `NotificationDropdown`
- **THEN** only matching notifications are displayed and the empty-filter state offers a reset to `Tất cả`

### Requirement: Realtime notification ingestion deduplicates by eventId
`useNotificationStore.addRealtimeNotification` MUST deduplicate incoming STOMP notifications by `id` or `eventId` without duplicating items or inflating `unreadCount`.

#### Scenario: Replayed STOMP event arrives after reconnect
- **WHEN** a realtime notification arrives with an `eventId` already present in the store
- **THEN** the existing entry is updated in place and `unreadCount` is not incremented twice

### Requirement: Notification dropdown and mute menu use semantic tokens
`NotificationDropdown`, `NotificationItem`, and `NotificationMuteMenu` MUST use `--df-*` and `--destructive` tokens for Light and Dark theme parity.

#### Scenario: Mute menu opens in Dark theme
- **WHEN** a user opens `NotificationMuteMenu` for a board or task
- **THEN** the popover, status text, error alert, and toggle button render with semantic `--df-*` variables

### Requirement: Notifications follow the language of the app
The inbox SHALL show the title and body of every known notification type in the current app language, and the server text for an unknown type.

#### Scenario: Vietnamese app
- **WHEN** a member with the Vietnamese app receives an assignment
- **THEN** its title and body are Vietnamese

### Requirement: The bell is on every signed-in page
Every signed-in page SHALL show one notification bell backed by one realtime subscription.

#### Scenario: Reports page
- **WHEN** a member on the reports page is assigned a task
- **THEN** the bell's unread count grows without a reload
