## ADDED Requirements

### Requirement: Provider credentials are ready before a read
The system SHALL fetch the GitHub App installation token of each configured repository after startup and before its expiry, without a user request. A failed fetch SHALL NOT stop the service, and the next read or refresh tries again.

#### Scenario: First pull request after a restart
- **WHEN** a member opens a pull request after the scheduled fetch succeeded
- **THEN** the read needs no token exchange
