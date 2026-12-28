# Design

## D1. Mobile LINK/REAUTH is confirmed by the app, not by the callback

The web flow proves "same browser" with an `HttpOnly` cookie. A system browser tab opened by the app shares no cookie
with it, so a callback that linked immediately would let an attacker send their own authorization URL to a victim and
attach the victim's GitHub identity to the attacker's DevFlow account.

The callback therefore changes nothing. It stores the proven identity in `oauth_mobile_completions` for 60 seconds under
`SHA-256(code + "." + code_challenge)` and redirects to the allow-listed deep link. `POST /oauth/mobile/complete` needs
the access token of the user who started the flow, the code and the PKCE verifier. The row is deleted on the first
matching attempt, whether or not linking then succeeds.

*Rejected:* reusing `verification_tokens`. It has no place for the GitHub identity, and a completion code must never be
usable at the sign-in exchange.

`MFA_ENROLLMENT` stays browser-only: its proof is itself a cookie. An account without a password enrols on the web.

## D2. Disconnect keeps the row

`git_commits`, `pull_requests` and `ci_pipelines` cascade from `repositories`. A hard delete would erase the history
shown on tasks. `disconnected_at` is set and every stored secret is erased in the same statement; the check constraint
makes a disconnected row with a secret impossible. The webhook lookup ignores such rows, so GitHub gets the same 401 as
for an unknown repository. Pending CI log downloads stop as well.

Connecting the same `owner/name` again **in the same workspace** reuses the row and its history. The numeric GitHub id
is cleared, because the name may now belong to a recreated repository: a signed ping has to prove it again. Another
workspace always gets a new row, so history never crosses workspaces.

## D3. The connection check does not call GitHub

Connections use a manually created webhook. DevFlow holds no hook id and no `admin:repo_hook` permission, so it cannot
ask GitHub for a ping. The check reports what the server can prove: receiver switched on, public URL configured, stored
secret readable and able to sign and verify, repository verified by a ping, and the outcome of the latest delivery. It
returns the first problem to fix. The UI must not describe it as a delivery sent by GitHub.

## D4. OWNER only

Registering and rotating stay with OWNER and ADMIN. Checking and disconnecting need OWNER, as the ticket asks. An ADMIN
gets 403 `WORKSPACE_OWNER_REQUIRED`; a non-member keeps getting 404.

## D5. One definition of "blocked"

The filter and the field use the rule behind the board badge: at least one blocker that is not archived and not `DONE`.
The filter runs in the page query and its count query, so paging totals stay right. The field uses the existing batched
count for the page (one extra query, no N+1).

## Risks

- A disconnected repository still occupies a row until its workspace is deleted. This is intended.
- The webhook stays configured on GitHub after a disconnect. DevFlow refuses it; the UI tells the owner to remove it.

## Rollback

Both migrations are additive. The previous application version ignores `oauth_mobile_completions`; it would list
disconnected repositories, whose webhooks still fail because their secrets are gone.
