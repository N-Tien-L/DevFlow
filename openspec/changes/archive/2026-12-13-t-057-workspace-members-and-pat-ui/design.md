# Design

## Context

See `proposal.md` for motivation. `AuthController` already lists a member's workspaces and returns paginated workspace members, but the member summary has no role. `WorkspaceController` and `WorkspaceInvitationService` already support invitations and ownership transfer with owner/admin checks. `PersonalAccessTokenController` already supports create/list/revoke; create responses are no-store and return the raw token once, while summaries expose only a prefix and metadata. No role-change or member-removal REST operation currently exists.

## Goals / Non-Goals

**Goals:**
- Keep workspace membership authorization and mutation in Auth and return the least information the UI needs.
- Reuse existing invitation, transfer, and PAT contracts rather than duplicate backend behavior in the frontend.
- Make role changes, member removal, transfer, and PAT revocation deliberate and recoverable through clear UI states.
- Ensure a PAT is not persisted or copied into project-scoped configuration by the UI.

**Non-Goals:**
- Changing PAT authentication, token hashing, MCP server behavior, invitation delivery, or ownership semantics.
- Adding schema tables or cross-module events unless implementation discovery reveals a required existing-domain contract.

## Decisions

### Workspace member APIs and authorization

Keep the current paginated member-list route in `AuthController`; add the current role to its response using the existing Auth-owned membership row. The UI can retain the existing member search and pagination behavior while displaying a role badge. Do not expose email addresses or add member details not needed for this workflow.

Add authenticated role-update and member-removal operations under the existing workspace routes, with service methods in `auth-impl`. Use workspace/member row locks and validate both actor and target membership within the same transaction. Only the owner can change a member between `MEMBER` and `ADMIN` or remove a non-owner; the owner row can only change through the existing ownership-transfer service. Admins retain the existing invitation-management permission, including the owner-only rule for inviting an admin. Give the new mutations per-user rate limits and stable RFC 7807 problem codes. Preserve a discoverable not-found response for foreign workspace/member IDs.

No new `DevFlowEvent` is required: these are Auth-owned synchronous REST operations, and no other module currently owns a row that must be atomically changed by role mutation or removal. Board and notification realtime authorization already rechecks current membership. If implementation finds a durable cross-module cleanup obligation, stop and revise this design rather than importing another implementation.

When a workspace member is removed, an existing task assigned to that member remains editable if a full PUT retains the same assignee ID. `TaskManagementService.replaceTask` validates membership only for a new or changed assignee, preserving existing cards without allowing new assignments to former members.

### Frontend surfaces and errors

Add workspace member/invitation management to the existing workspace navigation, using `/api/v1/auth/workspaces/{id}/members`, the existing invitation list/create/revoke and transfer routes, and the new role/remove routes. Derive controls from the caller's workspace role, but treat the server as authoritative: role changes can race, and every endpoint repeats the permission check. Use the existing confirmation dialog patterns before invitation revoke, member removal, or transfer. On `ProblemDetail`, retain the form and roster, show the stable safe message/code, and refresh after success.

Use the existing Auth request helper and `problemDetail` parser; do not make raw component-level fetch calls. Paginated roster requests remain bounded by the current API page size and current workspace scope.

### PAT lifecycle UI

Add a PAT section to `AccountPage` using the existing authenticated requests:
- `POST /api/v1/auth/tokens` for creation, with a validated name and optional `expiresInDays` from 1–365; expose a clear “never expires” choice because the API treats an omitted lifetime as no expiry.
- `GET /api/v1/auth/tokens` for non-revoked metadata. Display expired entries as expired (the endpoint includes an `expired` flag) and never expect a raw token from list.
- `DELETE /api/v1/auth/tokens/{id}` after confirmation.

Keep the raw token only in component state after the no-store create response; clear it when the one-time view closes, on navigation/unmount, and on account change. Provide copy feedback for the token and a generated MCP connection snippet based on `docs/MCP_CLIENT_SETUP.md`; explicitly warn users not to place the token in a committed project `.mcp.json`. A clipboard failure leaves the one-time value visible for manual copy but is never reported as a successful copy.

### Data and domain events

No Flyway migration is planned: membership and PAT persistence already exist and this change adds no tables. No `DevFlowEvent` is added or changed. Cross-module dependencies remain through the existing `auth-api`; no implementation package crosses module boundaries.

### Security, observability, and resilience

- **Authentication/authorization and IDOR:** all requests require the authenticated user. Auth checks workspace membership and the exact role in the service for every read or mutation; target membership must belong to the requested workspace. PAT endpoints remain owner-scoped, so a foreign token ID returns a non-disclosing error. The UI is not an authorization boundary.
- **Input validation / abuse:** rely on the current invitation email normalization, role constraints, pending-invitation quota, existing mutation rate limits, and PAT name/lifetime validation; add equivalent server validation and rate limits for role/removal actions. Do not include email, raw PAT values, or request bodies in logs.
- **Observability:** reuse existing workspace invitation/transfer and PAT metrics; add low-cardinality success/forbidden/invalid outcomes for new membership mutations. Record no member names, emails, token values, or token prefixes in logs.
- **Resilience:** keep API failures visible as safe RFC 7807 states; do not fabricate success or clear form state on failure. Retry only reads or mutations with a safe idempotency/reload path. No external provider call or circuit breaker is introduced.

## Risks / Trade-offs

- [The UI may show controls based on a stale role] → Every Auth service mutation rechecks the actor's current role under transaction/lock; return a safe authorization problem and refresh the roster.
- [A copied PAT can remain in the system clipboard after the one-time view closes] → Do not claim that closing the view can revoke clipboard content; show a clear secret-handling warning and provide immediate revoke if the user suspects exposure.
- [Role/removal mutations touch existing Auth behavior] → Add focused integration tests for owner invariants, target scoping, and transfer concurrency before wiring the controls.

## Migration Plan

1. Deploy additive Auth response/API changes before enabling the frontend controls; existing clients can ignore the added role field.
2. Keep existing invitation, transfer, and PAT endpoints unchanged; the frontend uses their current request/response shapes.
3. Roll back by hiding the new UI and reverting the API release. No migration rollback is required.
