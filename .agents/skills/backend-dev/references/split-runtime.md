# Split runtime (T-085)

Read this before changing `backend/service-*`, `backend/gateway`, `backend/split` or a `*RestConfiguration`. The spec is `openspec/changes/archive/2026-12-31-t-085-five-service-migration/design.md`: section 2 (synchronous contracts), 4 (events), 6 (restricted profile) and Appendices A, C and D.

## How a request is served

1. The gateway checks the route matrix, verifies the session and forwards the request with a signature and one deadline.
2. The owner service checks the matrix again, verifies the session with Auth and runs the same controller as the monolith.
3. Facts from another service come from a signed private read. Events leave through the outbox.

| Piece | Where |
|---|---|
| Route matrix | `backend/split/contract/.../route/AppendixDRouteMatrix.java` and design Appendix D |
| Beans a split service may load | `<Module>RestConfiguration` in `<module>-impl` (explicit `@Import`, no component scan) |
| Session, access checks and adapters | `<Module>OwnerConfiguration` and its helpers in `service-<owner>` |
| Signed reads between services | `ScopedReads` (`isAllowedRead` lists the permitted callers) |
| Auth decisions | `SplitRuntimeEndpoints`, `OwnerRoutes.AuthDecisions`, `MembershipReads` |
| Outbox, inbox, retry, quarantine | `backend/split/transport/`, `BrokerLoop` |

MCP does not use the generic forwarding, see "MCP" below.

## Opening a closed route

Reuse the `*-impl` controller. Do not write a second endpoint in `service-*`.

1. **Spec first.** Change the row in design Appendix D and in `AppendixDRouteMatrix`, with the `EXPECTED_*` counts. `AppendixDMatrixCoverageTest` compares the two. A route that is missing from the matrix fails CI.
2. **Beans.** Add the controller and everything it needs to `<Module>RestConfiguration`, including repositories and managed entities. The list is explicit, so a missing bean stops the startup.
3. **Access.** Make sure the owner's preflight covers the controller. In Board, add it to `CONTROLLERS` in `BoardOwnerConfiguration` and check that `BoardOwnerAccess` can find the workspace from the new path or body. A controller outside that set gets no preflight.
4. **Foreign data.** Add a narrow operation to `ScopedReads`, allow only the caller that needs it and validate its arguments. An unsupported `*-api` method must throw, never return an empty result.
5. **Events.** Check that the service's outbox accepts every event the route publishes. `BoardTaskOutbox` refuses an event it has no case for, so a new one needs a case and a tested consumer first.
6. **Test through HTTP.** Extend `<Module>SplitHttpIntegrationTest`: success, no session, outsider, foreign workspace, Auth unavailable, and version conflict for updates.

Workspace and account deletion need the deferred protocols in design section 9 (W6). Do not open them by changing the matrix alone.

The combined audit log is the only list in Auth that contains rows of another service. `BoardAuditSource` reads every Board row the page needs first, over the signed `audit-slice` read, and only then opens the Auth transaction. Keep that order: no Auth connection may be held while Board answers. An unusable answer is 503 `AUDIT_SOURCE_UNAVAILABLE`, never a shorter list.

Task and board deletion send `task.references_removed` to GitCI and AI. Both store the IDs in `split_removed_tasks`. Every new writer there that stores a task ID must call `RemovedTasks.lock` once in its own `READ COMMITTED` transaction, with all its task IDs, before it writes or locks a task, commit, pull request or link row, and skip the IDs it returns. A second call in the same transaction can deadlock. Otherwise a late webhook, scan or replay brings back a reference to a deleted task.

A deleted workspace or account is erased by a job in Auth (`ErasureJobs`), not by an event. Auth calls each service twice
through the signed `ErasureCalls`. **A new table with a workspace or user column needs a line in the eraser of its
service** (`BoardErasure`, `GitCiWorkspaceErasure`, `AiWorkspaceErasure`, `NotificationErasure`). `ErasureContract` reads the
schema and fails until it has one. `split_erased_workspaces` makes every consumer drop later events of the workspace.

## Board access and downloads

- Controller preflight resolves the workspace from its own resource, including a sprint or attachment ID. The signed Auth access decision supplies the actor's current `OWNER`, `ADMIN` or `MEMBER` role. `BoardOwnerAccess.findWorkspacesForUser` exposes that role for the scoped workspace. The `/tasks/me` route reads the actor's current workspace list with roles. Each decision lasts only for its request, and a missing or unknown role fails closed.
- Board reads display names through Auth's signed `/internal/auth/workspaces/{workspaceId}/names/{userIds}` endpoint. Auth authenticates the actor, checks membership in the requested workspace, and returns one name or explicit null per ID. It returns names only for active members. `BoardOwnerAccess.findUsers` splits lookups into batches of at most 100, fills only the display name on returned user summaries, and shares the request deadline across batches. Call it outside a Board database transaction.
- Notification checks the audience of an alert with the signed `members` read from Auth (`ScopedReads`, at most 100 users per call, one `true` or `false` per user). `NotificationScopedReadGateway.within` puts all reads of one event under one deadline; each parked event has its own. A new read of the consumer must go through that bounded gateway.
- The gateway forwards a single safe owner `Content-Disposition` header and the response bytes. Public request headers and private Auth decision responses cannot supply the download header.

## Rules that differ from the monolith

- **No in-process events between services.** An `@EventListener` in another module is never called here.
- **No network call inside a transaction.** Get the remote decisions first, then open the transaction. The transaction manager refuses to commit after the decision has expired.
- **Fail closed.** Missing, late or incomplete answers become 503, and nothing is written.
- **Outbox rows share the business transaction.** Consumers must tolerate duplicates and reordering.
- **No foreign keys or joins across services.** Each service has its own database, role and Flyway history.
- **Keep the monolith working.** `backend/app` uses the same `*-impl` code through component scan. Do not annotate a `*RestConfiguration` with `@Configuration`.

## Checks

| Goal | Command |
|---|---|
| One service | `./gradlew :service-board:test` (needs Docker) |
| Route matrix | `./gradlew :gateway:test` |
| Boundaries and all six archives | `./gradlew :splitBootJars` |
| Real processes, full rehearsal | `scripts/split/check.sh` from the repo root |
| Signed end-to-end smoke | `scripts/split/gate_a_smoke.sh`, after `:splitBootJars` |

Details: `scripts/split/README.md`.

## Membership is never cached

Auth's database is the only place that stores who belongs to a workspace and with which
role. A decision lives for one request and at most two seconds. Exports ask again before
they release bytes. A scheduled run and each consumed event ask once before they write.
Work that waits after its decision has its own limit: a phone push asks again when it
leaves the queue, and `RealtimeRelay` drops a message that waited more than 10 seconds.
Do not add a membership cache, and give new queued work one of these two checks.

A web GitHub link or confirmation belongs to the session that started it. The binding
cookie names that session, only its hash is stored, and the callback locks the account
and checks the session again before it writes.

## Gateway realtime relay

Clients send STOMP 1.2 over the gateway's `/ws`. They can subscribe to
`/topic/boards/{id}`, `/topic/boards/{id}/presence`, `/user/queue/notifications` and
`/user/queue/chat`, and send to `/app/chat` and `/app/chat/cancel` only.
The gateway checks Auth and reads the board with the client's bearer before
allowing a subscription or sending a batch. The gateway advertises 10-second
heartbeats and caps connections at 16 per user, with 20 subscriptions and
64 pending frames per connection. Signed-in sockets share 512 places. Sockets
before CONNECT have their own 128, at most 16 per client address, and a new one
replaces the oldest when they are taken. One address may hold 128 sockets in all
and send 120 CONNECT frames at once, then ten per second. The address is the one
the trusted-proxy valve reports. A user may send 60 SUBSCRIBE frames at once and then
two per second across all sockets, and a socket 200 frames and then 20 per second.
A `heart-beat` header must offer a positive client interval.

A refusal that may succeed later (a limit, or Auth or Board unavailable) closes the
socket with 1013 and its code as the reason, and sends no ERROR frame, because the web
client stops for good at an ERROR frame. Final refusals (400, 401, 403) send one.
Any doubt about access before a delivery also closes the socket without a frame, so
clients must refetch on reconnect. React Native clients send binary frames, which are
accepted too.

A quiet socket ends as well. Every 5 seconds the gateway asks Auth about each signed-in
socket and reads each board that it subscribes to, once per board and socket. A refusal
closes the socket with 1008 `STOMP_SESSION_ENDED`. This covers sign-out, a session closed
on the account page, a changed or reset password, an unlinked GitHub account, a new token
version and lost board access. Lost board access closes the whole socket, because STOMP
has no way to tell a client that one subscription ended. Auth sends no message about
this, so none can get lost. A dead session stays connected for up to about 5.5 seconds,
or about 8 with 512 sockets when each Auth answer takes half a second. While Auth or Board is unavailable the socket stays open
but receives nothing, and after 30 seconds without a complete answer the gateway closes it
with 1013. Deliveries, session checks and board checks have separate pools, so a slow
Board delays neither an inbox item nor the end of a session.

Owners call `RealtimeRelay.publish(destination, recipientUserId, payload)` after
commit or outside a database transaction. Pass a recipient UUID only for the
notification queue. The sender attempts one signed `POST /relay` on
`gateway:8083` and counts drops on queue pressure or failure. Register the client
for shutdown alongside the owner's other workers. The edge continues to proxy
the gateway's public connector on port 8080.

A request carries up to 64 KiB of JSON with `producerId`, `sequence`, `destination`,
optional `recipientUserId` and a `messages` array. Sequences start at 1 and are scoped
to the caller and canonical target, including the recipient for a user queue.
A replay returns 409. A gap or a replaced producer instance closes only sockets
subscribed to that target so they refetch. Board owns its topics and presence,
GitCI can publish board topics, Notification and AI can publish to the inbox, and only
AI can send to the chat queue.

### Chat

`ChatStreams` in the gateway owns every answer in progress, and `AiChatEndpoint` in AI
produces it. The gateway holds one `POST /internal/ai/chat/{streamId}` open per answer.
The response is a dot every 200 ms and nothing else: a failed write tells AI that nobody
waits, and silence tells the gateway that AI is gone. The frames use
`RealtimeRelay.send`, which waits for the gateway's answer, with `producerId = streamId`.
Unlike `publish` it has no queue, and a false result must end the answer.

Work of an answer runs on a worker thread that has the request bound to it, so the
owner reads work there. The endpoint thread stays until the worker has ended. Limits,
access checks and failure behaviour are in design section 5 of the T-085 change. Never
retry a broken answer.

Both SEND destinations check the session at Auth first, after the user's request budget. A refused
question gets no ERROR while the same conversation still has an answer in progress.

`ChatIntentClassifier` reads only the question. `MyTasksService` serves MCP only.

### Inbox push

`NotificationSplitConsumer` sends every stored inbox item to `/user/queue/notifications`
of its recipient, after the commit and before the phone push. The frame is the
`NotificationResponse` that REST returns. A muted status or pull request update has no
phone push but still sends its frame, and a CI item shows the stored summary while the
phone gets the fixed text. A repeated event, an operator replay and a summary that only
completes an existing item send nothing. The push only queues, so a gateway that is down
or slow neither delays the consumer nor loses the item: clients refetch on reconnect.

`scripts/smoke/realtime-probe.mjs` checks hints, the inbox item, an
offline chat answer and the end of a session.
`edge_smoke.sh` runs it through the web edge.

### Board hints and presence

`BoardRealtimeRelay` replaces the default `BoardMutationHintSink`. It sends every
Board mutation hint after the commit and only queues, so a gateway that is down or
slow neither fails nor delays the write. `BoardGitEventConsumer` sends one hint per
accepted Git event after its transaction: `CARD_MOVED` for a move, otherwise
`CARD_UPDATED` with `gitActivity`. `GitCiActivityHints` sends the `gitActivity` hint
for pull request updates and workflow results that create no Git event. It reads the
current columns from Board (`task-columns`) on its own worker, never on the webhook.

Presence lives in Board's memory. The gateway tells Board about each subscription to
`/topic/boards/{id}/presence` with a signed `POST /presence` on `board:8083`. The
message is a `RealtimeViewer`: workspace, user and session expiry as Auth and Board
verified them, and connection and subscription IDs that the gateway made up. Nothing
in it comes from the browser. Board checks the workspace against its own row.

Every viewer has a lease of 30 seconds. The gateway renews it every 10 seconds, with
every second access check. An unavailable dependency only skips the renewal. Board looks
for expired leases every second, so viewers of a lost gateway disappear 30 to 31 seconds
after their last renewal. A socket can subscribe to the presence of a board once.

Board sends a snapshot only when the visible users change. One snapshot per board is on
its way at a time; changes in the meantime go out together afterwards, and at most 32
boards wait in the sender so that card hints keep their room. When a send fails, Board
sends the latest viewers again after 5 seconds while anybody still watches. This uses
`RealtimeRelay.publishState`, which reuses the lost sequence so the gateway sees no gap.
`GET /boards/{id}/presence` first asks Auth about every viewer. It removes former members
and answers 503 when Auth cannot say.

Metrics, without tags: `devflow.split.realtime.sockets`, `.subscriptions`, `.refused`,
`.delivered`, `.dropped` and `.rejected` at the gateway, `.sender.dropped` at every
sender, `.presence.viewers` and `.presence.rejected` at Board, and
`devflow.split.gitci.activity.dropped` at GitCI.

## Metrics

`Management` creates the only registry (`Management.meters`), a Prometheus one with JVM binders, and serves
`/actuator/prometheus` on 8081. `Database.launch` binds its pool to it, so a second pool in a running service
needs the same call. `RequestTimings` records `http.server.requests` around the route filter, because the gateway
answers proxied routes before any handler. Its `uri` is the matched matrix route. Keep every new tag to a fixed
set of values, and give meters of one name the same tag keys, or Prometheus drops them. The tests in
`backend/split/metrics-test` run in all six deployables. Prometheus and Grafana are in
`compose.split.metrics.yml` (`DEVFLOW_METRICS=true`, see `scripts/split/README.md`).

## GitHub webhook

`POST /api/v1/gitci/webhook/github` is the only write without a session. The edge
limits it to 5 requests per second and address, with a burst of 50. The gateway skips
the session check for this exact path only. It forwards the raw body (at most 1 MiB),
`Content-Type` and three GitHub headers, which its own signature covers. GitCI accepts
the request from the gateway only, then `GitHubWebhookEndpoint` applies the monolith's
quotas and `SplitGitHubWebhookService` checks GitHub's signature before it parses
anything. The receiver answers 503 while `GITCI_PUBLIC_BASE_URL` is empty.

A delivery ID or a body that was stored before gets 204 without a second effect. A known
delivery ID with other bytes gets 409. After a rotation the previous secret stays valid
for 24 hours, and a second rotation ends the older one at once. Only a signed ping sets
the GitHub ID of a new or reconnected repository. A failed Board or Auth read is a 503
with nothing stored, and the same delivery can be sent again.

`GitCiRestConfiguration` lists the five cleanup jobs of GitCI. Daily: receipts after 7
days, delivery attempts after 30 days together with expired previous secrets, and sent
events after 7 or failed ones after 30 days with their `split_transport_deliveries`. Every
minute: expired log texts, sent failure events after 7 days, and groups without a failure.

## CI logs, clusters and failed events

The log worker of GitCI reads local files. With `SPLIT_GITCI_GITHUB_LOG_TOKENS_FILE` it uses
`GitHubLogSource` for the repositories listed there, which reuses the monolith's
`GitHubActionsReadClient` and `CiLogSanitizer`. It asks before every request whether the
repository is still connected, and holds no transaction while it waits.

Clusters use `CiClusterSignature`, like the monolith without vectors. The split stack never
asks for embeddings. The cluster routes carry the workspace in the query or the body, so
`GitCiOwnerAccess` binds the request to the first workspace that it checks.

The relay marks an event `FAILED` when one destination is `QUARANTINED`. A requeue resets
the event and only those deliveries, in one transaction. Consumers wait for a missing
sequence number, so later events of the same task arrive after the requeue.

## Deadline-risk alerts

`AiRiskJobs` registers the two timers of AI: the monolith's `DeadlineRiskScanJob` and `RiskDataPurgeJob`. They work on
the `RiskData` interfaces. `AiRiskStore` implements these with plain JDBC and stores a flag and its event in one
transaction. No AI provider is involved. `due-tasks` in Board is the only read that returns rows of all workspaces, so
do not add a field to it. The scan asks Auth once per workspace and run whether the workspace exists.

Notification checks `task-deadline` before it resolves recipients or chat webhooks. To see an alert without waiting for
the full hour, start the stack with `AI_RISK_SCAN_CRON='*/30 * * * * *'`.

## Chat webhooks

`ChatWebhookOwnerConfiguration` lists the beans. One setting turns the feature on: the key
file `CHAT_WEBHOOK_KEY_FILE`. Without a usable key, storing an address and test messages answer 503,
nothing is queued and the delivery job is not registered. Listing, disabling, deleting and
the retention job always work.

The routes ask Auth live for the caller's roles, and again right before an address is stored.
`NotificationSplitConsumer` asks Board for the title only when a webhook of the workspace wants
the event. It then queues the rendered text in its own transaction, once per event and webhook.
At most 500 messages wait per webhook.

`ChatWebhookOwnerJobs` starts up to four workers, one per webhook with due messages. Before each
post a worker asks Auth whether the workspace exists and Board whether the task is still active,
then marks the message as posting. A marker that is still there after a crash ends as `FAILED`,
because nobody knows whether the message arrived. An owner that does not answer costs no attempt.
A message ends after 5 attempts or 24 hours.

Tests use `ChatReceiver`, a local TLS server. It replaces only the DNS answer and the final
connect address, so the real address check, host list and limits run.

## MCP

`GET /sse` and `POST /mcp/message` are router functions, not controllers. They are in `McpRoutes`, not in Appendix D.
Limits and times are in design section 5, "MCP as built".

| Part | Where |
|---|---|
| Token check, streams, messages and their limits | `GatewayMcp` in `split/web`, called by `RestrictedRouteEnforcementFilter` |
| Token check in Auth, approved accounts | `AuthMcpTokens`, `McpApproval` |
| Session bound to user and token | `McpSessionRegistry`, `McpSessionOwnershipFilter` in `ai-impl` |
| Heartbeat, lifetime, number of streams | `AiMcpStreams` |
| Scope, deadline and membership of each tool call | `AiMcpCalls`, `AiMcpReads`, `McpToolCaller` |

A new tool gets its data through `AiMcpReads`, which checks the membership of the one workspace it reads. Add the tool to
`everyTool` in `McpSplitIntegrationTest`, so the tests for foreign workspaces and failed reads cover it. Tools run on
Reactor threads: read the caller from `McpToolCaller`, never from a request. Never log a token, session ID, argument or result.
