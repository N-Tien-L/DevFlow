# Proposal

## Why

Mobile ticket M-022 closes the last gaps between the Expo app and the backend. Three screens cannot work with the
current API:

1. **Account security.** M-003 shipped mobile GitHub sign-in for `LOGIN` only. A phone user cannot link GitHub, and an
   account without a password cannot delete itself, because the re-authentication grant is only issued to a browser.
2. **GitHub connections.** A workspace can connect a repository but never disconnect it, and has no way to ask whether
   the webhook is ready.
3. **My Tasks.** The design has a "Blocked" filter. The API neither filters nor reports it, so a client could only
   filter the page it already loaded.

## Related Ticket & Acceptance Criteria

- **Trello:** [M-022](https://trello.com/c/JqsjZfZJ)
- **Mobile plan:** `DevFlow-mobile/docs/plans/phase-06-api-parity-and-mock-removal.md` (BE-1, BE-2, BE-3)
- **Branch:** `feature/M-022-mobile-parity-apis` (from `origin/develop` `f8c7b41`)

## What Changes

- **BE-1 (`auth`, V50):** `POST /auth/oauth/mobile/authorize` accepts `intent` (`LOGIN` default, `LINK`, `REAUTH`). The
  callback parks the proven GitHub identity; the signed-in app confirms it at the new
  `POST /auth/oauth/mobile/complete`.
- **BE-2 (`gitci`, V51):** OWNER-only `DELETE .../repositories/{id}` (soft disconnect) and
  `POST .../repositories/{id}/test` (diagnosis without calling GitHub).
- **BE-3 (`board`):** `GET /tasks/me?blocked=true|false` and a `blocked` field on every item.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-oauth-pkce`: LINK and REAUTH for native clients.
- `github-repository-onboarding`: disconnect, reconnect and connection check.
- `workspace-task-discovery`: blocked filter and field.

## Impact

- **Modules:** `auth-api`, `auth-impl`, `gitci-api`, `gitci-impl`, `board-api`, `board-impl`, `app` (migrations, tests).
  No new `impl -> impl` dependency and no new domain event.
- **Compatibility:** every change is additive. Web flows, existing mobile sign-in and existing responses keep their
  fields; `MyTaskItem` gains one.
- **Out of scope:** web UI for disconnect/check/blocked, and merging `develop` into `main`.
