# Parity plan

Task 14.1. Written 27 December 2026 against `develop` at `2002937d` (after #150). This plan opens
no route and changes no Appendix D row. It needs owner approval before any code.

**Verdict.** All waves W1 to W5 fit before a feature freeze on **Friday 1 January, 22:00** if two
sessions each run about 7 hours a day and the owner's inputs arrive on time. W1 to W4 plus W5.1 to
W5.3 are the baseline. Chat webhooks, MCP and the deadline-risk scan (W5.4 to W5.6) come last and are
cut first. W6 was deferred at first and is planned since 28 December. Section 6 has the numbers behind this.

Terms: a **slice** is one PR. A **token** is the right to edit one group of shared files
(section 5). **S6** is the standard test set in section 3.

## 1. Verified state

Paths are relative to `backend/` unless they start with another top-level folder. `split/web`,
`split/transport` and `split/contract` stand for the source roots under `backend/split/`.

### Routes

`AppendixDRouteMatrix` holds 197 rows: 71 Required, 12 Optional, 114 Closed
(`split/contract/io/devflow/split/contract/route/AppendixDRouteMatrix.java:11`). 70 are served.

| Owner | Rows | Served | Note |
|---|---:|---:|---|
| Auth | 52 | 27 | |
| Board | 100 | 21 | `GET /boards/{boardId}/presence` answers, but the list is always empty (F3) |
| GitCI | 18 | 8 | The ninth Required row, the public webhook, is not forwarded (F9) |
| Notification | 20 | 13 | |
| AI | 7 | 1 | Health only |

### Findings

| # | Finding | Evidence |
|---|---|---|
| F1 | The split stack has no web UI. Both networks are internal, so Turnstile, GitHub, SMTP, Expo and an LLM are unreachable. A TLS edge file exists but no Compose service uses it | `compose.split.yml:33`, `deploy/split/nginx-tls.conf:6` |
| F2 | The gateway accepts STOMP `CONNECT` only. Any later command except `DISCONNECT` gets an `ERROR` and a close. It offers no heartbeat, so a quiet socket ends after 60 s | `gateway/src/main/java/io/devflow/split/ws/GatewayStompHandshakePolicy.java:184`, `:217`, `:218` |
| F3 | Board throws realtime hints away. Presence is counted only by the monolith's STOMP interceptor, which the split stack does not run | `service-board/src/main/java/io/devflow/split/BoardOwnerConfiguration.java:73`, `board-impl/src/main/java/io/devflow/board/internal/BoardStompAuthorizationInterceptor.java:107` |
| F4 | The inbox consumer sends Expo pushes but nothing to the browser | `notification-impl/src/main/java/io/devflow/notification/internal/NotificationDelivery.java:39` |
| F5 | **Role checks always fail in split Board.** Auth returns the role, but Board gives its services an empty workspace list outside `/tasks/me`. Custom fields, shared filter presets, templates, automation, recurring tasks and comment moderation all need the role | `split/web/io/devflow/split/SplitRuntimeEndpoints.java:124`, `service-board/src/main/java/io/devflow/split/BoardOwnerAccess.java:114`, `board-impl/src/main/java/io/devflow/board/internal/BoardFilterPresetService.java:197` |
| F6 | Board cannot resolve user names. The workload report would fail and exports would lose names | `service-board/src/main/java/io/devflow/split/BoardOwnerAccess.java:119`, `board-impl/src/main/java/io/devflow/board/internal/BoardReportsService.java:576` |
| F7 | The gateway drops `Content-Disposition`, so CSV and PDF downloads lose their file name. Bodies are fully buffered, so SSE cannot pass | `split/web/io/devflow/split/SplitRuntimeEndpoints.java:67`, `:529` |
| F8 | The Board outbox accepts `task.created`, `task.assigned` and `task.status_changed` only. The broker rules already allow `task.commented` and `task.watcher_subscribed`, but Notification quarantines both | `service-board/src/main/java/io/devflow/split/BoardTaskOutbox.java:53`, `service-notification/src/main/java/io/devflow/split/notification/NotificationSplitConsumer.java:89` |
| F9 | The signed webhook listens on GitCI's loopback only. The gateway excludes it, and it would also reject it for having no JWT. The connection test always reports the receiver as disabled | `service-gitci/src/main/java/io/devflow/split/gitci/SplitGitHubWebhookHttpServer.java:30`, `split/web/io/devflow/split/SplitRuntimeEndpoints.java:243`, `:191`, `service-gitci/src/main/java/io/devflow/split/GitCiOwnerConfiguration.java:51` |
| F10 | **CI logs come from a mounted folder, not from GitHub.** The real download client exists only in the monolith path | `service-gitci/src/main/java/io/devflow/split/GitCiRuntime.java:41`, `gitci-impl/src/main/java/io/devflow/gitci/internal/GitHubActionsReadClient.java:47` |
| F11 | AI has no REST configuration and the gateway does not forward to it. The only summary provider is a fixture behind an environment flag. Without the flag no summary is produced | `split/web/io/devflow/split/SplitRuntimeEndpoints.java:243`, `service-ai/src/main/java/io/devflow/split/AiApplication.java:31`, `:50` |
| F12 | AI quarantines every `task.created` and `task.status_changed`, although both are routed to it. The table grows with normal Board use | `service-ai/src/main/java/io/devflow/split/ai/AiCiSummaryJobs.java:89` |
| F13 | `risk.deadline_flagged` is blocked in the broker rules | `split/contract/io/devflow/split/contract/transport/EventClassification.java:87` |
| F14 | `git.task_activity_changed` has no producer in the split code. A Git event that moves a task also sends no board hint | `split/contract/io/devflow/split/contract/transport/EventClassification.java:75`, `service-board/src/main/java/io/devflow/split/board/BoardGitEventConsumer.java:78` |
| F15 | GitHub sign-in is fixed to prebound identities and has no email validator, so W3 must change both together | `auth-impl/src/main/java/io/devflow/auth/internal/AuthRestConfiguration.java:201` |
| F16 | Changing a password is open, but the notice email has no listener in the split Auth list | `auth-impl/src/main/java/io/devflow/auth/internal/PasswordChangeService.java:144`, `auth-impl/src/main/java/io/devflow/auth/internal/AuthRestConfiguration.java:85` |
| F17 | Board does not enable scheduling, so none of its jobs run | `board-impl/src/main/java/io/devflow/board/internal/BoardSchedulingConfiguration.java:8` |
| F18 | Fixed by W2B.1: alerts went to assignees only. Watchers and mentioned users are now looked up, and nobody is alerted about their own action | `service-notification/src/main/java/io/devflow/split/notification/NotificationSplitConsumer.java`, `resolveRecipients` |

### Where documents and code differ

| Document | Code | Action |
|---|---|---|
| Design §9 and tasks 14.7 count `webhooks/git` and `webhooks/ci` as features to open | The monolith returns 501 "not implemented" for both (`gitci-impl/src/main/java/io/devflow/gitci/internal/GitWebhookController.java:36`) | Keep closed, decision D9. Parity then means 113 opened routes, not 115 |
| Appendix C marks `risk.deadline_flagged` as distributed | Blocked (F13) | Enable in W5.6 |
| Appendix C routes task events to AI | Quarantined (F12) | Handle in W4.4 |
| Appendix D marks the public webhook Required, meaning "open only after verification" | Refused at gateway and owner | W5.1 |
| `split-runtime.md` lists the steps to open a route | The role, name and download gaps (F5 to F7) are not mentioned | W2A.1 updates it |

### Not verified

- I read code only. I did not start the stack, run Gradle or open the web UI against it.
- The web code tolerates 404 for labels and presets (`frontend/src/pages/BoardPage.tsx:1055`,
  `:1082`). Behaviour of the other screens with closed routes is unknown until W1.1.
- Memory with the extra containers is unmeasured. The current limits add up to 5.1 GiB.
- Real calls to an LLM, GitHub, SMTP and Expo from the split stack have never been recorded.
- Project query and task breakdown have no caller in `frontend/src/api/aiApi.ts`. They are proven
  over HTTP and through chat, not through a screen of their own.

### Work owned by other sessions

Checked with `git worktree list`, `gh pr list` (no open PR) and `git status`. Do not touch these.

| Worktree | State | Overlap |
|---|---|---|
| `t085-d51-ci` | Two commits plus uncommitted edits to `compose.split.yml`, `gate_a_smoke.sh`, `gitci_smoke.sh` | **Yes**, with W1.1. The owner should confirm that it is obsolete (D10) |
| `t085` | Untracked review notes | None |
| `t085-notif-rest`, `t085-w2-board`, `t085-pr137-fix`, `t085-recovery` | Clean. #147 and #148 merged the first two. The rest still have branch commits because PRs are squashed | None |
| `develop` | On `feature/T-085-d7-deploy-policy`, edited `.claude/settings.json`, one untracked note | None |
| `t-070-github-app-and-ai-draft-pr` | 161 uncommitted files in AI, GitCI and `backend/app` | Conflicts later if T-070 resumes. Keep it parked until 4 January |
| `devflow-ui-prototype` | 11 commits, UI work | None if it stays out of `frontend/src` |
| `~/.local/state/devflow-lan-smoke` | A **running** stack from `fc829c71` with its own edge on port 443 of the LAN address | Holds the only allowed Docker stack (D10) |

## 2. Coverage

### Routes

Every Closed or Optional row is in exactly one place. The full list is in Annex A.

| Place | Rows | Place | Rows | Place | Rows |
|---|---:|---|---:|---|---:|
| W2A.1 | 12 | W2B.3 | 5 | W4.2 | 4 |
| W2A.2 | 19 | W2B.4 | 5 | W5.1 | 1 |
| W2A.3 | 12 | W3.1 | 5 | W5.2 | 7 |
| W2A.4 | 8 | W3.2 | 7 | W5.3 | 1 |
| W2B.1 | 8 | W3.3 | 3 | W5.4 | 5 |
| W2B.2 | 6 | W3.4 | 5 | W6 | 7 |
| | | W4.1 | 2 | Private health | 4 |

Total 126. W1, W4.3, W4.4, W5.5 and W5.6 open no row. W5.1 also serves the webhook row that is
already Required.

### Events

| Event | State today | Slice |
|---|---|---|
| `workspace.membership_check_requested`, `workspace.write_access_requested` | Served by preflight in Board, GitCI and Notification | AI: W4.1 |
| `task.references_resolve_requested`, `task.workspace_check_requested` | Signed reads `refs` and `task` | Done |
| `ci.failure_log_read_requested` | Signed read `excerpt`, for events only | User-requested reads: W4.2 |
| `task.created`, `task.status_changed` | Both consumers handle both. Board sends the status categories | Done in W4.4 |
| `task.assigned`, `git.commit_linked`, `git.pr_opened`, `git.pr_merged`, `ci.task_failed`, `ci.failure_detected`, `ci.failure_summarized` | Work today, also for watchers of the task | Done |
| `task.commented`, `task.watcher_subscribed` | Board sends IDs only. Notification reads the excerpt from Board | Done in W2B.1 |
| `git.task_activity_changed` | No producer | W1.3, as a relay hint |
| `ci.failure_recorded` | Replaced by a local recovery loop | Done, reads in W5.2 |
| `risk.deadline_flagged` | AI sends it, Notification alerts | Done in W5.6 |
| `task.references_removed`, `workspace.erasure_requested`, `workspace.deleted`, `user.account_deleted` | Deferred | W6 |

Auth also has five local email events: verification, existing account, password reset, password
changed and invitation. The first four are in W3.1, the last in W3.2.

### Scheduled jobs

30 `@Scheduled` methods exist in the `*-impl` modules.

| Owner | Runs on split | To move | Slice |
|---|---|---|---|
| Auth (6) | Refresh token, OAuth and MFA cleanup, MFA key check | Verification cleanup | W3.1 |
| | | Workspace erasure receipts | W6 |
| Board (5) | None | Recurring task scheduler, draft receipt purge | W2B.3 |
| | | Attachment deletion, expired upload sweep | W2B.4 |
| | | Account cleanup | W6 |
| GitCI (9) | Two outbox polls, log fetch and clustering run as split workers | Webhook receipts, delivery attempts | W5.1 |
| | | Outbox cleanup, failure retention, cluster purge | W5.2 |
| AI (2) | Risk scan, risk data purge | None | Done in W5.6 |
| Notification (8) | Device cleanup, email dispatch, digests, email retention, orphan removal, inbox purge | None | Done in W5.3 |
| | | Chat webhook delivery and retention | W5.4 |

### STOMP and MCP

| Surface | Slice |
|---|---|
| Subscribe `/topic/boards/{id}` | W1.2, W1.3 |
| Subscribe `/topic/boards/{id}/presence` | W1.3 |
| Subscribe `/user/queue/notifications` | W1.4 |
| Subscribe `/user/queue/chat`, send `/app/chat` and `/app/chat/cancel` | W4.3 |
| Every other destination or command | Denied, tested in W1.2 |
| `GET /sse`, `POST /mcp/message` | Done in W5.5 |

## 3. Slices

### Rules for every slice

- **S6**, written first in `<Module>SplitHttpIntegrationTest` and seen failing: success, no session
  (401), outsider and foreign workspace (403 or masked 404), Auth down (503, nothing written),
  stale version for updates, and the same request sent twice. Slices list only extra tests.
- Port the assertions of the matching monolith test in `app/src/test`. Do not write new behaviour.
- Reuse the `*-impl` controller. New beans go to `<Module>RestConfiguration` explicitly.
- The last commit changes `AppendixDRouteMatrix`, its counts, design Appendix D and the closed-route
  checks in `gate_a_smoke.sh`. A route is never open without a passing test.
- Each slice ends with a check in the web UI on the demo stack, recorded in the PR.
- No migration is expected. The next free number is V69. If a slice needs one, it takes the number
  when its PR opens.

"Size" is the elapsed time of one agent session, including tests, one local smoke, review fixes
and CI. Section 6 gives the basis.

### W1. Web UI and realtime

**W1.1 Web edge and demo stack.** Fully specified in section 4. Size 1.25 to 2 h.

**W1.2 STOMP sessions and signed relay.** Size 2.5 to 3.5 h. Depends on W1.1 for the browser proof.

| Field | Content |
|---|---|
| Scope | `SUBSCRIBE`, `UNSUBSCRIBE`, `DISCONNECT`, 10 s heartbeats. `SEND` stays denied. A private `POST /relay` on port 8083 of the gateway |
| Files | `gateway/.../ws/` (split the policy class: frame codec, session registry, relay receiver), new `split/web/.../RealtimeRelay.java`, `SplitRuntimeEndpoints` (`GatewayRealtime` gets the bearer) |
| Design | A subscription is allowed when a forwarded `GET /boards/{id}` with the caller's token returns 200. Before each delivery the gateway asks Auth and Board again, once per session and board for a batch. No positive cache. The relay signs path and body, accepts `board`, `notification`, `ai` and `gitci`, caps bodies at 64 KiB and numbers messages per producer. A gap closes the affected sockets, because the web client refetches on reconnect |
| Limits | 8 sockets per user, 20 subscriptions per socket, 64 queued frames. A slow client is closed |
| Tests first | Port `WebSocketNativeOriginIntegrationTest`. Outsider and unknown destination denied, forged or replayed relay call refused, revoked session gets no further frame, Auth or Board down stops delivery, heartbeat keeps a quiet socket open past 60 s |
| Screen | `/boards/{id}` shows a connected state |
| Risk | Highest in W1. One access check per delivery may be slow with many viewers. Measure with 10 sockets |

**W1.3 Board hints and presence.** Size 1.5 to 2 h. Depends on W1.2.

| Field | Content |
|---|---|
| Scope | Board mutation hints, presence join, leave and expiry, hints after Git moves and Git activity |
| Files | New `service-board/.../BoardRealtimeRelay.java`, registered in `BoardApplication`. It replaces the default `BoardMutationHintSink`, so `BoardOwnerConfiguration` stays untouched. `BoardGitEventConsumer`, `GitCiRuntime`, gateway presence messages |
| Beans | None new in `BoardRestConfiguration`. `BoardPresenceService` is there. Its re-check needs an answer outside a web request, so the relay passes the workspace and expiry that the gateway verified |
| Calls | Board to gateway and gateway to Board, both through the signed relay. GitCI to gateway for activity |
| Tests first | Port `BoardPresenceStompIntegrationTest`. Hint only after commit, none after rollback, gateway down does not fail or slow the write, presence expires 30 s after a lost gateway, a repeated hint is harmless |
| Screen | Two browsers on `/boards/{id}`: a card moves in both, the presence bar shows two people |
| Risk | Presence lives in memory on one replica. Design §5 accepts this |

**W1.4 Inbox push, eviction and two-browser proof.** Size 1.25 to 2 h. Depends on W1.3.

| Field | Content |
|---|---|
| Scope | `/user/queue/notifications`, closing sockets on logout, session revoke and lost membership |
| Files | `NotificationApplication` (the push callback already exists), gateway registry, `scripts/smoke/realtime-probe.mjs`, `gate_a_smoke.sh` |
| Tests first | Only the recipient gets the frame, subscribing to another user's queue is denied, frame sent after commit only, a replayed event sends no second frame, Notification restart loses no inbox item |
| Screen | Notification bell updates without reload. Closing one session on `/account` disconnects it |
| Risk | Low |

### W2A. Board-local features (51 routes)

All in `board-impl` and `service-board`. No new events, except `task.created` from templates, which
the outbox accepts.

**W2A.1 Access foundation, labels, links, archive.** 12 routes. Size 1.5 to 2.25 h. No dependency.

| Field | Content |
|---|---|
| Foundation | Expose the role from Auth's answer in `OwnerDecision` and return it from `BoardOwnerAccess.findWorkspacesForUser` (F5). Add a names lookup for members of the actor's workspace (F6). Forward `Content-Disposition` (F7). Resolve `sprintId` and attachment `id` to a workspace |
| Files | `SplitRuntimeEndpoints`, `OwnerRoutes`, `BoardOwnerAccess`, `BoardOwnerConfiguration` (`CONTROLLERS`), `BoardRestConfiguration`, `split-runtime.md` |
| Beans | `BoardLabelController`, `BoardLabelService`, `BoardLabelMetrics`, `BoardLabelRateLimiter`, `TaskLinkController`, `TaskLinkService`, `TaskLinkMetrics`. Archive uses the served `TaskController` |
| Calls | Board to Auth: access with role, member names (at most 100) |
| Extra tests | MEMBER refused and ADMIN allowed on a role check, role lowered between two requests, names of a foreign workspace never returned, link between two boards, port `BoardLabelApiIntegrationTest` and the archive tests |
| Screens | Label manager, label picker, dependencies section, archived cards drawer |
| Risk | Every later Board slice depends on the role change. Review it alone |

**W2A.2 Custom fields, presets, templates, checklists.** 19 routes. Size 1.5 to 2.25 h. Depends on W2A.1.

| Field | Content |
|---|---|
| Beans | `BoardCustomFieldController`, `BoardCustomFieldService`, `BoardCustomFieldAndExportMetrics`, `BoardFilterPresetController`, `BoardFilterPresetService`, `BoardListAndBulkMetrics`, `BoardTaskTemplateController`, `BoardTaskTemplateService`, `TaskChecklistController`, `TaskChecklistService`, `TaskChecklistMetrics`, `BoardAutomationEngine`, `BoardAutomationMetrics` |
| Files | `BoardRestConfiguration`, `BoardOwnerAccess` (assignee of "from template"), `BoardOwnerConfiguration` |
| Calls | Board to Auth: role, assignee membership |
| Extra tests | A task made from a template emits one `task.created`, and one `task.assigned` for an assignee other than the author, because split Notification does not alert on `task.created`. A non-member assignee is refused. Port the custom field, preset, template and checklist tests |
| Screens | Custom fields modal, saved filters bar, create from template, checklist section |
| Risk | Templates and checklists require the automation engine as a constructor argument. It is harmless without rules, and rules stay closed until W2B.2. Rerun the task move tests |

**W2A.3 Sprints, backlog, schedule.** 12 routes. Size 1.25 to 2 h. Depends on W2A.1.

| Field | Content |
|---|---|
| Beans | `SprintController`, `SprintService`, `BacklogController`, `BacklogService`, `BacklogTaskAssembler`, `BoardScheduleController`, `BoardScheduleService` |
| Files | `BoardRestConfiguration`, `BoardOwnerConfiguration` |
| Extra tests | Two sessions start a sprint at once and one wins (port `SprintConcurrencyAndReportsPostgresIntegrationTest`), `/sprints/{sprintId}` of a foreign workspace is masked |
| Screens | `/boards/{id}/backlog`, timeline and calendar views |
| Risk | Low |

**W2A.4 Reports, progress, export.** 8 routes. Size 1.25 to 2 h. Depends on W2A.1 and W2A.3 for data.

| Field | Content |
|---|---|
| Beans | `BoardReportsController`, `BoardReportsService`, `BoardExportController`, `BoardExportService`, `BoardPdfExporter`, `BoardCsvExporter`. Progress uses the served `BoardAnalyticsController` |
| Files | `BoardRestConfiguration`, `BoardOwnerConfiguration`, a longer budget for `/export/` in `SplitRuntimeEndpoints` |
| Extra tests | File name and bytes survive the gateway, CSV formula escaping kept, export of the largest allowed board within the budget |
| Screens | `/boards/{id}/reports`, export menu |
| Risk | A PDF may exceed the 2 s read budget and the 640 MiB limit. Measure first |

### W2B. Board features with side effects (24 routes)

**W2B.1 Comments, reactions, watchers.** 8 routes. Size 2 to 3 h. Depends on W2A.1.

| Field | Content |
|---|---|
| Order | Consumer, then producer, then routes |
| Events | `task.commented` with comment ID, task key and mentioned IDs. `task.watcher_subscribed`. Watchers also receive status, pull request and CI alerts (F18) |
| Files | `NotificationSplitConsumer`, `NotificationDelivery` (COMMENT and MENTION categories), `BoardTaskOutbox`, `ScopedReads` and `BoardApplication` (`watchers` and `comment-excerpt` reads), `BoardOwnerAccess` (mention IDs), `BoardRestConfiguration` |
| Beans | `TaskCommentReactionController`, `TaskWatcherController`, `TaskWatcherService`, `TaskChecklistMetrics` if W2A.2 is not merged |
| Calls | Notification to Board: `watchers`, `comment-excerpt` (160 characters, as in the monolith). Board to Auth: membership of up to 10 mentioned users |
| Extra tests | Mention of a non-member refused, author not alerted, mention wins over watcher so one item per person, removed member gets nothing, Notification stopped then restarted gives one item, replay gives none. Port `TaskWatcherAndNotificationH2IntegrationTest` |
| Screen | Comments, reactions and watch button in the task dialog. Bell of the second user |
| Risk | The text must not travel in the event. Appendix C forbids comment content there. Notification reads the excerpt from Board instead, so an unavailable Board delays the alert |

**W2B.2 Automation and bulk edits.** 6 routes. Size 2 to 3 h. Depends on W2A.2.

| Field | Content |
|---|---|
| Beans | `BoardAutomationController`, `BoardAutomationService`, `BoardBulkActionController`, `BoardBulkActionService` |
| Files | `BoardOwnerAccess`, `BoardRestConfiguration`, `BoardOwnerConfiguration`, `BoardGitEventConsumer` |
| Calls | The engine checks an assignee inside the transaction (`BoardAutomationEngine.java:462`), where network calls are forbidden. Preflight must read the board's enabled rules and ask Auth about their assignees before every write that can trigger a rule |
| Extra tests | A rule moves and assigns once, a chain stops at the depth limit, an assignee who left gives `ASSIGNEE_NOT_MEMBER`, a rule added during the request is refused rather than guessed, bulk edit is all or nothing per task as today. Port the automation and bulk tests |
| Screens | `/boards/{id}/automation`, bulk toolbar in the list view |
| Risk | High. Preflight affects routes that already work |
| Writes that can start a rule | Create a task, create from a template, `PUT` a task (assignees, priority, column), move, update or delete a checklist item, bulk edit, a due schedule and a Git-driven move. Sprints, backlog, schedules, estimates, comments, archiving and draft saving never reach the engine, as in the monolith |
| Added cost | One local read of the enabled rules on each of those writes. One `members` call to Auth only when an enabled rule assigns somebody other than the actor, shared with the call for assignees that the request names. A board has at most 50 rules, so it stays one batch of 100 unless a request names many people too. A due schedule and a Git move ask with one signed `member` read per assignee instead, five seconds for all of them |
| Auth cannot answer | The user's change stays and the rule is recorded as `FAILED` with `PERMISSION_CHECK_UNAVAILABLE`, because the monolith also never undoes a change over a failed rule. A person named in the request still needs an answer (503, nothing written). A due schedule waits and is tried again |
| Rule changed during a request | The engine reads the rule in its transaction. If it names somebody nobody asked about, it is recorded as `FAILED` in the same way |
| Git-driven moves | The move, its receipt and its rules commit in one transaction, so an event that is delivered again runs no rule. Auth is asked before that transaction |
| New alerts | A person whom a rule assigns gets `task.assigned` once, unless they caused the change. The monolith tells only the main assignee, and only after some of these writes |

**W2B.3 Recurring tasks and draft saving.** 5 routes, 2 jobs. Size 1.5 to 2.25 h. Depends on W2A.2.

| Field | Content |
|---|---|
| Beans | `BoardRecurringTaskController`, `BoardRecurringTaskService`, `BoardRecurringTaskScheduler`, `BoardDraftSaveService`, a one-thread scheduler and `@EnableScheduling` |
| Files | `BoardRestConfiguration`, new `service-board/.../BoardJobAccess.java`, `ScopedReads` (`member` for caller `board`), `BoardOwnerAccess` |
| Calls | A job has no user session. It asks Auth through the signed `member` read before its transaction. The scheduler now checks inside the transaction, so it needs a preflight hook that the monolith leaves empty |
| Extra tests | Two schedulers create one task, Auth down skips the run and it succeeds later, archived board skipped, the same `Idempotency-Key` saves a draft once |
| Screens | Recurring section of the automation page. AI draft dialog, proven after W4.1 |
| Risk | Medium. Changes shared scheduler code, so rerun the monolith test |

**W2B.4 Attachments.** 5 routes, 2 jobs. Size 1.5 to 2.25 h. Depends on W1.1 and W2B.3 for scheduling.

| Field | Content |
|---|---|
| Beans | `TaskAttachmentController`, `TaskAttachmentService`, `TaskAttachmentRateLimiter`, `TaskAttachmentMetrics`, `WorkspaceAttachmentLock`, `AttachmentContentValidator`, `AttachmentDeletionWorker`, `AttachmentCleanupExecutor`, `ObjectStorageConfiguration`, `StorageProperties` |
| Files | `BoardRestConfiguration`, web overlay (MinIO, its secret, a public endpoint on loopback with CORS), `verify_stack.py` |
| Extra tests | Port `TaskAttachmentApiH2IntegrationTest` and `TaskAttachmentMinioIntegrationTest`. Storage down gives 503 and no row, wrong type or size refused, a second confirm adds nothing, a deleted file disappears after restart |
| Screen | Attachments section of the task dialog |
| Risk | The browser uploads straight to storage, so the signed URL must use the public host name. Backup must include the bucket |

### W3. Accounts and workspaces (20 routes)

**W3.1 Registration, verification, password recovery.** 5 routes, 1 job. Size 1.75 to 2.5 h. Depends on W1.1.

| Field | Content |
|---|---|
| Beans | `AccountLifecycleController` (move `DELETE /auth/me` to its own controller first, so it is not loaded), `RegistrationService`, `PasswordResetService`, `SessionRevocationService`, `EmailDomainValidator`, `MxLookup`, the four email senders and listeners, `VerificationCleanupJob`, mail and circuit breaker settings |
| Files | `AuthRestConfiguration`, `AuthOwnerConfiguration` (`PUBLIC_PATHS`), `split-auth.properties`, web overlay (Mailpit), `verify_stack.py` |
| Extra tests | Same answer for known and unknown email, failed Turnstile, expired and reused token, limit reached, mail server down leaves a usable resend, password reset ends sessions and sockets, the password notice is sent (F16) |
| Screens | `/register`, `/verify-email`, `/forgot-password`, `/reset-password` |
| Risk | Opens sign-up. The demo stack binds to loopback, so this does not publish it. A hosted target still needs owner approval |

**W3.2 Workspaces and invitations.** 7 routes. Size 1.5 to 2.25 h. Depends on W3.1.

| Field | Content |
|---|---|
| Beans | `WorkspaceController`, `WorkspaceService`, `WorkspaceInvitationService`, `WorkspaceAuditWriter`, `WorkspaceLifecycleLock`, `WorkspaceProperties`, invitation email, `WorkspaceSettingsController` (move deletion to its own controller first), `WorkspaceSettingsService` |
| Calls | Auth to Board: `default-board` read, to check and show the default board. Board down hides the default board and nothing else |
| Files | `AuthRestConfiguration`, `AuthOwnerConfiguration` (preview is public), `ScopedReads`, `AuthApplication` |
| Extra tests | Invitation for another email, revoked, expired and used twice, preview reveals no account, new member opens the workspace in Board, GitCI and Notification at once. Port `WorkspaceInvitationApiIntegrationTest` |
| Screens | `/workspaces/new`, `/workspaces/{id}/members`, `/workspaces/{id}/settings`, `/invitations/accept` |
| Risk | Medium. First Auth to Board call. Login must not use it |

**W3.3 Members, roles, ownership.** 3 routes. Size 1.5 to 2.25 h. Depends on W3.2, W1.4, W2A.1.

| Field | Content |
|---|---|
| Beans | None beyond W3.2 |
| Files | `AppendixDRouteMatrix`, tests, smoke. A fix in any service that keeps old access |
| Extra tests | After removal the next REST call in Board, GitCI and Notification, the open socket and the next inbox delivery all stop. A lowered role loses its rights. The last owner cannot leave. Two transfers at once give one owner. Login works with Board stopped |
| Screen | `/workspaces/{id}/members` in one browser, the removed member's board in the other |
| Risk | This is the main security proof of W3. Do not cut it if W3.2 ships |

**W3.4 Access tokens and GitHub accounts.** 5 routes. Size 1.5 to 2 h. Depends on W3.1.

| Field | Content |
|---|---|
| Beans | `PersonalAccessTokenController`, `PersonalAccessTokenService`, `PersonalAccessTokenProperties`, `PersonalAccessTokenCodec`, `GitHubIdentityMutationController` |
| Files | `AuthRestConfiguration` (pass the validator, stop forcing prebound mode, F15), `AuthOwnerConfiguration` |
| Extra tests | Token shown once, a PAT is refused on REST and STOMP, unlink of the last sign-in method refused, sign-in with an unverified email creates nothing, mobile link rules unchanged. Port the PAT and restricted OAuth tests |
| Screen | `/account`, sections for tokens and connected accounts |
| Risk | Changes who can sign in with GitHub. Needs an OAuth app (D5) for a live proof |

### W4. AI (6 routes)

**W4.1 AI over REST with a real provider.** 2 routes. Size 2 to 3 h. Depends on W1.1.

| Field | Content |
|---|---|
| Scope | Board draft and task breakdown |
| Beans | New `AiRestConfiguration`: `AiChatClientConfig`, `AiProperties`, `AiChatGateway`, `AiMetrics`, `AiRateLimiter`, `AiActorProvider`, `WorkspaceMembershipChecker`, `AiWorkspaceWriteFence`, `LogSanitizer`, `BoardDraftController`, `BoardDraftService`, `TaskBreakdownController`, `TaskBreakdownService` with validators and fallback responders, `AiApiControllerAdvice` |
| Files | New `AiOwnerConfiguration` and `AiOwnerReads` in `service-ai`, `SplitRuntimeEndpoints` (forward AI, 60 s budget for its writes), `ScopedReads` (`tasks` of a workspace for `ai`), `nginx-tls.conf` (AI location, 65 s), web overlay (provider key as a secret, egress for AI), `verify_stack.py` |
| Calls | AI to Auth: session and membership, checked again after the provider answers. AI to Board: task list, capped |
| Extra tests | Provider timeout, malformed answer and open circuit give the documented error, no key gives a labelled deterministic answer, one request costs at most the configured attempts, limit returns 429, key and prompt never logged |
| Screen | AI board draft dialog |
| Risk | High. First real outbound call. Three tries of 20 s exceed the budget, so lower the attempts for REST calls |

**W4.2 Task AI features.** 4 routes. Size 1.75 to 2.5 h. Depends on W4.1.

| Field | Content |
|---|---|
| Beans | `ProjectQuery*`, `TaskSummary*`, `AiChecklist*`, `SuggestedFix*`, `TaskCiSummaryResolver`, `CiSummaryLookupService`, `CiSummaryRepository` |
| Files | `AiRestConfiguration`, `AiOwnerReads`, `ScopedReads`, `BoardApplication`, `GitciApplication` |
| Calls | To Board: task context with text, comment thread. To GitCI: Git summaries, failed attempts, a log excerpt for an authorized user. To Auth: names |
| Extra tests | A foreign task gives nothing to the model, instructions inside a comment or log are not followed, GitCI down gives a summary without Git facts or 503 as in the monolith, large thread capped |
| Screens | Task summary, suggested fix and checklist sections |
| Risk | Medium. These reads carry real content, so keep caller and size limits narrow |

**W4.3 Streaming chat.** Size 1.75 to 2.5 h. Depends on W4.2 and W1.4.

| Field | Content |
|---|---|
| Scope | `SEND /app/chat` and `/app/chat/cancel`, `/user/queue/chat` |
| Beans | `ChatStreamService`, `ChatIntentClassifier`, `MyTasksService` |
| Files | Gateway (allow two destinations, signed private call to AI), `service-ai` relay sink in place of `SimpMessagingTemplate` |
| Extra tests | Port `ChatStompIntegrationTest`. Another user's conversation is invisible, cancel and disconnect stop the stream, a third stream is refused, a removed member gets no further chunk, AI restart ends with an error frame |
| Screen | Chat panel |
| Risk | Medium. Chunk order needs one sequence per conversation |

**W4.4 Real CI summaries and task events in AI.** Size 1 to 1.5 h. Depends on W4.1.

| Field | Content |
|---|---|
| Scope | `AiCiSummaryJobs.Provider` backed by `AiChatGateway`. Handlers for `task.created` and `task.status_changed` (completion tracking) |
| Files | `AiApplication`, new provider class, `AiCiSummaryJobs`, `TaskCompletionTracker` wiring |
| Extra tests | Timeout leaves the job uncertain and never pays twice, a restart keeps one summary, the fixture flag and a real key together refuse to start, duplicate status events record one completion |
| Screen | CI failure item in the inbox and the task |
| Risk | The provider offers no lookup by request, so `reconcile` returns empty. An uncertain job then needs an operator |

### W5. External edges and background work (14 routes)

**W5.1 Public signed webhook and secret rotation.** 1 route plus the Required webhook, 2 jobs. Size 1.75 to 2.5 h. Depends on W2A.1 for tokens only.

| Field | Content |
|---|---|
| Files | `SplitRuntimeEndpoints` (forward without a JWT, exact path, three GitHub headers, raw bytes), `GitCiOwnerConfiguration` (serve it, report the receiver as available only with `GITCI_PUBLIC_BASE_URL`), `GitciApplication`, `SplitGitHubWebhookService` (signed ping) |
| Beans | `GitHubWebhookReceiptCleanup`, `GitHubDeliveryAttemptCleanup`, `WebhookQuota` |
| Extra tests | Changed byte, wrong secret, unknown repository, 1 MiB limit, same delivery twice, old secret refused after rotation, ping stores the GitHub ID of a new or reconnected repository, broker down still acknowledges and delivers later |
| Screen | `/workspaces/{id}/repositories`: connect, test, rotate |
| Risk | High. First unauthenticated write path. A live GitHub delivery needs a public URL (D7) |

**W5.2 Real CI logs, clusters, outbox operations.** 7 routes, 3 jobs. Size 2 to 3 h. Depends on W5.1.

| Field | Content |
|---|---|
| Scope | Download logs from GitHub (F10), cluster list and rebuild, failed outbox list and requeue. The two 501 stubs stay closed (D9) |
| Beans | `CiFailureClusterController`, `CiFailureClusterReadService`, `CiFailureClusterStore`, `CiClusterDatabase`, `GitOutboxOpsController`, `GitOutboxOpsService`, `GitOutboxOpsRateLimiter`, `GitHubActionsProperties`, retention jobs |
| Files | `GitCiRestConfiguration`, `GitCiRuntime` (`GitHubActionsReadClient` behind the current log source), web overlay (egress for GitCI, token secret) |
| Extra tests | Redirect to an unlisted host refused, archive size limits, disconnected repository never downloaded, requeue twice sends once, a plain member cannot requeue |
| Screen | CI failure clusters panel. Outbox operations have no screen and are proven over HTTP |
| Risk | Clusters stay deterministic, without embeddings. Label them so |

**W5.3 Email alerts and digests.** 1 route, 5 jobs. Size 1.75 to 2.5 h. Depends on W3.1 and W2B.1.

| Field | Content |
|---|---|
| Beans | `NotificationEmailEligibility`, `NotificationEmailWorker`, `NotificationEmailSender`, `NotificationSmtpTransport`, `NotificationDigests`, `NotificationEmailScheduler`, `NotificationEmailCleanup`, `NotificationCleanup` |
| Files | `NotificationRestConfiguration`, `NotificationSplitConsumer` (queue the email with the inbox item), `ScopedReads` (`email` for `notification`), `NotificationOwnerReads` |
| Extra tests | Muted, removed or unverified user gets no email, SMTP down retries without a second inbox item, one digest per period after a restart, a late summary sends no second email, orphan removal does nothing while Board is down |
| Screen | `/account` notification settings with digest preview, Mailpit |
| Risk | Medium. A job that treats a failed read as "deleted" would remove data. Fail closed |

**W5.4 Chat webhooks.** 5 routes, 2 jobs. Size 1.75 to 2.5 h. Depends on W5.3. Stretch.

| Field | Content |
|---|---|
| Beans | `ChatWebhookController` and the services, cipher, DNS and HTTP classes, delivery scheduler and cleanup under `notification-impl` |
| Files | `NotificationRestConfiguration`, `NotificationSplitConsumer`, `NotificationOwnerConfiguration` (filter path `/api/v1/workspaces/*`, role), web overlay (egress, cipher key) |
| Extra tests | Private address and DNS change refused, MEMBER refused, receiver down opens the circuit, replay posts once |
| Screen | `/workspaces/{id}/webhooks` |
| Risk | Medium. User-supplied URLs leave the network |

**W5.5 MCP.** Size 2.5 to 3.5 h. Depends on W3.4 and W4.2. Stretch.

| Field | Content |
|---|---|
| Files | Gateway: separate streaming proxy for `/sse` and `/mcp/message`. Auth: private PAT check with scope and account state. AI: `McpToolConfig` and the `mcp` package. `nginx-tls.conf`: open both without buffering |
| Extra tests | Port `McpServerIntegrationTest`: first event arrives before the stream ends, JWT refused, a stolen session ID refused, revoking the PAT ends the stream, limit returns 429 |
| Screen | Token created on `/account`, then a real MCP client |
| Risk | High. A new transport and a new credential path. Do not start after 31 December |

**W5.6 Deadline-risk scan.** 2 jobs. Size 1.5 to 2.25 h. Depends on W4.4 and W2B.1. Stretch.

| Field | Content |
|---|---|
| Files | `service-ai` scheduler with `DeadlineRiskScanJob` and `RiskDataPurgeJob`, `EventClassification` (allow the event), AI outbox, `NotificationSplitConsumer`, `ScopedReads` (`due-tasks` for `ai`) |
| Extra tests | One alert per assignee, severity and due date, also after a restart. Board down skips the run |
| Screen | Bell of the assignee |
| Risk | Medium. The read spans workspaces, so it needs its own narrow operation |

### W6. Deletion and combined audit log (7 routes)

Deletion of accounts, workspaces, boards, columns and tasks, and the combined audit log with export.
The owner decided on 28 December 2026 to build W6 before the defense. Code starts after the current
test and fix session has merged. Order: column (W6.1, design section 9), task and board, combined
audit log, workspace, account. Design section 9 has them as W6.1 to W6.6. The order may stop after any slice
except that account deletion needs the saga of the workspace slice. Until a slice passes, the UI hides its action. W1.1 lists the affected buttons.

## 4. W1.1 in detail

**Goal.** One command starts the split stack with the web UI at `https://devflow.localhost:8443`.
A seeded user signs in, sees a board and moves a card. Nothing listens outside loopback.

Branch `feature/T-085-w1-web-edge`. Tokens: COMPOSE. No Java change, no matrix change.

### Decisions already made

- **Overlay, not a change to the base file.** `compose.split.yml` stays private and
  `verify_stack.py` keeps rejecting ports and open networks there. The web parts live in
  `compose.split.web.yml`.
- **Same edge file for demo and hosting.** Use `deploy/split/nginx-tls.conf` as the template.
- **Host name `devflow.localhost`.** It resolves to loopback in current browsers. HSTS then does
  not affect other projects on `localhost`.
- **Turnstile stays on.** The local stack uses Cloudflare's published test keys, labelled as such
  in the README. Check the current values in Cloudflare's documentation. They must never reach a
  hosted target.

### Files

| File | Change |
|---|---|
| `compose.split.web.yml` (new) | `web`: built from `frontend/Dockerfile.split`, user `nginx`, read-only, `cap_drop: ALL`, `no-new-privileges`, 64 MiB, networks `apps` (fixed address) and `edge`, port `127.0.0.1:${DEVFLOW_EDGE_PORT:-8443}:443`, TLS files as secrets, health check. `apps` gets a fixed subnet. `auth` joins a new `egress` network for Turnstile. `gateway` gets `DEVFLOW_ALLOWED_ORIGINS` and `DEVFLOW_SPLIT_TRUSTED_PROXIES` with the escaped address of `web`. `auth` gets `FRONTEND_BASE_URL` |
| `frontend/Dockerfile.split` (new) | Same Node build stage as `frontend/Dockerfile`, with the Turnstile site key as a build argument. Nginx stage with a pinned digest. Rendered config, cache and PID file go to tmpfs |
| `deploy/split/nginx-tls.conf` | Send requests to a variable upstream with `resolver 127.0.0.11`, so a restarted gateway is found again. Add a Content-Security-Policy that allows Turnstile and same-origin WebSocket. Keep every header strip |
| `scripts/split/demo.sh` (new) | `up`, `seed`, `status`, `stop`, `reset`. Secrets, certificate and passwords live in `~/.local/state/devflow-demo` with mode 0700. `reset` deletes volumes only after the project name is typed |
| `scripts/split/verify_stack.py`, `test_stack.py` | A `--web` mode. Only `web` may publish a port and only on 127.0.0.1. Only `web` may join `edge`. Only a listed set of services may join `egress`: `auth` for now |
| `scripts/split/test_edge_config.py` | Resolver, CSP, one Turnstile origin, unchanged header strip |
| `scripts/split/gate_a_smoke.sh` | Start `web` and add the edge checks below |
| `scripts/split/README.md` | How to run the demo, test keys, where secrets are |

### Steps

1. Take the COMPOSE token. Check that D10 is answered and no other split stack runs.
2. Write the failing tests: `test_stack.py` cases for a port on `0.0.0.0`, a port on `gateway`,
   `board` on `egress`, and a missing hardening option on `web`. Add the `test_edge_config.py` cases.
   Run `python3 -m unittest discover -s scripts/split` and see them fail.
3. Add the overlay, the image and the `--web` mode until they pass.
4. Write `demo.sh up`: create secrets with the same commands as `gate_a_smoke.sh` and
   `new_auth_secrets`, but only when missing. Create a certificate for `devflow.localhost` with
   `openssl` (`mkcert` is not installed). Provision, migrate through `up`, wait for health.
5. Write `demo.sh seed`: run the existing Auth, Board and Notification fixture commands with
   `LOCAL_ISOLATED`. Pass `FIXTURE_OWNER_PASSWORD_FILE` and the member and outsider files
   (`service-auth/src/main/java/io/devflow/split/fixture/FixtureCredentialSource.java`). Do not write
   passwords with SQL. Running it twice must change nothing.
6. Add the edge checks to the smoke.
7. Open every route of `App.tsx` as owner and as outsider. Record which screens call closed routes
   and what the user sees. Put the table in the PR. Fix only a crash or a retry loop. Buttons for
   W6 actions get hidden in the last slice before the freeze.
8. Run the full local gate, get the review, merge, release the token.

### Edge checks

| Check | Expected |
|---|---|
| `GET /` and `GET /boards/abc` | 200 and the SPA page |
| `GET /api/v1/unknown` and a closed route | 404 as `application/problem+json`, never the SPA page |
| `GET /actuator/health`, `/sse/x`, `/mcp/other` | 404 |
| `GET /sse`, `POST /mcp/message` without an access token | 401 |
| Header `X-DevFlow-Actor-Id` from the client | Stripped at the edge, no effect |
| Sign in, list boards, reload | Works, session kept. Moving a card in the UI needs W1.2, because the page locks edits without a realtime connection. The smoke moves one through the API |
| `/ws` with the page origin, then with another origin | 101, then 403 |
| Restart `gateway`, then load a board | Works without restarting `web` |
| Two test containers on `edge` with different addresses | The login limit counts each address, not the edge. Host browsers share one address behind Docker NAT, so they cannot prove this |
| `docker compose config` ports | Only `127.0.0.1:8443` |

**Done when** the checks pass locally and in CI, `demo.sh up` works from an empty state directory,
memory of the full stack is recorded, and the owner can sign in from a browser.

**Not in this slice.** SUBSCRIBE (the board shows a lost realtime connection until W1.2), Mailpit
(W3.1), MinIO (W2B.4), GitHub and LLM egress, any host other than loopback.

**Risks.** The browser warns about the certificate once. If a WebSocket fails because of it,
import the demo certificate in the browser profile used for the defense. If Turnstile's test
widget is blocked by the CSP, fix the CSP and keep Turnstile on.

## 5. Two sessions

| | Session A, platform | Session B, features |
|---|---|---|
| Slices | W1, W3, W4.1 to W4.3, then W5.5 and W5.6 | W2A, W2B, W5.1, W4.4, W5.2, W5.3, then W5.4 |
| Owns | `gateway/`, `auth-impl`, `service-auth`, `ai-impl`, `service-ai` except W4.4 files, `frontend/Dockerfile.split`, `demo.sh` | `board-impl`, `service-board`, `gitci-impl`, `service-gitci`, `notification-impl`, `service-notification` |
| Exceptions | W1.3 adds one new class in `service-board` and edits `BoardApplication`, `BoardGitEventConsumer` and `GitCiRuntime`. W1.4 edits `NotificationApplication` | W4.4 edits `AiApplication` and `AiCiSummaryJobs` after W4.1 merges |

### Tokens for shared files

| Token | Files |
|---|---|
| MATRIX | `AppendixDRouteMatrix.java`, design Appendix D, the count and denial tests |
| SPLIT | `backend/split/**` except the matrix, `gateway/**` |
| COMPOSE | `compose.split*.yml`, `deploy/split/**`, `scripts/split/**` |

- One session holds a token at a time. It writes `TOKEN <name> <A or B> <slice> <time>` to
  `~/.agents/skills/devflow-local/runs/T-085.md` when it takes the token and when it releases it.
- Take SPLIT or COMPOSE only when the change is ready to write. Take MATRIX for the last commit.
  Hold it until the PR merges. Never hold a token overnight without a running PR.
- If both need the same token, the slice that others depend on goes first: W1.2, W2A.1, W4.1.
- After each merge the other session merges `origin/develop` into its branch. No force push.
- `tasks.md` is ticked in the slice's own PR, only on its own line.

### Machine limits

The limits are one Gradle run and one Docker stack. Both sessions use the same locks:

```sh
flock ~/.local/state/devflow-gradle.lock ./gradlew ...
flock ~/.local/state/devflow-docker.lock scripts/split/gate_a_smoke.sh
```

- While coding run `:service-x:test`. Leave the full `check` to CI, which runs in parallel jobs.
- The demo stack counts as the Docker stack. Stop it before a smoke or rehearsal.
- Each worktree keeps its own build output.
- Independent review: W1.2, W2A.1, W2B.2, W3.x, W4.1, W5.1, W5.5 need the high-risk review of
  `DISPATCH.md`. The other slices need one reviewer. At most two rounds.

## 6. Schedule

### Basis of the estimates

Sizes are agent time, measured on this repository on 27 December, not human effort.

| PR | Added lines | First commit to merge |
|---|---:|---|
| #141 | 1,963 | 2 h 11 min |
| #143 | 1,862 | 1 h 27 min |
| #147 | 2,340 | 2 h 00 min |
| #148 | 2,556 | 2 h 16 min |

- #143, #147 and #148 share their first commits and overlapped, so all three merged within 2 h 16 min.
  Coding before the first commit is not in these figures.
- Writing code takes minutes. The time goes to test runs, up to two review rounds and CI, which takes
  8 to 11 minutes per backend push.
- Slices similar to those PRs are sized 1.25 to 2.5 h. W1.2, W2B.1, W2B.2, W4.1, W5.2 and W5.5 are new
  kinds of work and get more.
- The totals count slices one after another. I add 15 percent for waiting on Gradle, Docker and
  tokens. That figure is an assumption.
- This is one day of data. Waiting for the owner's answers is not included.

| Group | Low h | High h | Middle h |
|---|---:|---:|---:|
| W1 | 6.5 | 9.5 | 8.0 |
| W2A | 5.5 | 8.5 | 7.0 |
| W2B | 7 | 10.5 | 8.8 |
| W3 | 6.25 | 9 | 7.6 |
| W4 | 6.5 | 9.5 | 8.0 |
| W5.1 to W5.3 | 5.5 | 8 | 6.8 |
| **Baseline** | **37.25** | **55** | **46.1** |
| W5.4 to W5.6, stretch | 5.75 | 8.25 | 7.0 |
| **All** | **43** | **63.25** | **53.1** |

Hours per session, waiting included:

| Session | Baseline, middle | Baseline, high | All, middle | All, high |
|---|---:|---:|---:|---:|
| A | 26 | 30 | 31 | 37 |
| B | 27 | 33 | 30 | 36 |

Five days of 7 hours give 35 hours per session. The baseline fits even if every slice takes its high
estimate. With the stretch slices the middle case fits and the high case misses by 1 to 2 hours.
**The sessions are not the tightest limit.** The owner's inputs, live proofs against GitHub and the AI
provider, and one unexpected problem in W1.2 are.

### Calendar

| Day | Session A | Session B | Check at 22:00 |
|---|---|---|---|
| Mon 28 Dec | W1.1, W1.2 | W2A.1, W2A.2, W2A.3 | Web UI runs on split |
| Tue 29 Dec | W1.3, W1.4, W3.1 | W2A.4, W2B.1, W2B.2 | **C1**: two-browser board update works. All 51 W2A routes open |
| Wed 30 Dec | W3.2, W3.3, W3.4 | W2B.3, W2B.4, W5.1 | Sign-up, invitation and member removal work |
| Thu 31 Dec | W4.1, W4.2, start W4.3 | W5.2, W5.3, W4.4 | **C2**: baseline merged except W4.3 |
| Fri 1 Jan | W4.3, then W5.5, W5.6 | W5.4, hide W6 buttons, fixes | **C3: feature freeze, 22:00** |
| Sat 2 Jan | Tasks 14.9, 8.1, 8.4, 9.1, 10.1: parity check, stop each service in turn, load, restore. Fixes only | Expo with Xuan's build. Report and diagrams (12.1, 12.2) | Candidate pinned |
| Sun 3 Jan | Morning: first timed rehearsal and full recording. Afternoon: fixes for blocking defects only | Evening: second timed rehearsal | Nothing merges after 18:00 |
| Mon 4 Jan | Defense. Check machine, certificate, accounts and video only | | |

- Start the next slice while the previous one is in CI. A session that finishes early takes its next
  slice the same day.
- After the freeze no route opens. An unfinished slice stays on its branch and its routes stay
  closed.
- Reserve: most of Friday if the stretch slices are dropped, the second half of 2 January and the
  afternoon of 3 January.
- Hosted staging and promotion (tasks 9.2, 10.3, 11.3) are **not** in this schedule. They need a
  server, DNS and approval, and I recommend a local demo (D1).

## 7. Cut order and demo levels

Cut from the top. Slices of W6 that are not started go before all of them. Never cut access checks, the outbox, restore checks or tests.

| Order | Cut | Lost | Saved |
|---:|---|---|---:|
| 1 | W5.4 chat webhooks | Slack or Discord posts | 2 h |
| 2 | W5.6 risk scan | Deadline alerts | 2 h |
| 3 | W5.5 MCP | Coding agents reading tasks | 3 h |
| 4 | Automation on Git moves (part of W2B.2) | Not cut: done with W2B.2 | none |
| 5 | W5.3 email and digests | In-app and push alerts remain | 2 h |
| 6 | W2B.4 attachments | Files on tasks | 2 h |
| 7 | W2B.3 recurring tasks and draft saving | Boards from an AI draft are filled by hand | 2 h |
| 8 | W3.4 tokens and web GitHub linking | Needed only for MCP and new GitHub users | 1.75 h |
| 9 | W4.3 chat | AI buttons remain | 2 h |
| 10 | W5.2 real logs and clusters | Logs come from a labelled local file | 2.5 h |

| Checkpoint missed | Go to |
|---|---|
| C1, Tuesday: W1 not merged | Level 2. Session B helps with W1 before starting W2B.2 |
| C2, Thursday: W3.3 or W4.1 not merged | Level 2. Drop stretch work, then cuts 4 to 8 as needed |
| C3, Friday: a slice is red | Its routes stay closed. No extension |

**Level 1, full.** Two browsers, two people.
Register and verify by email, create a workspace, invite the second person. Create a board from an
AI draft. Move cards and see them move in the other browser. Comment with a mention, bell rings.
Start a sprint, open the reports, export a PDF. Connect a repository, push a commit, the task moves
to In Progress. CI fails, the AI summary appears in the inbox. Remove the member, their board
closes. Stop AI: boards still work. Start it: the pending summary arrives once.

**Level 2, core.** The same without email digests, attachments, recurring tasks, chat, MCP and
personal tokens. AI covers draft, breakdown and task help.

**Level 3, minimum.** W1, W2A.1 to W2A.3, W2B.1 and W3.1 to W3.3. Sign-up, invitation, live board,
labels, custom fields, sprints, comments and mentions, member removal. The signed Git and CI flow
that already works, with a locally signed delivery and the deterministic summary, both labelled.
Then stop and restart Notification to show that no alert is lost or repeated.

**Level 4, emergency.** If W1.2 fails, the UI is read-only for board edits: `BoardPage` refuses to move
cards while the realtime connection is down (found in W1.1). Move them with API calls, say so,
and show service isolation, the outbox and the restore. The monolith is never shown as the
product.

## 8. Needed from the owner

| # | Decision or input | Deadline | Recommendation | Without it |
|---|---|---|---|---|
| D0 | Approve this plan and W6 deferral | Mon 28 Dec, 09:00 | Approve. Each half day lost costs about two slices per session | Nothing starts |
| D1 | Where the defense runs | Mon 28 Dec | This machine, loopback, with a full video as backup. Hosting adds tasks 9.2 and 11.3, which are not in the schedule | Local |
| D2 | Hours per day for the sessions, and whether they may run at night | Mon 28 Dec | 7 h each. Night runs only add reserve | Stretch is cut first |
| D10 | Are `devflow-lan-smoke` and `t085-d51-ci` still needed? | Mon 28 Dec, before W1.1 | Stop the LAN stack and drop the branch work if #142 and later PRs cover it. I touched neither | W1.1 cannot run its smoke |
| D3 | AI provider and key | Wed 30 Dec, 20:00, before W4.1 | Gemini, which the code already supports. On the free tier Google may use prompts, so demo data only. A paid key needs a spending cap set by you | Deterministic answers, labelled |
| D4 | SMTP | Tue 29 Dec, before W3.1 | Mailpit on the demo machine, no account needed. Real SMTP only for a hosted target | Mailpit |
| D5 | GitHub OAuth app with callback `https://devflow.localhost:8443/api/v1/auth/oauth/github/callback` | Wed 30 Dec, 12:00, before W3.4 | A new app for the demo, separate from any existing one | GitHub sign-in is shown on tests only |
| D6 | Disposable GitHub repository, a fine-grained token that can read Actions, and optionally the GitHub App for checks | Wed 30 Dec, 20:00, before W5.2 | A small public repository with one failing workflow | Cut 10 |
| D7 | Public URL so that GitHub can deliver webhooks | Wed 30 Dec, 12:00, before W5.1 | A temporary tunnel, only during rehearsals and the defense, limited to the webhook path. This is public exposure, so I will not open it without your yes | A locally signed delivery, labelled |
| D8 | Turnstile | Mon 28 Dec | Cloudflare test keys on loopback. Real keys only if hosted | Test keys |
| D9 | The two GitCI routes that the monolith answers with 501 | Wed 30 Dec | Keep them closed. There is no feature behind them | Closed |
| D11 | Expo build from Xuan for Gate B (8.4) | Fri 1 Jan | A build that points to the demo host. A phone cannot reach loopback, so this also needs a LAN address and a trusted certificate | The mobile part is shown on video |

Put secrets in files under `~/.local/state/devflow-demo/secrets` yourself. Do not paste them into
a chat or a PR.

## Annex A. Every Closed and Optional route

Generated from design Appendix D. W1.x, W4.3, W4.4, W5.5 and W5.6 open no row.

| Slice | Owner | Method | Path |
|---|---|---|---|
| W2A.1 | board | DELETE | `/api/v1/boards/{boardId}/labels/{labelId}` |
| W2A.1 | board | DELETE | `/api/v1/tasks/{taskId}/archive` |
| W2A.1 | board | DELETE | `/api/v1/tasks/{taskId}/labels/{labelId}` |
| W2A.1 | board | DELETE | `/api/v1/tasks/{taskId}/links/{linkId}` |
| W2A.1 | board | GET | `/api/v1/boards/{boardId}/labels` |
| W2A.1 | board | GET | `/api/v1/boards/{boardId}/tasks/archived` |
| W2A.1 | board | GET | `/api/v1/tasks/{taskId}/links` |
| W2A.1 | board | PATCH | `/api/v1/boards/{boardId}/labels/{labelId}` |
| W2A.1 | board | POST | `/api/v1/boards/{boardId}/labels` |
| W2A.1 | board | POST | `/api/v1/tasks/{taskId}/links` |
| W2A.1 | board | PUT | `/api/v1/tasks/{taskId}/archive` |
| W2A.1 | board | PUT | `/api/v1/tasks/{taskId}/labels/{labelId}` |
| W2A.2 | board | DELETE | `/api/v1/boards/{boardId}/custom-fields/{fieldId}` |
| W2A.2 | board | DELETE | `/api/v1/boards/{boardId}/filter-presets/{presetId}` |
| W2A.2 | board | DELETE | `/api/v1/boards/{boardId}/task-templates/{templateId}` |
| W2A.2 | board | DELETE | `/api/v1/tasks/{taskId}/checklist-items/{itemId}` |
| W2A.2 | board | GET | `/api/v1/boards/{boardId}/custom-fields` |
| W2A.2 | board | GET | `/api/v1/boards/{boardId}/filter-presets` |
| W2A.2 | board | GET | `/api/v1/boards/{boardId}/filters` |
| W2A.2 | board | GET | `/api/v1/boards/{boardId}/task-templates` |
| W2A.2 | board | GET | `/api/v1/tasks/{taskId}/checklist-items` |
| W2A.2 | board | GET | `/api/v1/tasks/{taskId}/custom-fields` |
| W2A.2 | board | PATCH | `/api/v1/boards/{boardId}/custom-fields/{fieldId}` |
| W2A.2 | board | PATCH | `/api/v1/boards/{boardId}/task-templates/{templateId}` |
| W2A.2 | board | PATCH | `/api/v1/tasks/{taskId}/checklist-items/{itemId}` |
| W2A.2 | board | POST | `/api/v1/boards/{boardId}/custom-fields` |
| W2A.2 | board | POST | `/api/v1/boards/{boardId}/filter-presets` |
| W2A.2 | board | POST | `/api/v1/boards/{boardId}/task-templates` |
| W2A.2 | board | POST | `/api/v1/columns/{columnId}/tasks/from-template` |
| W2A.2 | board | POST | `/api/v1/tasks/{taskId}/checklist-items` |
| W2A.2 | board | PUT | `/api/v1/tasks/{taskId}/custom-fields` |
| W2A.3 | board | DELETE | `/api/v1/sprints/{sprintId}/tasks` |
| W2A.3 | board | DELETE | `/api/v1/sprints/{sprintId}/tasks/{taskId}` |
| W2A.3 | board | GET | `/api/v1/boards/{boardId}/backlog` |
| W2A.3 | board | GET | `/api/v1/boards/{boardId}/schedule` |
| W2A.3 | board | GET | `/api/v1/boards/{boardId}/sprints` |
| W2A.3 | board | PATCH | `/api/v1/boards/{boardId}/backlog/rank` |
| W2A.3 | board | PATCH | `/api/v1/sprints/{sprintId}` |
| W2A.3 | board | PATCH | `/api/v1/tasks/{taskId}/schedule` |
| W2A.3 | board | POST | `/api/v1/boards/{boardId}/sprints` |
| W2A.3 | board | POST | `/api/v1/sprints/{sprintId}/complete` |
| W2A.3 | board | POST | `/api/v1/sprints/{sprintId}/start` |
| W2A.3 | board | POST | `/api/v1/sprints/{sprintId}/tasks` |
| W2A.4 | board | GET | `/api/v1/boards/{boardId}/export/csv` |
| W2A.4 | board | GET | `/api/v1/boards/{boardId}/export/pdf` |
| W2A.4 | board | GET | `/api/v1/boards/{boardId}/progress` |
| W2A.4 | board | GET | `/api/v1/boards/{boardId}/reports/burndown` |
| W2A.4 | board | GET | `/api/v1/boards/{boardId}/reports/cfd` |
| W2A.4 | board | GET | `/api/v1/boards/{boardId}/reports/cycle-time` |
| W2A.4 | board | GET | `/api/v1/boards/{boardId}/reports/lead-time` |
| W2A.4 | board | GET | `/api/v1/boards/{boardId}/reports/workload` |
| W2B.1 | board | DELETE | `/api/v1/tasks/{taskId}/comments/{commentId}` |
| W2B.1 | board | DELETE | `/api/v1/tasks/{taskId}/comments/{commentId}/reactions/{emoji}` |
| W2B.1 | board | DELETE | `/api/v1/tasks/{taskId}/watchers` |
| W2B.1 | board | GET | `/api/v1/tasks/{taskId}/watchers` |
| W2B.1 | board | PATCH | `/api/v1/tasks/{taskId}/comments/{commentId}` |
| W2B.1 | board | POST | `/api/v1/tasks/{taskId}/comments` |
| W2B.1 | board | POST | `/api/v1/tasks/{taskId}/comments/{commentId}/reactions` |
| W2B.1 | board | POST | `/api/v1/tasks/{taskId}/watchers` |
| W2B.2 | board | DELETE | `/api/v1/boards/{boardId}/automation-rules/{ruleId}` |
| W2B.2 | board | GET | `/api/v1/boards/{boardId}/automation-rules` |
| W2B.2 | board | GET | `/api/v1/boards/{boardId}/automation-rules/executions` |
| W2B.2 | board | PATCH | `/api/v1/boards/{boardId}/automation-rules/{ruleId}` |
| W2B.2 | board | POST | `/api/v1/boards/{boardId}/automation-rules` |
| W2B.2 | board | POST | `/api/v1/boards/{boardId}/bulk-actions` |
| W2B.3 | board | DELETE | `/api/v1/boards/{boardId}/recurring-tasks/{recurringTaskId}` |
| W2B.3 | board | GET | `/api/v1/boards/{boardId}/recurring-tasks` |
| W2B.3 | board | PATCH | `/api/v1/boards/{boardId}/recurring-tasks/{recurringTaskId}` |
| W2B.3 | board | POST | `/api/v1/boards/{boardId}/recurring-tasks` |
| W2B.3 | board | POST | `/api/v1/workspaces/{workspaceId}/boards/from-draft` |
| W2B.4 | board | DELETE | `/api/v1/attachments/{id}` |
| W2B.4 | board | GET | `/api/v1/attachments/{id}/download` |
| W2B.4 | board | GET | `/api/v1/tasks/{taskId}/attachments` |
| W2B.4 | board | POST | `/api/v1/tasks/{taskId}/attachments` |
| W2B.4 | board | POST | `/api/v1/tasks/{taskId}/attachments/presign` |
| W3.1 | auth | POST | `/api/v1/auth/forgot-password` |
| W3.1 | auth | POST | `/api/v1/auth/register` |
| W3.1 | auth | POST | `/api/v1/auth/resend-verification` |
| W3.1 | auth | POST | `/api/v1/auth/reset-password` |
| W3.1 | auth | POST | `/api/v1/auth/verify-email` |
| W3.2 | auth | DELETE | `/api/v1/auth/workspaces/{workspaceId}/invitations/{invitationId}` |
| W3.2 | auth | GET | `/api/v1/auth/invitations/preview` |
| W3.2 | auth | GET | `/api/v1/auth/workspaces/{workspaceId}/invitations` |
| W3.2 | auth | PATCH | `/api/v1/workspaces/{workspaceId}` |
| W3.2 | auth | POST | `/api/v1/auth/invitations/accept` |
| W3.2 | auth | POST | `/api/v1/auth/workspaces` |
| W3.2 | auth | POST | `/api/v1/auth/workspaces/{workspaceId}/invitations` |
| W3.3 | auth | DELETE | `/api/v1/auth/workspaces/{workspaceId}/members/{memberId}` |
| W3.3 | auth | PATCH | `/api/v1/auth/workspaces/{workspaceId}/members/{memberId}/role` |
| W3.3 | auth | POST | `/api/v1/auth/workspaces/{workspaceId}/transfer-ownership` |
| W3.4 | auth | DELETE | `/api/v1/auth/identities/github` |
| W3.4 | auth | DELETE | `/api/v1/auth/tokens/{tokenId}` |
| W3.4 | auth | GET | `/api/v1/auth/tokens` |
| W3.4 | auth | POST | `/api/v1/auth/oauth/github/link` |
| W3.4 | auth | POST | `/api/v1/auth/tokens` |
| W4.1 | ai | POST | `/api/v1/ai/board-drafts` |
| W4.1 | ai | POST | `/api/v1/ai/task-breakdown` |
| W4.2 | ai | POST | `/api/v1/ai/project-query` |
| W4.2 | ai | POST | `/api/v1/ai/tasks/{taskId}/checklist` |
| W4.2 | ai | POST | `/api/v1/ai/tasks/{taskId}/suggested-fix` |
| W4.2 | ai | POST | `/api/v1/ai/tasks/{taskId}/summary` |
| W5.1 | gitci | POST | `/api/v1/gitci/workspaces/{workspaceId}/repositories/{repositoryId}/rotate-secret` |
| W5.2 | gitci | GET | `/api/v1/gitci/failures/clusters` |
| W5.2 | gitci | GET | `/api/v1/gitci/workspaces/{workspaceId}/outbox/failed` |
| W5.2 | gitci | POST | `/api/v1/gitci/failures/cluster` |
| W5.2, stays closed (D9) | gitci | POST | `/api/v1/gitci/webhooks/ci` |
| W5.2, stays closed (D9) | gitci | POST | `/api/v1/gitci/webhooks/git` |
| W5.2 | gitci | POST | `/api/v1/gitci/workspaces/{workspaceId}/outbox/failed/requeue` |
| W5.2 | gitci | POST | `/api/v1/gitci/workspaces/{workspaceId}/outbox/failed/{eventId}/requeue` |
| W5.3 | notification | GET | `/api/v1/notifications/digest/preview` |
| W5.4 | notification | DELETE | `/api/v1/workspaces/{workspaceId}/webhooks/{webhookId}` |
| W5.4 | notification | GET | `/api/v1/workspaces/{workspaceId}/webhooks` |
| W5.4 | notification | POST | `/api/v1/workspaces/{workspaceId}/webhooks` |
| W5.4 | notification | POST | `/api/v1/workspaces/{workspaceId}/webhooks/{webhookId}/test` |
| W5.4 | notification | PUT | `/api/v1/workspaces/{workspaceId}/webhooks/{webhookId}` |
| W6, deferred | auth | DELETE | `/api/v1/auth/me` |
| W6, deferred | auth | DELETE | `/api/v1/workspaces/{workspaceId}` |
| W6, deferred | auth | GET | `/api/v1/audit-logs` |
| W6, deferred | auth | GET | `/api/v1/audit-logs/export` |
| W6, deferred | board | DELETE | `/api/v1/boards/{boardId}` |
| W6, deferred | board | DELETE | `/api/v1/columns/{columnId}` |
| W6, deferred | board | DELETE | `/api/v1/tasks/{taskId}` |
| None, private health | auth | GET | `/api/v1/auth/health` |
| None, private health | board | GET | `/api/v1/boards/health` |
| None, private health | gitci | GET | `/api/v1/gitci/health` |
| None, private health | notification | GET | `/api/v1/notifications/health` |
