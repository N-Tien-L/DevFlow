# GitHub repository onboarding (T-058)

Self-serve Phase 1 lets a workspace OWNER/ADMIN connect one GitHub repository to a board and
configure its webhook manually. The optional GitHub App for task Pull Request details requires
separate deployment configuration.

## GitHub App for task Pull Request details (T-061)

Install a GitHub.com App on the connected repository with **Pull requests: Read-only** and
**Checks: Read-only** repository permissions. Configure the App's numeric ID, a mounted RSA
private key in unencrypted PKCS#8 PEM format, and an explicit binding for each connected
repository. If GitHub supplies a PKCS#1 PEM, convert it to PKCS#8 in your secret-management
workflow and mount the converted file with access restricted to the service account.

Supply these Spring properties using the deployment's external configuration. The map key
is the local DevFlow connection UUID from the repositories API. The two numeric values
are the verified remote GitHub repository ID and its App installation ID.

```yaml
devflow:
  gitci:
    pull-request-app:
      enabled: true
      app-id: "12345"
      private-key-file: /run/secrets/gitci-pr-app-key.pem
      bindings:
        "01234567-89ab-4cde-8fab-0123456789ab":
          repository-id: 12345678
          installation-id: 98765432
```

GitCI mints a short-lived installation token restricted to the binding's repository and
the two read permissions. PR metadata remains available for connected repositories without
an App binding. Remove a binding or set `enabled: false` to turn off the corresponding GitHub reads.

In the test repository, link a task to a PR with a same-repository head, submit and
re-request a review, and run a workflow that publishes individual checks on that head.
Open the task's **Pull Request** tab and compare the reviewers, check statuses and
conclusions with GitHub. Verify that **Nhật ký job** opens the same numbered Actions job
when available. The separately labeled check page opens the GitHub check itself.
GitCI supports checks on the current same-repository head. Fork-only and synthetic merge
commit checks are outside that scope. [GitHub App installation tokens](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-an-installation-access-token-for-a-github-app) · [GitHub check runs](https://docs.github.com/en/rest/checks/runs#list-check-runs-for-a-git-reference)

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

All routes require a JWT for a workspace OWNER or ADMIN and are rate limited per user. Checking and
disconnecting (M-022) need OWNER; an ADMIN gets `403 WORKSPACE_OWNER_REQUIRED`.

| Method | Route | Result |
|---|---|---|
| `POST` | `/api/v1/gitci/workspaces/{workspaceId}/repositories` | `201` with `repository` and one-time `webhookSecret`. Body: `{"repository":"owner/name","boardId":"<uuid>"}`. |
| `GET` | `/api/v1/gitci/workspaces/{workspaceId}/repositories` | Secret-free list with `status`, `lastDeliveryAt`, `recentFailureCount`, and the exact `callbackUrl`. |
| `POST` | `/api/v1/gitci/workspaces/{workspaceId}/repositories/{repositoryId}/rotate-secret` | New one-time secret plus `previousSecretValidUntil`. |
| `POST` | `/api/v1/gitci/workspaces/{workspaceId}/repositories/{repositoryId}/test` | OWNER. First problem to fix, or `READY`. Does not call GitHub. |
| `DELETE` | `/api/v1/gitci/workspaces/{workspaceId}/repositories/{repositoryId}` | OWNER. `204`; see [Disconnecting](#disconnecting). |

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

## Checking a connection

DevFlow has no GitHub permission to request a delivery, so `POST .../test` reports what the server can
prove: `RECEIVER_DISABLED`, `CALLBACK_URL_MISSING`, `SECRET_UNREADABLE`, `WAITING_FOR_PING`,
`LAST_DELIVERY_FAILED` or `READY`. To trigger a real delivery, use **Recent Deliveries → Redeliver**
on the webhook page in GitHub, then check again.

## Disconnecting

Disconnecting erases both stored secrets, refuses later deliveries with `401` and stops pending CI log
downloads. Commits, pull requests and CI runs already shown on tasks stay. DevFlow cannot remove the
webhook from GitHub: delete it there too. Registering the same repository again in the same workspace
brings its history back with a new secret and needs a new signed ping. Another workspace starts empty.

## Health and privacy

`github_webhook_delivery_attempts` stores only repository id, delivery id, event name, outcome,
and timestamp after a successful HMAC check. It never stores payloads, signatures, or secrets.
Duplicate GitHub retry delivery ids update the same row. Rows older than the retention window
are deleted in bounded batches.
