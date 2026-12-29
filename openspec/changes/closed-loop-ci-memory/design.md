# Design

Read at `1caa9d98` (`integration/T-085-night2`, which holds #204). "Split" means the five services, "monolith" means
`backend/app`. The demo uses the split. Both run the same `*-impl` code, so one implementation serves both.

## 1. The main decision: the memory lives in GitCI, not in AI

The draft T-YYY puts the memory into AI and copies group IDs, hashes and recovery events over from GitCI. In the split
that needs a new private read, a new event with outbox and consumer, and a second place that follows deletions.

GitCI already owns failures, groups, signatures, runs, repositories and task links. A text about a failure belongs beside
that failure:

- One table with a foreign key to `ci_failures`. The group, the repository, the workspace and the source come from joins.
- No event, no outbox and no repeated delivery to handle for the memory itself.
- It works without an AI key and while AI is down.
- The deletion of a workspace reaches the table through its foreign key.

Cost: GitCI is Xuan Le's module, and GitCI stores user IDs that it must erase (section 5). The record of AI answers stays
in AI. The two features share no table, event or endpoint.

## 2. Tables and migrations

`ci_failure_resolutions`, owner GitCI, one row per solved failure:

| Column | Type | Rule |
|---|---|---|
| `failure_id` | UUID | Primary key, `REFERENCES ci_failures(id) ON DELETE CASCADE` |
| `summary` | VARCHAR(1000) | `NOT NULL`, not blank. Cleaned text |
| `status` | VARCHAR(16) | `NOT NULL DEFAULT 'PENDING'`, `CHECK (status IN ('PENDING','APPROVED'))` |
| `confirmed_by` | UUID | Null after the account is deleted |
| `confirmed_at` | TIMESTAMPTZ | `NOT NULL` |
| `approved_by` | UUID | Null while waiting, or after the account is deleted |
| `approved_at` | TIMESTAMPTZ | `CHECK ((status = 'APPROVED') = (approved_at IS NOT NULL))` |
| `version` | SERIAL | Every insert, edit and approval takes the next number of one sequence |

**Versions are never used twice for a failure.** A counter in the row would start again after a deletion, and an admin could
approve, withdraw or overwrite a text they have not seen. One sequence for all texts avoids this without a change to
`ci_failures`. Writes of one failure are ordered by its lock, so its numbers only grow. They have gaps, and nobody may count
on the first one. A member could guess from the gaps how many texts are written on the whole server, which is accepted.

There is no `workspace_id`, `cluster_id` or `task_id`. A copy could disagree with the failure, and a stored task ID would
need `RemovedTasks.lock`. The lookup starts at the group and uses the existing index `idx_ci_failure_members`.
There is no `REJECTED` state: a refused text is deleted.

`ai_answer_outcomes`, owner AI:

| Column | Type | Rule |
|---|---|---|
| `id` | UUID | Primary key, random, the `answerId` |
| `workspace_id` | UUID | `NOT NULL` |
| `feature` | VARCHAR(32) | `CHECK (feature IN ('suggested_fix','ai_checklist'))`, the tags of `AiFeature` |
| `model` | VARCHAR(255) | `NOT NULL`, the name that the gateway already returns. Without a key it names the offline model |
| `outcome` | VARCHAR(16) | `NOT NULL DEFAULT 'SHOWN'`, `CHECK (outcome IN ('SHOWN','ACCEPTED','CHANGED','REJECTED'))` |
| `shown_at` | TIMESTAMPTZ | `NOT NULL`, indexed for the daily deletion |
| `reported_at` | TIMESTAMPTZ | `CHECK ((outcome = 'SHOWN') = (reported_at IS NULL))` |

No user, task or failure ID. The random ID goes only to the person who asked, so it is enough to accept a report from a
member of the workspace.

**Numbers.** The highest number is V73 on `origin/develop` and V78 on `integration/T-085-night2`, `feature/T-085-w6-erasure`
(#204) and `feature/T-085-ui-audit-readable`. No other branch is higher (checked on 29 December). Each table needs two scripts
with the next free numbers: one in `backend/app`, one in the owner's `backend/service-*`. The merge that comes second
takes new numbers. Existing scripts stay as they are.

**H2.** The application tests of the monolith run on H2 without Flyway.
- GitCI: the handler for deleted accounts returns at once when `CiClusterDatabase.postgres()` is false. Otherwise every
  H2 test that deletes an account fails on the missing table.
- AI: add a JPA entity as for `ai_task_completions`, so that H2 creates the table. Read and write with `JdbcTemplate`.

## 3. Endpoints

### 3.1 Memory (GitCI)

Base: `/api/v1/gitci/workspaces/{workspaceId}`. The workspace in the path is needed: `GitCiOwnerAccess` gives the role only
for such paths.

| Method and path | Who | Success |
|---|---|---|
| `GET /failures/{failureId}/resolution` | Member | 200, see below |
| `PUT /failures/{failureId}/resolution` `{summary, version?}` | Member. Replace: author, owner, admin | 200, the text |
| `POST /failures/{failureId}/resolution/approval` `{version}` | Owner, admin | 200, the text |
| `DELETE /failures/{failureId}/resolution?version=` | Waiting: author, owner, admin. Approved: owner, admin | 204 |
| `GET /failure-resolutions` (slice 3) | Owner, admin | 200 `{enabled, items, hasMore}` |

```json
{ "enabled": true, "grouped": true, "canApprove": false,
  "own": null,
  "similar": [{ "failureId": "…", "summary": "…", "status": "APPROVED", "version": 1,
    "confirmedBy": "…", "confirmedAt": "…", "approvedBy": "…", "approvedAt": "…",
    "source": { "repositoryName": "org/api", "runId": "5001", "runAttempt": 1, "commitSha": "…",
                "url": "…", "occurredAt": "…", "taskId": "…" } }] }
```

- `own` has the same shape as an item of `similar`. With the flag off the answer is `{"enabled": false}` with empty values.
- `source` is joined from the run and its repository. `taskId` is any one task of `ci_failed_task_links`, or null.
- Names are not part of the answer, because GitCI has none. The web UI takes them from the member list and shows "former
  member" when it finds none.
- A version is checked before the right to change the text, so whoever acts on an old view gets 409 and loads it again. This
  includes a version for a text that is gone. `DELETE` without a version is 409 while a text exists.
- An author who is neither owner nor admin and withdraws their approved text gets 403 `WORKSPACE_ADMIN_REQUIRED`.
- Broken JSON and malformed IDs answer 400 `INVALID_REQUEST`, as on the other GitCI routes.
- Repeating the current `PENDING` text of the same author returns 200 without a new version. Approving an approved text with
  its current version returns 200 as well. An approval gives the text a new, higher version.

| Status | Code | When |
|---|---|---|
| 400 | `VALIDATION_FAILED` | Text or version unusable |
| 401 | `AUTHENTICATION_REQUIRED` | No session |
| 403 | `CI_RESOLUTION_NOT_YOURS` | Neither author nor owner or admin |
| 403 | `WORKSPACE_ADMIN_REQUIRED` | Approval or list without the role. Its message must stop naming the outbox |
| 404 | `WORKSPACE_NOT_FOUND`, `CI_FAILURE_NOT_FOUND` | Outsider, foreign or unknown failure, nothing to approve |
| 404 | `CI_RESOLUTIONS_DISABLED` | Write while the flag is off |
| 409 | `CI_FAILURE_NOT_GROUPED`, `CI_RESOLUTION_CHANGED`, `CI_RESOLUTION_APPROVED` | See the spec |
| 429 | `RATE_LIMIT_EXCEEDED` | With `Retry-After` |
| 503 | `SERVICE_UNAVAILABLE` | Database, Auth or time budget |

Order of a write: user, limit per user, role from Auth, limit per workspace, flag, input, then one transaction:
`WorkspaceWriteFence.require`, `SELECT … FOR UPDATE` of the failure in this workspace, version check, write. Auth is
asked before the transaction, never inside it. `CiFailureClusterController` and `CiFailureClusterStore.submit` are the
pattern. Reads use the shared limit of 120 per minute, writes 20 per user and 60 per workspace per minute, as for grouping.
Add the new controller and its read method to `GitCiRestConfiguration` (`@Import` and `gitCiReadDeadline`).

### 3.2 Outcome (AI)

`PUT /api/v1/ai/workspaces/{workspaceId}/answers/{answerId}/outcome` with `{"outcome": "ACCEPTED"}`, for a member, 204.
Errors: 400 `AI_OUTCOME_INVALID`, 401, 403 `WORKSPACE_ACCESS_DENIED`, 404 `AI_ANSWER_NOT_FOUND` (unknown, foreign, expired
or flag off), 429 `AI_RATE_LIMITED`, 503. It has its own limiter with 30 per user and minute, never the AI quota.

`SuggestedFix` and `AiChecklistProposal` get an optional last component `answerId`, with a second constructor so that
existing callers compile. The services store the row after the output is validated. It is one insert with a statement
timeout of 1 s. Any error is counted and the answer goes out without the ID.

"Shown" means that the server gave the answer to a request. A closed tab still counts. A suggestion that the browser takes
from its cache is not counted again.

### 3.3 Route matrix of the gateway

All rows are `Required`. The flag decides inside the service, so a closed feature answers in a defined way.

| After | Rows added | Total | Required | Per owner |
|---|---:|---:|---:|---|
| Today | | 197 | 191 | GitCI 18, AI 7 |
| Slice 1 | 4 | 201 | 195 | GitCI 22 |
| Slice 2 | 1 | 202 | 196 | AI 8 |
| Slice 3 | 1 | 203 | 197 | GitCI 23 |

Change together: `AppendixDRouteMatrix` with its `EXPECTED_*` values, Appendix D of the T-085 design with the counts in its
text, and the counts in `AppendixDMatrixCoverageTest`. The gateway needs no other change.

## 4. Events

No new `DevFlowEvent`. Existing ones that touch the new data:

| Event or call | Pattern | Effect |
|---|---|---|
| `task.references_removed` (Board to GitCI) | Outbox in the split, same transaction in the monolith | The existing consumer deletes `ci_failed_task_links`. The source then has no task. Second delivery: no effect |
| `workspace.erasure_requested`, `workspace.deleted` | Same transaction, monolith only | Deleting repositories deletes the texts. AI deletes its records |
| `user.account_deleted` | Same transaction (`MANDATORY`), monolith only | New GitCI listener sets the user columns to null |
| `ErasureCalls` of Auth | Signed private call, two passes, split only | See section 5 |

If a later version puts the text into AI, it needs an outbox event then. Nothing here prepares for it.

## 5. Deletion

| What is deleted | Memory (GitCI) | AI records |
|---|---|---|
| Workspace | Gone with `repositories → ci_pipelines → ci_failures`. `GitCiWorkspaceErasure` needs no new line, the contract test proves it | Add the table to `TABLES` of `AiWorkspaceErasure`, and to the workspace cleanup of the monolith |
| Account | `confirmed_by` and `approved_by` become null, the text stays | Nothing to do, no user is stored |
| Task or board | Link in the source disappears, text stays | Nothing to do |
| Repository disconnected | Stays, as commits and runs do. Reconnecting shows it again | Nothing to do |
| Failure or run | Gone by the foreign key | Nothing to do |

**Accounts in the split.** Auth erases accounts today in Board and Notification only. GitCI must join:
1. `GitCiRuntime.erasers` gets a `USER` entry with one `UPDATE` per column.
2. `ErasureJobs.USER_PARTICIPANTS` gets `"gitci"`. The check in `split_erasure_steps` already allows it.
3. `ScopedReads` lets GitCI ask Auth whether an account still exists, as Board and Notification may. Without it GitCI refuses
   every erasure of an account, because it cannot confirm the deletion.
4. `ErasureContract` then runs its account tests for GitCI by itself.

Start GitCI before Auth when upgrading. An older GitCI answers 400 for an account, and Auth repeats the call until it is
served. A confirmation that commits after the first pass is caught by the second one, at least three minutes later.

The text may name a person if somebody types a name. The hint below the field asks to leave names and secrets out.

## 6. When something is down

| Down | Memory card | AI outcome |
|---|---|---|
| AI, or no AI key | Works fully | No suggestion, so nothing to report. Without a key the offline answer is recorded with its model name |
| GitCI | 503. Error with a retry in the card only, a typed text stays in the field | Works. The suggested fix itself needs GitCI and answers 503, as today |
| Auth | 503, nothing written | 503, nothing written |
| Board | Endpoints work, but the page and the dialog need Board to open | Same |
| RabbitMQ | Works. The link to a deleted task disappears later | Works |

## 7. Security, limits and observability

- Text cleaning: make the redaction of `CiLogSanitizer` a package-private static method and use it. `CiResolutionText` adds
  rules for what only people write: Markdown around a name or value, "Mật khẩu:", webhook addresses of Slack and Discord.
  With Markdown or in Vietnamese a value counts only with a digit or a symbol, so that sentences stay whole; a password of
  letters alone stays there, and the hint and the approving admin are the guard.
  They run inside the same order and not on logs, because a log cleaned in another way would change the group of a failure.
  Strip and count characters after cleaning. The answer shows the stored text, so the author sees what was removed.
- Access: role from Auth on each request, workspace and failure in one SQL condition, 404 for anything foreign.
- The text never goes to a model or to MCP, so a planted instruction reaches people only. React renders it as text, without links.
- Logs hold IDs and codes only. Counters: `devflow.gitci.resolutions{action,result}` and
  `devflow.ai.answer_outcomes{feature,outcome}`, with `outcome="lost"` for a failed insert.
- No external call is added, so there is no new timeout, retry or circuit breaker beyond the database and request budgets.

**Flags**, both false by default, read at startup with `@Value("${…:false}")`:

| Property | Environment variable | Service |
|---|---|---|
| `devflow.gitci.resolutions.enabled` | `DEVFLOW_GITCI_RESOLUTIONS_ENABLED` | GitCI |
| `devflow.ai.outcomes.enabled` | `DEVFLOW_AI_OUTCOMES_ENABLED` | AI |

`compose.split.yml` passes them on with the default `false`. `verify_stack.py` refuses unknown variables, so each needs a
line there and a case in `test_stack.py`: right service only, `true` or `false` only. Rollback is the flag. Data stays and
erasure goes on. `DEVFLOW_CI_MEMORY=true` turns both on for the demo stack.

## 8. Screens

New `frontend/src/components/ciAnalysis/CiResolutionCard.tsx`, made of `taskPanelClass`, `df-tool`, the icons and spinner of its
neighbours. It follows "Lịch sử CI và bản sửa" of the prototype (`docs/component-gallery/src/sections/Triage.tsx`): a card per
entry with person and time. Texts go to `i18n/areas/ciAnalysis.*` in both languages.

```text
+ Lỗi này đã từng được sửa thế nào ----------------+
| Đặt Java 21 trong setup-java của workflow.       |
| Một người đã xác nhận · Nguyễn A · 27/12         |
| Duyệt: Trần B · org/api · CI #5001 · a1b2c3d     |
| [Xem công việc]                       [Thu hồi]  |
+ Cách sửa của lỗi này ----------------------------+
| [ textarea, 1.000 ký tự ]                        |
| Không ghi mật khẩu, token hay tên người.         |
| [Lưu cách sửa]                                   |
|   sau khi lưu: Chờ duyệt   [Sửa] [Duyệt] [Xoá]   |
+--------------------------------------------------+
```

- **Page.** In `CiTaskDetail.tsx`, at the comment that keeps the place, below the AI part.
- **Task dialog.** In `TaskDetailModal.tsx`, below `TaskAiFixSection`.
- `FailedCiState` in `TaskGitActivitySection.tsx` gets `failureId`: that of the first failed run in the answer that has one. Both
  places already receive this state, so no run is read twice.
- Nothing appears while the first read runs, with the flag off, without a failed run or without a `failureId`. A failure without
  a group shows one line that says why no text can be saved.
- The run list holds the latest attempt of each run, newest commit first. A run that passed on a second attempt is no longer a
  failure there, so no text can be saved for it. That is intended: running again is not a fix.
- An archived card or board shows texts without actions. The task dialog and the page "Phân tích AI"
  ask before they drop a changed text (close, another task, Back, a link, reload), as for a comment draft.
- The card says "same failure group", never "same cause", and shows the date, because an old fix may no longer apply.
- When confirmer and approver are the same person, the card says so.
- Slice 2 adds "Đã dùng", "Đã sửa rồi dùng" and "Không đúng" below the suggested fix in `TaskAiFixSection.tsx`. The checklist reports by
  itself after its items are saved. Without an `answerId` nothing appears.
- Slice 3 adds a card "Cách sửa chờ duyệt" to the list of `BoardCiAnalysisPage.tsx`, for owners and admins.

## 9. Cut, and why

| Cut from the drafts | Reason |
|---|---|
| Stored text in the prompt of the suggested fix | A poisoned text would steer the model, and it cannot be tested well before the freeze. The card shows the text beside the suggestion |
| Automatic proof that CI recovered, `ci.failure_recovered` | GitCI stores no workflow identity, so a green run may belong to another workflow. A person confirms instead |
| Ranking, decay, vector search over texts | The group already answers "similar". Three latest texts need no score |
| Expiry after 90 days, `DISABLED`, `EXPIRED`, evidence table | The date is visible and an admin can withdraw. Can be added without a change of the data |
| Matching across repositories | Groups belong to one repository. Another repository often needs another fix |
| Prompt version, tokens, attempts, items, fingerprints, reason codes | Not needed to know what became of an answer |
| Outcomes for board drafts, task breakdown, summaries and chat | Each needs its own rule for "accepted". Two features show the idea |
| Proof by Board that an item was created | Needs a new event across services. The report of the browser is named as such |
| Risk observations, calibration, replay, dashboards (T-ZZZ) | Needs weeks of data. The two tables keep what a later study can start with |

## 10. Risks

- **Few repeated failures in the demo.** The scenario in `tasks.md` creates them with signed local webhooks.
- **Grouping can be wrong.** In the split it compares the normalized stack only. In the monolith with embeddings it is looser.
  An admin can withdraw a text, and the source is always visible.
- **Freeze on 1 January.** Slice 3 goes first, then slice 2. Slice 1 without the flag changes nothing that a user sees.
- **#204 must merge first.** The erasure code that this change extends is only there.

## 11. Decisions for the owner

| # | Question | Recommendation |
|---|---|---|
| 1 | May an owner or admin approve their own text? | Yes. Many workspaces have one admin. The card says that both are the same person |
| 2 | The table and endpoints go into GitCI, Xuan Le's module. Is that fine? | Yes. Tell Xuan before the merge. In AI it would need a new event and a second cleanup |
| 3 | After an account is deleted, does its text stay without the name? | Yes, as with comments. The text belongs to the team and was cleaned |
| 4 | Is it enough for the defence to show the text beside the AI suggestion, not to give it to the AI? | Yes. Say it openly: DevFlow remembers, people decide |
| 5 | Do texts stay until somebody withdraws them, without expiry? | Yes for now. Decide on a period with real data after the defence |

The coding can start with these recommendations. Only a "no" to 2 changes the structure.
