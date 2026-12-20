# Spec Delta

## MODIFIED Requirements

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
