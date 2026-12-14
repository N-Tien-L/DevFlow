# Design

## Context

At base `aee2aa601d50cb56a621403a20d5a18ac3238140`, `GitCiReadService` joins `git_pull_request_task_links`, `pull_requests` and workspace-scoped repositories. `TaskGitPrSummary` exposes PR lifecycle fields. `pull_requests.head_sha` can be null on older rows. `CiWorkflowIngestion` persists completed workflow attempts in `ci_pipelines`. The failure-log worker reads Actions jobs for triage. The activity API has workflow attempt URLs and lacks check IDs, job URLs, reviewer votes and active requests. `TaskGitActivitySection` fetches on mount and keeps activity in component state.

## Goals / Non-Goals

Keep GitCI as the owner of the read API and provider credentials. Deliver linked PR metadata from local data even when GitHub is unavailable. See the proposal for provider and feature scope.

## Decisions

### API and DTOs

Use the established workspace prefix and include the task ID on the second route to authorize the exact association. The card's shorter routes describe these two reads.

| Route | Success body |
| --- | --- |
| `GET /api/v1/gitci/workspaces/{workspaceId}/tasks/{taskId}/pull-request?page=0` | `TaskPullRequestListResponse{workspaceId, taskId, page, hasMore, pullRequests[]}`. Rows carry local PR UUID `id` and `prNumber, title, status, repositoryName, url`. Fixed pages of 20, zero-based page range 0–49. Use activity ordering (open, merged, closed, then effective update timestamp, PR number and UUID descending). `hasMore` reflects an additional reachable page. |
| `GET /api/v1/gitci/workspaces/{workspaceId}/tasks/{taskId}/pull-requests/{prId}/checks` | `TaskPullRequestDetailsResponse{workspaceId, taskId, prId, headSha, reviewAvailability, checksAvailability, reviewers[], checks[]}`. Reviewers carry `login, state`. Checks carry `id` (decimal string), `name, status, conclusion, durationMillis, logUrl, checkUrl`. Fields `headSha, conclusion, durationMillis, logUrl, checkUrl` are nullable. |

The two availability fields use `AVAILABLE, NOT_CONFIGURED, UNAVAILABLE`. Empty arrays with `AVAILABLE` represent successful empty sources. A valid detail read can return 200 with partial provider data. Use RFC 7807 for request failures. Validate UUIDs and page, return 401 for unauthenticated actors, 404 for an unknown/inaccessible workspace, task or association, 429 with a retry hint for quota, and 503 for internal authorization or persistence failures. Mark responses private with `Cache-Control: no-store`. The SPA owns the short-lived cache.

### Access and module boundaries

Reuse GitCI actor resolution, actor rate limiting and `WorkspaceMembershipCheckRequestedEvent`. Add `TaskWorkspaceCheckRequestedEvent` (`task.workspace_check_requested`) in Common. GitCI publishes it and a Board listener checks the task-to-workspace association using Board-owned queries, including archived tasks still available in the modal. Use synchronous request/decision with exactly one `MATCH` or `NOT_FOUND` response. Fail closed on missing, ambiguous or failed decisions. Resolve the PR through GitCI-owned joins constrained by workspace ID, task ID and local PR UUID. Complete local reads before outbound I/O. Reuse the existing Git activity event for invalidation. This design requires zero schema migrations and zero impl-to-impl dependencies.

### Provider and credentials

Fetch PR metadata from `GET /repos/{owner}/{repo}/pulls/{number}` to get the authoritative head and current requested individual reviewers, including for old rows with a null stored SHA. Verify the base repository ID against the connected remote. Read submitted reviews from the GitHub list endpoint. Query the connected repository's Checks API with the live `head.sha` and `filter=latest`, and verify each returned SHA. If the head repository differs from the connected base, mark checks unavailable. An unbound repository returns `NOT_CONFIGURED` and causes zero provider calls.

Group by stable GitHub user ID. Sort submitted reviews by submission time and review ID, and reduce to the latest decisive vote. A later comment or draft leaves an existing vote in place. A dismissal clears the effective vote. A current individual request takes precedence as `PENDING`. Include reviewers with an active vote or current request. Return only bounded, sanitized login and check name text and the fields listed above. Read at most five pages of 100 per review or check list. An additional page or invalid response marks that source unavailable. Team requests and branch protection aggregation are outside the individual reviewer contract.

Use a deployment-managed GitHub App with repository permissions **Pull requests read** and **Checks read**. Configuration binds the local repository UUID to the remote repository ID and App installation ID. Mint installation tokens scoped to that one numeric repository and the two read permissions, and deduplicate minting in process. Reuse tokens until provider expiry minus 60 seconds. Load signing material from deployment secrets. Keep credentials out of persistence and telemetry. GitHub sign-in discards the OAuth token. The current CI credential establishes Actions access, and the Checks API lists App tokens for fine-grained access. A webhook read model would require new subscriptions, replay and backfill. The proposed App reads current state on demand.

Build fixed `api.github.com` URLs from validated identifiers and the verified binding. Disable redirects and construct pagination locally. Bound each response to 1 MiB. Use a 2 s connect timeout, 3 s read timeout, 8 s total budget including token mint, and a provider bulkhead of eight concurrent operations per instance. Separate the GitHub App read circuit breaker from the existing CI archive worker. Retry a transient idempotent metadata GET once with jittered backoff within that budget. Missing permissions, invalid payloads and quota responses skip retries. Return unavailable per source on provider failure. Record low-cardinality latency and outcome metrics for API and provider operations. Log correlation IDs and error categories without reviewer names, payloads or credentials.

See [Pull requests](https://docs.github.com/en/rest/pulls/pulls#get-a-pull-request), [Reviews](https://docs.github.com/en/rest/pulls/reviews#list-reviews-for-a-pull-request), [Check runs](https://docs.github.com/en/rest/checks/runs#list-check-runs-for-a-git-reference), [Workflow jobs](https://docs.github.com/en/rest/actions/workflow-jobs) and [Installation tokens](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-an-installation-access-token-for-a-github-app).

### GitHub links

Allow HTTPS on the exact `github.com` host and configured repository path. Reject explicit ports, userinfo, query, fragment, encoded path segments, traversal and unrecognized path shapes. For a GitHub-owned Actions check (`app.slug=github-actions`, `app.owner.login=github`), accept `details_url` only when its exact path is `/{owner}/{repo}/actions/runs/{runId}/job/{jobId}` or `/{owner}/{repo}/runs/{runId}/jobs/{jobId}`, with positive numeric IDs and job ID equal to the check ID. This is a job page served under the viewer's GitHub permissions. Accept `html_url` as the separate check link only when it matches `/{owner}/{repo}/runs/{checkId}` exactly. Return null for each missing or unsafe URL. Apply the rule server-side and recheck scope and exact check identity in the SPA. Open links with `noopener noreferrer`. The API provides link metadata without redirects or log downloads.

### Browser cache and lifecycle

Load metadata page zero when the user first opens the PR tab. Select the first linked PR by default and load details on selection. Paginate the list and cache pages individually. A bounded in-memory store keyed by authenticated session generation, workspace and task owns the list pages and nested PR details. Cache successful results, including empty data, for 60 seconds from completion. Keep successful sections visible on partial provider failure and offer retry. A wholly unavailable or transport-failed detail has no success cache entry. Deduplicate in-flight work per entry and retain requests across modal close. Expire entries on explicit reload or an existing Git activity invalidation for that task. Check freshness on activation or reopen without polling. Clear on logout/account change, remove affected entries on task deletion or workspace access loss, and fence late writes by session and entry generation. Cap the store at 50 tasks per session with least-recently-used eviction.

## Risks / Trade-offs

- A linked PR can predate the App installation. Show a provider availability state and verify a configured installation before release.
- A run available only on a fork or synthetic merge commit may have no check on the supported head. Mark forks unavailable and explain the head-only scope.
- GitHub can return an exact check page and omit an eligible direct log URL. Preserve the separate labels and verify real Actions URLs during acceptance.
- Review and check changes can miss existing Git activity signals. Explicit refresh and the 60-second freshness window limit the staleness.

## Rollout

Provision a read-only App installation on a test repository, bind it to the GitCI connection and verify the security and log-link behavior against actual provider data. Removing the binding or disabling the App configuration disables outbound reads. The existing activity endpoint keeps its contract. No schema rollout is required.
