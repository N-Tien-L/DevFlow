# Proposal

## Why

DevFlow users need a second factor for browser sign-in and a way to identify and end suspicious sessions themselves. The existing refresh-token family already represents a browser sign-in across token rotations and duplicated tabs.

## What Changes

- Generate independent TOTP seeds, serialize activation with all session issuance paths and reject sensitive mutations from revoked sessions. Preserve MFA error codes without automatic retries and verify security audit outcomes after commit.
- Add verified TOTP enrollment and one-time display of 10 single-use recovery codes per batch. Loss of both the authenticator and all codes requires a separate recovery ticket.
- Require TOTP or a recovery code after a valid password or GitHub sign-in for enrolled accounts. Only completed sign-in creates a DevFlow session. Limit verification to 5 attempts per five-minute challenge and 10 attempts per account in a rolling 15-minute window.
- Apply the existing Turnstile verification to password login when bot protection is enabled.
- Add account settings for listing active browser sessions and revoking an owned refresh-token family, including tokens issued through the existing refresh retry window.
- Require a new sign-in after MFA activation so existing sessions cannot keep refreshing without the second factor.
- **BREAKING** for clients of `POST /api/v1/auth/login` and `POST /api/v1/auth/oauth/exchange` that assume every successful response contains tokens. Enrolled accounts return a typed `202 Accepted` challenge, followed by the normal token payload on successful verification.
- **Rollout compatibility** for stored sessions. Preserve compatible rotating families across deployment. Require sign-in again for legacy families whose issuing account token version cannot safely be established.

[T-072 acceptance criteria, translated from the card](https://trello.com/c/IFFSQCcd/83-t-072-implement-2fa-mfa-totp-active-session-management)

> Users can enroll in TOTP and verify a code before MFA is enabled.\
> Recovery codes are generated, can be used once, and cannot be reused.\
> Users can view their own active sessions and devices.\
> Remote session revocation invalidates the corresponding refresh token and blocks subsequent refresh.

## Capabilities

### New Capabilities

- `account-mfa` covers proof of control before enrollment, second-factor sign-in, and backup recovery codes.

### Modified Capabilities

- `session-tokens` covers session creation after completed sign-in, active session discovery, and owner-scoped family revocation.
- `github-identity` covers the browser-bound OAuth handoff and equivalent MFA behavior across both sign-in methods.

## Impact

- **Auth, owned by Tien Lam** adds factor and challenge persistence, extends rotating refresh-token metadata, and owns all API, authorization, and lifecycle changes. The app module hosts the append-only Flyway migration using the next free number at implementation. Land T-072 before the T-070 migration.
- **Frontend, account and sign-in surfaces owned for T-072 by Tien Lam** updates the password and GitHub sign-in flows and account settings.
- **Scope exclusions.** Organization-wide enforcement, security keys, SMS, email or support overrides, MFA factor reset or removal, provider session revocation, PAT policy changes, and immediate per-family access-JWT or socket invalidation. Revocation immediately blocks refresh and security settings mutations. The existing access JWT retains its normal expiry for ordinary routes.
