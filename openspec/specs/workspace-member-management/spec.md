# workspace-member-management Specification

## Purpose

Gives workspace members a safe interface for discovering collaborators, managing invitations, and performing owner-controlled membership changes.

## Requirements

### Requirement: Members can view a workspace roster with roles
An authenticated workspace member SHALL be able to view a paginated member roster for that workspace, including each member's role and the information needed to identify them.

#### Scenario: Member opens the roster
- **WHEN** a workspace member opens member management
- **THEN** the roster shows the workspace's members and their current roles, with pagination for larger workspaces

#### Scenario: User requests another workspace's roster
- **WHEN** a caller who is not a member requests the roster for a workspace
- **THEN** the server returns the existing non-disclosing not-found or authorization response and no member data

### Requirement: Owners and admins can invite members by email
An owner or admin SHALL be able to invite an email address as `MEMBER` or `ADMIN`; only the owner may invite an `ADMIN`, and invalid, duplicate, or over-quota invitations SHALL be rejected.

#### Scenario: Owner invites a member or admin
- **WHEN** the owner submits a valid email and allowed role
- **THEN** a pending invitation is created and appears in the pending list

#### Scenario: Admin attempts an admin invitation
- **WHEN** an admin submits an invitation with role `ADMIN`
- **THEN** the server rejects the request and creates no invitation

#### Scenario: Invalid or duplicate invitation
- **WHEN** the email is invalid, an unexpired invitation already exists, or the workspace invitation limit is reached
- **THEN** the UI displays the API's safe validation or conflict problem and does not report success

### Requirement: Owners and admins can view and revoke pending invitations
An owner or admin SHALL be able to view unexpired pending invitations and revoke a pending invitation belonging to that workspace.

#### Scenario: Invitation is revoked
- **WHEN** an authorized manager confirms revocation of a pending invitation
- **THEN** the invitation is revoked and disappears from the pending list

#### Scenario: Invitation is no longer pending or belongs elsewhere
- **WHEN** a manager revokes an unknown, expired, used, or foreign-workspace invitation
- **THEN** the server returns a non-disclosing not-found problem and no other workspace's invitation is changed

### Requirement: Only the owner can change member roles or remove members
The owner SHALL be able to promote a `MEMBER` to `ADMIN`, demote an `ADMIN` to `MEMBER`, and remove a non-owner member. The owner role SHALL only change through ownership transfer.

#### Scenario: Owner changes a member role or removes a member
- **WHEN** the owner confirms a valid role change or member removal
- **THEN** the change is applied and the roster reflects the new membership state

#### Scenario: Non-owner attempts member administration
- **WHEN** an admin or member attempts to change a role or remove another member
- **THEN** the server rejects the mutation and leaves the roster unchanged

#### Scenario: Owner or last owner would be removed
- **WHEN** a request targets the workspace owner or would leave the workspace without an owner
- **THEN** the server rejects it and preserves the ownership invariant

### Requirement: Ownership transfer requires confirmation and an active member target
The owner SHALL be able to transfer ownership only to another active workspace member; after transfer, the former owner becomes an admin.

#### Scenario: Owner confirms transfer
- **WHEN** the owner confirms transfer to an eligible member
- **THEN** the target becomes owner and the former owner becomes admin

#### Scenario: Transfer target is invalid or caller is not owner
- **WHEN** the target is inactive, is not a workspace member, or the caller is not the owner
- **THEN** the server rejects the transfer without changing ownership

### Requirement: Management actions show confirmation and API problems
The UI SHALL require explicit confirmation before revoking an invitation, removing a member, or transferring ownership, and SHALL present RFC 7807 failures without exposing internal details.

#### Scenario: Destructive action is cancelled
- **WHEN** a user dismisses a confirmation dialog
- **THEN** no mutation request is sent

#### Scenario: Management request fails
- **WHEN** an action fails due to authentication, authorization, validation, rate limiting, conflict, or server error
- **THEN** the UI shows an appropriate safe problem message, preserves the current data state, and offers retry only when it is safe

### Requirement: Lost authority ends the invitations issued with it
When a manager is removed, demoted, or hands over ownership, the server SHALL revoke in the same transaction every pending invitation of that person which they may no longer issue. Other pending invitations SHALL stay valid.

#### Scenario: Removed manager uses an invitation they sent before
- **WHEN** the owner removes an admin who had invited another address, and that address accepts the invitation afterwards
- **THEN** the server refuses the invitation as invalid and adds no member

#### Scenario: Owner becomes an admin through a transfer
- **WHEN** an owner with pending invitations for an admin and for a member transfers ownership
- **THEN** the invitation for the admin is revoked and the invitation for the member stays valid
