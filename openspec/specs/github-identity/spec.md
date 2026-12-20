# github-identity Specification

## Purpose

Lets people sign in to DevFlow with their GitHub account alongside email and password, and gives each user at most one verified GitHub identity. Linking, invitations and re-authentication rely on that identity without weakening the existing password flows.

## Requirements

### Requirement: GitHub sign-in availability is discoverable
The system SHALL expose `GET /api/v1/auth/providers`, an unauthenticated endpoint that reports whether GitHub sign-in is enabled. When GitHub sign-in is disabled by configuration, every GitHub OAuth endpoint SHALL answer 404 and the SPA SHALL NOT show any GitHub button.

#### Scenario: Enabled
- **WHEN** GitHub sign-in is enabled and a client calls `GET /api/v1/auth/providers`
- **THEN** the response is 200 with `github` reported as enabled, and the login and register pages show "Continue with GitHub"

#### Scenario: Disabled
- **WHEN** GitHub sign-in is disabled and a client calls any `/api/v1/auth/oauth/github/**` endpoint
- **THEN** the response is 404, and `GET /api/v1/auth/providers` reports `github` as disabled

#### Scenario: Enabled without credentials
- **WHEN** GitHub sign-in is enabled but the client id or client secret is missing
- **THEN** the application refuses to start

### Requirement: Password sign-in is unchanged

Password registration, verification, login, refresh, password reset and Turnstile protection SHALL behave the same with or without a linked GitHub account. Registration follows `account-registration`, and refresh rotation follows `session-tokens`. When enabled, Turnstile SHALL be verified before password credentials. Enrolled users SHALL satisfy `account-mfa` before either sign-in method creates a session.

#### Scenario: Existing password user

- **WHEN** a user who has no GitHub link and has not enrolled in MFA signs in with the correct email and password
- **THEN** they receive an access token and a refresh token that starts a new token family, exactly as an unenrolled user with a GitHub link would

#### Scenario: Wrong password

- **WHEN** a sign-in passes any required bot challenge but uses a wrong password
- **THEN** the response is the generic 401 invalid-credentials error with code `INVALID_CREDENTIALS`

#### Scenario: Password login fails the bot challenge

- **WHEN** bot protection is enabled and a password login omits the Turnstile proof or presents a rejected proof
- **THEN** the response is 400 `BOT_CHALLENGE_FAILED` without disclosing account status or creating an MFA challenge or session

#### Scenario: MFA applies to both sign-in methods

- **WHEN** an enrolled user has a password and a GitHub link and completes either primary sign-in method
- **THEN** both paths return an MFA challenge and issue no access or refresh token until verification succeeds

### Requirement: GitHub sign-in uses a single-use, expiring authorization flow
Starting GitHub sign-in SHALL return a GitHub authorization URL that carries a fresh random `state` and PKCE challenge, and requests only the `read:user` and `user:email` scopes. A callback SHALL be accepted only once per `state`, within 10 minutes, only in the browser that started it, and only for its original purpose. Starting the flow is rate limited per client IP.

#### Scenario: Valid round trip
- **WHEN** a visitor starts GitHub sign-in and GitHub redirects back with a valid code and the same `state` within 10 minutes
- **THEN** the callback proceeds to account resolution

#### Scenario: Replayed, unknown or expired state
- **WHEN** the callback receives a `state` that is unknown, already used or older than 10 minutes
- **THEN** no account is created or signed in and the browser is redirected to the SPA login page with error `OAUTH_STATE_INVALID`

#### Scenario: Callback in a different browser
- **WHEN** a callback URL started in one browser is opened in another browser that lacks the flow's binding cookie
- **THEN** nobody is signed in or linked and the browser is redirected with error `OAUTH_STATE_INVALID` (prevents login CSRF)

#### Scenario: User denies access on GitHub
- **WHEN** GitHub redirects back with `error=access_denied`
- **THEN** the browser is redirected to the SPA login page with error `OAUTH_CANCELLED` and the state is consumed

#### Scenario: Too many starts
- **WHEN** one client IP exceeds the start rate limit
- **THEN** the response is 429 with a `Retry-After` header

### Requirement: GitHub access tokens are never stored or exposed
The backend SHALL use the GitHub access token only to read the GitHub profile and email list during the callback, and SHALL then discard it. The GitHub token, the authorization code and `state` SHALL NOT be persisted in plaintext, returned to the SPA or written to logs.

#### Scenario: After a successful callback
- **WHEN** a GitHub callback completes
- **THEN** no GitHub access token is stored in the database and none appears in any API response or log line

### Requirement: SPA receives DevFlow tokens through a single-use handoff code

After a successful GitHub sign-in, the backend SHALL set a browser-bound `HttpOnly` `SameSite=Strict` handoff cookie scoped to `/api/v1/auth/oauth/exchange` and redirect the browser to the SPA with a random handoff code valid for 60 seconds and usable once. `POST /api/v1/auth/oauth/exchange` SHALL verify that the code matches the browser's handoff cookie, consume it and return the password sign-in result shape for the same MFA state. No JWT SHALL appear in any URL.

#### Scenario: Successful exchange

- **WHEN** the SPA in the same browser posts a fresh handoff code to the exchange endpoint with the matching handoff cookie for an account without MFA
- **THEN** it receives the same response shape as password login (access token, refresh token, expiry, user)

#### Scenario: Reused or expired handoff code

- **WHEN** a handoff code is exchanged a second time or after 60 seconds
- **THEN** the response is 400 with code `OAUTH_HANDOFF_INVALID` and no tokens are issued

#### Scenario: Handoff code used in another browser

- **WHEN** a handoff code is submitted without the matching handoff cookie (e.g. from another browser)
- **THEN** the response is 400 with code `OAUTH_HANDOFF_INVALID` and no tokens are issued

#### Scenario: Enrolled GitHub-only user

- **WHEN** the SPA exchanges a valid browser-bound handoff for an MFA-enrolled account whose only primary sign-in method is GitHub
- **THEN** the exchange returns 202 `MFA_REQUIRED` with no session tokens
- **AND** only successful second-factor verification returns the standard token payload

### Requirement: First GitHub sign-in creates an active account
When no DevFlow user is linked to the GitHub account and none of its verified emails belongs to an existing account, the system SHALL create an `ACTIVE` user from GitHub's primary verified email, name (falling back to the login) and avatar. The account has no password, needs no email OTP and no Turnstile challenge, and is linked to the GitHub account.

#### Scenario: New developer
- **WHEN** a GitHub user whose primary verified email is unknown to DevFlow completes GitHub sign-in
- **THEN** an active account with that email is created, linked to the GitHub user id, and the user is signed in

#### Scenario: No verified email on GitHub
- **WHEN** the GitHub account has no verified email
- **THEN** no account is created and the browser is redirected to the SPA login page with error `GITHUB_EMAIL_UNVERIFIED`

#### Scenario: Disposable or rejected email domain
- **WHEN** the primary verified email's domain is on the disposable-domain list used by registration
- **THEN** no account is created and the browser is redirected with error `EMAIL_DOMAIN_REJECTED`

### Requirement: Linked GitHub account signs in to its DevFlow user
When the GitHub user id is already linked to a DevFlow user, GitHub sign-in SHALL sign in that user, regardless of the GitHub account's current email. The stored GitHub login and verified emails SHALL be refreshed from GitHub.

#### Scenario: Returning user changed their GitHub email
- **WHEN** a linked GitHub user signs in after changing their primary email on GitHub
- **THEN** they are signed in to the same DevFlow account and their DevFlow email is unchanged

#### Scenario: Linked account whose emails are now all unverified
- **WHEN** a linked GitHub user signs in after GitHub stops reporting any verified email
- **THEN** they are still signed in (the link, not the email, identifies them), and their stored verified-email list becomes empty, so it no longer matches invitations

### Requirement: Existing accounts are never linked silently
When the GitHub account is not linked and one of its verified emails equals the email of an existing active DevFlow account, GitHub sign-in SHALL NOT sign in or link that account. An existing account still pending email verification with that email SHALL be replaced by the new GitHub account, since its owner never proved the email.

#### Scenario: Email collides with an active password account
- **WHEN** an unlinked GitHub user whose verified email belongs to an active DevFlow account completes GitHub sign-in
- **THEN** nobody is signed in and the browser is redirected to the SPA login page with error `GITHUB_ACCOUNT_LINK_REQUIRED`, telling the user to sign in with their password and link GitHub from account settings

#### Scenario: Email collides with a pending, never-verified account
- **WHEN** the colliding account is still `PENDING_VERIFICATION`
- **THEN** that pending account and its verification tokens are deleted, and a new active account linked to GitHub is created

### Requirement: Signed-in users can link one GitHub account
An authenticated user without a GitHub link SHALL be able to start a link flow from account settings. On callback, the GitHub account SHALL be linked to that user. A user SHALL have at most one GitHub identity and a GitHub account SHALL be linked to at most one user.

#### Scenario: Successful link
- **WHEN** a signed-in password user starts linking and completes the GitHub round trip
- **THEN** the GitHub identity is linked to them and they return to `/account` with a success notice

#### Scenario: GitHub account already linked to someone else
- **WHEN** the GitHub account is already linked to a different DevFlow user
- **THEN** no link is created and the user returns to `/account` with error `GITHUB_IDENTITY_IN_USE`

#### Scenario: User already has a GitHub link
- **WHEN** a user who already has a linked GitHub identity starts a link flow
- **THEN** the response is 409 with code `GITHUB_ALREADY_LINKED`

#### Scenario: Unauthenticated link attempt
- **WHEN** the link start endpoint is called without a valid access token
- **THEN** the response is 401

### Requirement: Users can unlink GitHub only while another sign-in method remains
`DELETE /api/v1/auth/identities/github` SHALL remove the caller's GitHub link only if the account has a password. Unlinking SHALL revoke every existing access and refresh token of the user and close their realtime sessions.

#### Scenario: Unlink with a password set
- **WHEN** a user with a password and a GitHub link unlinks GitHub
- **THEN** the response is 204, the link is removed, and tokens issued before the unlink are rejected

#### Scenario: Unlink the last sign-in method
- **WHEN** a user without a password tries to unlink GitHub
- **THEN** the response is 409 with code `LAST_SIGN_IN_METHOD` and the link remains

#### Scenario: Nothing to unlink
- **WHEN** a user without a GitHub link calls the unlink endpoint
- **THEN** the response is 404

### Requirement: Sign-in methods are visible to their owner
`GET /api/v1/auth/me/sign-in-methods` SHALL return, for the authenticated caller only, whether a password is set and the linked GitHub identity (GitHub login and link time), without other users' data and without the GitHub user's emails.

#### Scenario: GitHub-only user
- **WHEN** a user created through GitHub calls the endpoint
- **THEN** it reports no password and the linked GitHub login

#### Scenario: Unauthenticated
- **WHEN** the endpoint is called without a valid access token
- **THEN** the response is 401

### Requirement: Password-less accounts can add a password
A user without a password SHALL be rejected by password login with the generic invalid-credentials error. They SHALL be able to set a password through the existing forgot-password flow, after which both methods work.

#### Scenario: Password login on a GitHub-only account
- **WHEN** someone submits the email of a GitHub-only account with any password
- **THEN** the response is the generic invalid-credentials error

#### Scenario: Adding a password
- **WHEN** a GitHub-only user completes forgot-password and reset-password for their account email
- **THEN** they can sign in with that password and their GitHub link remains

### Requirement: Invitations accept any verified GitHub email of the user
Accepting a workspace invitation SHALL succeed when the invited email equals the user's account email or any verified email of their linked GitHub identity, as last read from GitHub. All other invitation rules (token, expiry, single use, revocation) are unchanged.

#### Scenario: Invited at a work email verified on GitHub
- **WHEN** a user whose account email is personal, but whose linked GitHub account has the invited work email verified, accepts the invitation
- **THEN** they become a member with the invited role

#### Scenario: Unverified or unrelated email
- **WHEN** the invited email matches neither the account email nor a verified email of the linked GitHub identity
- **THEN** the response is the existing 403 email-mismatch error

### Requirement: Account deletion accepts GitHub re-authentication
`DELETE /api/v1/auth/me` SHALL accept either the current password or a `reauthToken`. A re-auth token SHALL come from a fresh GitHub round trip with the caller's linked GitHub account, be valid for 5 minutes and be usable once. Only an account without a password SHALL use GitHub re-authentication: an account with a password confirms deletion with that password. Requests with both or neither SHALL be rejected. The per-user rate limit applies to both.

#### Scenario: GitHub-only user deletes their account
- **WHEN** a GitHub-only user completes a GitHub re-authentication and submits the resulting token within 5 minutes
- **THEN** the account is deleted exactly as with a correct password

#### Scenario: Re-authenticated with a different GitHub account
- **WHEN** the GitHub account used for re-authentication is not the one linked to the caller
- **THEN** no token is issued and the user returns to `/account` with error `REAUTHENTICATION_FAILED`

#### Scenario: Expired, reused or foreign token
- **WHEN** the re-auth token is expired, already used or issued to another user
- **THEN** the response is 403 with code `REAUTHENTICATION_FAILED` and nothing is deleted

#### Scenario: Account with a password tries GitHub re-authentication
- **WHEN** a user who has a password starts a GitHub re-authentication
- **THEN** the response is 409 with code `PASSWORD_REAUTH_REQUIRED` and no flow starts
- **AND** a re-auth token issued before the user set a password is refused at deletion with 403 `REAUTHENTICATION_FAILED`

#### Scenario: Password and token both missing
- **WHEN** the request carries neither a password nor a re-auth token
- **THEN** the response is 400 validation error

### Requirement: GitHub outages fail closed
Calls to GitHub during a callback SHALL be bounded by timeouts and a circuit breaker. If GitHub cannot be reached or answers with an error, no account SHALL be created, linked or signed in.

#### Scenario: GitHub times out
- **WHEN** the token exchange or profile request to GitHub times out or the circuit is open
- **THEN** the browser is redirected to the SPA with error `OAUTH_PROVIDER_UNAVAILABLE` and password sign-in keeps working

### Requirement: Account deletion removes the GitHub identity
Deleting an account SHALL delete its GitHub identity and stored GitHub emails in the same transaction. The GitHub account SHALL then be free to sign up or link again.

#### Scenario: Re-sign-up after deletion
- **WHEN** a deleted user signs in with the same GitHub account
- **THEN** a new account is created as for a first GitHub sign-in

#### Scenario: Deletion refused
- **WHEN** account deletion is refused (wrong re-authentication, or the user still owns a workspace with other members)
- **THEN** the GitHub identity and its emails remain linked
