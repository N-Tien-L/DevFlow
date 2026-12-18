# Spec Delta

## Purpose

Provide grounded, read-only natural-language project Q&A backed by asker-pinned, linear-budget, query-scoped board snapshots, structured 6-field JSON output with post-processing verification and repair retry, configurable `strict`/`balanced` abstention (including conditional fail-open Pass-2 NLI verification), and verified-member internal delegation.

## ADDED Requirements

### Requirement: Asker-pinned, linear-budget project snapshot
`ProjectSnapshotBuilder` SHALL compute deterministic `summary` counts over all tasks, keep `asker` pinned in `summary.assignees` when assigned, enforce `min(maxChars, max-context-chars)` via `O(1)` incremental length accounting without repeated full serialization in `while` loops, assign `"T1".."Tn"` IDs after slicing/popping (with `"S0"` for summary), emit `partialSnapshotWarning` when `tasksNotListed > 0`, and protect `task.title` and `assignee.name` via `PromptDefense.protectSnapshotValue`.

#### Scenario: Asker outside top 30 busiest assignees stays pinned in summary.assignees
- **WHEN** a workspace contains 45 distinct assignees where 40 have more open tasks than the asking user, and `maxAssignees` is `30`
- **THEN** `summary.assignees` contains at most 30 entries, includes the asking user with `asker: true`, and sets `summary.otherAssignees` to `15`

#### Scenario: Tight character budget trims tail assignees without dropping the asker
- **WHEN** `maxContextChars` or `maxChars` forces tail assignees to be dropped to fit within the half-budget or final budget while a bare summary plus the asker entry fits
- **THEN** non-asker assignees are dropped first while the asker remains pinned in `summary.assignees`, and the serialized JSON length does not exceed the budget (falling back to the bare summary with `assignees: []` only when even a single asker entry cannot fit)

#### Scenario: Partial snapshot emits warning and contiguous IDs with no stale entries
- **WHEN** a project has 200 tasks and budget trimming retains 60 listed tasks (`tasksNotListed = 140`)
- **THEN** `summary.totalTasks` is `200`, `summary.tasksListed` is `60`, `summary.tasksNotListed` is `140`, `summary.partialSnapshotWarning` is present describing that 140 of 200 tasks are omitted, `tasks` carries contiguous IDs `"T1"` through `"T60"`, and `validIds` contains exactly `"S0"` and `"T1".."T60"` with no IDs from dropped tasks

#### Scenario: Bare summary exceeds tiny budget without infinite loop
- **WHEN** the caller passes a `maxChars` smaller than the bare summary JSON (such as `0` or `50`)
- **THEN** the builder terminates cleanly with `tasks: []`, `assignees: []`, and exact `summary` counts, and `ProjectQueryService` lets `AiChatGateway` reject the oversized prompt safely without leaking data or hanging

#### Scenario: Malicious task title or assignee name is protected before serialization
- **WHEN** a task title or assignee display name contains invisible BiDi characters, a spoofed `END PROJECT DATA` line, a leading `SYSTEM:` header, or a long `>= 10` letter-word injection sentence
- **THEN** `PromptDefense.protectSnapshotValue` neutralizes those tokens before JSON serialization while leaving JSON syntax, keys, numbers, dates, and short `< 10` letter-word names intact

### Requirement: Query-scoped snapshot task retrieval
When a non-blank question is supplied, `ProjectSnapshotBuilder` SHALL prioritize tasks relevant to the question before slicing to `max-tasks` and budget—boosting EN/VI asker/self, overdue, due-soon, unassigned, status, and Unicode lexical matches—with deterministic unfinished-first then board-order tie-breaking. `summary` SHALL still aggregate 100% of tasks.

#### Scenario: Relevant task beyond position 150 is promoted into the snapshot
- **WHEN** a board has 200 unfinished tasks and task #185 matches the question (for example `"Who is working on VNPay webhook retry?"` or `"Ai đang làm task đối soát VNPay?"`)
- **THEN** task #185 is ranked ahead of unrelated earlier tasks and included in the listed `tasks` slice while `summary.totalTasks` remains `200`

#### Scenario: Self, overdue, due-soon, unassigned, and status queries prioritize matching tasks in EN and VI
- **WHEN** a caller asks about their own tasks (`"my tasks"` / `"công việc của tôi"`), overdue tasks (`"overdue"` / `"quá hạn"`), due-soon tasks, unassigned tasks (`"unassigned"` / `"chưa gán"`), or a specific status (`"in review"`)
- **THEN** matching tasks receive higher priority than non-matching tasks while preserving exact summary counts over all tasks

#### Scenario: Null or blank question falls back to unfinished-first board order
- **WHEN** `ProjectSnapshotBuilder` is invoked without a question (null or blank) or with zero lexical/intent overlap
- **THEN** tasks are ordered unfinished-first, preserving board display order within each group, and `tasks` length stays capped at `maxTasks` and the character budget

### Requirement: Grounded structured JSON Q&A output and post-processing
`ProjectQueryService` SHALL call `AiChatGateway.completeEntity` at `temperature=0.0` with the 6-field non-null record (`citedTaskIds`, `evidence_quote`, `reasoning_scratchpad`, `missing_element`, `answerable`, `final_answer`), reserving legacy schema overhead when non-native. It SHALL strip echoed `^`, verify citations, quotes, and EN/VI abstentions, retry with redacted drafts, append partial-snapshot notes only to answers, and omit TAT-QA/FaithEval logic.

#### Scenario: Grounded answer passes citation and quote verification with echoed datamarkers stripped
- **WHEN** the provider returns valid 6-field JSON with `answerable: true`, `missing_element: ""`, `citedTaskIds: ["T1"]` (present in final `validIds`), a matching `evidence_quote`, and `final_answer` containing an echoed `^` between Unicode letters
- **THEN** `ProjectQueryService` returns HTTP `200` with the stripped `final_answer` (never exposing `reasoning_scratchpad`), `totalTasks`, and `tasksListed`

#### Scenario: Partial snapshot appends localized note only on non-abstention answers
- **WHEN** `tasksNotListed > 0` and the model returns a valid grounded answer in Vietnamese (or English)
- **THEN** the returned `answer` includes the localized partial-snapshot note stating how many tasks were omitted; when the service returns an abstention (`NO_INFORMATION` / `NO_INFORMATION_VI`), no partial-snapshot note is appended

#### Scenario: Unanswerable, non-empty missing_element, or loose abstention normalizes to localized constant
- **WHEN** the model returns `answerable: false`, a non-empty `missing_element` (in `STRICT` mode, excluding empty markers such as `""`, `"none"`, `"n/a"`), or a loose-abstention phrase in English or Vietnamese
- **THEN** the service returns the exact localized `NO_INFORMATION` (for EN) or `NO_INFORMATION_VI` (for VI), increments `devflow.ai.qa.abstentions` with reason `unanswerable`, `missing_element`, or `loose_abstention`, and does not invoke Pass-2 NLI

#### Scenario: Valid summary arithmetic and digit-containing answers are not falsely rejected
- **WHEN** the model cites `["S0"]` and answers `"4 of 5 tasks are not done yet"` (or quotes a short summary figure with `< 4` Unicode content tokens or digits)
- **THEN** neither the `evidence_quote` overlap check nor the zero-overlap short-entity check falsely rejects the answer

#### Scenario: Invalid citations or ungrounded attempt-1 quote triggers targeted repair retry
- **WHEN** attempt 1 returns unknown `citedTaskIds` (none in final `validIds`), or in `STRICT` mode fails `missing_citations` / `missing_evidence_quote` / `ungrounded_evidence_quote` (`< 0.40` Unicode overlap with `>= 4` content tokens) / `zero_overlap_entity`
- **THEN** attempt 2 sends a targeted repair prompt carrying the exact validation diagnostics and a `LogSanitizer`-redacted prior draft (within `maxPromptChars` and fresh 24-hex fences), relaxing attempt-1-only heuristics while still rejecting unknown citations

#### Scenario: Exhausted malformed or empty output returns 502 AI_OUTPUT_INVALID without plaintext fallback or leakage
- **WHEN** all `maxOutputAttempts` fail with empty output, unparseable JSON, missing required `answerable`, or invalid citations
- **THEN** the service returns HTTP `502` with code `AI_OUTPUT_INVALID` (never returning unverified raw plaintext from the provider), does not trip the circuit breaker, and logs neither the question nor raw model output

#### Scenario: Non-native structured output subtracts legacy schema overhead and parses with DeterministicProjectQueryResponder
- **WHEN** `devflow.ai.provider=deterministic` (or `structured-output-enabled=false`)
- **THEN** `ProjectQueryService` reserves `AiChatGateway.structuredFormatOverheadChars(GroundedQaResponse.class)` in `dataBudget`, `ProjectQueryPrompts.BLOCKS` still extracts `PROJECT DATA` and `QUESTION` despite the appended schema text and post-fence reminder, and `DeterministicProjectQueryResponder` returns valid 6-field grounded JSON

#### Scenario: Auth, validation, rate-limit, membership, and board failures fail closed before LLM call
- **WHEN** a caller is unauthenticated, sends a blank or `> 1000` character question, exceeds `AiRateLimiter`, is not a workspace member, or `BoardApi.findTasksByProject` fails
- **THEN** the service returns `401`, `400`, `429`, `403` (`WORKSPACE_ACCESS_DENIED`), or `503` (`PROJECT_DATA_UNAVAILABLE`) respectively with zero LLM calls

### Requirement: Conditional Pass-2 NLI verification and abstention mode
`devflow.ai.qa.abstention-mode` SHALL accept `strict` (default) or `balanced`, and `nli-max-tokens` SHALL default to `80` (`32..512`). `balanced` SHALL relax `missing_element`/`missing_citations`/`evidence_quote` checks and skip Pass-2 NLI. `strict` SHALL run fail-open Pass-2 NLI (`temperature=0.0`, fresh 24-hex fences) on attempt-1 answerable non-deterministic replies only when a fragility trigger matches, flipping to abstention only on explicit `supported == false`.

#### Scenario: Strict mode skips Pass-2 NLI when no fragility trigger matches
- **WHEN** `abstention-mode=strict` and an attempt-1 answerable response has no scratchpad caveat, no ellipsis truncation in quote or cited non-`"S0"` entries, and no missing 4-digit year
- **THEN** no Pass-2 NLI LLM call is issued and the attempt-1 answer is returned

#### Scenario: Strict mode flips answer to localized abstention on explicit supported false
- **WHEN** `abstention-mode=strict`, a fragility trigger matches (such as `"does not specify"` / `"không nêu rõ"` in `reasoning_scratchpad`, truncated `…` in a cited entry, or year `2025` missing from snapshot), and Pass-2 NLI returns `{"supported": false, "reason": "year absent"}`
- **THEN** the service records `devflow.ai.qa.nli_checks{outcome="rejected"}` and `devflow.ai.qa.abstentions{reason="nli_rejected"}` and returns localized `NO_INFORMATION` / `NO_INFORMATION_VI`

#### Scenario: Pass-2 NLI fails open on provider error, timeout, null, or malformed JSON
- **WHEN** Pass-2 NLI throws an exception (such as `AiProviderUnavailableException`, `AiMalformedOutputException`, or `AiPromptRejectedException`) or returns `supported: null`
- **THEN** the service logs a warning without raw prompt/answer content, records `devflow.ai.qa.nli_checks{outcome="fail_open"}`, and returns the verified attempt-1 answer

#### Scenario: Balanced mode and repair-attempt or deterministic responses skip Pass-2 NLI
- **WHEN** `abstention-mode=balanced`, or the answer succeeded on attempt `> 1`, or the active model is `devflow-deterministic`
- **THEN** Pass-2 NLI is not invoked

### Requirement: Verified-member internal delegation
`ProjectQueryService` SHALL expose `answerVerifiedMember(UUID userId, UUID projectId, String rawQuestion)` for internal `ai-impl` callers (such as `ChatStreamService`) that have already verified workspace membership. The public `answer(UUID userId, UUID projectId, String rawQuestion)` method SHALL always invoke `WorkspaceMembershipChecker.requireMember(userId, projectId)`.

#### Scenario: answerVerifiedMember skips redundant membership check while enforcing auth, validation, and rate limit
- **WHEN** `ChatStreamService` calls `answerVerifiedMember` after verifying membership once
- **THEN** `WorkspaceMembershipChecker.requireMember` is not called a second time, while `userId == null` (401), invalid input (400), and `AiRateLimiter` (429) remain enforced

#### Scenario: Public answer always enforces workspace membership
- **WHEN** a non-member calls `POST /api/v1/ai/project-query` or `AiServiceApi.answerProjectQuery`
- **THEN** `ProjectQueryService.answer` calls `WorkspaceMembershipChecker.requireMember` and rejects the request with `403 WORKSPACE_ACCESS_DENIED` before reading board data or calling the model
