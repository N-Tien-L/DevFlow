## MODIFIED Requirements

### Requirement: Password sign-in is unchanged
Email and password registration, verification, login, refresh, password reset and Turnstile protection SHALL behave the same for accounts that have a password whether or not a GitHub account is linked. Registration follows the `account-registration` capability and refresh-token rotation follows the `session-tokens` capability.

#### Scenario: Existing password user
- **WHEN** a user with a password and no GitHub link signs in with the correct email and password
- **THEN** they receive an access token and a refresh token that starts a new token family, exactly as a user with a GitHub link would

#### Scenario: Wrong password
- **WHEN** a sign-in uses a wrong password
- **THEN** the response is the generic 401 invalid-credentials error with code `INVALID_CREDENTIALS`
