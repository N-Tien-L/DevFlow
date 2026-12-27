# Split runtime (T-085)

Read this before changing `backend/service-*`, `backend/gateway`, `backend/split` or a `*RestConfiguration`. The spec is `openspec/changes/t-085-five-service-migration/design.md`: section 2 (synchronous contracts), 4 (events), 6 (restricted profile) and Appendices A, C and D.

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

`service-ai` has no REST configuration yet. It serves its health route and the CI summary jobs. The gateway also excludes the AI owner from generic forwarding (`SplitRuntimeEndpoints` and `RestrictedRouteEnforcementFilter`), so opening an AI route needs both parts first. The public GitHub webhook is excluded on purpose.

## Opening a closed route

Reuse the `*-impl` controller. Do not write a second endpoint in `service-*`.

1. **Spec first.** Change the row in design Appendix D and in `AppendixDRouteMatrix`, with the `EXPECTED_*` counts. `AppendixDMatrixCoverageTest` compares the two. A route that is missing from the matrix fails CI.
2. **Beans.** Add the controller and everything it needs to `<Module>RestConfiguration`, including repositories and managed entities. The list is explicit, so a missing bean stops the startup.
3. **Access.** Make sure the owner's preflight covers the controller. In Board, add it to `CONTROLLERS` in `BoardOwnerConfiguration` and check that `BoardOwnerAccess` can find the workspace from the new path or body. A controller outside that set gets no preflight.
4. **Foreign data.** Add a narrow operation to `ScopedReads`, allow only the caller that needs it and validate its arguments. An unsupported `*-api` method must throw, never return an empty result.
5. **Events.** Check that the service's outbox accepts every event the route publishes. `BoardTaskOutbox` accepts only `task.created`, `task.assigned` and `task.status_changed`, so comment and watcher routes need new cases and a tested consumer first.
6. **Test through HTTP.** Extend `<Module>SplitHttpIntegrationTest`: success, no session, outsider, foreign workspace, Auth unavailable, and version conflict for updates.

Routes that delete or erase data across services (workspace, account, task and board deletion, combined audit logs) need the deferred protocols in design section 6. Do not open them by changing the matrix alone.

## Board access and downloads

- Controller preflight resolves the workspace from its own resource, including a sprint or attachment ID. The signed Auth access decision supplies the actor's current `OWNER`, `ADMIN` or `MEMBER` role. `BoardOwnerAccess.findWorkspacesForUser` exposes that role for the scoped workspace. The `/tasks/me` route reads the actor's current workspace list with roles. Each decision lasts only for its request, and a missing or unknown role fails closed.
- Board reads display names through Auth's signed `/internal/auth/workspaces/{workspaceId}/names/{userIds}` endpoint. Auth authenticates the actor, checks membership in the requested workspace, and returns one name or explicit null per ID. It returns names only for active members. `BoardOwnerAccess.findUsers` splits lookups into batches of at most 100, fills only the display name on returned user summaries, and shares the request deadline across batches. Call it outside a Board database transaction.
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
