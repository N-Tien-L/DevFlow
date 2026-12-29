# account-mfa Specification

## Purpose

Protect DevFlow browser sign-ins with an authenticator app and give the account owner one-time backup codes for use when the authenticator is unavailable.

## Requirements

### Requirement: The account owner must verify TOTP before enabling MFA

The account owner SHALL be able to start enrollment from a live browser session after proving their current password or their linked GitHub identity again. Enrollment SHALL provide expiring setup material without enabling MFA. Only a valid TOTP submitted by that owner from the originating session SHALL enable MFA. Successful activation SHALL end the account's existing browser sessions and require another sign-in.

#### Scenario: Owner confirms a new authenticator

- **WHEN** the owner proves their primary sign-in method, obtains setup material and submits a valid authenticator code before setup expires
- **THEN** MFA is enabled, the confirmation response provides backup codes, and existing browser refresh tokens can no longer be exchanged
- **AND** the settings screen lets the owner save the codes before continuing to sign in again

#### Scenario: Invalid, expired or replaced setup

- **WHEN** the owner submits a wrong code, an expired setup, or an earlier setup after starting a replacement
- **THEN** the response is a stable ProblemDetail error and no MFA state or recovery codes are activated

#### Scenario: Caller lacks enrollment authorization

- **WHEN** enrollment is attempted with only a PAT or an absent, foreign, expired or reused primary proof, or when confirmation is submitted from a different session
- **THEN** the API denies the request without exposing the secret or changing MFA state

#### Scenario: MFA is already enabled

- **WHEN** the owner starts another enrollment after activation or retries a committed confirmation
- **THEN** the existing factor stays enabled and the response contains no setup material or recovery codes

### Requirement: Enrolled accounts complete a second factor before sign-in

After valid password or GitHub proof, enrolled accounts SHALL receive 202 `MFA_REQUIRED` with a five-minute single-use challenge and no tokens or session. Only an unused valid TOTP or recovery code for that owner SHALL complete sign-in. The SPA SHALL keep the challenge in memory and resume the validated destination only on success.

#### Scenario: Complete a valid challenge

- **WHEN** the user submits a valid unused second factor before the challenge expires
- **THEN** the API consumes the challenge and returns the standard token payload for a new session
- **AND** the SPA signs in and continues to the original safe destination

#### Scenario: Incorrect primary credentials

- **WHEN** password login receives credentials for an unknown account or a wrong password after any required bot challenge succeeds
- **THEN** both receive the same 401 `INVALID_CREDENTIALS` response without disclosing MFA status

#### Scenario: Failed or interrupted verification

- **WHEN** the factor or challenge is invalid, expired or already used, or the user cancels or reloads the sign-in screen
- **THEN** no session is created from the failed submission
- **AND** the SPA supports retry for a live challenge or a new primary sign-in when the challenge is unavailable

#### Scenario: Replayed TOTP

- **WHEN** a code already accepted for the current authenticator time step is submitted again under a different challenge
- **THEN** the second submission returns the generic 401 `INVALID_MFA_CODE` without issuing tokens

### Requirement: Verification budgets span both sign-in methods

Auth SHALL allow at most 5 attempts per challenge and 10 per account in a rolling 15-minute window across both sign-in methods, factors and instances.

#### Scenario: Verification deadline
- **WHEN** a challenge reaches five minutes from issuance
- **THEN** verification returns 401 `MFA_CHALLENGE_INVALID` and requires new primary authentication without consuming a factor

#### Scenario: Verification budgets are shared
- **WHEN** a sixth verification is attempted on a live challenge or an eleventh on the account within a rolling 15-minute window
- **THEN** the service returns 429 with `Retry-After` without consuming a code or issuing tokens
- **AND** switching sign-in provider, factor, challenge or application instance cannot bypass the account limit

#### Scenario: Too many verification attempts

- **WHEN** verification exceeds the applicable network, account, or challenge limit
- **THEN** it returns 429 `RATE_LIMIT_EXCEEDED` with `Retry-After` and issues no tokens

### Requirement: Recovery codes are one-time backup factors

Activation and each replacement SHALL generate exactly 10 single-use recovery codes and return plaintext only in that response. Recovery codes SHALL be verifiable without retaining their plaintext. Successful use SHALL spend exactly one code as part of session creation. The owner SHALL be able to replace the entire set from a live browser session by supplying a fresh valid TOTP.

#### Scenario: Use a recovery code

- **WHEN** a user with a valid sign-in challenge submits an unused recovery code for the same account
- **THEN** sign-in completes and that code cannot complete another sign-in
- **AND** the TOTP factor stays enabled

#### Scenario: Two requests submit the same code

- **WHEN** concurrent MFA sign-ins submit the same unused code for the same account
- **THEN** at most one creates a session and the other gets the generic 401 `INVALID_MFA_CODE` if its challenge remains valid

#### Scenario: Recovery code replacement

- **WHEN** the owner verifies a fresh TOTP in settings and replaces their backup codes
- **THEN** all old codes immediately stop working and the new set appears in the successful response once
- **AND** settings can show the remaining count without revealing codes

#### Scenario: Replacement lacks a valid authenticator code

- **WHEN** the owner supplies an invalid or replayed TOTP or supplies a recovery code instead of a TOTP to replace the set
- **THEN** the response is a stable ProblemDetail error and the previous set remains valid

#### Scenario: Both factors are unavailable
- **WHEN** an enrolled user has lost the authenticator and all usable recovery codes
- **THEN** password reset and GitHub sign-in cannot disable or bypass MFA and no support override is offered

### Requirement: MFA operations fail closed and keep secrets out of routine responses

The system SHALL prevent caching of MFA secrets and challenges, protect TOTP setup and active secrets at rest, and omit MFA credentials and proofs from logs, URLs, browser persistence and telemetry. A failed persistence operation SHALL issue no tokens and leave no partial enrollment, recovery-code use or replacement.

#### Scenario: Database unavailable during verification

- **WHEN** a verification request cannot commit due to database unavailability
- **THEN** the API sends 503 `DATABASE_BUSY` with `Retry-After` and returns no tokens or recovery codes
- **AND** a rolled-back factor use does not spend a code or consume a challenge

#### Scenario: Routine settings and sign-in responses

- **WHEN** the user views settings, retries a committed activation or finishes a normal sign-in
- **THEN** no response exposes a TOTP seed, an enrollment URI or already-issued recovery codes

### Requirement: Provisioning preserves secret integrity throughout rotation

Auth SHALL generate a fresh 160-bit seed per enrollment using a cryptographically secure random source and SHALL provision it as canonical uppercase unpadded Base32. Provisioning, recovery-code and challenge responses SHALL carry `Cache-Control: no-store`.

#### Scenario: Enrollment is restarted
- **WHEN** an owner replaces a pending setup
- **THEN** the new QR and manual key decode to the same fresh 20 bytes and the previous setup cannot activate MFA

#### Scenario: Seed generation is unavailable
- **WHEN** the secure random source fails
- **THEN** setup fails closed without creating a usable enrollment or exposing seed material

#### Scenario: The encryption key rotates
- **WHEN** a valid factor protected with a retained key is verified after rotation
- **THEN** verification still works and new writes use the current key

#### Scenario: Protected data is moved across accounts or purposes
- **WHEN** ciphertext belongs to another owner or a different purpose
- **THEN** verification fails closed without disclosing the secret or issuing credentials

### Requirement: Activation and sign-in races preserve second-factor enforcement

Auth SHALL serialize MFA activation with password sign-in, GitHub handoff exchange and refresh. The SPA SHALL avoid automatic token refresh and replay for factor failures.

#### Scenario: Issuance commits first
- **WHEN** password, GitHub or refresh issuance commits immediately before activation
- **THEN** activation invalidates the resulting family and even a grace retry cannot refresh it

#### Scenario: Activation commits first
- **WHEN** an earlier refresh or primary sign-in reaches issuance after activation
- **THEN** the old refresh is denied and primary sign-in requires MFA or rejects a stale proof without issuing tokens

#### Scenario: The user submits a wrong or replayed factor
- **WHEN** confirmation or replacement returns 401 `INVALID_MFA_CODE`, or challenge verification returns 401
- **THEN** the SPA never refreshes or replays the request
- **AND** it requests fresh input or restarts sign-in for an invalid challenge
