# Tasks

Three slices. Slices 1 and 2 can be built at the same time. Slice 3 starts when slice 1 is merged.

| Slice | Useful alone | Drop order |
|---|---|---|
| 1. How a failure was solved: GitCI, Auth, page and dialog | Yes. It is the demo | Never |
| 2. What became of an AI answer: AI and `TaskAiFixSection` | Yes. It does not use slice 1 | Second |
| 3. List of waiting texts on the page | Yes, on top of slice 1. Without it an admin approves in the task | First |

Each slice has its own branch from `integration/T-085-night2`, or from `develop` once #204 is merged, and its own PR.

**Files.** The slices own different files:

- Slice 1: `gitci-api`, `gitci-impl`, `service-gitci`, `ErasureJobs` and its tests in `service-auth`; in the web UI `ciAnalysis/`,
  `TaskGitActivitySection`, `TaskDetailModal`, `gitciApi.ts`, `types/gitci.ts`, `i18n/areas/ciAnalysis.*`; the demo script.
- Slice 2: `ai-api`, `ai-impl`, `service-ai`; in the web UI `TaskAiFixSection`, `aiApi.ts`, `types/ai.ts` and the `taskAiFix.*` texts in
  `messages.*.ts`.
- Shared: `AppendixDRouteMatrix`, `AppendixDMatrixCoverageTest`, Appendix D of the T-085 design, `compose.split.yml`,
  `verify_stack.py`, `test_stack.py`, `docs/SPLIT_STACK_LIMITATIONS.md` and `docs/DATABASE_DESIGN*.md`. Each slice changes them only in its last commit.
  Who merges second takes the other version first, then adds its own lines, counts and migration numbers.

## 1. Slice 1: how a failure was solved

Tests first:

- [ ] 1.1 `CiFailureResolutionIntegrationTest` in `app` (PostgreSQL): confirm, correct, repeat, conflict, approve, withdraw, group lookup with the limit of three, waiting texts hidden, two workspaces with the same hash, roles, flag off, 429
- [ ] 1.2 Unit test of the cleaning: GitHub token, password assignment, private key, email, signed URL, control characters, a text of nothing but secrets
- [ ] 1.3 `GitCiSplitHttpIntegrationTest`: success, no session, outsider, foreign workspace, role, version conflict, Auth unavailable, with no row left behind
- [ ] 1.4 `GitCiErasureTest`: the workspace removes texts, the account removes both user IDs, a late write goes with the second pass. `ErasureJobsTest` and the Auth HTTP test: GitCI takes part in the erasure of accounts. This is a change of specified behaviour, so name it in the PR
- [ ] 1.5 Monolith: account deletion clears the IDs on PostgreSQL and still passes on H2. Task deletion twice leaves the text without a task

Backend:

- [ ] 1.6 Two migrations with the next free numbers (`app`, `service-gitci`), after a new check of all open branches
- [ ] 1.7 Store, service and controller in `gitci-impl` in the order of design 3.1. Records in `gitci-api`. Share the redaction of `CiLogSanitizer`
- [ ] 1.8 `GitCiRestConfiguration`: import and read deadline. Flag in `compose.split.yml`, `verify_stack.py` and `test_stack.py`
- [ ] 1.9 Account erasure: listener in the monolith, `USER` in `GitCiRuntime.erasers`, `gitci` in `USER_PARTICIPANTS`

Web UI:

- [ ] 1.10 Vitest: flag off, no failure, no group, similar text with its source, former member, confirm, conflict keeps the text, approve only with the right, withdraw, archived, GitCI error with retry, markup shown as characters
- [ ] 1.11 API functions with checked answers, `failureId` in `FailedCiState`, `CiResolutionCard`, mounted in `CiTaskDetail` and `TaskDetailModal`, texts in Vietnamese and English
- [ ] 1.12 Screenshots of the page and the dialog, light and dark, desktop and phone, beside "Lịch sử CI và bản sửa" of the prototype, for the owner

Finish:

- [ ] 1.13 Route matrix with four rows, `SPLIT_STACK_LIMITATIONS.md` (data kept after an account is deleted, GitCI before Auth), database document, Product Registry record
- [ ] 1.14 Demo scenario of section 4

## 2. Slice 2: what became of an AI answer

Tests first:

- [x] 2.1 `app` tests: an answer has an ID and a row without text, a refused output has none, a failed insert keeps the answer, reports, repeat, unknown value, foreign and expired ID, own limit that spends no AI quota, flag off
- [x] 2.2 `AiTaskFeaturesSplitIntegrationTest` (it has the database and both features): report through HTTP, no session, outsider, Auth unavailable. AI erasure test: the workspace removes the rows
- [x] 2.3 Vitest: choices only with an `answerId`, choice kept after a report, retry after an error, checklist complete, edited, in part, and refused by Board

Implementation:

- [x] 2.4 Two migrations with the next free numbers (`app`, `service-ai`) and the JPA entity for H2
- [x] 2.5 One class that stores, reports and deletes with `JdbcTemplate`. Call it from `SuggestedFixService` and `AiChecklistService` after validation
- [x] 2.6 Controller and limiter, added to `AiRestConfiguration`. It calls no model, so it stays out of `CONTROLLERS` in `AiOwnerConfiguration`
- [x] 2.7 Workspace cleanup in `AiWorkspaceErasure` and in the monolith. Deletion after 90 days in the daily AI purge of both
- [x] 2.8 `answerId` in the types, the three choices below the suggested fix, and the report after the checklist is saved
- [x] 2.9 Route matrix with one row, flag in `compose.split.yml`, `verify_stack.py` and `test_stack.py`, database document

## 3. Slice 3: list of waiting texts (drop first)

- [ ] 3.1 Tests: order, limit of 50 and `hasMore`, member gets 403, other workspace, flag off. Vitest: only owners and admins ask, approve and withdraw from the list
- [ ] 3.2 `GET /failure-resolutions` in the controller of slice 1, with the read deadline
- [ ] 3.3 Card "Cách sửa chờ duyệt" on the list of `BoardCiAnalysisPage`, reusing the entry of `CiResolutionCard`. Route matrix with one row

## 4. Demo without GitHub and without an AI key

- [ ] 4.1 Add `compose.split.local-logs.yml`, which mounts `$SPLIT_SECRETS/logs` read-only at `/run/ci-logs`, and turn it on in `demo.sh` with `DEVFLOW_CI_MEMORY=true`, together with both flags. `verify_stack.py` already allows this mount
- [ ] 4.2 Add `scripts/split/ci_memory_demo.sh` with the commands `first` and `second`, based on `gitci_smoke.sh`. It works on the demo stack only, uses the demo accounts, keeps the webhook secret in `$SPLIT_SECRETS` with mode 0600 and prints no secret

| Step | Who | What | Expected |
|---|---|---|---|
| 1 | Script `first` | Connects a made-up repository through the API, sends a signed ping, a push that names task A and a failed run with a local log that holds a fake password | Task A fails, one group with one failure, no password in the database or the logs |
| 2 | Member | Opens task A on "Phân tích AI" and saves how it was solved, with a fake token in the text | "Chờ duyệt", the token is replaced |
| 3 | Script `second` | Same failure with other line numbers for task B | The group has two failures |
| 4 | Member | Opens task B | No text yet, because it waits for approval |
| 5 | Owner | Opens task A and approves | "Đã duyệt" |
| 6 | Member | Opens task B on the page, then in the task dialog | The text with repository, run, commit, persons and a link to task A |
| 7 | Operator | Stops AI, member reloads task B | The card still works |
| 8 | Owner | Withdraws the text | Task B shows none |
| 9 | Outsider | Calls the read of task B's failure | 404 |

- [ ] 4.3 Run it twice on a fresh demo stack through the stack lock, the second time with the flags off: no card, writes answer 404
- [ ] 4.4 With slice 2: ask for the suggested fix of task B offline, choose "Đã sửa rồi dùng", and show the one row with its model name and without text

## 5. Verification of each slice

- [ ] 5.1 Focused tests while working. Once at the end `./gradlew check` through `gradle.sh`, `npm run lint`, `npm test`, `npm run build` and `openspec validate closed-loop-ci-memory --strict`
- [ ] 5.2 Fresh review of the diff for access, cleaning of the text and erasure
- [ ] 5.3 PR against `develop` with both flags off. The owner decides when the demo stack turns them on
