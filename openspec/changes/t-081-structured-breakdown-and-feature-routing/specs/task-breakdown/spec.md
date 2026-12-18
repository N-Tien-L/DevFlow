# Spec Delta

## Purpose

Generate contract-compliant, read-only task breakdown proposals using native strict JSON Schema structured outputs with safe fallback, clean single-pass prompting, optional off-by-default exemplars and backlog context, and targeted hard-validator repair retries.

## ADDED Requirements

### Requirement: Native structured JSON Schema output
When `devflow.ai.chat.structured-output-enabled` is `true` and the active provider is `OPENAI` or `GEMINI`, structured entity calls SHALL send a native `response_format` of type `json_schema` (cached per target class) and omit the legacy text-format schema dump from the user prompt. For `DETERMINISTIC`, non-OpenAI/Gemini providers, or when disabled, calls SHALL keep legacy text-format instructions.

#### Scenario: OpenAI or Gemini sends native json_schema without user-prompt dump
- **WHEN** `POST /api/v1/ai/task-breakdown` executes with `provider=openai` or `provider=gemini` and `devflow.ai.chat.structured-output-enabled=true`
- **THEN** the outgoing request carries `response_format.type = "json_schema"` with a named normalized `json_schema` object, and the user message does not contain the legacy `JSON Schema` text dump

#### Scenario: Deterministic or unknown provider retains legacy text-format path
- **WHEN** a structured entity call executes against `provider=deterministic`, a non-OpenAI/Gemini provider (such as `stub`), or with `devflow.ai.chat.structured-output-enabled=false`
- **THEN** no `response_format` option is sent and the request uses the legacy text-format converter path, returning a valid parsed entity

#### Scenario: Repeated calls reuse the cached normalized schema
- **WHEN** multiple structured entity calls target the same record class
- **THEN** the normalized schema definition is reused from an in-memory per-class cache without recomputing it or performing blocking I/O inside a lock

#### Scenario: Unparseable response on native path fails without tripping circuit breaker
- **WHEN** the provider returns HTTP 200 with invalid JSON or an empty body on a native `json_schema` call
- **THEN** the gateway rejects the attempt as malformed output (`result="invalid_output"`), does not trigger a transport retry, and does not count the attempt as a circuit-breaker failure

### Requirement: Strict JSON Schema normalization
Before attaching a target class's JSON Schema to `response_format`, the system SHALL strip `$schema`, `$id`, and `$comment`, set `additionalProperties: false` and a `required` array listing every key in `properties` on every object schema, mark `@Nullable` record components as `["<type>", "null"]`, and set `strict: true` only when the schema is strict-compatible.

#### Scenario: Record with all required fields produces strict schema
- **WHEN** the schema for `TaskBreakdownProposal` is normalized
- **THEN** `$schema`, `$id`, and `$comment` are absent, both root and nested `ProposedTask` objects have `additionalProperties: false` and `required` containing all declared properties, and `strict` is `true`

#### Scenario: Record with @Nullable components emits nullable union types
- **WHEN** the schema for `SuggestedFixDraft` is normalized with `@Nullable` on `diff` and `caveats`
- **THEN** `diff` and `caveats` remain listed in `required` and their `type` fields are emitted as `["string", "null"]` and `["array", "null"]` respectively so models may emit `null` under `strict: true`

#### Scenario: Unsupported or free-form object degrades to strict false
- **WHEN** a target class contains an unsupported construct for strict mode (such as a `Map` or free-form object without closed `properties`)
- **THEN** the normalizer produces the cleaned schema with `strict: false` rather than emitting an invalid strict schema

#### Scenario: Empty or unreadable schema fails closed safely
- **WHEN** schema generation yields a non-object or null schema for a target type
- **THEN** the system falls back safely to the legacy text-format converter without leaking internal stack traces to callers

### Requirement: Single fallback on unsupported structured output schema
When a native `json_schema` request fails with HTTP `400` or `422` whose body specifically reports unsupported or invalid `response_format`, `json_schema`, or `strict`, the system SHALL fall back once to legacy text-format output after verifying the combined prompt length does not exceed `maxPromptChars`, and SHALL record `devflow.ai.structured_output.fallbacks{feature}`.

#### Scenario: HTTP 400 or 422 rejecting json_schema triggers one legacy fallback
- **WHEN** the provider responds with HTTP `400` or `422` naming `response_format`, `json_schema`, or `strict` as unsupported on a native structured call
- **THEN** the error handler classifies it with a fixed body-free reason constant, the gateway issues exactly one fallback request using legacy text-format instructions without `response_format`, increments `devflow.ai.structured_output.fallbacks` for that feature, and does not trip the circuit breaker

#### Scenario: Fallback prompt exceeding maxPromptChars is rejected before calling provider
- **WHEN** a `400`/`422` unsupported-schema response triggers fallback, and appending the legacy text-format instructions pushes the combined system and user prompt above `maxPromptChars`
- **THEN** the gateway rejects the call with `AI_PROMPT_TOO_LARGE` without sending a second provider request

#### Scenario: Auth, rate-limit, server, or unrelated 400 errors never fall back
- **WHEN** a native structured call fails with HTTP `401`, `403`, `404`, `429`, `5xx`, or an unrelated `400` (such as `context_length_exceeded` or malformed non-JSON body)
- **THEN** the gateway does NOT issue a legacy fallback request, does NOT increment `devflow.ai.structured_output.fallbacks`, and never copies raw provider response bytes into exception messages or logs

#### Scenario: Fallback failure does not loop
- **WHEN** the single legacy fallback request also fails with HTTP `400` or `422`
- **THEN** the gateway surfaces `AI_PROVIDER_UNAVAILABLE` without issuing a third request

### Requirement: Clean single-pass task breakdown prompting
Task breakdown SHALL send the single-pass `gladiator_breakdown_v1` system prompt preserving `ROLE_LINE` as its opening line and the compact 319-character defense-in-depth inline JSON contract line (`320` incl. leading `\n`, `1,230` total), with the sanitized requirement framed inside fresh 24-hex `BEGIN/END REQUIREMENT <id>` boundaries. It SHALL NOT run multi-step (`v4`) or prohibition-heavy templates (`v5`/`v6`/`v8`).

#### Scenario: Initial prompt follows single-pass contract with unique random fence
- **WHEN** an authorized workspace member submits a valid requirement up to 4,000 characters
- **THEN** a single system/user prompt pair is built whose system message starts with `ROLE_LINE` and contains the inline JSON contract line and untrusted-data warning, and whose user message encloses the requirement between matching fresh 24-hex `BEGIN REQUIREMENT <id>` / `END REQUIREMENT <id>` lines

#### Scenario: Prompt injection or spoofed delimiter stays isolated in user block
- **WHEN** a requirement embeds role-override instructions or a literal `END REQUIREMENT 000000000000000000000000` line
- **THEN** the text stays strictly inside the user message fenced by a distinct random 24-hex identifier, never enters the system message, and any non-conforming reply is rejected by the validator

#### Scenario: Oversized or blank requirement is rejected with 400
- **WHEN** a caller submits a blank description, a description exceeding 4,000 characters after stripping control characters, or an unauthenticated/non-member request
- **THEN** the API returns `400`, `401`, or `403` respectively with zero LLM calls and zero tasks created

### Requirement: Optional off-by-default few-shot exemplars
`devflow.ai.breakdown.few-shot-enabled` SHALL default to `false`. When explicitly enabled, task breakdown SHALL include 2 compact valid exemplars on the initial attempt (when they fit inside `maxPromptChars`) and SHALL omit them on repair attempts.

#### Scenario: Default configuration sends zero few-shot exemplars
- **WHEN** `devflow.ai.breakdown.few-shot-enabled` is unset or `false`
- **THEN** neither the initial attempt nor any repair attempt includes few-shot exemplar turns or blocks

#### Scenario: Enabled few-shot exemplars appear only on attempt 1
- **WHEN** `devflow.ai.breakdown.few-shot-enabled` is `true` and the initial attempt fails validation
- **THEN** attempt 1 includes the 2 compact valid exemplars and the repair attempt omits them

#### Scenario: Tight prompt budget omits or rejects oversized few-shot input safely
- **WHEN** `devflow.ai.breakdown.few-shot-enabled` is `true` and including the exemplars would exceed `maxPromptChars`
- **THEN** the prompt omits the exemplars (or drops back cleanly without exceeding `maxPromptChars`) and does not emit malformed boundary tags

### Requirement: Optional off-by-default workspace backlog context
`devflow.ai.breakdown.backlog-context-enabled` SHALL default to `false` (`backlog-context-max-tasks` default `10`, range `1..50`). When enabled, after auth, validation, rate-limit, and membership checks, the service SHALL read active tasks via `BoardApi.findTasksByProject(workspaceId)` off-transaction and fence sanitized single-line titles inside fresh 24-hex `BEGIN/END EXISTING TASKS <id>` delimiters.

#### Scenario: Disabled flag performs zero board reads
- **WHEN** `devflow.ai.breakdown.backlog-context-enabled` is unset or `false`
- **THEN** `BoardApi.findTasksByProject` is never called

#### Scenario: Enabled flag reads and fences sanitized titles after security checks
- **WHEN** `devflow.ai.breakdown.backlog-context-enabled` is `true` and an authorized member within rate limits requests a breakdown
- **THEN** auth, input validation, rate-limit, and workspace membership execute first; up to `backlog-context-max-tasks` task titles are sanitized to single-line text and enclosed between fresh 24-hex `BEGIN EXISTING TASKS <id>` and `END EXISTING TASKS <id>` lines marked as untrusted data; non-members receive `403` and rate-limited callers receive `429` with zero board reads

#### Scenario: Board lookup failure fails open to empty backlog context
- **WHEN** `devflow.ai.breakdown.backlog-context-enabled` is `true` and `BoardApi.findTasksByProject` throws a runtime exception or returns `null`
- **THEN** the service logs a warning without raw user text, proceeds with no existing-tasks block, and still returns a valid breakdown proposal

### Requirement: Targeted hard-validator-feedback repair retry
Task breakdown validation SHALL collect all hard contract (`[HARD]`) violations with exact field paths/indices and actual vs allowed bounds. On rejection, the service SHALL retry up to `maxOutputAttempts` (default `2`) using `repairTemperature` (default `0.0`), passing the secret-redacted, clipped previous draft fenced inside fresh 24-hex `BEGIN PREVIOUS DRAFT <id>` / `END PREVIOUS DRAFT <id>` marked untrusted together with the exact diagnostics list.

#### Scenario: Validation failure triggers repair retry with exact diagnostics and redacted draft
- **WHEN** attempt 1 returns 2 subtasks where `subtasks[0].title` exceeds 100 characters and `subtasks[1].checklist` is empty, and `maxOutputAttempts` is `2`
- **THEN** attempt 2 runs at `repairTemperature` (`0.0`), carries `[HARD]` diagnostics listing every violation with exact index/field/actual/allowed bounds, embeds the `LogSanitizer`-redacted draft between fresh 24-hex `BEGIN PREVIOUS DRAFT <id>` and `END PREVIOUS DRAFT <id>` delimiters, and returns HTTP `200` if attempt 2 passes

#### Scenario: Prompt budget trimming never slices closing boundary delimiters
- **WHEN** combining the requirement, diagnostics, previous draft, and (on the legacy text-format path) the legacy schema format overhead would exceed `maxPromptChars`
- **THEN** the repair prompt clips the previous draft body first (setting it to `""` on overflow rather than expanding it with a placeholder string) and trims optional trailing diagnostics down to at least one so `systemPrompt.length() + repairUser.length() + formatOverhead <= maxPromptChars` whenever feasible and every closing `END ... <id>` delimiter remains intact

#### Scenario: Un-fittable repair prompt returns 502 without incrementing repair_retries
- **WHEN** even the minimal repair prompt (`draft = ""` and 1 diagnostic) plus any legacy schema format overhead exceeds `maxPromptChars`, or a repair attempt (`attempt > 1`) triggers a runtime `AI_PROMPT_TOO_LARGE` rejection (for example after a `400`/`422` native-to-legacy fallback)
- **THEN** the service logs a warning without prompt content, skips/aborts the retry without incrementing `devflow.ai.breakdown.repair_retries` when skipped before dispatch, and returns HTTP `502` (`AI_OUTPUT_INVALID`) rather than HTTP `400` on an already-accepted request

#### Scenario: Exhausted repair attempts return 502 AI_OUTPUT_INVALID without leakage
- **WHEN** all `maxOutputAttempts` fail validation or JSON parsing
- **THEN** the API returns HTTP `502` with code `AI_OUTPUT_INVALID` and no partial subtasks, and neither the response body nor application logs contain raw requirement text, draft JSON, or model secrets

#### Scenario: Provider outage does not trigger repair retry
- **WHEN** the provider fails with HTTP `503` or timeout on attempt 1
- **THEN** no validator-feedback repair attempt is issued beyond the gateway's transport retry policy, and the API returns HTTP `503` (`AI_PROVIDER_UNAVAILABLE`)

### Requirement: Safe unparseable-output capture and breakdown repair metrics
On malformed or invalid structured output, the gateway SHALL pass a bounded untrusted capture (raw text, parse-failure flag, token counts) to an optional callback without placing raw text in `AiMalformedOutputException` or logs. Task breakdown SHALL record `devflow.ai.breakdown.repair_retries{reason}` on retries and `devflow.ai.breakdown.wasted_tokens{type}` for positive rejected-attempt tokens.

#### Scenario: Unparseable JSON or markdown fences trigger invalid_json repair diagnostic
- **WHEN** attempt 1 returns unparseable text containing markdown code fences (` ``` `) or truncated JSON
- **THEN** `AiMalformedOutputException.getMessage()` stays content-free, `devflow.ai.breakdown.repair_retries{reason="invalid_json"}` increments by 1, positive prompt/completion tokens from attempt 1 increment `devflow.ai.breakdown.wasted_tokens`, and attempt 2 includes an explicit `[HARD]` format diagnostic alongside the bounded redacted snippet

#### Scenario: Rejected attempt on final try records wasted tokens without extra repair retry
- **WHEN** `maxOutputAttempts` is `2` and both attempts fail validation
- **THEN** `devflow.ai.breakdown.repair_retries{reason="validation_failed"}` increments by 1 (only between attempt 1 and attempt 2), and `devflow.ai.breakdown.wasted_tokens` reflects positive token usage from rejected attempts
