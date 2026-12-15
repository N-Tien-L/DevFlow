# Proposal

## Why

Workspace collaboration and MCP access can already be managed through backend APIs, but users lack a single interface to invite and manage team members or securely manage their personal access tokens. The UI should expose the existing contracts while adding only the missing membership management operations, preserving owner/admin authorization and one-time PAT disclosure.

- **Author:** Tien Lam (@tienlam15)
- **Trello:** [T-057](https://trello.com/c/ukEqGV45/76-t-057-build-workspace-member-invitation-personal-access-token-pat-management-ui) (To Do)

Acceptance criteria from the ticket:
- “Build Workspace Members & Invitations UI backed by existing `WorkspaceController` / `WorkspaceInvitationService` APIs: invite by email + role (`MEMBER`/`ADMIN`, respecting owner-only admin invite rule), view & revoke pending invitations, list workspace members, manage roles/remove/transfer ownership with confirmation & ProblemDetail error handling.”
- “Build Personal Access Token (PAT) Management UI in Account/Settings backed by existing `PersonalAccessTokenController`: create token with name/expiry, display raw token **once** with copy button + MCP snippet, list active tokens (prefix/last-used/expiry), revoke token.”
- “Out of scope: 2FA/MFA, board-level permissions, session management.”

## What Changes

- Add workspace members and pending-invitation views with invite, revoke, role-management, member-removal, and ownership-transfer actions; require explicit confirmation for destructive or ownership-changing operations.
- Reuse existing authenticated member-list, invitation, transfer, and PAT endpoints. Add Auth APIs for role changes and member removal because these operations are not currently exposed; expose role data required by the UI without widening member visibility.
- Add PAT create/list/revoke UI using the existing token endpoints. The creation response is no-store and returns the raw token once; the UI presents it once with copy and MCP connection instructions and never attempts to retrieve it again.
- Present RFC 7807 failures as actionable, non-sensitive UI states and keep all mutations protected by server-side membership/role checks and existing rate limits.

## Capabilities

### New Capabilities

- `workspace-member-management`: member/invitation UI flows and owner/admin authorization for workspace collaboration management.
- `personal-access-token-management`: authenticated PAT lifecycle UI and one-time secret presentation.

### Modified Capabilities

None. The existing `mcp-server` requirement covers token authentication and MCP calls, not token lifecycle management UI.

## Impact

| Module | Change | Owner |
|---|---|---|
| `auth-impl` / `auth-api` | Reuse current member/invitation/transfer and PAT APIs; add role and member-removal APIs not currently present | Tien Lam |
| `frontend` | Workspace members/invitations surfaces and Account/Settings PAT management | Tien Lam |

**Observed API gap:** member listing, invitation create/list/revoke, ownership transfer, and PAT create/list/revoke exist. Role changes and member removal do not currently have REST operations and must be added before the corresponding UI controls can work.

**Authorization assumption:** only the workspace owner can transfer ownership, change member roles, or remove another member; owners and admins can manage invitations, while every workspace member may view the member list. The owner cannot be removed or leave without transferring ownership.

**Out of scope:** 2FA/MFA, board-level permissions, session management, email-invitation redesign, and changing MCP token authentication semantics.
