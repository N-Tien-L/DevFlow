# Design

## Context

See `proposal.md` for motivation. GitCI owns the existing `repositories` table, including `workspace_id`, `provider`, `remote_repo_id`, `repository_url`, and a legacy `webhook_secret_ref`. `GitHubWebhookService` currently requires a matching `GitHubWebhookProperties` binding and compares signatures over raw bytes before processing. The endpoint already bounds body size and in-flight work, validates GitHub headers, rate-limits callers, and stores completed delivery receipts. There is no self-serve repository or connection-health API.

## Goals / Non-Goals

**Goals:**
- Keep repository registration, encrypted secrets, webhook verification, receipts, and health data owned by GitCI.
- Reuse the current webhook endpoint, signature verifier semantics, repository mapping, and ingestion/outbox behavior.
- Avoid GitHub App credentials and external GitHub API calls in this phase.
- Preserve compatibility with legacy property-backed repository bindings without allowing decryption failures to fall back to weaker configuration.

**Non-Goals:**
- GitHub App OAuth, repository content access, or support for GitLab/Bitbucket.
- Changing Git/CI event payloads or the existing durable outbox delivery contract.

## Decisions

### Authenticated repository registration and mapping

Add repository registration, list/health, and rotation request/response DTOs in `gitci-api`; implement REST routes in `gitci-impl`. Every manager action uses the authenticated principal, checks `AuthApi.findWorkspacesForUser(userId)` for the requested workspace and `OWNER`/`ADMIN` role, and uses `BoardApi` to prove the selected board belongs to that workspace. These are read-only API calls (module-boundaries Pattern B); never import `auth-impl` or `board-impl`.

Normalize `owner/name` once (reject URL syntax, extra path segments, whitespace, and invalid GitHub-name characters) and derive the canonical repository URL. The callback URL is generated from a validated externally configured public base URL, never from an untrusted `Host` header. Require HTTPS except explicit localhost development configuration. Apply authenticated per-user rate limits to registration, list/health, and rotation. No outbound GitHub REST call is necessary.

The existing table requires `remote_repo_id` and `webhook_secret_ref`, but neither is known/meaningful for a new database-managed connection. Use a new append-only migration to add the nullable `board_id` and encrypted secret columns, make the legacy remote ID and secret reference optional for new records, and add a partial unique constraint for canonical unbound GitHub repositories. Preserve existing non-null legacy values unchanged. Keep all identifiers to Auth/Board as UUID soft references.

### Learn the provider repository ID from a signed ping

At registration, store the canonical `owner/name` and leave `remote_repo_id` null. The callback path continues to carry the internal repository UUID as its selector. Load the repository row and choose its verification key as follows:

1. If a database-managed encrypted key exists, decrypt it and verify with the current and still-valid previous key.
2. If no database-managed key exists, use the existing `GitHubWebhookProperties` binding only when the legacy `webhook_secret_ref` matches the configured reference.
3. If an encrypted key exists but cannot be decrypted, reject the request; never fall back to properties.

After signature verification, accept a `ping` for an unbound row only if the payload's positive numeric repository ID and case-insensitive canonical `full_name` match the registration. Bind that ID under a row lock and mark the connection verified in the same transaction as the ping receipt. Subsequent webhook ingestion continues through the current `GitHubWebhookService` and existing Git/CI outbox; unsupported events remain ignored as today. This avoids unauthenticated GitHub metadata fetches and supports private repositories without granting repository API access.

### Secret encryption and rotation

Generate a 256-bit secret using `SecureRandom` and encode it in a webhook-compatible base64url representation. Encrypt using AES-GCM with a fresh 96-bit nonce for every write, a 128-bit authentication tag, and the internal repository UUID as associated data. Store versioned nonce+ciphertext, never plaintext. Load the 256-bit master key from a dedicated deployment secret, not source or ordinary config. If unavailable, existing legacy webhook verification may continue, but self-serve registration and rotation fail closed with an unavailable error.

Rotation stores a newly generated encrypted current secret and the former encrypted secret with an absolute 24-hour expiry, then returns the new secret once with `Cache-Control: no-store`. Extend the verifier to accept both eligible keys using constant-time comparisons. After expiry, clear the old ciphertext. Do not cache decrypted keys in logs or in an unbounded in-memory map; query and decrypt only the selected repository's key for each delivery.

### Connection health

Existing `github_webhook_receipts` records successfully processed deliveries, but it does not retain verified failures because failed processing rolls its transaction back. Add a GitCI-owned `github_webhook_delivery_attempts` table with repository ID, delivery ID, timestamp, a small outcome code, and event type; do not persist payloads, signatures, or secrets. Record/update the attempt only after successful HMAC verification, with a unique `(repository_id, delivery_id)` key to avoid counting GitHub retries as separate deliveries. A 24-hour query supplies the failure count; latest attempt time plus whether `remote_repo_id` is bound supplies timestamp and verification status. Purge old attempt rows in bounded batches (30-day retention).

If processing fails after signature verification, persist the failure outcome in a short independent transaction after the failed ingestion transaction has rolled back, then return the existing safe webhook problem response. A failure to update health is metered/logged but does not turn an otherwise successful ingestion into a duplicate failure or expose internal details.

### UI behavior

Add a workspace/board repository connection page with registration, pending/verified/degraded states, the exact backend-provided callback URL, event/content-type instructions, health, and rotation. The secret is kept only in the transient create/rotate view and cleared when dismissed or navigated away. Never place secrets in query strings, browser storage, logs, analytics, or list responses. After rotation, clearly prompt the manager to update the value in GitHub during the 24-hour overlap.

### Domain events

No new or changed `DevFlowEvent` is needed for repository registration, rotation, or health. Existing Git/CI webhook ingestion and its Git/Ci outboxes remain unchanged: `GitDomainEventOutbox` and `CiFailureEventOutbox` are written in the owning GitCI transaction and delivered by their existing durable outbox pattern. No `impl -> impl` dependency is introduced.

### Schema ownership and migration

One migration in `backend/app/src/main/resources/db/migration` uses the **next free number** and changes only GitCI-owned data:

- `repositories`: nullable `board_id` soft reference; nullable `remote_repo_id` for the pending ping; nullable legacy `webhook_secret_ref`; current and previous AES-GCM ciphertext, key version, and previous-key expiry; uniqueness for pending canonical repository identity.
- `github_webhook_delivery_attempts`: bounded, deduplicated verified-delivery outcome history with repository FK and retention index.

Do not edit existing migrations. Existing repository rows and their legacy refs remain intact.

### Security, observability, and resilience

- **Authentication/authorization and IDOR:** require JWT and the owner/admin role from `AuthApi` on every manager endpoint. Validate board/workspace pairing through `BoardApi`; scope all queries and mutations by the caller's authorized workspace and repository ID. The webhook selector is an opaque internal UUID and does not authorize delivery without an HMAC. Missing, invalid, or foreign selectors return generic errors.
- **Secret and input handling:** exact-byte HMAC-SHA256 verification remains constant-time. Validate repository identifiers, body size, media type, GitHub header cardinality, JSON constraints, delivery id, and allowed event names before ingestion. Store only AES-GCM ciphertext with repository ID as AAD. API responses for lists/health never contain secrets or ciphertext; create/rotate are `no-store`. Never log secret, signature, request body, user email, or repository credentials.
- **Observability:** extend existing `devflow.gitci.webhook.requests` and duration metrics with bounded outcomes for verified/unverified results; add low-cardinality onboarding/rotation outcomes and health-persistence failures. Logs use repository UUID, event type, outcome, and exception class only.
- **Resilience:** keep existing webhook body/in-flight limits, caller quotas, DB lock/statement timeouts, and response semantics. No outbound provider call is added, so no circuit breaker is needed. AuthApi/BoardApi or DB failures during registration fail without creating a partial connection. Secret decryption or health read failures fail closed/surface unavailable rather than skip verification.

## Risks / Trade-offs

- [The initial signed ping is required before normal ingestion] → Show the connection as pending until GitHub's automatic ping is verified; do not infer verification from a successful UI registration.
- [A lost master encryption key makes stored secrets unverifiable] → Keep the key in deployment secret management with backups/rotation procedures; fail closed and require per-repository secret rotation after recovery.
- [A verified GitHub delivery can fail before health is persisted] → Use a separate short health transaction and metric; keep ingestion outcome authoritative and avoid storing the request body.
- [Changing legacy columns to nullable can weaken repository invariants] → Add constraints requiring a valid legacy ref or encrypted secret for every enabled GitHub repository, and test both legacy and self-serve rows with PostgreSQL.
- [Managers may forget to update GitHub after rotation] → Keep the previous key valid for exactly 24 hours, surface expiry and pending state, and alert in the setup UI; do not accept previous keys indefinitely.

## Migration Plan

1. Apply the additive GitCI migration and deploy code that reads both existing property-backed rows and new encrypted rows.
2. Provision the encryption key and validated public HTTPS base URL before enabling self-serve registration; keep legacy webhook bindings available during rollout.
3. Create one test repository, configure its webhook manually, and confirm the signed ping binds the provider ID and health becomes verified before enabling the UI broadly.
4. Roll back by disabling self-serve registration and reverting the application. Preserve encrypted columns and attempt history for a forward-compatible redeploy; never downgrade to plaintext storage or drop legacy bindings.
