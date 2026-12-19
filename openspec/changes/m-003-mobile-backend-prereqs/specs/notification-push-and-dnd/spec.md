## ADDED Requirements

### Requirement: Mobile push devices can be registered, listed masked, and removed
Authenticated, rate-limited POST /api/v1/notifications/devices SHALL validate Expo tokens and IOS or ANDROID, revoke another owner’s registration, upsert by user and token, evict the oldest above maxDevicesPerUser (default 10) and return 200 or 201 with masked tokenPreview. GET SHALL list only owned active devices with masked tokens. DELETE /{deviceId} SHALL revoke an owned device (204) or return 404 DEVICE_NOT_FOUND.

#### Scenario: Shared device switched between users
- **WHEN** User B registers the same Expo push token previously active for User A
- **THEN** User A's active token row is revoked and User B's token becomes active

#### Scenario: Cross-user device deletion
- **WHEN** User A calls `DELETE /api/v1/notifications/devices/{userBDeviceId}`
- **THEN** the response is 404 with code `DEVICE_NOT_FOUND` and User B's device stays active

### Requirement: Expo Push dispatcher respects Quiet Hours, Snooze, and critical bypass outside DB transactions
When enabled, Expo delivery SHALL run after commit on a bounded executor with timeouts, bounded exponential retries and a circuit breaker. Revoke DeviceNotRegistered tokens in a separate transaction. Respect pushEnabled unconditionally. During local quiet hours (including overnight) or snooze, suppress pushes unless critical bypass is enabled for CI_FAILURE or HIGH DEADLINE_RISK.

#### Scenario: Overnight Quiet Hours suppresses comment but bypasses critical CI failure
- **WHEN** Quiet Hours is `22:00`–`07:00` (`Asia/Ho_Chi_Minh`), `criticalBypassEnabled=true`, and local time is `23:30`
- **THEN** a `COMMENT` push is suppressed while a `ci.task_failed` push and a `HIGH` `DEADLINE_RISK` push are delivered

#### Scenario: DeviceNotRegistered auto-revokes token
- **WHEN** the Expo Push API responds with ticket error `DeviceNotRegistered`
- **THEN** that device token row is marked `revoked_at = now` and excluded from subsequent pushes

### Requirement: Users can permanently delete their own notifications
`DELETE /api/v1/notifications/{id}` SHALL hard-delete the notification row scoped to the authenticated recipient (`204 No Content`), leaving `notification_receipts` intact so event deduplication continues to work. Unknown, already-deleted, or foreign notification IDs SHALL return `404 NOTIFICATION_NOT_FOUND`.

#### Scenario: Owner deletes notification
- **WHEN** the recipient deletes an existing notification
- **THEN** the response is 204, unread count decreases if it was unread, and subsequent `DELETE` returns 404 `NOTIFICATION_NOT_FOUND`
