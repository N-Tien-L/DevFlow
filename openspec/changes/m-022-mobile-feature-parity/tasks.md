# Tasks

## 1. Mobile GitHub LINK and REAUTH (`auth`)
- [x] 1.1 Migration V50, completion entity, repository and nightly cleanup.
- [x] 1.2 `intent` on `/oauth/mobile/authorize`, parked completion in the callback, `/oauth/mobile/complete`.
- [x] 1.3 API tests: ownership, verifier, replay, expiry, preconditions, rate limit; migration test.

## 2. Repository disconnect and check (`gitci`)
- [x] 2.1 Migration V51 (`disconnected_at`, secret constraint).
- [x] 2.2 `DELETE` and `POST /test`, OWNER only; reconnect reuses the row in the same workspace.
- [x] 2.3 Webhook lookup and CI log download ignore disconnected repositories.
- [x] 2.4 Tests: roles, IDOR, secret erasure, refused delivery, kept history, reconnect, write fence.

## 3. Blocked filter (`board`)
- [x] 3.1 `blocked` parameter and field; H2 and PostgreSQL tests.

## 4. Gates
- [x] 4.1 `./gradlew :verifyModuleBoundaries` and `./gradlew check`.
- [x] 4.2 `openspec validate m-022-mobile-feature-parity`.
- [x] 4.3 Update DATABASE_DESIGN, ARCHITECTURE, GITHUB_REPOSITORY_ONBOARDING.
