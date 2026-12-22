# Design

## Context

See `proposal.md` for motivation, Trello T-081 acceptance criteria, and branch stacking on T-080 (`feature/T-080-fix-ci-summary-and-clustering-p0`, PR #105, SHA `fe5087144ebaac55a3ada73007b3ea0b2f04b0a6`).

Current codebase constraints (verified against Spring AI `1.0.0` bytecode and `backend/ai-impl`):
- **Shared provider client:** `AiChatClientConfig` wires one `ChatModel` bean (`DeterministicChatModel` when `info.isDeterministic()`, otherwise `OpenAiChatModel` with `NO_RETRY` and `ProviderResponseErrorHandler`) and one `ChatClient`. Both `OPENAI` (`/v1/chat/completions`) and `GEMINI` (`/v1beta/openai/chat/completions`) use `OpenAiChatModel` and `OpenAiChatOptions`.
- **Spring AI 1.0.0 option merging:** `OpenAiChatModel.buildRequestPrompt` invokes `ModelOptionsUtils.copyToTarget(promptOpts, ToolCallingChatOptions.class, OpenAiChatOptions.class)` — which returns `source` unchanged when `source` is already an `OpenAiChatOptions` — then `ModelOptionsUtils.merge(options, defaultOptions, OpenAiChatOptions.class)`. Non-null fields (including `Double.valueOf(0.0)`) override `defaultOptions`, and `responseFormat` (`@JsonProperty("response_format")`) merges onto `OpenAiApi$ChatCompletionRequest`.
- **Spring AI 1.0.0 `BeanOutputConverter` strict-mode gap:** `BeanOutputConverter.generateSchema()` configures `JacksonModule(RESPECT_JSONPROPERTY_REQUIRED, RESPECT_JSONPROPERTY_ORDER)`, `SchemaVersion.DRAFT_2020_12`, `OptionPreset.PLAIN_JSON`, and `Option.FORBIDDEN_ADDITIONAL_PROPERTIES_BY_DEFAULT`. It emits `$schema` and `additionalProperties: false`, **but omits `required`** unless fields carry `@JsonProperty(required = true)`. OpenAI `strict: true` rejects schemas whose `required` does not list every key in `properties` with HTTP `400`, and Gemini's OpenAI-compatible endpoint can reject `$schema`. Furthermore, `backend/ai-api/build.gradle.kts` has no Jackson dependency (only `:common` and `jakarta.validation-api`), so `TaskBreakdownProposal` cannot carry `@JsonProperty(required = true)` without adding a dependency.
- **Spring AI 1.0.0 `ResponseFormat`:** `ResponseFormat.builder().type(ResponseFormat.Type.JSON_SCHEMA).jsonSchema(ResponseFormat.JsonSchema.builder().name(String).schema(Map<String, Object>).strict(Boolean).build()).build()` (`@JsonInclude(NON_NULL)`, default `name = "custom_schema"`, default `strict = Boolean.TRUE`).
- **Existing `ProviderResponseErrorHandler` behavior:** `ProviderResponseErrorHandler.handleError` currently inspects the response body (up to `MAX_ERROR_BODY_BYTES = 8 KB`) **only** for HTTP `429` (`INSUFFICIENT_QUOTA`). On HTTP `400` and `422`, it calls `classify(status)` and throws `NonTransientProviderException(code, null)` with no body or reason.
- **Existing callers & test shadowing:**
  - `AiChatGateway` has a 5-arg constructor called directly in `CiFailureSummarizerServiceTest:560` and `AiChatGatewaySystemSchemaTest:52`.
  - `AiChatGateway.completeEntity` (6-arg) is called by `TaskBreakdownService:70`, `AiChecklistService:148`, and `SuggestedFixService:146`, and mocked with 6 args in `SuggestedFixServiceTest` and `AiChecklistServiceTest`.
  - `AiChatGateway.completeEntityWithSystemSchema` is called by `TaskSummaryService:210` and `BoardDraftService:115` and remains untouched. `AiChatGatewaySystemSchemaTest:57` uses `new AiProviderInfo("stub", "stub-model", null)`.
  - `OpenAiProviderIntegrationTest:44,104,115` sets `devflow.ai.chat.max-tokens=256`, calls `gateway.complete(AiFeature.CI_SUMMARY, ...)` (passing `callerMaxTokens = null`), and asserts `max_tokens == 256` (not `ci-summary.max-output-tokens = 512`).
  - Both `backend/app/src/test/resources/application.yml` and `backend/ai-impl/src/test/resources/application.yml` shadow `backend/app/src/main/resources/application.yml`; therefore all new defaults must live in `AiProperties` Java fields as well as main `application.yml`.
  - `AiObservabilityIntegrationTest:49-52` matches exact Prometheus tag sets (e.g., `devflow_ai_requests_total{feature="qa",result="success"}`); existing `AiMetrics` meter tags must not change.
  - All 7 `Deterministic*Responder` implementations match strictly on `system.getText().startsWith(*Prompts.ROLE_LINE)` and ignore `Prompt.getOptions()`.
  - `org.springframework.lang.Nullable` has `@Target({METHOD, PARAMETER, FIELD})` and `@Retention(RUNTIME)` (not `RECORD_COMPONENT`), so on Java records `javac` propagates it to the accessor method, backing field, and canonical constructor parameter.

## Goals / Non-Goals

**Goals:**
- Send normalized native `ResponseFormat.Type.JSON_SCHEMA` from `AiChatGateway.completeEntity` on `OPENAI` and `GEMINI` (when `structured-output-enabled=true`), omitting the legacy user-prompt schema dump, with a single body-free fallback to legacy text format strictly on HTTP `400`/`422` unsupported-schema rejections.
- Adopt the Pareto-optimal `gladiator_breakdown_v1` single-pass prompt (preserving `ROLE_LINE` and adding the 320-char defense-in-depth inline JSON line) paired with T-080-style hard-validator-feedback repair retry (all `[HARD]` diagnostics, redacted/clipped fenced draft, `repairTemperature = 0.0`, delimiter-preserving budget trim).
- Expose off-by-default flags for 2 compact few-shot exemplars and read-only workspace backlog context.
- Support per-`AiFeature` `model` and `temperature` overrides with `ci_summary = 0.0`, `qa = 0.0`, `breakdown = 0.1` defaults and backward-compatible env/YAML/Compose wiring.
- Freeze exact Java contracts so `gateway-dev` and `breakdown-dev` can execute in parallel on disjoint files without interface drift.

**Non-Goals:**
- No database migrations, no new/changed `DevFlowEvent`, no `:ai-api` or `:common` changes, no frontend changes.
- No changes to `completeEntityWithSystemSchema`, `TaskSummaryService`, or `BoardDraftService`.
- No cross-provider routing (a single active `AI_PROVIDER` still backs `ChatModel`; per-feature routing selects `model`, `temperature`, and `maxTokens` within that provider).
- No `v2` soft quality-critic retries, no `v4` multi-step pipeline, no `v5`/`v6`/`v8` prohibition-heavy prompts, and no `T-082` prompt-injection safety gate or `BEGIN`/`END` spoof stripping.
- No rebasing T-080 or modifying any T-080-touched file (including T-080's pending `V43` migration collision with `origin/develop` T-064, which PR #105 owns).

## Cross-Module Events & Contracts

**No new `DevFlowEvent` is introduced and no existing event payload changes.** Existing cross-module contracts used unchanged:

| Contract | Producer / Caller | Consumer / Callee | Pattern | Notes |
|---|---|---|---|---|
| `workspace.membership_check_requested` (`WorkspaceMembershipCheckRequestedEvent`) | `ai` (`WorkspaceMembershipChecker`) | `auth` (`WorkspaceMembershipCheckListener`) | Synchronous request/decision (fail-closed) | Runs before `BoardApi` backlog lookup and before any LLM call. |
| `AiServiceApi.proposeTaskBreakdown(UUID, UUID, String)` | `TaskBreakdownController` / external `-api` callers | `ai` (`AiService` -> `TaskBreakdownService`) | Synchronous `-api` | Unchanged signature and `TaskBreakdownProposal` DTO. |
| `BoardApi.findTasksByProject(UUID workspaceId)` | `ai` (`TaskBreakdownService`, optional) | `board` (`BoardService.findTasksByProject`) | Read-only `-api` (off-transaction) | Invoked only when `backlogContextEnabled = true`; returns active workspace tasks (`projectId` is `workspaceId`). |

## Schema Changes & Table Ownership

- **Database migration:** **None.** T-081 introduces no tables, columns, indexes, or constraints, and modifies no existing Flyway migrations.
- **Table ownership:** No tables are created, altered, or written. `TaskBreakdownService` remains strictly read-only toward `board`-owned tables (only reading via `BoardApi.findTasksByProject` when explicitly opted in).

## Decisions

### D1. Frozen `AiChatGateway` Internal Contract (Backward-Compatible)
- Keep the existing 5-arg constructor `AiChatGateway(ChatClient, AiResilience, AiMetrics, AiProperties, AiProviderInfo)` unchanged.
- Keep the existing 6-arg `completeEntity` signature unchanged (delegating to the 8-arg overload with `null, null`) so `SuggestedFixService`, `AiChecklistService`, and their Mockito unit tests require zero signature changes and face zero overload ambiguity.
- Add a nested public record and 8-arg overload in `io.devflow.ai.internal.llm.AiChatGateway`:
  ```java
  public record StructuredAttemptFailure(
          String rawText,
          boolean parseFailed,
          int promptTokens,
          int completionTokens) {
      public static final int MAX_RAW_TEXT_CHARS = 8_192;

      public StructuredAttemptFailure {
          rawText = AiTextSanitizer.truncate(rawText == null ? "" : rawText, MAX_RAW_TEXT_CHARS);
          promptTokens = Math.max(0, promptTokens);
          completionTokens = Math.max(0, completionTokens);
      }
  }

  public <T> AiStructuredCompletion<T> completeEntity(
          AiFeature feature,
          String systemPrompt,
          String userPrompt,
          Class<T> type,
          Integer maxTokens,
          Double temperatureOverride,
          UnaryOperator<T> validator,
          Consumer<StructuredAttemptFailure> failureObserver)

  public boolean usesNativeStructuredOutput(Class<?> type)
  ```
- **Contract semantics:**
  - `usesNativeStructuredOutput(type)` mirrors `invokeStructured`'s native-path gate (`type != null && supportsNativeOpenAiOptions() && properties.getChat().isStructuredOutputEnabled() && schemaBuilder.forType(type) != null`), allowing callers such as `TaskBreakdownService` to subtract `AiChatGateway.structuredFormatOverheadChars(type)` only on the legacy text-format path (and safely defaulting to `false` on unstubbed Mockito mocks).
  - `failureObserver` (when non-null) is invoked once right before `AiChatGateway` throws `AiMalformedOutputException`, whether `converter.convert(text)` returned `null`/blank (`parseFailed = true`) or `validator.apply(value)` threw `AiMalformedOutputException` (`parseFailed = false`). `notifyFailure` catches any `RuntimeException` thrown by `failureObserver` and logs only its simple class name at `WARN` (no message or raw text) so `AiMalformedOutputException` (`result="invalid_output"`) still propagates instead of becoming `503` / `result="error"`.
  - `failureObserver` is **never** called on `AiPromptRejectedException` or `AiProviderUnavailableException`.
  - `rawText` is bounded to `8,192` chars (never splitting surrogate pairs) and must be passed through `LogSanitizer.sanitize(...)` by `TaskBreakdownService` before embedding inside `BEGIN/END PREVIOUS DRAFT <id>`. Raw text is **never** copied into `AiMalformedOutputException.getMessage()` or logs.
  - Note: `BeanOutputConverter.convert(String)` strips balanced leading/trailing ` ```json ` / ` ``` ` fences before parsing; valid fence-wrapped JSON still parses cleanly without burning a retry, while unparseable or truncated fenced JSON yields `parseFailed = true` with `rawText` containing ` ``` ` so `TaskBreakdownService` emits the `[HARD] format` diagnostic.
  - *Alternative considered:* Adding a `rawText` field to `AiMalformedOutputException` — rejected to prevent accidental logging or serialization of untrusted model output via exception wrappers.

### D2. `StructuredOutputSchemaBuilder` Normalization & `SuggestedFixDraft` Nullability
- Add package-private helper `StructuredOutputSchemaBuilder` in `io.devflow.ai.internal.llm` backed by `ConcurrentHashMap<Class<?>, Optional<ResponseFormat>>` (lock-free `get` -> build -> `putIfAbsent`, pure CPU/reflection, no I/O inside any lock; expose `ResponseFormat forType(Class<?> type)` returning `null` if schema cannot be built as a JSON object).
- Obtain the base schema `Map<String, Object>` (or JSON string) via `QuietBeanOutputConverter.getJsonSchema()` (expose `String getJsonSchema()` on `QuietBeanOutputConverter`), parse into mutable Jackson `ObjectNode` / `Map`, and recursively transform:
  1. Strip `$schema`, `$id`, and `$comment` at root and nested nodes.
  2. For every node representing an object (`"type": "object"` or possessing `"properties"`):
     - If `"properties"` is absent or not a non-empty object (or `additionalProperties` is a schema / `Map`-like free-form type, or unsupported combinators/keywords such as `patternProperties`, `oneOf`, `not`, `allOf`, `$ref` with sibling keywords, or an empty `{}` schema node lacking `type`/`properties`/`$ref`/`anyOf`/`enum`/`const` appear), mark `strictCompatible = false`.
     - Otherwise set `"additionalProperties": false` and `"required"` to a list of **all** keys in `"properties"` (preserving order).
     - Inspect the corresponding Java `RecordComponent` (for record classes, recursing into nested records and `List<NestedRecord>`/`Collection` element types). Check for `@Nullable` (`org.springframework.lang.Nullable`, matching by simple name `"Nullable"` as well across `component`, `component.getAccessor()`, and the declared backing `Field` because `org.springframework.lang.Nullable` lacks `ElementType.RECORD_COMPONENT`). For each nullable component whose schema has a scalar `"type"` string `T` (e.g., `"string"`, `"array"`), rewrite `"type"` to `[T, "null"]`.
  3. Build `ResponseFormat` with `type = JSON_SCHEMA`, `name = toSchemaName(type)` (snake_case matching `^[a-zA-Z0-9_-]{1,64}$`, falling back to `"structured_output"`), `schema = normalizedMap`, `strict = strictCompatible`.
- Annotate `SuggestedFixDraft.diff` and `SuggestedFixDraft.caveats` with `org.springframework.lang.Nullable` (matching `SuggestedFixPrompts:33` `"or null"` and `SuggestedFixValidator:53,68`). `TaskBreakdownProposal` and `AiChecklistDraft` have no nullable fields and require zero annotations (keeping `:ai-api` dependency-free).
- *Alternative considered:* Adding `jackson-annotations` to `:ai-api` and `@JsonProperty(required = true)` to every DTO — rejected because it expands `:ai-api`'s dependency surface and still fails to handle `$schema` stripping or third-party/unannotated records automatically.

### D3. Native Dispatch & Safe HTTP 400/422 Fallback (`ProviderResponseErrorHandler` + `AiChatGateway`)
- `AiChatGateway` enables native `ResponseFormat.Type.JSON_SCHEMA` in `completeEntity` only when `properties.getChat().isStructuredOutputEnabled()` is `true` **and** `supportsNativeOpenAiOptions()` is `true`, where `supportsNativeOpenAiOptions()` checks `AiProviderInfo.OPENAI.equals(providerInfo.provider()) || AiProviderInfo.GEMINI.equals(providerInfo.provider())` (so `deterministic` and test providers like `"stub"` remain on the legacy text-format path).
- In `ProviderResponseErrorHandler`, add `static final String UNSUPPORTED_RESPONSE_FORMAT = "unsupported_response_format";`. In `handleError`, when `status.value() == 400 || status.value() == 422`, read at most `MAX_ERROR_BODY_BYTES` (`8 KB`) and run `isUnsupportedResponseFormat(byte[])`:
  - Parse JSON safely (fail-closed `false` on non-JSON, empty, or truncated bodies). Support both OpenAI `{"error": {...}}` and Gemini array-wrapped `[{"error": {...}}]`.
  - Inspect lowercased `error.param`, `error.code`, and `error.message` (never copying any bytes into exceptions or logs).
  - Run exclusion checks **before** `isResponseFormatParam(param)` (fail-closed): return `false` on unrelated known codes/messages (`context_length_exceeded`, `maximum context length`, `max_tokens`, `model_not_found`, `invalid_api_key`, `rate_limit`, `insufficient_quota`), and return `false` when `error.param` is non-blank and names an explicit unrelated parameter (e.g., `messages`, `prompt`, `max_tokens`, `max_completion_tokens`, `temperature`, `top_p`, `model`, `seed`, `tools`, `input`).
  - Return `true` only when `param` matches `response_format` / `response_format.*` / `json_schema` / `json_schema.*` / `response_schema` / `response_schema.*` **or** `message`/`code` mentions a format indicator (`response_format`, `json_schema`, `response_schema`, `structured output`, `structured_output`, or `strict && schema`) alongside a rejection term (`unsupported`, `not supported`, `does not support`, `invalid`, `unknown`, `unrecognized`, `not allowed`, `cannot be used`, `not valid`, etc.).
  - When matched, throw `new NonTransientProviderException(code, UNSUPPORTED_RESPONSE_FORMAT)` (extends `NonTransientAiException`, so ignored by Resilience4j `Retry` and `CircuitBreaker`). Keep `classify(HttpStatusCode)` unchanged.
- In `AiChatGateway.completeEntity`:
  - Native attempt calls `request.call().chatResponse()` (never `responseEntity(converter)`, so `converter.getFormat()` is not appended to the user message), extracts `text`, and parses via `converter.convert(text)`.
  - If the native call throws `NonTransientProviderException` (walking cause chain up to `MAX_CAUSE_DEPTH`) with `status` `400` or `422` and `UNSUPPORTED_RESPONSE_FORMAT.equals(reason)`:
    1. Build legacy fallback user prompt `userPrompt + "\n\n" + format` (or verify `systemPrompt.length() + userPrompt.length() + structuredFormatOverheadChars(type) <= maxPromptChars`; calling `chatResponse()` with `userPrompt + "\n\n" + format` also avoids any `DefaultChatClient` template-rendering surprises on `{`/`}` braces inside repair drafts).
    2. Increment `metrics.recordStructuredOutputFallback(feature)`.
    3. Execute **once** with `responseFormat = null` (no further fallback if this second call fails).
  - Wait on `AiChatGateway.execute`: if the native attempt itself fails with `UNSUPPORTED_RESPONSE_FORMAT`, perform the single fallback inside the structured call so `devflow.ai.requests` records the single final outcome (or catches before mapping to `AiProviderUnavailableException`) without tripping the circuit breaker.

### D4. Per-Feature Routing (`AiProperties` + `AiChatGateway`)
- Add `public record ResolvedFeatureOptions(String model, double temperature, int maxTokens) {}` and:
  ```java
  public ResolvedFeatureOptions resolveFeatureOptions(
          AiFeature feature, String providerDefaultModel, Integer callerMaxTokens, Double callerTemperature)
  ```
- Resolution rules:
  - `model`: feature's `model` trimmed if `StringUtils.hasText(...)`, else `providerDefaultModel` trimmed (if non-null).
  - `temperature`: `callerTemperature != null ? callerTemperature : (featureTemperature != null ? featureTemperature : chat.getTemperature())`.
  - `maxTokens`: `callerMaxTokens != null ? callerMaxTokens : chat.getMaxTokens()`. *(Preserves `AiChatGateway`'s documented contract that `null` keeps `devflow.ai.chat.max-tokens` and avoids breaking `OpenAiProviderIntegrationTest:115`, which sets `chat.max-tokens=256` and calls `gateway.complete(CI_SUMMARY, ...)` with `null`. Every feature service already passes its own `properties.get<Feature>().getMaxOutputTokens()` explicitly.)*
- Java defaults (mirrored in `application.yml` and `docker-compose.yml`): `ciSummary.temperature = 0.0`, `qa.temperature = 0.0`, `breakdown.temperature = 0.1`, `breakdown.repairTemperature = 0.0`, `suggestedFix`/`aiChecklist`/`taskSummary`/`boardDraft` `temperature = null` (inherit `chat.temperature = 0.2`), `chat.structuredOutputEnabled = true`, `breakdown.fewShotEnabled = false`, `breakdown.backlogContextEnabled = false`, `breakdown.backlogContextMaxTasks = 10`.
- `AiChatGateway.request(...)` builds `OpenAiChatOptions` (`model`, `temperature`, `maxTokens`, and `responseFormat` when non-null) for `OPENAI`/`GEMINI`, and `ChatOptions` (`model`, `temperature`, `maxTokens`) for `DETERMINISTIC`/other providers.
- Update `AiChatGateway.execute` warning/error logs (lines 346, 355) and `Attempt.model()` fallback (lines 493-496) to log/return `resolved.model()` instead of `providerInfo.model()`.

### D5. Task Breakdown Prompting & Validator-Feedback Repair (`TaskBreakdown*`)
- `TaskBreakdownPrompts`:
  - Keep `ROLE_LINE = "You are DevFlow's task breakdown assistant for software teams."` byte-identical (for `DeterministicTaskBreakdownResponder`).
  - Keep the 910-char `v0`/`v1` system prompt and append `v1`'s verbatim `319`-char defense-in-depth inline JSON line (`320` chars including the leading `\n`; total `SYSTEM` = `1,230` chars: `Output ONLY a valid RFC8259 JSON object (no markdown fences, no commentary) matching {"subtasks":[{"title":"...","description":"...","checklist":["..."]}]} with 3 to 5 subtasks, single-line titles (1-100 chars), plain descriptions (1-3 sentences, 1-500 chars), and 1 to 6 single-line checklist steps (each 1-120 chars).`), plus concise mention via `system(hasExistingTasks, isRepair)` that `BEGIN/END EXISTING TASKS <id>` and `BEGIN/END PREVIOUS DRAFT <id>` (when present) are untrusted data.
  - Keep `user(String requirement)` unchanged in shape (`END REQUIREMENT <id>` at `\z`).
  - Add helper for optional few-shot (2 compact valid examples, disabled by default, omitted on repair and omitted if exceeding `maxPromptChars`) and optional backlog context block (`BEGIN EXISTING TASKS <id>` / `END EXISTING TASKS <id>`).
  - Add `repairUser(...)` mirroring `CiSummaryPrompts.repairUser`: fresh 24-hex boundary ID, `BEGIN REQUIREMENT <id>` ... `END REQUIREMENT <id>`, optional `BEGIN PREVIOUS DRAFT <id>` ... `END PREVIOUS DRAFT <id>` (clipped cleanly; set to `""` on overflow rather than substituting `"(empty response)"` or slicing any closing `END ... <id>`), and bulleted `[HARD]` diagnostics (up to 12, newlines collapsed), enforcing `SYSTEM.length() + repairUser.length() <= maxPromptChars`.
- `TaskBreakdownValidator`:
  - Keep `normalize(TaskBreakdownProposal)` throwing `AiMalformedOutputException` on failure (backward-compatible), capping the joined message passed to `AiMalformedOutputException` (in both `normalize` and `TaskBreakdownService`) to the first `12` errors plus `"; (+<extra> more)"` when `errors.size() > 12` so oversized replies cannot produce multi-KB single `WARN` log lines (still zero raw text).
  - Add `record ValidationResult(TaskBreakdownProposal normalized, List<String> errors)` (with `boolean valid()`) and `validateWithDetails(TaskBreakdownProposal)` collecting **all** `[HARD]` violations with exact field paths/indices and actual vs allowed bounds (never embedding proposal text):
    - Subtask count: `[HARD] subtasks: count is {actual} (allowed 3-5); ...`
    - Null subtask: `[HARD] subtasks[{i}]: subtask entry is null.`
    - Empty / overlong title, description, checklist item: `[HARD] subtasks[{i}].title: field is empty. Provide a concrete non-empty value (1-100 chars).` / `length is {actual} chars (max 100). Shorten by at least {delta} chars.`
    - Checklist size: `[HARD] subtasks[{i}].checklist: has {actual} items (allowed 1-6).`
- `TaskBreakdownService`:
  - Inject `LogSanitizer`, `AiMetrics`, and optional/required `BoardApi` (keep a clean Spring-wired constructor; no test currently calls `new TaskBreakdownService(...)` directly).
  - Preserve check order: `userId` (401) -> `workspaceId` (400) -> sanitize/blank/4000 (400) -> `rateLimiter.check` (429) -> `membership.requireMember` (403) -> optional `BoardApi.findTasksByProject(workspaceId)` (strictly off-transaction, capped to `backlogContextMaxTasks`, `AiTextSanitizer.sanitizeSingleLine`, fail-open on exception/null) -> LLM loop (`1..maxOutputAttempts`).
  - Compute `formatOverhead = gateway.usesNativeStructuredOutput(TaskBreakdownProposal.class) ? 0 : AiChatGateway.structuredFormatOverheadChars(TaskBreakdownProposal.class)` and subtract it from `maxUserChars` on both attempt 1 and repair attempts (clamped via `Math.max(0, ...)`).
  - Attempt 1 uses `user(...)` (with optional few-shot/backlog when enabled) and `temperatureOverride = null` (`0.1`). Attempt `> 1` sanitizes `lastRawText` via `LogSanitizer.sanitize(...)` followed by stripping ANSI escape sequences, control characters except `\n`/`\t`, `\p{Cf}` bidi/format characters, and Unicode tag characters `U+E0000..U+E007F` (without calling `AiTextSanitizer.sanitize`, which strips HTML and caps tokens at 256 chars and would corrupt compact JSON), then passes the result and `lastDiagnostics` into `repairUser(...)` at `temperatureOverride = properties.getBreakdown().getRepairTemperature()` (`0.0`).
  - Pre-check `(long) repairSystem.length() + candidateUser.length() + formatOverhead <= maxPromptChars` **before** incrementing `metrics.recordBreakdownRepairRetry(reason)`: if it overflows, log `WARN` (without prompt content) and `break` to `502 AI_OUTPUT_INVALID`. Likewise, if a retry (`attempt > 1`) throws `AiPromptRejectedException` at runtime (e.g., after a `400`/`422` native-to-legacy fallback exceeds `maxPromptChars`), log `WARN` (no prompt content) and `break` to `502 AI_OUTPUT_INVALID` (while attempt-1 `AiPromptRejectedException` still propagates).
  - On `AiMalformedOutputException`: record `metrics.recordBreakdownWastedTokens(failure.promptTokens(), failure.completionTokens())`; if `attempt < attempts` and the pre-checked repair prompt fits, record `metrics.recordBreakdownRepairRetry(failure.parseFailed() ? "invalid_json" : "validation_failed")` and continue. If `parseFailed` and `rawText` contains ` ``` `, emit the fenced-JSON `[HARD] format: Output contained markdown code fences or invalid JSON...` diagnostic; otherwise emit the invalid-JSON `[HARD] format: Output was not valid RFC8259 JSON matching the required schema...` diagnostic.

### D6. Benchmark Ablation Rationale (`v0..v8`) & Honest Caveats
Protocol: `DevFlow-benchmark` Sealed Eval Vault, `N = 3` trials (`mean ± std`, population std `ddof = 0`), `seed = 42`, `tier = quick`, 100% `TAWOS` (`dev = 60`, `eval = 60` -> 180 eval runs), single backbone `cx/gpt-6.1-terra` via `9router`, same-family judge `cx/gpt-6.1-terra` (`reasoning_effort = medium`, rubric `task_breakdown_invest_v1`), pricing `$0.25/1M` in / `$1.00/1M` out.

| Ver | Rk | Effort / `T` (repair) | `max_tok` | Dev (`mean±std`) | Eval (`mean±std`) | `Δv0` | Gap (`d-e`) | P@1 | P@2 | JSON | INVEST | Self-BLEU | Wasted | Pooled p95 ms (`Δv0`) | Cost/1K (`Δv0`) | Pareto |
|---|---:|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|:---:|
| `v0` | 1 | `low` / `0.2` (blind) | 2048 | `90.15±0.08` | `90.34±0.17` | `0.00` | `-0.19` | `100.00` | `100.00` | `100.00` | `3.58` | `0.0807` | `0.00%` | `10,578.45` (`0.00%`) | `$0.5594` (`0.00%`) | Yes |
| `v1` | 3 | `med` / `0.1` (blind) | 2048 | `90.03±0.39` | `89.97±0.28` | `-0.37` | `+0.06` | `100.00` | `100.00` | `100.00` | `3.53` | `0.0828` | `0.00%` | `9,028.07` (`-14.66%`) | `$0.4172` (`-25.42%`) | Yes |
| `v2` | 9 | `med` / `0.1` (`low`/`0.1`) | 2048 | `90.19±0.28` | `84.35±8.24` | `-5.99` | `+5.84` | `92.22` | `93.33` | `93.33` | `3.40` | `0.1332` | `0.70%` | `18,772.81` (`+77.46%`) | `$0.5977` (`+6.85%`) | — |
| `v3` | 2 | `low` / `0.1` (`low`/`0.0`) | 2048 | `89.86±0.14` | `90.02±0.38` | `-0.32` | `-0.16` | `100.00` | `100.00` | `100.00` | `3.54` | `0.0847` | `0.00%` | `11,910.19` (`+12.59%`) | `$0.8022` (`+43.40%`) | — |
| `v4` | 5 | `none` / `0.1` (s2 `0.0`, rep `low`/`0.0`) | 1200/1600 | `88.78±0.35` | `89.35±0.29` | `-0.99` | `-0.57` | `100.00` | `100.00` | `100.00` | `3.43` | `0.0792` | `0.54%` | `19,813.24` (`+87.30%`) | `$0.9637` (`+72.27%`) | — |
| `v5` | 6 | `low` / `0.0` (`low`/`0.0`) | 1536 | `89.00±0.29` | `88.77±0.36` | `-1.57` | `+0.23` | `100.00` | `100.00` | `100.00` | `3.36` | `0.0956` | `0.00%` | `11,009.80` (`+4.08%`) | `$0.5287` (`-5.49%`) | — |
| `v6` | 7 | `low` / `0.0` (`low`/`0.0`) | 1600 | `87.78±0.34` | `88.04±0.62` | `-2.30` | `-0.26` | `98.89` | `100.00` | `99.44` | `3.34` | `0.1122` | `1.60%` | `9,654.12` (`-8.74%`) | `$0.4873` (`-12.89%`) | — |
| `v7` | 4 | `low` / `0.1` (`low`/`0.0`) | 2048 | `89.54±0.42` | `89.62±0.39` | `-0.72` | `-0.08` | `99.44` | `100.00` | `100.00` | `3.50` | `0.0846` | `0.68%` | `17,922.67` (`+69.43%`) | `$0.5755` (`+2.88%`) | — |
| `v8` | 8 | `low` / `0.1` (`low`/`0.0`) | 2048 | `87.69±0.62` | `88.03±0.08` | `-2.31` | `-0.34` | `100.00` | `100.00` | `100.00` | `3.21` | `0.0750` | `0.00%` | `13,343.72` (`+26.14%`) | `$0.6011` (`+7.45%`) | — |

Why `v1` + `[HARD]`-only repair is chosen over other variants:
- `v1` cuts pooled p95 **`-14.66%`** (`10.58s -> 9.03s`), cost **`-25.42%`** (`$0.5594 -> $0.4172`), mean input tokens **`-32.3%`** (`708.1 -> 479.1`), and mean output tokens **`-22.1%`** (`392.8 -> 306.1`) with `100%` Pass@1/2/JSON/IFEval and `+0.06` dev-eval gap.
- `v2` fired Attempt 2 on `75/360` (`20.8%`) via aggressive soft QUS/INVEST critics, spiking p95 `+77.46%` for flat `INVEST` (`3.54` dev) -> we adopt only its `[HARD]` validator-feedback loop, not soft critics.
- `v3` (2-shot) bloated mean input tokens **`+138.8%`** (`708.1 -> 1,690.9`), raising cost `+43.40%` and p95 `+12.59%` while edging `v1` by only `+0.05` pts (dominated by `v0`) -> few-shot stays **OFF** by default.
- `v4` (2-step) increased p95 **`+87.30%`** (`19.81s`) and cost **`+72.27%`** (`$0.9637`) and dropped `-0.99` vs `v0` (`INVEST 3.43`).
- `v5`/`v6`/`v8` (prohibition-heavy, `2,706–3,385`-char system prompts) induced stub/fixture crutches (`0% -> 40%`), output starvation, fake coding tasks on pure study epics, and `INVEST` collapse (`3.36`, `3.34`, `3.21`).
- Backlog RAG was **never benchmarked** in `v0..v8` -> stays **OFF** by default.
- Per-feature temperatures: `ci_summary` (`gladiator_ci_v4`, `83.07±0.05`) and `project_qa` (`gladiator_qa_safe_v9`, `76.67±0.27`) used `T = 0.0` across all challengers; `task_breakdown` favors `T = 0.1` because greedy `T = 0.0` (`v5`/`v6`) increased `Self-BLEU` echo (`0.0956`/`0.1122` vs `0.0750–0.0847`).

**Honest benchmark caveats:**
1. **Datasets:** 100% `TAWOS` + programmatic 6-constraint `IFEval` metric (PS/PL/IS/IL). Neither `google/IFEval` dataset nor `JSONSchemaBench` was downloaded or run.
2. **Single backbone & same-family judge:** Only `cx/gpt-6.1-terra` was tested (multi-model sweep across `gpt-4o-mini`, `gemini-2.5-flash`, `gemini-3.5-flash-lite` is deferred to T-079 AC2), and the same model family judged `INVEST`.
3. **Ceiling on frontier backbone:** `v0` already hit `100%` Pass@1/2/JSON and `0%` wasted tokens on `cx/gpt-6.1-terra`; the reliability benefits of native `json_schema` and repair retry materialize primarily on smaller/cheaper production models.
4. **`v1` originally lacked repair retry and Agile Tech Lead persona:** `v1` set `include_error_feedback: false` (blind retry) and kept `v0`'s verbatim `ROLE_LINE` (`Principal Agile Tech Lead` appeared in `v3`/`v5..v8`). We pair `v1`'s prompt with `v2+`'s `[HARD]` validator-feedback retry.
5. **Rank #3 vs Pareto:** `v1` (`89.97`) ranks #3 behind `v0` (`90.34`) and `v3` (`90.02`, `+0.05`), but `v3` is Pareto-dominated by `v0`; `v0` and `v1` are the only Pareto-optimal submissions.
6. **`v2` eval collapse:** Driven by `25` transient HTTP `503` errors in Eval Trial 3, not JSON failures (`v2` had the highest Dev score `90.19±0.28`, 0 Dev errors).
7. **Confounded `v1` knobs & proxy note:** `v1` changed native `json_schema`, `reasoning_effort` (`low -> medium`), and `temperature` (`0.2 -> 0.1`) simultaneously; `9router`'s Codex backend could ignore `response_format` without an inline JSON line, justifying the 320-char line.
8. **Prompt-dump size:** `BeanOutputConverter` output was `1,312` chars (not `~950`); `v1`'s `320`-char inline line saves net `994` chars (`-229` prompt tokens).
9. **Evaluator quirks:** Pooled p95 vs trial-mean p95 (`v1` `-14.66%` vs `-14.85%`; `v5` `+4.08%` vs `-3.06%`); `v6` `Pass@2=100%` vs `JSON=99.44%` (evaluator scored `attempts[-1]` instead of `res["output"]`); `v4` `Wasted=0.54%` from failed Step 2 calls while keeping `Pass@1=100%`.
10. **Judge truncation & ceiling bias:** Judge truncated `requirement[:2000]` and `pred_str[:2500]` (`~11.7%` of `v0` outputs; `INVEST` dropped `3.58 -> 3.07` on truncated outputs); only `9/2,028` (`0.44%`) verdicts scored `5/5`.

## Security, Observability, Resilience & Concurrency

- **Security:** All untrusted blocks (`REQUIREMENT`, `EXISTING TASKS`, `PREVIOUS DRAFT`) use fresh 24-hex `SecureRandom` boundary IDs and are declared untrusted data in `SYSTEM`. `PREVIOUS DRAFT` is redacted through `LogSanitizer.sanitize(...)` and clipped before re-sending. Zero raw prompts, drafts, or provider error bodies enter `AiMalformedOutputException`, REST `ProblemDetail`, or logs. `ProviderResponseErrorHandler` reads at most `8 KB` and emits only fixed constant reasons. `TaskBreakdownService` runs auth (401), input validation (400), rate limit (429), and workspace membership (403, IDOR guard) before `BoardApi` or LLM calls. `AiProperties` validates `model` (`<= 128` chars, `^[^\s\p{Cntrl}]*$`) and `temperature` (`0.0..2.0`).
- **Observability:** Existing 4 meters (`devflow.ai.requests`, `devflow.ai.request.latency`, `devflow.ai.tokens`, `devflow.ai.ci_summary`) keep identical names and tag sets. Three low-cardinality counters are added: `devflow.ai.breakdown.repair_retries{reason="validation_failed|invalid_json"}`, `devflow.ai.breakdown.wasted_tokens{type="prompt|completion"}` (incremented only when `> 0`), and `devflow.ai.structured_output.fallbacks{feature="<tag>"}`. Gateway logs report the resolved per-feature `model`.
- **Resilience:** Provider timeouts, Resilience4j exponential retries, and circuit breaker (`aiChat`) remain unchanged. Both `AiMalformedOutputException` and HTTP `400`/`422` `unsupported_response_format` stay outside circuit-breaker failure counts and transport retries. Fallback runs at most once. Optional `BoardApi.findTasksByProject` fails open to an empty list on error.
- **Concurrency:** No outbound LLM call or `BoardApi` read executes inside `@Transactional`. `StructuredOutputSchemaBuilder` caches in `ConcurrentHashMap` with pure CPU/reflection computation (zero blocking I/O inside the lock, safe on Java 21 virtual threads).

## Risks / Trade-offs

- **Gemini OpenAI-compat / proxy schema quirks** → Strip `$schema`/`$id`/`$comment`, keep 320-char defense-in-depth inline JSON line, and support single automatic fallback on HTTP `400`/`422` `unsupported_response_format` plus kill switch `AI_STRUCTURED_OUTPUT_ENABLED=false`.
- **Per-feature `model` typo or unsupported model ID** → Bounded regex prevents injection/whitespace; provider `404`/`400` (`model_not_found`) does not fall back to legacy schema and surfaces `503 AI_PROVIDER_UNAVAILABLE` with resolved `model` logged (no body).
- **Stacked branch on T-080 (PR #105)** → T-081 touches zero T-080 files; PR #105 owns rebasing onto `origin/develop` (`8f1f588`) and renumbering its migration before T-081 merges into `develop`.
- **Few-shot / backlog flags increase cost if enabled** → Both default to `false` and are strictly bounded by `maxPromptChars`.

## Migration Plan

- No DB migration or data backfill. Roll back native structured outputs immediately with `AI_STRUCTURED_OUTPUT_ENABLED=false`, and revert feature temperatures with `AI_CI_SUMMARY_TEMPERATURE=0.2`, `AI_QA_TEMPERATURE=0.2`, `AI_BREAKDOWN_TEMPERATURE=0.2`.
