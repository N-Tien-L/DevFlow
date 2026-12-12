# GitHub repository onboarding (T-058)

Self-serve Phase 1 lets a workspace OWNER/ADMIN connect one GitHub repository to a board and
configure its webhook manually. It does not install a GitHub App and never asks GitHub for
repository contents.

## Deployment requirements

| Variable | Required | Purpose |
|---|---|---|
| `GITCI_REPOSITORY_SECRET_KEY` | Yes for self-serve | Base64-encoded 256-bit AES key used to encrypt per-repository webhook secrets. Store it in secret management with a backup; never commit it. |
| `GITCI_REPOSITORY_SECRET_KEY_VERSION` | No (default `1`) | Key version written into every new envelope. Rotating it requires a planned re-encryption; existing envelopes with another version fail closed. |
| `GITCI_PUBLIC_BASE_URL` | Yes for self-serve | Externally reachable origin used to build the callback URL, e.g. `https://app.example.com`. HTTPS is mandatory; `http://localhost` is accepted for local development only. The request `Host` header is never trusted. |
| `GITCI_PREVIOUS_SECRET_OVERLAP_HOURS` | No (fixed `24`) | Must be exactly `24`; startup fails for any other value. A rotated-out secret verifies only during this window. |
| `GITCI_REPOSITORY_SECRET_RETENTION_DAYS` | No (default `30`) | Retention for verified delivery-attempt history used by connection health. |

When the key or public base URL is missing, registration and rotation fail closed with
`SECRET_STORAGE_UNAVAILABLE` or `CALLBACK_URL_UNAVAILABLE`. Legacy property-backed bindings
(`devflow.gitci.github-webhook.bindings.*`) keep working unchanged.

Never log or persist plaintext secrets. Create and rotate responses are `Cache-Control: no-store`
and the secret is returned exactly once.

## API

All routes require a JWT for a workspace OWNER or ADMIN and are rate limited per user.

| Method | Route | Result |
|---|---|---|
| `POST` | `/api/v1/gitci/workspaces/{workspaceId}/repositories` | `201` with `repository` and one-time `webhookSecret`. Body: `{"repository":"owner/name","boardId":"<uuid>"}`. |
| `GET` | `/api/v1/gitci/workspaces/{workspaceId}/repositories` | Secret-free list with `status`, `lastDeliveryAt`, `recentFailureCount`, and the exact `callbackUrl`. |
| `POST` | `/api/v1/gitci/workspaces/{workspaceId}/repositories/{repositoryId}/rotate-secret` | New one-time secret plus `previousSecretValidUntil`. |

Status values: `PENDING` (no signed ping yet), `VERIFIED`, `DEGRADED` (verified with recent
processing failures), `VERIFIED_LEGACY` (property-backed binding).

## Manual GitHub setup

1. Open the repository → **Settings → Webhooks → Add webhook**.
2. **Payload URL**: the `callbackUrl` returned by the API/UI, e.g.
   `https://app.example.com/api/v1/gitci/webhook/github?repositoryId=<internal-uuid>`.
3. **Content type**: `application/json` (the endpoint rejects other media types).
4. **Secret**: paste the one-time secret exactly as shown.
5. **Events**: at minimum *push*; also enable *pull requests* and *workflow runs*. GitHub sends
   a `ping` when the webhook is created.
6. Save. The signed `ping` binds GitHub's numeric repository id and flips the connection from
   `PENDING` to `VERIFIED`. A ping whose `repository.full_name` does not match the registered
   `owner/name` is rejected and leaves the connection pending.

Supported event names: `ping`, `push`, `pull_request`, `workflow_run`. Other events are accepted
with `204` and ignored. Delivery signatures are HMAC-SHA256 over the exact request bytes in
`X-Hub-Signature-256`.

## Rotation

Rotate from the UI or API. The new secret works immediately; the previous one stays valid until
`previousSecretValidUntil` (exactly 24 hours). Update the GitHub webhook during that window.
After the window only the current secret verifies deliveries, and failed attempts are not
reported as connection failures unless their signature was valid.

## Health and privacy

`github_webhook_delivery_attempts` stores only repository id, delivery id, event name, outcome,
and timestamp after a successful HMAC check. It never stores payloads, signatures, or secrets.
Duplicate GitHub retry delivery ids update the same row. Rows older than the retention window
are deleted in bounded batches.
