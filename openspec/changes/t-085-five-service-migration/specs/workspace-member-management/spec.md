## ADDED Requirements

### Requirement: Lost authority ends the invitations issued with it
When a manager is removed, demoted, or hands over ownership, the server SHALL revoke in the same transaction every pending invitation of that person which they may no longer issue. Other pending invitations SHALL stay valid.

#### Scenario: Removed manager uses an invitation they sent before
- **WHEN** the owner removes an admin who had invited another address, and that address accepts the invitation afterwards
- **THEN** the server refuses the invitation as invalid and adds no member

#### Scenario: Owner becomes an admin through a transfer
- **WHEN** an owner with pending invitations for an admin and for a member transfers ownership
- **THEN** the invitation for the admin is revoked and the invitation for the member stays valid
