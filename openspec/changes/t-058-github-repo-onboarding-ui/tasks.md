# Tasks

## 1. GitCI-owned repository and health persistence

- [x] 1.1 Add Testcontainers tests first for legacy repository rows, pending self-serve rows, encrypted-secret constraints, pending-repository uniqueness, verified-attempt deduplication, and retention indexes; verify PostgreSQL behavior before adding the migration.
- [x] 1.2 Add the append-only GitCI migration using the **next free number**, extending `repositories` and adding bounded webhook-attempt history; verify 1.1 passes and existing repository rows remain valid.
- [x] 1.3 Add AES-GCM secret storage and configuration tests first for encryption/decryption, unique nonce, tamper/AAD rejection, absent key behavior, and previous-key expiry; verify plaintext never enters persistence.
- [x] 1.4 Implement secret generation, AES-GCM persistence, and one-time no-store create/rotation responses; verify 1.3 passes and API/list responses never contain stored ciphertext or plaintext.

## 2. Webhook verification and delivery health

- [x] 2.1 Add verifier/service tests first for exact-byte HMAC, current/previous secret overlap, legacy property fallback, no fallback after DB decryption failure, signed ping identity match/mismatch, and repository-ID binding; verify invalid signatures never ingest.
- [x] 2.2 Add PostgreSQL integration tests first for verified success/failure recording, duplicate delivery IDs, unverified traffic exclusion, and 24-hour health counts; verify health-write failure does not alter successful ingestion.
- [x] 2.3 Update webhook secret resolution, signed-ping binding, and verified-attempt persistence; verify existing webhook receipt deduplication and Git/CI outbox tests remain green.
- [x] 2.4 Add bounded cleanup and low-cardinality metrics for delivery-attempt history; verify old rows are removed and logs/metrics contain no secret, signature, body, or user email.

## 3. Authenticated GitCI onboarding API

- [x] 3.1 Add API tests first for owner/admin access, member denial, foreign workspace/board IDs, malformed/duplicate repository names, missing public HTTPS base URL, rate limits, and unavailable Auth/Board lookups; verify no failed request creates a connection.
- [x] 3.2 Add typed GitCI API DTOs and REST operations for repository registration, list/health, and rotation; authorize through `AuthApi` and validate board/workspace pairing through `BoardApi`, verifying 3.1 passes without `impl -> impl` imports.
- [x] 3.3 Add API contract tests for the exact generated callback URL, pending/verified state, last delivery time, recent verified-failure count, and secret omission from health/list responses; verify create/rotation responses are `no-store`.

## 4. Self-serve frontend

- [x] 4.1 Add Vitest cases first for manager gating, repository registration and validation, exact setup instructions, pending/verified/degraded health, one-time secret display/copy/clearing, rotation guidance, and ProblemDetail failures; verify secrets never enter browser storage.
- [x] 4.2 Add GitCI API clients and the workspace/board repository onboarding UI; verify 4.1 passes and existing GitHub OAuth account-linking behavior is unchanged.
- [x] 4.3 Document the encryption-key and public-base-URL deployment requirements and manual GitHub webhook setup in the relevant GitCI operations documentation; verify the documented setup matches the endpoint and supported event list.

## 5. Verification and PR

- [x] 5.1 Run `./gradlew check` from `backend/` (including `:verifyModuleBoundaries`); verify migration, GitCI, API, and app tests pass.
- [x] 5.2 Run `npm run lint`, `npm test`, and `npm run build` from `frontend/`; verify all three pass.
- [x] 5.3 Run `openspec validate t-058-github-repo-onboarding-ui`; verify the change validates cleanly.
- [ ] 5.4 Open the reviewed PR against `develop` with the project PR template and verify CI is green.
