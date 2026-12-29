# Spec Delta

## Purpose

Produce concise, grounded, secret-redacted three-bullet CI failure summaries that stay within the chat prompt ceiling, retry once on validation errors, and recover cleanly from prior fallback outcomes.

## ADDED Requirements

### Requirement: Synchronized log budget and prompt sizing
The system SHALL compute the effective CI log character budget dynamically as `maxPromptChars - systemPromptLength - framingOverhead - 32`, capped by `min(logBudgetChars, maxLogSizeKb * 1024)` (with default `logBudgetChars = 9600`), so logs sized 16 KB to 200 KB are never rejected for exceeding the prompt limit.

#### Scenario: Large CI log fits within the prompt ceiling
- **WHEN** a sanitized CI failure log between 16 KB and 200 KB is prepared under the default 16,000-character prompt ceiling
- **THEN** the combined system prompt and framed user prompt are strictly less than or equal to `maxPromptChars` and the request is not rejected with `AI_PROMPT_TOO_LARGE`

#### Scenario: Tighter configured prompt ceiling constrains the log budget
- **WHEN** `maxPromptChars` minus framing overhead minus 32 is smaller than `min(logBudgetChars, maxLogSizeKb * 1024)` (or repository/pipeline metadata is unusually long)
- **THEN** the log budget shrinks to that smaller allowance so the assembled prompt still satisfies `maxPromptChars`

#### Scenario: Unsatisfiable prompt ceiling fails safely without leaking input
- **WHEN** `maxPromptChars` leaves no room for log content (`effectiveLogBudget <= 0` or `maxPromptChars <= SYSTEM + framing + 32`), or the gateway rejects an oversized prompt with `AI_PROMPT_TOO_LARGE` as a safety net
- **THEN** the system proactively skips the gateway/model call (0 LLM calls) when no budget remains, and records a fallback outcome without retrying the prompt or logging raw CI log content

### Requirement: Diversity-aware multi-failure log reduction and secret redaction
The system SHALL redact all built-in secret patterns, `github_pat_` tokens, and configured custom patterns, strip ANSI escapes, timestamps, benign post-cleanup blocks, and dependency-download noise, and reduce oversized logs using multi-language error scoring, diversity-aware failure windows, a reserved tail, and optional `[VERIFIED LOG SIGNALS]` strictly within `budgetChars`.

#### Scenario: Multi-failure log preserves distinct errors and redacts secrets
- **WHEN** an oversized log contains secrets (private keys, JWTs, auth headers, URI credentials, key-value secrets, API keys including `github_pat_`, or custom patterns), ANSI codes, download progress lines, and multiple distinct failures across Java, Kotlin, Python, pytest, Ruff, Node.js, TypeScript, Go, Rust, or leading-`/` paths
- **THEN** every secret is masked before model dispatch, noise and benign trailing post-cleanup are stripped, distinct failure windows plus the tail and verified signals are retained, and the reduced output length is strictly `<= budgetChars`

#### Scenario: Log without recognized error patterns preserves tail within budget
- **WHEN** an oversized log contains no lines matching error scoring rules and exceeds `budgetChars`
- **THEN** the reducer preserves the log tail within `budgetChars` (never exceeding `budgetChars` due to truncation markers)

#### Scenario: Trailing post-cleanup containing a real error is retained
- **WHEN** a trailing post-job cleanup section contains a genuine error indicator (such as `##[error]`, `HTTP 5xx`, or non-zero exit code)
- **THEN** the system does not strip that cleanup section so the failure remains visible

#### Scenario: Post-cleanup or unredacted oversized input still enforces redaction
- **WHEN** a log exceeds 120,000 characters and contains embedded credentials inside error lines or extracted signal blocks
- **THEN** redaction runs on all emitted signals and reduced log text so zero raw credentials appear in the outgoing prompt

### Requirement: Zero-shot three-bullet prompt and boundary delimiters
The system SHALL dispatch a zero-shot three-bullet failure-analyst prompt whose untrusted log content is enclosed between randomly generated 24-hex `BEGIN CI LOG <id>` and `END CI LOG <id>` lines, and SHALL preserve both intact boundary delimiters on every initial and repair request.

#### Scenario: Initial prompt encloses log with unique random delimiters
- **WHEN** a non-empty CI failure log is sent for summarization
- **THEN** the user prompt wraps the reduced log between matching `BEGIN CI LOG <id>` and `END CI LOG <id>` lines using a fresh 24-hex identifier, and each invocation uses an independent identifier

#### Scenario: Repair prompt truncation never strips the closing delimiter
- **WHEN** adding prior assistant output and validator feedback would push a repair prompt past `maxPromptChars`
- **THEN** the system shrinks only the log content inside the `BEGIN CI LOG <id>` and `END CI LOG <id>` boundaries so the closing delimiter remains intact and the request stays within `maxPromptChars`

#### Scenario: Prompt injection attempt inside the log cannot escape instructions
- **WHEN** a CI log embeds instructions attempting to override the role or output format
- **THEN** the system prompt instructs the model to treat all text between the matching 24-hex boundaries strictly as untrusted diagnostic data, and any non-conforming output is rejected by the validator

### Requirement: Summary validation excluding bullet markers
The system SHALL accept only summaries containing exactly three non-empty markdown bullet points starting with `"- "` or `"* "` (normalized to `"- "`) whose total content word count, excluding leading `"- "` and `"* "` bullet markers, does not exceed the configured `maxSummaryWords` limit (default 100).

#### Scenario: Summary at exactly 100 content words passes validation
- **WHEN** a model returns three `"- "` or `"* "` bullets containing exactly 100 content words total (103 whitespace-delimited tokens including markers)
- **THEN** the validator normalizes `"* "` to `"- "` and accepts the summary

#### Scenario: Wrong bullet count, empty bullet, or excess content words fail validation
- **WHEN** a model returns a blank response, fewer or more than three bullets, a bullet with an empty body (e.g., `"-   "`), or 101 content words excluding bullet markers
- **THEN** the validator rejects the output with a descriptive error message safe for logs and repair feedback without exposing answer text

### Requirement: Empty-log skip, repair retry, and non-locking fallback persistence
The system SHALL skip calling the model when the fetched log is null or blank, SHALL retry at most once with exact validator error feedback when output fails validation (`maxOutputAttempts = 2` total calls), SHALL execute all outbound model calls outside database transactions, and SHALL allow persisted `FALLBACK` summaries to be retried and upgraded in place to `LLM` while keeping `LLM` summaries idempotent.

#### Scenario: Blank or empty log skips model invocation
- **WHEN** a CI failure detection yields a null, empty, or whitespace-only log (including when stored log read returns denied or unavailable)
- **THEN** the system does not invoke the model and records the standard fallback summary with source `FALLBACK`

#### Scenario: Single validator-feedback repair retry succeeds
- **WHEN** the first model response fails summary validation and `maxOutputAttempts` is 2
- **THEN** the system issues one repair call passing the exact validator error feedback, and if the second response is valid, persists it with source `LLM`

#### Scenario: Non-validation failures do not trigger repair retry
- **WHEN** the first model call fails with `AI_PROMPT_TOO_LARGE` or a provider-unavailable error
- **THEN** the system performs zero repair retries and stores the standard fallback summary with source `FALLBACK`

#### Scenario: Exhausted repair attempts fall back without locking future retries
- **WHEN** both the initial and repair attempts fail validation
- **THEN** the system persists the standard fallback summary with source `FALLBACK` so a subsequent retry for the same pipeline re-attempts summarization and upgrades the stored row in place to `LLM` upon success

#### Scenario: Existing LLM summary remains idempotent
- **WHEN** summarization is requested for a pipeline that already has a persisted summary with source `LLM`
- **THEN** the system returns the cached summary without fetching the log, calling the model, or emitting a duplicate summarized event
