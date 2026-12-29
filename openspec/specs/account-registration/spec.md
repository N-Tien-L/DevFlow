# account-registration Specification

## Purpose

Lets people create an email and password account and confirm their address, without letting anyone learn whether an email already has a DevFlow account.

## Requirements

### Requirement: Registration does not reveal existing accounts
For a request that passes validation, Turnstile and the email domain check, `POST /api/v1/auth/register` SHALL answer 201 with the same body whether the address is new, registered but unverified, verified, or GitHub-only: the normalized email, status `PENDING_VERIFICATION` and the "check your email" message. No 409 SHALL be returned for an existing address.

#### Scenario: New address
- **WHEN** a visitor registers an address with no account
- **THEN** the response is 201 with status `PENDING_VERIFICATION`, a pending account is created and a verification email is sent

#### Scenario: Address of a verified account
- **WHEN** a visitor registers the address of a verified account
- **THEN** the response is 201 with exactly the same body as for a new address, and no account is created or changed

#### Scenario: Two simultaneous registrations of a new address
- **WHEN** two registrations of the same new address arrive at the same time
- **THEN** both answer 201 with the same body, exactly one account exists afterwards, and neither request fails with 409 or 500

#### Scenario: Invalid request still rejected
- **WHEN** the request has an invalid email, a weak password, a failed Turnstile challenge or a disposable email domain
- **THEN** the existing 400 / 403 validation error is returned, the same for new and existing addresses

### Requirement: Existing account owners are told by email
A registration of an existing address SHALL send one email to that address, after the request's transaction commits. The owner of a verified or GitHub-only account SHALL receive an "account already exists" email with links to sign in and to reset the password. The owner of an unverified account SHALL receive a new verification link, and earlier verification links SHALL stop working.

#### Scenario: Verified owner
- **WHEN** someone registers the address of a verified account
- **THEN** the owner receives an email saying someone tried to register with their address, with links to sign in and to reset the password, and no verification token is created

#### Scenario: Unverified owner
- **WHEN** someone registers the address of an unverified account
- **THEN** the owner receives a new verification link, and the earlier link answers `VERIFICATION_TOKEN_INVALID`

#### Scenario: Mail provider down
- **WHEN** the mail provider is unreachable during such a registration
- **THEN** the response is still the same 201, and the failure is logged without the email address

### Requirement: Registration never changes an existing account
A registration of an existing address SHALL NOT change that account's password, name, status or sessions, whatever password the request carries.

#### Scenario: Attacker registers a victim's pending address
- **WHEN** someone registers the address of an unverified account with a password of their choice, and the owner later confirms the address
- **THEN** only the password established by the mailbox owner at verification signs in. Verification SHALL require a valid newPassword and SHALL never activate a pending password by token alone

### Requirement: Mail triggered by anonymous requests is limited per address
Emails sent because of a registration of an existing address SHALL share one per-address budget with resend-verification. When the budget is spent, the email SHALL be skipped silently: the registration still answers the same 201 and never answers 429 because of this per-address budget.

#### Scenario: Repeated registrations of one address
- **WHEN** the same existing address is registered more times than the per-address budget allows within its window
- **THEN** every request answers 201 with the same body, and the owner receives no more emails than the budget allows

#### Scenario: Per-IP limit still applies
- **WHEN** one client sends more registrations than the per-IP register limit allows
- **THEN** the existing 429 `RATE_LIMIT_EXCEEDED` with `Retry-After` is returned, the same for new and existing addresses

### Requirement: Registration response time does not reveal accounts
The server SHALL hash the submitted password on every registration that passes validation, and SHALL send every email off the request thread, so that the response time is dominated by the same work for new and existing addresses.

#### Scenario: Timing comparison
- **WHEN** an observer times many registrations of new addresses and of existing addresses
- **THEN** both groups include one password hash and no email delivery in the request, and their median times differ by less than the hashing cost

### Requirement: The register page always shows the check-your-email state
After a 201 from registration, the SPA SHALL show the same "check your email" state for every address, including a hint that an existing account owner gets sign-in instructions instead. It SHALL NOT show an "this email already has an account" message.

#### Scenario: Existing address in the UI
- **WHEN** a visitor submits the register form with an address that already has an account
- **THEN** the page shows the check-your-email state, the same as for a new address

#### Scenario: Registration failure in the UI
- **WHEN** registration answers 429 or 503
- **THEN** the form shows the error with the wait time, and no check-your-email state
