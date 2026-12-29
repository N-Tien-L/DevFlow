# Tasks

Tests come first in each group. Groups 1 to 4 can be merged one by one.

## 1. Time zone and overdue by time

- [x] 1.1 Write failing tests in `ProjectSnapshotBuilderTest`: due `2026-12-29T23:14Z` gives 30 December in `Asia/Ho_Chi_Minh`; due earlier today is overdue; due later today is not; without `dueAt` the comparison by day still works. Verify: they fail for the expected reason
- [x] 1.2 Write failing API tests: optional `timeZone` on `POST /api/v1/ai/project-query`; unknown and overlong zones give `400 INVALID_TIME_ZONE` with no model call and no used AI request; the chat sends an `ERROR` frame with the same code. Verify: they fail
- [x] 1.3 Add `TaskPlanning` and `TaskSprint` to `board-api` and fill `dueAt` in `BoardService`, keeping the existing constructors. Verify: `./gradlew :board-impl:test` passes and no other module had to change
- [x] 1.4 Make `AiOwnerReads` and `AiMcpReads` ignore unknown fields of owner answers, then send `dueAt` in `ai-tasks`. Verify: a split test reads an answer with an extra field and one without `dueAt`
- [x] 1.5 Pass the zone through the request records, `AiServiceApi`, `ChatStreamService` and `ProjectQueryService`; add `devflow.ai.default-time-zone`, also in `compose.split.yml`; use the default in both MCP tools. Verify: 1.1 and 1.2 pass, and a test shows the same due date from both MCP tools
- [x] 1.6 Forward `timeZone` in the gateway and send it from `ChatPanel`. Verify: `GatewayChatIntegrationTest` and `ChatPanel.test.tsx` check the field

## 2. Keys, sprints, points and completion dates

- [x] 2.1 Write failing Board tests on PostgreSQL for both runtimes: key, points, sprint, completion date of a task that was reopened and finished again, no completion date for an open task, tasks of another workspace absent, and a constant number of queries for 1 and 50 tasks. Verify: they fail
- [x] 2.2 Fill the fields in `BoardService` and `AiTaskReads`. Verify: 2.1 passes, and one shared fixture gives the same values in both runtimes
- [x] 2.3 Write failing snapshot tests: counts and points per sprint over all tasks, two active sprints, no active sprint, at most six sprints, open points per person, `doneThisWeek` at the week's edges in the zone, absent fields for missing facts, a sprint name with instructions, and the character budget. Verify: they fail
- [x] 2.4 Extend `ProjectSnapshot`, the builder with its length accounting, and `DeterministicProjectQueryResponder`. Verify: 2.3 passes and the existing budget tests still pass
- [x] 2.5 Add the ranking signals for task key, current sprint and completed this week, tests first. Verify: `T-185` of 200 tasks is listed when the question names it
- [x] 2.6 Extend the system prompt and the fields in the MCP description. Verify: prompt tests pass and the prompt stays within 16,000 characters with a full data block

## 3. Phrasings

- [x] 3.1 Add the 36 labelled audit messages and all messages of the spec to `ChatIntentClassifierTest`, with and without accents. Verify: the known gaps fail (16 of 36 right today)
- [x] 3.2 Extend the patterns. Verify: at least 28 of 36 are right, no question about existing work becomes a breakdown, all messages of the spec and all older tests pass, and a 2,000-character message is classified in under 50 ms

## 4. Previous turns

- [x] 4.1 Write failing frontend tests: up to three finished turns are sent; failed, stopped and running turns are not; reset clears them; the body stays within 7,500 bytes and the current question whole; a proposal sends its titles. Verify: they fail
- [x] 4.2 Write failing backend tests: limits by cutting, malformed turns, absent `history`, switched off, breakdown ignores it, a forged turn stays inside its block, a quote found only in a previous turn is rejected, and no text of a turn in the logs. Verify: they fail
- [x] 4.3 Add `ChatTurn` and `history`, the `CONVERSATION` block in the question, repair and NLI prompts, the ranking input, the switch and the counter. Verify: 4.2 passes and the `BLOCKS` tests pass unchanged
- [x] 4.4 Build the turns in `ChatPanel` and correct the comment on history in `types/chat.ts`. Verify: 4.1 passes
- [x] 4.5 Forward `history` in the gateway without raising the frame limit. Verify: `GatewayChatIntegrationTest` covers a forwarded history and a refused oversized frame

## 5. Verification

- [x] 5.1 Run `./gradlew check` in `backend/`, `npm run lint && npm test && npm run build` in `frontend/`, `scripts/split/check.sh`, and `openspec validate chat-sprint-and-follow-up-answers --strict`. Verify: all exit with 0
- [x] 5.2 Ask the 22 audit questions on the split stack through the chat, three times each, and compare with SQL, using the accounts `minhanh`, `quocbao` and `thuha`. Verify: every question on sprint, key, points, due date, overdue and completed work is right in all runs, nothing that was right before is wrong, and median time and tokens are recorded
- [x] 5.3 Check live: a follow-up about another person, "liệt kê cụ thể ra", a forged turn, a question after switching the board, a board with more than 100 tasks, and "Phân task…" up to a created task in a temporary workspace that is deleted afterwards. Verify: results are in the PR
- [x] 5.4 Get a security review of the diff (untrusted turns, logs, workspace scope). Verify: no open blocking finding
- [ ] 5.5 Update `docs/features/AI_VI.md`, the audit report's list and the Product Registry records for the chat. Verify: the Registry's `validate.mjs` passes
- [x] 5.6 Open the PR against `develop` with the results of 5.1 to 5.4. Verify: `CI Gate` is green

Results of 29 and 30 December 2026:

- 5.2: 22 questions, three rounds, 66 answers. Sprint, key, points, due date, overdue and completed work were right in every round, and no earlier right answer became wrong. Median 3.2 s, p95 6.0 s, about 3,030 input and 153 output tokens per question (before: 2.97 s, 5.64 s, 2,257 input tokens).
- 5.2, still without an answer: open pull requests and task descriptions, which are not in the snapshot. The comparison of two sprints was refused twice and answered correctly once.
- 5.3: all cases passed. The board had 115 tasks in two active sprints. The temporary workspace is deleted.
- 5.5 stays open: the records and the Vietnamese notes are updated, but `validate.mjs` reports the same seven errors as on `develop` before this change.

## Workflow follow-up

- Archive `t-082-qa-grounding-spotlighting-chat-routing` before this change.
