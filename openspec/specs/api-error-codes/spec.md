# api-error-codes Specification

## Purpose

Gives every error response of the auth and notification APIs a stable machine-readable `code`, so clients branch on the code instead of the HTTP status or the English detail text.

## Requirements

### Requirement: Every auth and notification error carries a code
Every ProblemDetail error response from `/api/v1/auth/**` and `/api/v1/notifications/**` SHALL include a `code` property: an upper-case identifier that stays stable across releases. Existing codes SHALL keep their values.

#### Scenario: Unknown workspace
- **WHEN** a signed-in user lists members of a workspace that does not exist or that they cannot see
- **THEN** the response is 404 with code `WORKSPACE_NOT_FOUND`, the same for both cases

#### Scenario: Unknown personal access token
- **WHEN** a user revokes a personal access token that does not exist, is already revoked, or belongs to someone else
- **THEN** the response is 404 with code `ACCESS_TOKEN_NOT_FOUND`, the same for all three cases

#### Scenario: Malformed path parameter
- **WHEN** a client calls an auth endpoint with a path or query parameter of the wrong type, such as a non-UUID workspace id
- **THEN** the response is 400 with code `INVALID_PARAMETER`

#### Scenario: Unreadable body
- **WHEN** a client posts a body that is not valid JSON to an auth endpoint
- **THEN** the response is 400 with code `MALFORMED_REQUEST`

#### Scenario: Notification errors
- **WHEN** a user marks an unknown or someone else's notification as read, or lists notifications with an out-of-range page size
- **THEN** the response is 404 with code `NOTIFICATION_NOT_FOUND`, or 400 with code `INVALID_NOTIFICATION_REQUEST`

### Requirement: Authentication failure codes stay coarse
Authentication failures SHALL use codes that reveal no more than the response already does. A wrong password and an unknown email SHALL both answer 401 `INVALID_CREDENTIALS`. Every refresh failure (invalid signature, expired, wrong token type, revoked, reused, unknown) SHALL answer 401 `INVALID_TOKEN`.

#### Scenario: Unknown email versus wrong password
- **WHEN** one login uses an unknown email and another uses a registered email with a wrong password
- **THEN** both answer 401 with code `INVALID_CREDENTIALS` and the same detail text

#### Scenario: Reused refresh token versus garbage
- **WHEN** one refresh presents a reused token and another presents a random string
- **THEN** both answer 401 with code `INVALID_TOKEN` and the same detail text

### Requirement: Error responses never leak internals
Error responses SHALL NOT include exception class names, stack traces, SQL, token values or email addresses of other users, whatever their code.

#### Scenario: Unexpected notification failure
- **WHEN** the notification API fails with an unexpected exception
- **THEN** the response is 500 with code `NOTIFICATION_UNAVAILABLE` and a generic detail, and the exception type is only in the server log
