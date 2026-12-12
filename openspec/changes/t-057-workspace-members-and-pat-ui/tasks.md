# Tasks

## 1. Workspace member API

- [ ] 1.1 Add Auth H2/API tests first for role fields, owner-only role changes/removal, foreign-workspace target IDs, owner removal, and invite-role enforcement; verify unauthorized mutations leave membership unchanged.
- [ ] 1.2 Add service/controller operations for member role updates and removal, include roles in the paginated roster, and apply per-user rate limits; verify existing invite/revoke/transfer routes and 1.1 pass.

## 2. Workspace member and invitation UI

- [ ] 2.1 Add Vitest cases first for roster pagination/roles, owner/admin controls, invite validation, invitation revoke, role/remove/transfer confirmations, and ProblemDetail failures; verify mutation failures preserve the displayed state.
- [ ] 2.2 Add workspace member/invitation API clients and management UI using existing endpoints plus the new Auth operations; verify 2.1 passes and no action is sent after confirmation is cancelled.

## 3. PAT management UI

- [ ] 3.1 Add Vitest cases first for create/list/revoke, expiry choices, one-time secret display, copy success/failure, transient clearing, and error states; verify no raw token appears in list or after dismiss/reload.
- [ ] 3.2 Add authenticated PAT API clients and the Account/Settings section using existing endpoints; verify the MCP snippet is generated in memory only, list entries show prefix/last-use/expiry, and 3.1 passes.

## 4. Verification and PR

- [ ] 4.1 Run `./gradlew check` from `backend/` (including `:verifyModuleBoundaries`); verify Auth integration and module-boundary checks pass.
- [ ] 4.2 Run `npm run lint`, `npm test`, and `npm run build` from `frontend/`; verify all three pass.
- [ ] 4.3 Run `openspec validate t-057-workspace-members-and-pat-ui`; verify the change validates cleanly.
- [ ] 4.4 Open the reviewed PR against `develop` with the project PR template and verify CI is green.
