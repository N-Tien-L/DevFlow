# Proposal

## Why

Git/CI ingestion already processes signed GitHub webhooks for repositories seeded through deployment configuration, but workspace teams cannot onboard or manage their own repository connections. A Phase 1 self-serve flow will let workspace owners/admins register a repository, configure its webhook in GitHub, and inspect its delivery health without requiring a GitHub App installation.

- **Author:** Tien Lam (@N-Tien-L)
- **Trello:** [T-058](https://trello.com/c/YPdG2pDb/77-t-058-build-github-repository-connection-webhook-onboarding-ui-phase-1-self-serve) (To Do)

Acceptance criteria from the ticket:
- “Phase 1 self-serve onboarding (no GitHub App required yet): workspace admins/owners can register a GitHub repo (`owner/name`) and map it to a workspace/board via REST API & UI.”
- “Server generates a high-entropy webhook secret per repo, stores it encrypted-at-rest (or AES-GCM with app master key, never returned again after creation/rotation), supports secret rotation, and updates `GitHubWebhookSignatureVerifier` / `GitHubWebhookService` to resolve repo secrets from DB (with safe fallback to properties for legacy/dev).”
- “UI displays exact Webhook URL, one-time Secret copy, step-by-step GitHub webhook setup instructions, and connection health (last delivery timestamp, verified status, recent failure count).”
- “Out of scope: GitHub App OAuth installation flow (Phase 2 after HTTPS production domain), GitLab/Bitbucket.”

## What Changes

- Add authenticated GitCI APIs and UI to register a GitHub `owner/name`, select a workspace and board, view connection status, and rotate a webhook secret.
- Generate a cryptographically random per-repository secret and return it only in the successful create/rotate response. Encrypt secret material at rest with AES-GCM and an externally supplied application key; retain only a bounded previous-key grace period during rotation.
- Resolve webhook secrets from GitCI-owned repository persistence at request time, retaining a fail-safe properties-backed path for legacy/development bindings. Bind an initially unknown GitHub numeric repository ID only after a valid signed `ping` matches the registered `owner/name`, so private repositories do not require API credentials in Phase 1.
- Expose a secret-free health view with last verified delivery, verification status, and bounded recent failure counts; provide the exact callback URL and GitHub setup instructions in the UI.

## Capabilities

### New Capabilities

- `github-repository-onboarding`: workspace-authorized repository registration, secret lifecycle, webhook verification, health reporting, and self-serve setup.

### Modified Capabilities

None. `github-identity` specifies user OAuth identity and does not change; this ticket deliberately does not install a GitHub App or alter OAuth scopes.

## Impact

| Module | Change | Owner |
|---|---|---|
| `gitci-api` / `gitci-impl` | Add repository onboarding/health APIs, encrypted secret persistence and dynamic webhook verification | Tien Lam |
| `frontend` | Add repository setup, one-time secret display, rotation, and health UI | Tien Lam |
| `auth-api` | Reuse the read-only workspace summaries/roles to authorize owner/admin operations; no cross-`impl` dependency | Tien Lam review |
| `board-api` | Validate that the selected board belongs to the requested workspace | Xuan Le |

**Schema:** Extend GitCI-owned `repositories` metadata and add bounded GitCI-owned delivery-health persistence if existing webhook receipts cannot represent failed deliveries. Any Flyway migration uses the **next free number**; workspace and board identifiers remain raw UUIDs.

**Out of scope:** GitHub App OAuth installation (Phase 2, after an HTTPS production domain), GitLab, Bitbucket, and granting GitHub API access to private repository contents. Phase 1 configures delivery only; GitHub webhook setup remains a manual action in GitHub.
