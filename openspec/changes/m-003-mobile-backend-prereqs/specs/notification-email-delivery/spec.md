## ADDED Requirements

### Requirement: Workspace-scoped mutes and mute listing
WORKSPACE mutes SHALL require membership and targetId equal to workspaceId. BOARD inherits WORKSPACE and TASK inherits both across inbox, push, email and digest preview. GET /api/v1/notifications/mutes SHALL list owned active mutes with optional workspaceId filtering. Cleanup SHALL distinguish workspace and board IDs.

#### Scenario: Workspace mute suppresses child board and task notifications
- **WHEN** a member mutes a workspace via `POST /api/v1/notifications/mute` with `scope="WORKSPACE"` and `targetId=workspaceId`
- **THEN** `GET /api/v1/notifications/mute` for a board or task inside that workspace reports `effectiveMuted: true` and `GET /api/v1/notifications/mutes` includes the workspace mute

### Requirement: Preferences API stays backward compatible while adding push and Quiet Hours controls
`GET /api/v1/notifications/preferences` SHALL return `pushEnabled`, `quietHoursEnabled`, `quietHoursStart`, `quietHoursEnd`, `criticalBypassEnabled`, and `snoozeUntil` in addition to `version`, `zoneId`, `digestTime`, and `channels`. `PUT /api/v1/notifications/preferences` SHALL treat those new fields as optional so legacy 4-field requests preserve existing push/DND settings.

#### Scenario: Legacy 4-field SPA update
- **WHEN** the web SPA sends `PUT /api/v1/notifications/preferences` with only `version`, `zoneId`, `digestTime`, and `channels`
- **THEN** the response is 200 and previously saved `pushEnabled` and Quiet Hours values remain unchanged
