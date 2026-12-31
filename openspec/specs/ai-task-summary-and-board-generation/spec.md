# ai-task-summary-and-board-generation Specification

## Purpose

Give workspace members a fast, reviewable understanding of a card's discussion and Git/CI history, and a reviewable starting board generated from a project description, without ever persisting AI output unasked.

## Requirements

### Requirement: Access is decided before any content is loaded

Both AI routes SHALL resolve the target workspace from server-side data and require current membership before reading comments, Git activity, or calling the model. To prevent cross-workspace task-ID enumeration, missing tasks, workspace mismatches, and non-member access on `POST /api/v1/ai/tasks/{taskId}/summary` SHALL return the same `403` error shape.

#### Scenario: Non-member or unknown task receives uniform denial
- **WHEN** a caller requests a summary for a `taskId` that does not exist or belongs to a workspace they are not a member of
- **THEN** the service returns `403` (`WORKSPACE_ACCESS_DENIED`) without reading comments or Git records and without calling the model.

#### Scenario: Caller-supplied workspace is verified before task lookup
- **WHEN** a summary request includes an optional `workspaceId` body field that the caller is not a member of, or that does not match the task's real workspace
- **THEN** the service refuses the request with the same `403` (`WORKSPACE_ACCESS_DENIED`) shape and loads nothing from the real workspace.

#### Scenario: Archived task or board is rejected after authorization
- **WHEN** an authorized workspace member requests a summary for a card whose task or parent board is archived (`active = false`)
- **THEN** the service returns `409` (`TASK_ARCHIVED`) without reading comments or Git records and without calling the model; callers who are not members of that workspace still receive the uniform `403` (`WORKSPACE_ACCESS_DENIED`) so archived state is never disclosed to outsiders.

#### Scenario: Missing session and rate limit are distinct
- **WHEN** a request has no valid session or exceeds the AI per-user rate limit
- **THEN** the service returns `401` for the former and `429` with `Retry-After` for the latter without calling the model.

#### Scenario: Draft generation is workspace-scoped
- **WHEN** a caller requests a board draft for a workspace they do not belong to or that does not exist
- **THEN** the service returns `403` (`WORKSPACE_ACCESS_DENIED`) before any model call.

### Requirement: Card summary from thread and Git context

`POST /api/v1/ai/tasks/{taskId}/summary` SHALL accept an optional JSON body (`{ "workspaceId": UUID? }`) and return a structured, editable 4-section summary (`overview`, `decisions`, `openQuestions`, `nextActions`) built from sanitized task fields (title, description, status), a bounded comment thread, and optional linked Git/CI summary, with exact coverage metadata populated by the backend.

#### Scenario: All comments fit within budget
- **WHEN** a member requests a summary for a card whose valid comments fit within both the 200-comment cap and the dynamic prompt character budget
- **THEN** all valid comments are supplied in chronological order (`createdAt ASC, id ASC`), the response contains bounded `overview`, `decisions`, `openQuestions`, and `nextActions`, `includedCommentCount == totalCommentCount`, `truncated == false`, and `selectionStrategy == "ALL"`.

#### Scenario: Long thread is truncated newest-first within gateway prompt budget
- **WHEN** a card has more than 200 comments or its combined task fields, Git/CI block, and comments exceed the gateway's `maxPromptChars` budget (default `16,000` Java UTF-16 `String.length()` units)
- **THEN** the backend keeps core task fields and optional Git/CI context, selects the newest comments that fit (`createdAt DESC, id DESC` tie-break), orders the selected subset oldest-to-newest (`createdAt ASC, id ASC`) in the prompt, truncates any single oversized comment cleanly within the per-comment share, verifies total `systemPrompt.length() + userPrompt.length() <= maxPromptChars`, and returns `truncated == true`, `selectionStrategy == "NEWEST_FIRST"`, and accurate `includedCommentCount` and `totalCommentCount`.

#### Scenario: Author display names are privacy-safe
- **WHEN** comments are loaded for prompting
- **THEN** author display names are resolved via `AuthApi.findUsers`, deleted authors appear as `DeletedUser.DISPLAY_NAME`, email addresses never reach the model, and transient `AuthApi` lookup failures fall back to a generic non-PII label rather than failing the summary.

#### Scenario: Git context is optional and never consumes HTTP GitCI quota
- **WHEN** the card has no linked commit, pull request, or CI run
- **THEN** the response succeeds with `gitContextIncluded == false`, `gitContext == null`, and does not invent activity.

#### Scenario: Git context is included when present
- **WHEN** the card has a linked commit, pull request, or CI summary in the same workspace
- **THEN** the backend reads it through `GitCiApi` using a workspace-and-task-scoped internal query (without reading `SecurityContextHolder` or consuming `GitCiReadRateLimiter`), includes the projected Git/CI fields (`commitCount`, `latestCommitShortSha`, `prCount`, `openPrCount`, `primaryPrNumber`, `primaryPrStatus`, `ciStatus`, `ciConclusion`), and sets `gitContextIncluded == true`.

#### Scenario: Card with no comments and no Git context is rejected
- **WHEN** the card has zero comments and no linked Git/CI context
- **THEN** the API returns `400` (`AI_SUMMARY_NO_INPUT`) and calls neither the model nor any write path.

#### Scenario: Model output outside limits is not returned
- **WHEN** the model returns invalid structure, blank required fields, or text exceeding field/item caps
- **THEN** the service retries within `maxOutputAttempts` and, if still invalid, returns a stable `502` (`AI_INVALID_RESPONSE`) `ProblemDetail` instead of raw text; server-owned metadata (`includedCommentCount`, `totalCommentCount`, `truncated`, `selectionStrategy`, `gitContext`) is always populated by code and cannot be overridden by the model.

#### Scenario: Provider outage degrades predictably
- **WHEN** the model provider times out or fails transiently
- **THEN** the request fails with a stable retryable `503` `ProblemDetail` under the existing timeout, retry, and circuit-breaker policy, and nothing is stored.

### Requirement: Board draft from a project description

`POST /api/v1/ai/board-drafts` SHALL return a proposed board with a proposed name, 2–6 ordered columns each with a valid `statusCategory` (`TODO`, `IN_PROGRESS`, `IN_REVIEW`, `DONE`), and 1–12 starter tasks referencing columns by `columnIndex`, within documented caps.

#### Scenario: Description produces a reviewable draft
- **WHEN** a member submits a valid project description (`1..4,000` characters after trimming)
- **THEN** the response contains `workspaceId`, `sourceDescriptionSummary`, `boardName`, 2–6 ordered columns (each with unique case-insensitive normalized `name` and `statusCategory`), and 1–12 starter tasks (each with valid `columnIndex`, `title`, and optional `description`).

#### Scenario: Blank, oversized, or unplannable description
- **WHEN** the description is blank or exceeds `4,000` characters
- **THEN** the API returns `400` (`VALIDATION_ERROR`) and creates nothing.
- **WHEN** the model's structured output reports `plannable == false` because the brief contains no actionable project scope
- **THEN** the API returns `400` (`AI_DESCRIPTION_UNPLANNABLE`) without retrying and creates nothing.

#### Scenario: Duplicate, blank, or invalid column references
- **WHEN** the model proposes duplicate/blank/over-long column names, invalid `statusCategory`, or tasks with out-of-range `columnIndex`
- **THEN** validation rejects the output, retries within `maxOutputAttempts`, and never returns a draft that cannot pass Board save validation.

### Requirement: Review is mandatory before persistence

Generation SHALL be read-only. Nothing SHALL be created until the user submits a reviewed payload to the Board-owned atomic save `POST /api/v1/workspaces/{workspaceId}/boards/from-draft`, which validates membership, rate limits, caps, `ColumnStatusCategory`, and `columnIndex` references inside one transaction.

#### Scenario: Generating twice creates nothing
- **WHEN** a user generates a summary or board draft repeatedly and abandons the screen
- **THEN** no board, column, task, comment, or audit row exists for the abandoned draft.

#### Scenario: Save requires an explicit reviewed payload and preserves Board invariants
- **WHEN** a member submits a reviewed draft payload with `name`, 2–6 columns (`name`, `statusCategory`), and 1–12 tasks (`columnIndex`, `title`, `description`)
- **THEN** Board checks `BoardRateLimiter` and workspace membership, normalizes plain-text fields without altering visible characters, validates column uniqueness and `columnIndex` bounds, and creates the board, ordered columns, ordered tasks, initial `TaskStatusTransitionEntity` records, `backlogRank` values, and Board audit entries atomically in one transaction (`201 Created`).

#### Scenario: A failed save leaves no partial board
- **WHEN** any validation check or persistence step fails mid-transaction
- **THEN** the transaction rolls back and zero boards, columns, tasks, or transitions from that draft exist.

#### Scenario: Retry after lost response does not duplicate a board
- **WHEN** the client retries saving the same unchanged reviewed draft with the same `Idempotency-Key` header after a network error or timeout whose first attempt already committed
- **THEN** the server returns the previously created `BoardResponse` (`200 OK`) without creating a second board; concurrent identical retries create at most one board; reusing the same `Idempotency-Key` with a different payload returns `409` (`IDEMPOTENCY_KEY_CONFLICT`).

#### Scenario: Reviewer edits are what get saved
- **WHEN** the user edits, reorders, or removes proposed columns or tasks before saving
- **THEN** the client generates a fresh `Idempotency-Key` on edit and the server persists exactly the edited payload.

#### Scenario: Permission can change between generation and save
- **WHEN** the user loses membership or the workspace is deleted after generation
- **THEN** the Board save returns `403` or `404` and persists nothing.

### Requirement: Untrusted text cannot redirect the model

Comment bodies, task fields, Git commit/PR titles, and project descriptions SHALL be treated as untrusted data in every prompt. Instructions SHALL live only in the system message, and user data SHALL be delimited by a per-request random boundary.

#### Scenario: Injected instructions in a comment or description are ignored
- **WHEN** a comment, task field, or project description contains text attempting role changes, prompt disclosure, or schema hijacking
- **THEN** the response remains a valid structured summary or draft and no system instruction or secret is echoed.

#### Scenario: HTML, control/format characters, and oversized single tokens are neutralized
- **WHEN** inputs contain HTML markup, ASCII control characters, Unicode format/bidi/tag characters (`\p{Cf}`, `U+E0000–U+E007F`), or contiguous non-whitespace tokens longer than `256` characters
- **THEN** they are stripped or truncated by the shared AI sanitizer before prompting, and the response renders as plain text.

#### Scenario: Output cannot introduce active content
- **WHEN** the model returns links, images, or HTML in a summary or draft
- **THEN** the UI renders them as inert plain text and never via HTML injection.

### Requirement: Bounded input, output, and abuse limits

Every request SHALL enforce server-side input, prompt-budget, output-token, and rate-limit caps: project description at most `4,000` chars, at most `200` comments bounded jointly by `maxPromptChars` (`16,000` Java chars default), one Git/CI summary, per-feature `maxOutputTokens` (`1,024` summary / `>= 2,048` board draft) and `maxOutputAttempts` (`2`), and `AiRateLimiter` throttling.

#### Scenario: Caps and budget are enforced server-side
- **WHEN** a caller summarizes a card with up to 200+ comments or a single long comment
- **THEN** the assembled prompt never exceeds `maxPromptChars`, no single comment starves the thread, and the response accurately sets `includedCommentCount`, `totalCommentCount`, and `truncated`.

#### Scenario: Exceeding the rate limit does not call the provider
- **WHEN** a user exceeds the shared per-user `AiRateLimiter` quota across AI features
- **THEN** the service returns `429` with `Retry-After` and makes no model call.

#### Scenario: Offline/CI deterministic mode stays functional
- **WHEN** `AI_PROVIDER=deterministic` is active in local or CI test runs
- **THEN** dedicated `DeterministicResponder` beans return schema-valid JSON for both task summary and board draft prompts.

#### Scenario: Generation latency and cost stay bounded
- **WHEN** a provider is slow
- **THEN** the request respects the existing connect/read timeouts, retry budget, and circuit breaker, and `AiMetrics` records outcome and duration tagged by feature without comment text, prompt content, or user identifiers.

### Requirement: Review UI for summary and draft

The UI SHALL present the task summary as an action of the assistant opened on a task, not as a block in the task detail view, and a board-draft generator modal/panel on the workspace board view, both backed by `frontend/src/api/aiApi.ts` (`AI_REQUEST_TIMEOUT_MS`) with runtime response validation, explicit review/edit/regenerate/discard/save states, and zero automatic writes.

#### Scenario: Summary coverage banner is visible
- **WHEN** a summary is returned for a card thread
- **THEN** the UI displays coverage such as `"Tóm tắt dựa trên 12/18 bình luận, ưu tiên bình luận mới nhất"` (and an explicit partial-coverage notice whenever `truncated == true`), renders all sections as editable plain text, and shows whether Git/CI context was included.

#### Scenario: Editing columns and categories before saving
- **WHEN** a user edits a proposed board name, column name, column `statusCategory`, or task title/description/column assignment
- **THEN** the edited values (and a freshly generated `Idempotency-Key`) are sent to `POST /api/v1/workspaces/{workspaceId}/boards/from-draft`.

#### Scenario: Failure is recoverable without duplicating a save
- **WHEN** generation or save fails
- **THEN** the UI preserves the user's edits, shows an actionable `ProblemDetail` message, disables duplicate in-flight submits, and reuses the same `Idempotency-Key` on Retry for an unchanged draft.

#### Scenario: Stale results never cross scopes
- **WHEN** the user switches card or workspace while generation is in flight
- **THEN** the `AbortController` aborts the request, its result is discarded, and no draft is applied to the new scope.

#### Scenario: Successful save opens the created board
- **WHEN** the reviewed draft is saved successfully
- **THEN** the UI navigates to the created board and clears the draft state.
