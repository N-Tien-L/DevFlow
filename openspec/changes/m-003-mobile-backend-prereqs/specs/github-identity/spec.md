## ADDED Requirements

### Requirement: Shared GitHub callback routes mobile PKCE flows without weakening web flows
The shared callback SHALL recheck the stored mobile redirect URI, skip browser binding for mobile flows and redirect with 302, no-referrer, no-store and no cookies. Return code or error with client state when available. Never include credentials or email.

#### Scenario: Web flow remains cookie-bound
- **WHEN** a `WEB` callback arrives without the `devflow_oauth_binding` cookie
- **THEN** nobody is signed in and the browser is redirected to the SPA login page with `error=OAUTH_STATE_INVALID`
