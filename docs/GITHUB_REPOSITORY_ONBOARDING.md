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
(`devflow.gitci.github-webhook.bindings.*`) keep working unchanged while managed-only mode is
off. With webhooks enabled and `GITCI_MANAGED_WEBHOOKS_ONLY=true`, any configured static
bindings fail startup; remove them or set the flag false. Disabled webhooks do not fail startup
because of static bindings.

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

## T-070 rollout runbook

### Database order

1. Back up the database and verify restore in isolation. Confirm the refresh-token baseline
   (V45) and complete the T-072 Auth rollout (V46) with legacy session writers drained.
   Verify the current session list, refresh rotation and MFA key readiness before proceeding.
2. Keep App onboarding, App ingress and draft publication disabled. Apply the Git & CI migration
   (V47) through Flyway. It adds routing, flow, preview, operation and lifecycle receipt storage.
   It leaves Auth tables untouched. Schedule the migration when the repository table can
   tolerate a schema lock and index builds.
3. Check Flyway validation and compare repository, receipt and task link counts with the
   pre-upgrade snapshot. Before enabling any App bindings, the following query must return zero.

   ```sql
   SELECT count(*) FROM repositories
   WHERE connection_mode <> 'MANUAL' OR draft_enabled OR installation_id IS NOT NULL;
   ```

4. Exercise a pending manual ping, a verified manual delivery and its redelivery. Confirm
   existing browser sessions can still refresh. Install the compatible application on all
   replicas before any App rows are written. Schema installation alone enables no GitHub writes.
5. After the GitHub App implementation and HTTPS smoke checks are complete, enable App
   routing and onboarding first. Verify delivery and removal events before separately
   enabling draft publication. Each repository still requires an explicit opt-in.

### Cleanup and rollback

Keep cleanup running even while feature flags are disabled. The default
`devflow.gitci.github-app.cleanup-cron` runs every 30 seconds in UTC. Reject expired grants
and previews on access, independently of the scheduled sweep. Monitor overdue rows and
retention warnings. App-wide delivery IDs and digests expire after 24 hours. Retain minimal
operation outcomes for 30 days from the terminal result or, for unresolved operations, the
end of the resume window. Workspace, user and task erasure take priority.

1. Set `GITCI_DRAFT_PR_ENABLED=false` and roll out the setting to every backend replica.
   For a single repository, an OWNER or ADMIN can turn off Draft PRs in Repository
   Connections. Neither change can recall a request already sent to GitHub. Check for
   [partially completed publication](draft-pr-recovery.md) before retrying or removing access.
2. Pause new App bindings at the ingress if existing App reads and lifecycle delivery
   must continue. Block the onboarding start and connection-save routes while keeping
   the manual rollback route and App webhook available. To stop all T-070 App ingress,
   onboarding and App-backed reads, set `GITCI_GITHUB_APP_ENABLED=false` on every replica.
   This preserves binding records. Keep the flags off until configuration and verification
   are complete.
3. If returning a binding to manual mode, follow the manager procedure below. Keep the
   additive schema and a compatible binary until all remaining App bindings and
   pending removals are resolved.

## GitHub App registration and recovery (T-070)

Use a separate GitHub App for each environment. The GitHub sign-in OAuth client and the
legacy read-only PR integration have separate credentials. Keep onboarding disabled until
the callback UI and signed App ingress are deployed and tested on the same HTTPS origin.
The selection API alone cannot deliver events.

### Operator setup

1. [Register the App](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/registering-a-github-app)
   in the owning organization. Record the App ID, slug, client ID, and organization approval
   contact. Replace `devflow.example.org` in all three URLs with the exact deployment host.

   | GitHub setting | URL |
   |---|---|
   | Setup URL | `https://devflow.example.org/api/v1/gitci/github-app/setup` |
   | User authorization callback | `https://devflow.example.org/api/v1/gitci/github-app/callback` |
   | Webhook URL | `https://devflow.example.org/api/v1/gitci/webhook/github-app` |

2. Leave automatic user authorization during installation and redirect on update off.
   DevFlow starts a separate OAuth exchange with fresh state and PKCE after setup. Keep SSL
   verification on. Set a dedicated random webhook secret. Allow only selected repositories.
   Grant Metadata read, Contents read for push events, Pull requests read for PR activity and
   Actions read for workflow runs and CI logs. For a deployment authorized to publish
   drafts, raise Contents and Pull requests to read/write and have each affected installation
   approve the new permissions. Leave Administration and Workflows write disabled.
   Subscribe to push, pull request and workflow run events. Verify installation and
   installation repository lifecycle delivery before enabling traffic.
   [GitHub webhook permissions](https://docs.github.com/en/webhooks/webhook-events-and-payloads) and
   [installation approval for permission changes](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/choosing-permissions-for-a-github-app#about-changes-to-permissions).
3. Provide the following values through deployment secrets or a private environment file.
   Leave both App onboarding and publication off during initial configuration.

   | Setting | Value |
   |---|---|
   | `GITCI_PUBLIC_BASE_URL` | Exact HTTPS origin without a path or trailing slash |
   | `GITCI_GITHUB_APP_ID`, `GITCI_GITHUB_APP_SLUG` | Numeric App ID and registration slug |
   | `GITCI_GITHUB_APP_CLIENT_ID`, `GITCI_GITHUB_APP_CLIENT_SECRET` | Client credentials from the App registration |
   | `GITCI_GITHUB_APP_WEBHOOK_SECRET` | Independent random secret, 32–512 printable ASCII characters without spaces |
   | `GITCI_GITHUB_APP_KEY` | Base64 of 32 random bytes for encrypted PKCE, code and user grant storage |
   | `GITCI_REPOSITORY_SECRET_KEY` | Separate 32-byte Base64 key for manual recovery. Preserve the existing key on upgrade |
   | `GITCI_MANUAL_WEBHOOK_ENABLED` | Enable the manual endpoint for recovery |
   | `GITCI_MANAGED_WEBHOOKS_ONLY` | Set true to allow database-managed secrets without any legacy static bindings. With webhooks enabled, configured static bindings fail startup; remove them or set this false for legacy bindings |
   | `GITCI_GITHUB_APP_ENABLED` | Default false. Controls App onboarding, ingress and App-backed reads |
   | `GITCI_DRAFT_PR_ENABLED` | Default false. Controls Draft PR publication. Requires App enablement and explicit manager opt-in for each active App repository |

   Generate each new storage key independently with `openssl rand -base64 32`. Back up keys
   separately from database backups. Do not reuse the App OAuth secret, legacy webhook
   secrets, or sign-in credentials. Run `docker compose config --quiet` before rollout.
   Trust forwarding headers only from the controlled ingress. Suppress callback queries,
   cookies, authorization headers and request bodies in every proxy and tracing layer.

### Scoped App reads and staging verification

For an App connection, enable the signer from the T-061 section with the **same App ID**
as onboarding. DevFlow resolves the numeric repository and installation from the current
binding. Do not add static bindings or manual Actions credentials for App repositories.
Use separate test repositories when verifying legacy manual reads. Dynamic PR reads
include metadata and reviews. Check runs show as unavailable because dynamic tokens
do not request Checks. Manual PR bindings retain the configured T-061 behavior.

Before caching a [scoped installation token](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-an-installation-access-token-for-a-github-app),
the reader requires exactly the requested repository, the requested read permission
and at most an additional Metadata read grant. Missing or mismatched scope fails closed.
Verify both read modes against the staging provider before rollout.

For Compose, set `GITCI_GITHUB_APP_PRIVATE_KEY_FILE` to the absolute host path of the
unencrypted PKCS#8 PEM outside the checkout. Restrict access to the deployment account.
The optional overlay mounts the file only in the backend and enables the shared signer.
Preserve any existing static bindings and check their App ID before applying this overlay.
Set both switches through the base Compose file. Mounting the signing key through the
overlay leaves both switches at their configured values.
Validate the merged configuration without displaying secrets.

```sh
docker compose -f docker-compose.yml -f docker-compose.github-app.yml config --quiet
```

Use the same file pair for the authorized deployment. The signing key is distinct from
`GITCI_GITHUB_APP_KEY`, which protects stored OAuth data. Review log retention, allowed
archive hosts and publishing settings before enabling `CI_LOG_FETCH_ENABLED`. In Compose
the failure publisher and retention worker default to that flag unless explicitly set.

1. Use a TLS endpoint with a valid certificate for the registered hostname. Keep ports
   8080 and 8081 private in staging. The supplied local Compose stack publishes 8080.
   Route the exact App webhook POST through the controlled proxy. The sample Nginx
   server listens on HTTP. Terminate TLS at that proxy in staging or use a trusted TLS
   ingress with equivalent rules. Overwrite client forwarding headers at the edge.
   The sample uses the direct peer IP. Behind another load balancer configure real IP
   resolution only for its trusted addresses or all senders share one quota.
2. Preserve raw bytes, content type, signature, event and delivery headers. Strip cookies
   and Authorization. The App route accepts up to 64 KiB with the default global API cap.
   The manual route retains its separate 1 MiB default. Check for edge 413 responses
   when deliveries appear missing. Edge rejections never reach application counters.
3. On the internal management port, verify `components.githubApp` in `/actuator/health`.
   Enable the App with the expected signer before sending a GitHub App ping, then an
   attributable push to a selected test repository.
   Expect 200 for ping and 204 for push. Check that only the push updates repository
   health. Redeliver the push and verify a single business event. A bad signature must
   return 401 without changing health. Inspect the internal Prometheus scrape for
   `devflow_gitci_app_webhook_requests_total` by outcome and code, and
   `devflow_gitci_app_webhook_duration_seconds_count`. A bad App signature increments
   `devflow_gitci_app_webhook_signature_rejections_total`. Keep Actuator private.
4. Read a PR and fetch logs for a failed workflow in that repository. Confirm that
   the App grants Pull requests read and Actions read. Check each operation separately.
   Archive downloads must use an approved HTTPS host without forwarding Authorization.
   Suspended or removed access must stop App reads even with manual credentials present.
   Recheck the original manual connection independently.
5. For a denied read, check installation status, selected repositories, App ID, signing
   key mount, clock and permission grants. For provider outages retry after recovery.
   Verify fresh access after reactivation and leave draft opt-in off until explicitly
   re-enabled. Record status codes, counters and timestamps only. Never capture tokens,
   signed archive URLs, webhook bodies or private keys in the staging report.

### Internal health and alerts

The `githubApp` health component reports `UP` with mode `disabled` when both features
are off, or `UP` with mode `configured` when App enablement and the local signer agree.
An enabled App without a matching signer reports `DOWN` with mode
`signing-unavailable`. Enabling publication with the App off also reports `DOWN`.
Check settings and the key mount across replicas. Use the staging delivery and
read checks above to verify GitHub access.

`GitHubAppWebhookSignatureRejections` warns after the combined five-minute increase
reaches 20 across backend instances for one minute. It counts missing or invalid App
signatures that reach the signature verifier. For an alert, compare change times with
GitHub delivery status and proxy rejections. Verify the deployed App and webhook secret
against the registered webhook and confirm valid ping and delivery before requesting
redelivery. Use delivery status and timestamps in incident notes.

`DraftPrOperationStuck` warns when the oldest unresolved operation without a live lease
is over five minutes old for two minutes. Follow the
[Draft PR recovery procedure](draft-pr-recovery.md). Both new metrics aggregate across
repositories and have no repository, installation, operation or actor labels.

### Manager flow

- POST `/api/v1/gitci/workspaces/{workspaceId}/github-app/start` for setup or add
  `?existing=true` to use an existing installation. Follow the returned URL. If the
  organization requires approval, wait for its owner before starting the existing-installation
  flow. A setup hint never establishes repository access.
- After either return to `/github-app/return`, POST `/api/v1/gitci/github-app/continue` in the
  original browser and authenticated session. Follow the next authorization URL if present.
  Restart after denial, session change, lost callback or expiry. The original ten-minute
  deadline covers setup, OAuth and selection.
- Under `/api/v1/gitci/workspaces/{workspaceId}/github-app`, GET `/installations`, then GET
  `/repositories?installationId=77` with the chosen ID. DevFlow reads the
  [user's installation and repository lists](https://docs.github.com/en/rest/apps/installations)
  with the App user grant. The five-page limit applies independently to each list. Narrow
  the installation's repository selection if the limit is exceeded.
- To cancel repository selection, POST `/cancel` under the same workspace prefix. This
  deletes the current grant and expires its browser cookies.
- POST `/connections` with numeric `installationId`, numeric GitHub `repositoryId` and
  `boardId`. For an explicit upgrade also supply the existing local UUID as
  `upgradeRepositoryId`. Confirm the board belongs to this workspace. A verified connection
  matches by remote ID. A pending one matches by canonical owner/name. The save consumes
  the grant. If the response is lost, inspect the connection list before authorizing again.
- GET `/api/v1/gitci/workspaces/{workspaceId}/repositories` to check mode, access, last
  verified delivery, recent failures, draft opt-in and removal warning. Only ACTIVE App
  bindings may route events. SUSPENDED, REMOVED and UNAVAILABLE require renewed
  verification. Retire the old manual webhook after the cutover and a verified App delivery.

### Return a repository to manual delivery

1. POST `/api/v1/gitci/workspaces/{workspaceId}/github-app/connections/{localId}/manual`.
   This local operation works during a GitHub outage with new onboarding disabled. Keep
   the public origin, manual endpoint and manual storage key configured. Copy the one-time
   secret and callback into the repository webhook settings. Rotate if the response is lost.
2. Send a signed ping from GitHub. Check that manual status changes from PENDING to
   VERIFIED and test delivery. A removal warning can remain while manual processing works.
3. In the GitHub installation settings deselect only this repository. Uninstall only a
   dedicated installation after checking all other users. Do not uninstall a shared App.
   [Issued installation tokens](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-an-installation-access-token-for-a-github-app)
   can have a one-hour lifetime. Local eviction does not remotely revoke issued credentials.
4. Check for signed uninstall or exact repository removal evidence for the former
   installation. Keep the warning pending during outages or when evidence is missing.
   Once App ingress is available, check lifecycle delivery and request redelivery as needed.
   Manual delivery verification and GitHub removal have separate status indicators.
