# mobile-oauth-pkce Specification

## Purpose

Enable native mobile clients to run GitHub OAuth PKCE `LOGIN`, `LINK`, and `REAUTH` flows safely without browser cookies, confirming identity changes only when the originating signed-in session completes the handoff within 60 seconds.

## Requirements

### Requirement: A signed-in mobile user can start GitHub LINK and REAUTH flows
`POST /api/v1/auth/oauth/mobile/authorize` SHALL accept an optional `intent` of `LOGIN` (default), `LINK` or `REAUTH`. `LINK` and `REAUTH` SHALL require a valid access token and apply the same preconditions as the web flows. The mobile endpoints SHALL NOT offer MFA enrolment.

#### Scenario: Intent omitted
- **WHEN** a client posts a valid request without `intent`
- **THEN** the flow signs the user in exactly as before

#### Scenario: Not signed in
- **WHEN** `LINK` or `REAUTH` is requested without a valid access token
- **THEN** the response is 401 with code `INVALID_TOKEN` and no flow is stored

#### Scenario: Preconditions fail
- **WHEN** a user who already has a GitHub identity requests `LINK`, a user without one requests `REAUTH`, or a user with a password requests `REAUTH`
- **THEN** the response is 409 `GITHUB_ALREADY_LINKED`, 404 `GITHUB_NOT_LINKED` or 409 `PASSWORD_REAUTH_REQUIRED` respectively

### Requirement: The app that started the flow confirms it
A mobile `LINK` or `REAUTH` callback SHALL change no account. It SHALL redirect to the allow-listed deep link with a code that is valid for 60 seconds and usable once. `POST /api/v1/auth/oauth/mobile/complete` SHALL apply the result only for the user who started the flow, with that code and the matching PKCE verifier.

#### Scenario: Link confirmed
- **WHEN** the same signed-in user posts the code and the verifier within 60 seconds
- **THEN** the GitHub identity is linked and the response has `intent` `LINK` and no `reauthToken`

#### Scenario: Re-authentication confirmed
- **WHEN** a user without a password completes `REAUTH` with the linked GitHub account
- **THEN** the response carries a single-use `reauthToken` and its lifetime, accepted by account deletion

#### Scenario: Another user, wrong verifier, expired or reused code
- **WHEN** any of these is presented
- **THEN** the response is 400 with code `OAUTH_HANDOFF_INVALID` and nothing is linked or granted

#### Scenario: Wrong GitHub account
- **WHEN** `REAUTH` is completed with a GitHub account that is not the linked one, or `LINK` with one that belongs to another user
- **THEN** the response is 403 `REAUTHENTICATION_FAILED` or 409 `GITHUB_IDENTITY_IN_USE`, and the code is spent

#### Scenario: Code used for sign-in
- **WHEN** a completion code is posted to `/oauth/mobile/exchange`
- **THEN** no tokens are issued
