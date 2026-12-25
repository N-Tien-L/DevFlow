## ADDED Requirements

### Requirement: An owner can disconnect a repository without losing history
`DELETE /api/v1/gitci/workspaces/{workspaceId}/repositories/{repositoryId}` SHALL be available to a workspace OWNER only. It SHALL erase the stored secrets, refuse later deliveries, stop pending GitHub reads and remove the connection from the list. Commits, pull requests and CI runs already on tasks SHALL remain.

#### Scenario: Owner disconnects
- **WHEN** an OWNER disconnects a connection of their workspace
- **THEN** the response is 204, no webhook secret remains stored, and a delivery signed with the old secret gets 401

#### Scenario: Not the owner
- **WHEN** an ADMIN or MEMBER tries to disconnect or check a connection
- **THEN** the response is 403 with code `WORKSPACE_OWNER_REQUIRED` and nothing changes

#### Scenario: Unknown, foreign or already disconnected
- **WHEN** the connection does not exist in that workspace or is already disconnected
- **THEN** the response is 404 with code `REPOSITORY_NOT_FOUND`

#### Scenario: Reconnected in the same workspace
- **WHEN** a manager registers the same `owner/name` again
- **THEN** the connection returns with its history, a new secret and status `PENDING` until GitHub sends a signed ping

#### Scenario: Connected by another workspace
- **WHEN** another workspace registers a disconnected repository
- **THEN** it gets a new connection without any of the earlier history

### Requirement: An owner can check whether a connection is ready
`POST /api/v1/gitci/workspaces/{workspaceId}/repositories/{repositoryId}/test` SHALL report the first problem that stops deliveries, using only server configuration, a sign-and-verify round trip with the stored secret and the recorded deliveries. It SHALL NOT call GitHub, change the connection or return a secret.

#### Scenario: Ready
- **WHEN** GitHub has verified the repository and its latest delivery was processed
- **THEN** the result is `READY` with the time and event name of that delivery

#### Scenario: Something needs fixing
- **WHEN** the receiver is off, no public callback URL is configured, the secret cannot be read, no signed ping has arrived, or the latest delivery failed
- **THEN** the result is `RECEIVER_DISABLED`, `CALLBACK_URL_MISSING`, `SECRET_UNREADABLE`, `WAITING_FOR_PING` or `LAST_DELIVERY_FAILED`, in that order of precedence
