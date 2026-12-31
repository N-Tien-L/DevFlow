# T-085 implementation and acceptance

> Archived on 31 December 2026 at the owner's request with 22 open tasks. The implementation is merged.
> Hosted deployment, the mobile build, load and failure measurements, the candidate freeze and the
> defense material were not accepted here. Neither were 8.1 (test ports), 13.3 (final review) and 14.6: its
> tests use a stub provider, and the live provider runs are recorded only in PRs #182 and #209. An open box means "not proven", not "done".

Planning-only PR against `develop`. Keep all implementation boxes open after that PR.
No archive until implementation and acceptance. Each group starts with a failing check
or a documented rehearsal criterion. Use H2 for fast API tests, Testcontainers for
PostgreSQL and RabbitMQ behavior, Vitest for SPA changes and real processes for gates.
Record failures, reruns and evidence daily. Tien implements and verifies every numbered migration task.
Xuan supplies the Expo revision and advises on Board, GitCI and local Docker contracts.
Tien may run parallel agent sessions on separate waves. Reassess remaining hours every evening.

21 December 2026 through 3 January 2027. D1 2 h, D2–D13 6 h each, D14 4 h buffer.
78 h was the ceiling for the restricted profile. Defense on 4 January. On 27 December the owner
set full feature parity as the goal (design §9). Section 14 holds that work and runs before the
candidate freeze in 11.2, so the D10 to D12 dates move to the freeze date set in 14.1.
A missed gate blocks promotion until the missing evidence passes. Preserve mobile,
authorization, durability, restore and five service/database boundaries throughout.

## 1. D1 — Baseline and inputs

- [x] 1.1 Check the existing worktree and compare the proposed implementation base to `065ccdfb07e9cd056605a7fa74067b3e11215d5f`. Reconcile any drift in design Appendices A–D against source before coding. Confirm no coordinator or T-070 changes.
- [ ] 1.2 Capture the comparison test baseline, separate 357 backend test files (141 in app) from executed test counts and record T-085 scope and P0 deferrals. Confirm temporary DNS control, test network and certificate availability by D2, GitHub callback and device by D3, Expo revision before D6 and VPS, staging DNS and vault by D7.
- [x] 1.3 Start the acceptance matrix and daily T-045 trace log. Map P0-4, P1-1 and P1-2 to named checks. Record an explicit no-go for missing mandatory inputs.

## 2. D2 — Build and minimal private stack

- [x] 2.1 Fail boundary, artifact and CI path-filter tests on foreign implementations, gateway business dependencies, comparison DB access or skipped checks.
- [x] 2.2 Split Gradle settings, build and Docker targets. Update the split boundary rules and extend `:verifyModuleBoundaries` through runtime classpaths. Keep `app` isolated. Verify six distinct images build with capped heaps.
- [x] 2.3 Prepare private Compose services, readiness probes, separate secrets, broker and Redis. Deny ingress and disable unported handlers and workers. Verify configuration and no host data ports before boot.
- [ ] 2.4 Prepare the temporary hostname, private DNS and DNS-validated certificate for the test host. Preflight the DNS record and certificate chain locally before routing traffic. Keep ingress blocked until §4 passes.

## 3. D2 — Database isolation before application startup

- [x] 3.1 Fail Testcontainers checks for duplicate versions, protected SQL changes, role leakage, wrong history, extension loss and trigger regressions. Include `MobileOAuthAndSessionsMigrationIntegrationTest` and `NotificationPushSchemaIntegrationTest`.
- [x] 3.2 Provision five PostgreSQL 17 databases with offline grants, extensions and separate runtime and migration roles. Prove own access, runtime DDL denial, 20 runtime and 20 migration cross-connect denials.
- [x] 3.3 Derive owned histories from immutable V1–V49 per design §3. Guard global next free number in CI. Disable baseline-on-migrate. Verify two fresh runs and restart, 77 tables, 79 local FKs after removing six cascades, 281 indexes (282 with vector), V15/V46 effects and optional vector fallback.
- [x] 3.4 Boot only after migration succeeds. Verify six probes, distinct PIDs, correct DB identities and pools 4/6/4/3/3. Measure startup. If behind, reuse one build template and drop all optional paths.

## 4. D3 — Restricted profile and bootstrap before exposure

- [x] 4.1 Generate positive and negative tests for all 194 rows in Appendix D including literal precedence, method aliases, overlapping workspace paths, direct owner calls and internal bypass. Add interrupted seed, conflicting owner and production-refusal cases.
- [x] 4.2 Enforce default deny in gateway and services. Test closed operations as authorized users and check no grants, leaked data, mutations or outgoing effects. Keep unsupported jobs disabled. Fail CI on unclassified routes.
- [x] 4.3 Build the protected fixture runner and Auth bootstrap from design §6. Verify two verified members, outsider, two workspaces, prebound provider IDs and safe repeat with signup closed.

## 5. D3 — Gate A, Auth and Board through TLS

- [x] 5.1 Fail contract tests for unauthorized pairs, payloads, timeout, stale decision, forged identity, IDOR and dependency outages. Fail closed on an untrusted TLS chain, missing prerequisites or a credential on the wrong transport. Fail H2 and Vitest tests for OAuth provisioning, PKCE/channel replay, MFA bypass, stale sid, PAT confusion, refresh and revoke-others. Port `MobileOAuthPkceApiIntegrationTest` and `ProfileSessionsAndInvitePreviewApiIntegrationTest` with restricted preview denial.
- [x] 5.2 Implement private caller verification, split signing and Auth decisions. Test key rotation and reject unknown keys. Verify account and family revocation without stale grants, failure of required Redis checks, rate limits and Turnstile. Enforce prebinding before web or mobile sign-in mutates identity.
- [x] 5.3 Wire Board reads and writes through scoped adapters. Test two-member create/list/move, optimistic conflict, outsider denial and no network waits inside write transactions. Keep Auth independent of Board.
- [x] 5.4 Configure Nginx TLS, exact OAuth/webhook forwarding, gateway and authenticated WSS handshake. Test native absent Origin, denied browser origins and missing STOMP credentials. Check PAT rejection on REST and STOMP, and JWT rejection on MCP in the isolated enabled-profile tests. Start process CI and staging smoke with gateway URL, private health and bootstrap instead of registration.
- [ ] 5.5 Gate A requires six probes, live Auth/Board round trip, mobile-trusted HTTPS and WSS, forged/revoked/outsider rejection and independent Board restart. Capture hostname, chain, callback registration and physical device HTTPS and STOMP CONNECT results on the temporary edge. No certificate overrides. On slip stop expansion and resolve these checks first.

## 6. D4 — First durable consumer and complete seed

- [x] 6.1 Fail broker tests for missing one required binding, nack, lost confirm, crash before ACK, lease expiry, gap, poison record and unauthorized replay. Simulate interrupted fixture runs after each local commit. Fail on duplicate data, suppression via a client flag or any seed-triggered business event.
- [x] 6.2 Add local transport tables separately from Appendix B. Implement design §4 envelope, ACLs, destination confirms, sequence, retry, quarantine and replay. Verify all 23 classifications, redaction and counters.
- [x] 6.3 Move five Board producers to atomic outbox. Implement Notification scoped reads, inbox and receipts. In a separate normal-write test, stop Notification, assign a task, restart and replay twice. Verify one visible item and retained pending deliveries for absent consumers.
- [x] 6.4 Use offline owner commands for Board, verified GitCI binding and Notification preferences. Keep repository webhooks off. Run twice on fresh stacks with Notification up and down. After restart and drain verify stable IDs and parsed key, no imported data, fake tokens, business outbox rows, broker messages, AI jobs, delivery receipts or notifications. Enable signed ingestion only after verification.

## 7. D5 — Signed GitCI flow

- [x] 7.1 Port `GitBoardNotificationFlowIntegrationTest` and `CiWorkflowWebhookHttpIntegrationTest` to real HTTP and broker paths. Cover raw bytes, wrong repo, tampering, duplicate ID, stale PR, manual override and late task links.
- [x] 7.2 Implement GitCI scoped reference reads, receipt, both existing outbox relays and durable per-task failure intents. Verify signed push publication and webhook acknowledgement during provider outage. Track the live Board transition in 7.4.
- [x] 7.3 Verify GitCI-local cluster recovery without AI embeddings. Validate consumer permissions, no cross-workspace links and no synchronous dependency cycle.

### D5.1 — Live GitCI runtime (separate PR, required before closing D5)

- [x] 7.4 Wire the internal webhook, scoped Auth and Board reads, log fetch and relay workers, and real Board and Notification consumers. Keep public webhooks closed. On the isolated Compose stack, send a signed push with the captured Board key, replay the delivery and prove one task transition, one audit entry and one inbox item per eligible recipient. Exercise broker and Board recovery, AI unavailability and failed recipient lookups.

## 8. D6 — Gate B, summary and mobile inbox

- [ ] 8.1 Port `CiAiNotificationEventFlowIntegrationTest` and `NotificationPushAndDndPostgresIntegrationTest`. Test both CI arrival orders and races, null task ID, wrong workspace or attempt, expired excerpt, provider timeout, uncertain billing, duplicate enrichment, token transfer, mute inheritance and DND. Require a successful Expo build and reject startup loops.
- [x] 8.2 Implement AI durable jobs and atomic summary output, gate any risk producer on equivalent tests. Verify bounded reads, one stored summary, redaction and no blind paid retry after interruption.
- [x] 8.3 Port Notification preferences, inbox actions, devices, mutes and post-commit push. Correlate summaries by workspace and internal pipeline UUID. Prove in-place enrichment, partial fanout retry, recipient dedup, foreign 404, quiet/snooze bypass and DeviceNotRegistered cleanup against a stub.
- [x] 8.5 Serve the Required Auth routes from the split runtime before Gate B, reusing `auth-impl` through an explicit bean allowlist. Prove login, refresh, logout, MFA challenge, web and mobile OAuth, mobile REAUTH and LINK completion and session revocation through the gateway without SQL-seeded sessions or test-signed JWTs. Keep registration and unbound identities closed.
- [x] 8.6 Serve the Required Board and GitCI routes that web and Expo need for boards, columns, tasks, search, activity and repository status, including repository connection test and disconnect. Prove scoped reads, optimistic conflicts and foreign-workspace denial through the gateway. Keep the public webhook closed until its signed edge path is verified.
- [ ] 8.4 Gate B requires a successful Expo build and cold start with optional routes closed. Run a signed workflow through all five services with real writes. Log in on web and Expo and verify one matching CI inbox item per eligible recipient showing the stored sanitized AI summary. Fail a generic alert, duplicate or wrong run. Replay and refetch on both clients. Record fallback video. Freeze UI on slip and label deterministic summaries and fixtures explicitly.

## 9. D7–D8 — Staging and realtime

- [ ] 9.1 Fail deployment checks on exposed ports, leaked secrets, wrong caps or permissive policies. Port `BoardPresenceStompIntegrationTest` and `WebSocketNativeOriginIntegrationTest` with revoke, destination spoofing, restart and lost-hint cases.
- [ ] 9.2 D7 deploy isolated staging with pinned images, private metrics, TLS, persistent volumes and separate DNS/secrets. Repeat device TLS, authenticated WSS and real OAuth on the staging domain with Expo. Retire the temporary endpoint and callback after successful cutover. Test web and mobile startup without closed APIs. Measure cold start and exercise the mobile inbox.
- [ ] 9.3 D8 complete the four producer paths per design §5, keeping chat closed until 14.6 passes. Prove recipient isolation, session eviction and reconnect refetch with two browsers and Expo. Record a controlled GitHub Actions failure separately from fixtures.
- [ ] 9.4 Verify every path that is still closed stays denied. Only open MCP or chat after `McpServerIntegrationTest` or `ChatStompIntegrationTest` respectively plus PAT/session, unbuffered stream and cancellation checks as applicable. Record live push, LLM, email and attachments only when verified.

## 10. D9 — Gate C, failure and recovery

- [ ] 10.1 Define failure thresholds from design §8 and run process-kill, broker interruption, missing binding, stale delivery, outage, revocation and cross-tenant tests. Include cold boot and 2/5/10 users with signed traffic, active sockets and slow AI.
- [ ] 10.2 Implement and exercise coordinated backup and restore with five stores, objects, positions, encrypted off-host copy and outbound disabled. Reconcile queues before resumption. Measure recovery time and compare receipts, totals and delivery lag.
- [ ] 10.3 Gate C requires Gate B repeated on staging with Expo and authenticated WSS, no unauthorized access, no committed event loss, no duplicate irreversible effects and demonstrated restore within resource limits. Otherwise close hosted ingress and use isolated replay or labeled recording.

## 11. D10–D11 — Candidate and conditional promotion

- [x] 11.1 Fail postdeploy tests on login, refresh, mutation or unlisted requests. Convert `scripts/smoke/postdeploy-check.sh` to preissued credentials and GET-only probes. Verify no session changes. Keep writable smoke on isolated staging only. Evidence 29 December: `scripts/smoke/test_postdeploy.py`, and `postdeploy-check.sh --split` against a local hosted stack, 17 passed and 0 failed, with identical rows in the six session, token and OAuth tables before and after. The writable smoke is limited to staging by `docs/SMOKE_TEST_PLAN.md`, not by the script.
- [ ] 11.2 D10 run §13.1–13.3 before promotion. Freeze candidate digests, configuration, tested route matrix, known defects, deferrals and rollback target. Block unresolved critical defects and require owner release approval.
- [ ] 11.3 D11 rehearse rollback including first release without a previous image. Promote restricted access only after all gates pass. Verify read-only probes and a 30-minute watch, applying stop thresholds. Preserve evidence or record no-go.

## 12. D12–D14 — Defense evidence

- [ ] 12.1 Check every claim against traces, baseline SHA, actual demo scope and benchmark provenance. Flag missing mobile, GitCI clustering, Auth authority, TLS or recovery evidence.
- [ ] 12.2 D12 align architecture, charter, T-043/T-044/T-045, smoke plan, diagrams, slides and report sources including `docs/complete-report` and `docs/pttk-report`. Prepare an 8–10 minute recording and verify offline playback.
- [ ] 12.3 D13 perform two timed rehearsals including isolation, restart and mobile. Reserve D14 for credential, device, domain, backup and video checks only. Pin last verified evidence.

## 14. Feature parity waves (before 11.2)

Each wave starts with failing gateway tests for its routes and ends with the Appendix D rows,
`AppendixDRouteMatrix` and counts updated in the same PR. Follow "Opening a closed route" in
`.agents/skills/backend-dev/references/split-runtime.md`. Slices W1.1 to W5.6 are defined in
`parity-plan.md`. Tick a parent only when all its subtasks are done or recorded as cut.

- [x] 14.1 Write the detailed parity plan: slices with files, tests, dependencies and estimates, the session split, the feature freeze date and the cut order. Get owner approval before coding.
- [x] 14.2 W1: serve the web UI from the split stack and complete STOMP subscribe, board hints, presence and inbox push. Prove two-browser updates, access loss and reconnect refetch.
  - [x] 14.2.1 W1.1: Web edge, `compose.split.web.yml`, demo stack script and smoke through the edge.
  - [x] 14.2.2 W1.2: STOMP subscribe, unsubscribe, heartbeat and the signed relay.
  - [x] 14.2.3 W1.3: Board hints, presence and Git activity hints.
  - [x] 14.2.4 W1.4: Inbox push, eviction on lost access and the two-browser proof.
- [x] 14.3 W2A: open the 51 Board-local routes. Prove conflicts, foreign-workspace denial and use from the web UI.
  - [x] 14.3.1 W2A.1: Access foundation, labels, links and archive (12 routes).
  - [x] 14.3.2 W2A.2: Custom fields, presets, templates and checklists (19 routes).
  - [x] 14.3.3 W2A.3: Sprints, backlog and schedule (12 routes).
  - [x] 14.3.4 W2A.4: Reports, progress and export (8 routes).
- [x] 14.4 W2B: open comments, reactions, watchers, automation, recurring tasks, bulk edits, attachments and draft saving. Add the missing producers, bindings and consumers first and prove replay creates no duplicate effect.
  - [x] 14.4.1 W2B.1: Comments, reactions and watchers with their events (8 routes).
  - [x] 14.4.2 W2B.2: Automation and bulk edits (6 routes).
  - [x] 14.4.3 W2B.3: Recurring tasks and draft saving (5 routes, 2 jobs).
  - [x] 14.4.4 W2B.4: Attachments (5 routes, 2 jobs).
- [x] 14.5 W3: open registration, recovery, workspaces, invitations, members, ownership, PATs and web GitHub link and unlink. Prove removal and role changes in every service, abuse limits and login during a Board outage.
  - [x] 14.5.1 W3.1: Registration, verification and password recovery (5 routes, 1 job).
  - [x] 14.5.2 W3.2: Workspaces and invitations (7 routes).
  - [x] 14.5.3 W3.3: Members, roles and ownership (3 routes).
  - [x] 14.5.4 W3.4: Access tokens and GitHub accounts (5 routes).
- [ ] 14.6 W4: connect a real AI provider, serve the AI routes and stream chat. Prove session isolation, cancellation, provider failure and no blind paid retry.
  - [x] 14.6.1 W4.1: AI over REST with a real provider (2 routes). Proven with a stub provider only. 14.6 stays open until one run with a real key.
  - [x] 14.6.2 W4.2: Task AI features (4 routes).
  - [x] 14.6.3 W4.3: Streaming chat over STOMP.
  - [x] 14.6.4 W4.4: Real CI summaries and task events in AI.
- [x] 14.7 W5: open the public signed webhook, remaining GitCI and Notification routes, email, digests, chat webhooks, MCP, deadline-risk scan and cleanup jobs. Prove each job runs in one owner only.
  - [x] 14.7.1 W5.1: Public signed webhook and secret rotation (1 route, 2 jobs).
  - [x] 14.7.2 W5.2: Real CI logs, clusters and outbox operations (7 routes, 3 jobs). The two 501 stubs stay closed if the owner accepts D9.
  - [x] 14.7.3 W5.3: Email alerts and digests (1 route, 5 jobs).
  - [x] 14.7.4 W5.4: Chat webhooks (5 routes, 2 jobs). Stretch.
  - [x] 14.7.5 W5.5: MCP over SSE (2 paths outside Appendix D). Closed to everybody until `MCP_APPROVED_USERS` names accounts.
  - [x] 14.7.6 W5.6: Deadline-risk scan (2 jobs). Stretch.
- [x] 14.8 W6, planned in design section 9 as W6.1 to W6.6 and still deferrable: deletion of workspaces, accounts, boards, columns and tasks, and the combined audit log. If cut, keep the routes closed and record the limitation.
  - [x] 14.8.1 W6: Task, column and board deletion with `task.references_removed` in every owner (3 routes).
    - [x] 14.8.1.1 W6.1: Write failing split tests for column deletion in `BoardSplitHttpIntegrationTest`: success with positions, audit, one hint and no outbox row; active and archived cards; archived board; missing session, outsider and missing column; Auth down; decision expired behind the board lock.
    - [x] 14.8.1.2 W6.1: Add a PostgreSQL test that runs a Git move and the column deletion concurrently in both orders.
    - [x] 14.8.1.3 W6.1: Open the column route in Appendix D and `AppendixDRouteMatrix` with its counts. Remove `columnDeletion` from `features.ts`, its two UI conditions, `ColumnModal.test.tsx` and `test_edge_config.py`. Mention archived cards in the `COLUMN_NOT_EMPTY` message.
    - [x] 14.8.1.4 W6.1: Check two browsers and an Auth stop on the demo stack, then update `docs/SPLIT_STACK_LIMITATIONS.md` and `scripts/split/README.md`.
    - [x] 14.8.1.5 W6.2: Classify `task.references_removed` as distributed (Appendix C, `EventClassification`, the counts in the transport spec). Write failing tests for the payload limits and the atomic Board write and rollback.
    - [x] 14.8.1.6 W6.2: Add the GitCI consumer with its migration, bound queue, tombstones and per-card lock. Test cleanup, repeat, restart, a pending Git event that must not block the relay, and the webhook race on PostgreSQL in both orders.
    - [x] 14.8.1.7 W6.2: Handle the event in the AI consumer. Test order after a pending status change, repeat and restart.
    - [x] 14.8.1.8 W6.2: Register `TaskReferenceLifecycle`, open the task route and show the UI action. Move the closed-route examples in the Board, gateway and `gate_a_smoke.sh` tests to routes that stay closed after W6: a `health` route and the GitCI webhook stubs.
    - [x] 14.8.1.9 W6.2: On the demo stack delete a card with a commit, a pull request and a file while GitCI is stopped, restart it, check both databases and the bucket, and update the limitations.
    - [x] 14.8.1.10 W6.3: Write failing tests for the batch limits, archived boards and cards, rollback and a late status change. Add the AI tombstones with their migration.
    - [x] 14.8.1.11 W6.3: Measure a board with 2,000 cards and attachments. Record the time and give the route a longer budget only if it needs one.
    - [x] 14.8.1.12 W6.3: Open the board route and show the UI action. Test the workspace and repository pages when their board is gone.
    - [x] 14.8.1.13 W6.3: Check two browsers and the cleanup in GitCI, AI and the bucket on the demo stack, then update the limitations.
  - [x] 14.8.2 W6: Workspace and account deletion with cleanup receipts from every owner.
    - [x] 14.8.2.1 W6.5: Write failing tests for the private erase call of each participant: caller, signature, repeat, other workspaces untouched, and a row count of zero over every table with a workspace. Then add the calls.
    - [x] 14.8.2.2 W6.5: Add the tombstones of AI and Notification with migrations, and remove the pending deliveries in GitCI. Test late events and that the relay goes on.
    - [x] 14.8.2.3 W6.5: Add the erasure job, the worker with lease, retry and second pass, its metrics and the receipt. Test an Auth kill at each step, each participant stopped, and a write that races with the deletion.
    - [x] 14.8.2.4 W6.5: Return 202 on the split, open the route and show the UI action with a text about the cleanup. The monolith keeps 204.
    - [x] 14.8.2.5 W6.5: On the demo stack delete a full workspace while GitCI is stopped, restart it and count the rows in five databases and the files. Update the limitations.
    - [x] 14.8.2.6 W6.6: Write failing tests for the private user cleanup of Board and Notification: caller, repeat, other users untouched, and a check of the Notification deletes against every user column of the schema. Then add both.
    - [x] 14.8.2.7 W6.6: Turn the events of `AccountDeletionService` into jobs. Test two sole-owned workspaces, refusal without a job, each participant stopped, a comment in flight, old sessions, tokens and sockets, and a new registration with the same address.
    - [x] 14.8.2.8 W6.6: Open the route, return 202 on the split and show the UI action. Check it on the demo stack and record the Git author and risk flag limitations.
  - [x] 14.8.3 W6.4: Combined audit log.
    - [x] 14.8.3.1 Write failing tests for the private `audit-slice` read: caller, arguments, keyset, limit and projected fields. Then add it to `ScopedReads` and Board.
    - [x] 14.8.3.2 Separate the Board read from the Auth transaction and keep the monolith tests green. Test equal timestamps, paging, lost access, a stopped, slow or badly signed Board, and that no Auth connection is held while Board answers.
    - [x] 14.8.3.3 Register the controller and service in Auth, open both routes, set the export budget, show the UI and its hint for a stopped Board. Replace the closed-route checks in `AuthSplitHttpIntegrationTest`.
    - [x] 14.8.3.4 Measure page 199 and an export of 10,000 rows. Check a mixed page, a CSV and a stopped Board on the demo stack, then update the limitations.
  - [x] 14.8.4 W6: If cut: hide the buttons in the web UI, keep the routes closed and list the limitation.
- [x] 14.9 Verify parity: compare the main specs with the split stack, stop each service in turn, run all split suites and publish the list of remaining limitations. Result: `docs/SPLIT_STACK_LIMITATIONS.md`, 28 December 2026.

## 13. Verification and PR

- [ ] 13.1 Run at candidate freeze and repeat after changes. Use JDK 21 for `./gradlew check :verifyModuleBoundaries` in backend or `docker compose -f docker-compose.test.yml run --rm backend-check`. Run frontend `npm run lint && npm test && npm run build`, multi-process CI, `openspec validate --all --strict` and `git diff --check`. Record exact results.
- [ ] 13.2 Build and install the pinned Expo candidate. Record source revision, SDK, redacted config, build ID, artifact digest, device/OS and service image digests. With excluded routes closed, verify cold start without retry loops, login, inbox, matching web and mobile AI summary, authenticated WSS and reconnect. Block promotion on failure or missing evidence. Repeat after relevant changes.
- [ ] 13.3 Review security, migrations, all caller dispositions, route coverage, broker crashes and acceptance evidence. Fix findings and rerun affected gates. Separate any later independent review from this work and obtain dispatch approval first.
- [ ] 13.4 Prepare implementation PRs against `develop` with T-085, tested scope, exclusions, rollback and evidence. Require review before merging. Archive only after completed implementation and acceptance.
