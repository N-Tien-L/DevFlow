# Proposal

## Why

DevFlow's task breakdown endpoint (`POST /api/v1/ai/task-breakdown`, `TaskBreakdownService`) and shared LLM gateway (`AiChatGateway`, `AiProperties`) currently carry three reliability, cost, and configurability gaps:

1. **Prompt-embedded JSON schema instead of native structured outputs:** `AiChatGateway.completeEntity` delegates to Spring AI's `request.call().responseEntity(QuietBeanOutputConverter)`, which appends `BeanOutputConverter.getFormat()` (`1,312` characters for `TaskBreakdownProposal` in the benchmark baseline) as free text to the **user** message instead of passing a native `response_format` of type `json_schema` on OpenAI-compatible providers (`OPENAI` and `GEMINI`). This inflates prompt tokens, mixes format instructions with untrusted user data, and leaves schema adherence purely to prompt-following.
2. **Blind retry on invalid task breakdowns:** When `TaskBreakdownService` receives malformed JSON or a proposal that fails `TaskBreakdownValidator` (which currently throws on the first violation without reporting field indices or actual bounds), it sends the identical prompt again (`maxOutputAttempts = 2`) with no diagnostic feedback or prior draft, wasting tokens and increasing 502 `AI_OUTPUT_INVALID` failures on smaller or stricter models.
3. **Single global model and temperature across all AI features:** `AiChatClientConfig` builds one `OpenAiChatOptions` using a single `OPENAI_MODEL` / `GEMINI_MODEL` and global `devflow.ai.chat.temperature = 0.2`. Analytical features (`ci_summary`, `qa`) cannot default to deterministic `0.0`, `breakdown` cannot default to `0.1` (with `0.0` on repair), and operators cannot override per-feature `model`, `temperature`, or `max-output-tokens` independently.

In `DevFlow-benchmark` (`N = 3`, `seed = 42`, `tier = quick`, `TAWOS` 60 dev / 60 eval items = 180 eval runs, single backbone `cx/gpt-6.1-terra`), `gladiator_breakdown_v1` (single-pass clean prompt + native strict `json_schema` + 320-char defense-in-depth inline JSON line + `temperature = 0.1`) is the only Pareto-optimal challenger alongside baseline `v0`: it keeps `100.00%` Pass@1, Pass@2, JSON validity, and programmatic IFEval with `0.00%` wasted tokens while reducing pooled p95 latency by **`-14.66%`** (`10,578.45 ms -> 9,028.07 ms`) and cost by **`-25.42%`** (`$0.5594 -> $0.4172 / 1K`), at `89.97 ± 0.28` vs `v0`'s `90.34 ± 0.17` (`-0.37` pts, dev-eval gap `+0.06`). By contrast, `v3` (2-shot) increased cost `+43.40%` (`+138.8%` mean input tokens), `v4` (2-step) increased p95 `+87.30%` and cost `+72.27%` (`89.35`), and `v5`/`v6`/`v8` (prohibition-heavy prompts) degraded composite score (`88.77`, `88.04`, `88.03`).

## Related Ticket & Acceptance Criteria

- **Trello:** [T-081: [P1] Upgrade Task Breakdown (Native JSON Schema, Self-Refine Retry, Few-Shot) & Per-Feature AI Routing](https://trello.com/c/1cygn8SX/121-t-081-p1-upgrade-task-breakdown-native-json-schema-self-refine-retry-few-shot-per-feature-ai-routing)
- **Branch stacking:** `feature/T-081-structured-breakdown-and-feature-routing` is branched directly from T-080 (`feature/T-080-fix-ci-summary-and-clustering-p0`, PR #105, currently `OPEN`, SHA `fe5087144ebaac55a3ada73007b3ea0b2f04b0a6`). It does not re-base T-080 onto `origin/develop`.

Verbatim acceptance criteria (with English translations):

1. > "AiChatGateway.completeEntity sử dụng Native JSON Schema (ResponseFormat.Type.JSON_SCHEMA) với fallback an toàn cho provider deterministic."
   - *(`AiChatGateway.completeEntity` uses Native JSON Schema (`ResponseFormat.Type.JSON_SCHEMA`) with a safe fallback for the deterministic provider.)*
2. > "TaskBreakdownService truyền chính xác danh sách lỗi từ TaskBreakdownValidator vào lượt repair-retry thay vì gửi lại prompt cũ."
   - *(`TaskBreakdownService` passes the exact list of errors from `TaskBreakdownValidator` into the repair-retry attempt instead of resending the old prompt.)*
3. > "AiProperties hỗ trợ override model và temperature riêng theo từng AiFeature (ci_summary, qa, breakdown) mà vẫn giữ tương thích ngược cấu hình env hiện tại."
   - *(`AiProperties` supports overriding `model` and `temperature` separately per `AiFeature` (`ci_summary`, `qa`, `breakdown`) while maintaining backward compatibility with existing environment variable configuration.)*
4. > "Benchmark Ablation trên TAWOS + IFEval + JSONSchemaBench ghi nhận cải thiện rõ trên JSON Schema Compliance, Pass@1/Pass@2, Wasted Token Rate, và G-Eval / Pairwise Win Rate."
   - *(Ablation benchmark on TAWOS + IFEval + JSONSchemaBench demonstrates clear improvement on JSON Schema Compliance, Pass@1/Pass@2, Wasted Token Rate, and G-Eval / Pairwise Win Rate. **Evidence caveat:** `DevFlow-benchmark` ran 100% `TAWOS` with a programmatic 6-constraint `IFEval` metric on a single backbone `cx/gpt-6.1-terra`; neither the `google/IFEval` dataset nor `JSONSchemaBench` was downloaded or executed, and baseline `v0` already reached 100% Pass@1/JSON/0% wasted tokens on that model. `v1` achieves its verified gains in latency (`-14.66%` p95) and cost (`-25.42%`) rather than raising composite score above `v0`. See `design.md` for full numbers and caveats.)*

## What Changes

### Native Structured Outputs & Safe Fallback (`ai-impl`)
- Add `StructuredOutputSchemaBuilder` to normalize and cache (per `Class<?>`) JSON Schemas produced by `QuietBeanOutputConverter` / Spring AI `BeanOutputConverter`: strip `$schema`/`$id`/`$comment`, enforce `additionalProperties: false`, populate `required` with all object properties, convert `@Nullable` record components (including `SuggestedFixDraft.diff` and `SuggestedFixDraft.caveats`) to nullable type arrays `["<type>", "null"]`, and set `strict = true` only when the resulting schema is strict-compatible.
- Update `AiChatGateway.completeEntity` to send `ResponseFormat.Type.JSON_SCHEMA` (via `OpenAiChatOptions`) without the legacy `QuietBeanOutputConverter` text dump in the user prompt when the active provider is `OPENAI` or `GEMINI` and `devflow.ai.chat.structured-output-enabled=true`.
- Retain legacy text-format `QuietBeanOutputConverter` handling for `DETERMINISTIC`, non-OpenAI/Gemini providers (such as test `stub`), and when `structured-output-enabled=false`.
- Extend `ProviderResponseErrorHandler` to classify HTTP `400`/`422` errors rejecting `response_format`/`json_schema`/`strict` into a fixed, body-free constant reason `unsupported_response_format` (reading at most `8 KB`, mirroring `isQuotaExhausted`), and fall back **once** in `AiChatGateway.completeEntity` to legacy text format (after verifying combined prompt length `<= maxPromptChars`, recording `devflow.ai.structured_output.fallbacks{feature}`), never falling back on `401`/`403`/`404`/`429`/`5xx` or unrelated `400` errors.
- Add a new backward-compatible `AiChatGateway.completeEntity` overload accepting an optional `temperatureOverride` and a bounded `Consumer<StructuredAttemptFailure>` callback so callers can obtain sanitized-ready raw attempt diagnostics and wasted token counts without storing raw text in `AiMalformedOutputException`.

### Task Breakdown Prompting & Repair Retry (`ai-impl`)
- Upgrade `TaskBreakdownPrompts` to the clean single-pass `gladiator_breakdown_v1` system prompt (preserving `ROLE_LINE` and adding the 320-char defense-in-depth inline JSON line) with 24-hex random `BEGIN/END REQUIREMENT <id>` boundaries.
- Add optional, **off-by-default** configuration flags for 2 compact few-shot examples (`fewShotEnabled = false`, omitted on repair) and read-only workspace backlog context (`backlogContextEnabled = false`, `backlogContextMaxTasks = 10`, fetched via `BoardApi.findTasksByProject(workspaceId)` strictly outside any transaction after auth/rate-limit/membership checks, fenced inside 24-hex `BEGIN/END EXISTING TASKS <id>`, failing open on error).
- Upgrade `TaskBreakdownValidator` with `validateWithDetails` to collect **all** `[HARD]` contract violations (exact field paths/indices and actual vs allowed bounds) instead of failing on the first rule.
- Upgrade `TaskBreakdownService` to replace blind retries with targeted validator-feedback repair retry (up to `maxOutputAttempts`, default `2`) using `repairTemperature` (default `0.0`), passing the `LogSanitizer`-redacted, clipped previous draft fenced inside fresh 24-hex `BEGIN/END PREVIOUS DRAFT <id>` delimiters alongside exact `[HARD]` diagnostics, strictly keeping `SYSTEM + repairUser <= maxPromptChars` without slicing any closing delimiter.
- Handle unparseable JSON and markdown-fenced failures via the bounded `StructuredAttemptFailure` capture and record `devflow.ai.breakdown.repair_retries{reason}` and `devflow.ai.breakdown.wasted_tokens{type}` in `AiMetrics` without modifying any existing meter tags.

### Per-Feature AI Routing & Configuration (`ai-impl`, `app`, `docker-compose.yml`)
- Extend `AiProperties` with optional per-feature `model` (validated max 128 chars, no whitespace/control chars; blank treated as unset) and `temperature` (`0.0..2.0`) across `Chat`, `Breakdown`, `CiSummary`, `Qa`, `SuggestedFix`, `AiChecklist`, `TaskSummary`, and `BoardDraft`, plus `Chat.structuredOutputEnabled` (`true`) and the new `Breakdown` flags (`repairTemperature = 0.0`, `fewShotEnabled = false`, `backlogContextEnabled = false`, `backlogContextMaxTasks = 10`).
- Set Java and `application.yml` default temperatures to `ci_summary = 0.0`, `qa = 0.0`, `breakdown = 0.1`, leaving the remaining features `null` (inheriting global `devflow.ai.chat.temperature = 0.2`).
- Add `AiProperties.ResolvedFeatureOptions` and `resolveFeatureOptions(...)` and propagate resolved `model`, `temperature`, `maxTokens`, and optional `responseFormat` through `AiChatGateway` (`OpenAiChatOptions` for `OPENAI`/`GEMINI`, `ChatOptions` otherwise), updating gateway warning/error logs and `Attempt.model()` fallback to report the resolved model.
- Wire new `AI_*` environment variables with backward-compatible safe defaults in `backend/app/src/main/resources/application.yml` and `docker-compose.yml`.

## Capabilities

### New Capabilities
- `task-breakdown`: Native strict JSON Schema structured output with safe unsupported-schema fallback, clean single-pass `gladiator_breakdown_v1` prompting, off-by-default few-shot and backlog context hooks, and targeted hard-validator-feedback repair retry with bounded redaction and Micrometer observability.
- `ai-feature-routing`: Per-`AiFeature` `model`, `temperature`, and `maxTokens` resolution with backward-compatible fallback to global defaults, Jakarta validation bounds, and gateway propagation without changing existing metric tag sets.

### Modified Capabilities
- *(None — existing `ai-suggested-fix-and-checklist` REST endpoints, response schemas, error codes, and authorization rules remain unchanged.)*

## Impact

- **Affected modules & ownership (`AGENTS.md` Section 1.1):**
  - `ai-impl` — owned by **Tien Lam** (`@tienlam15`, GitHub `@N-Tien-L`); request PR review for all `ai-impl` changes.
  - `app` (`backend/app/src/main/resources/application.yml` and config/observability tests) — shared bootstrap, coordinated by **Xuan Le** (`@xuanle2`) and **Tien Lam** (`@tienlam15`).
  - `docker-compose.yml` — owned by **Xuan Le** (`@xuanle2`, GitHub `@lvXuankg`).
- **Unchanged modules/contracts:** `:common`, `:ai-api`, `:board-api`, `:auth-api`, `:gitci-api`, `AiServiceApi`, `TaskBreakdownRequest`, `TaskBreakdownProposal`, existing REST paths/status codes, and existing `DevFlowEvent` records remain untouched. Zero new `impl -> impl` dependencies or external libraries.
- **Database:** **No** database schema changes and **no** Flyway migration required.
- **Out of scope:**
  - Any database migration or edits to existing migrations.
  - Any frontend UI or API client changes.
  - Changes to `AiChatGateway.completeEntityWithSystemSchema` text-schema path (or `TaskSummaryService` / `BoardDraftService` behavior).
  - Re-running LLM benchmarks or editing files inside `DevFlow-benchmark`.
  - Downloading or executing `JSONSchemaBench` or the `google/IFEval` dataset.
  - Adopting `v4` multi-step decomposition or `v5`/`v6`/`v8` prohibition-heavy prompts.
  - `T-082` prompt-injection safety gate or `BEGIN`/`END` delimiter-spoof stripping.
  - Soft quality-critic retries from `v2` (only hard contract violations trigger repair retry).
  - Rebasing T-080 onto `origin/develop`, touching any T-080-modified file (`CiFailureSummarizerService`, `CiSummaryRepository`, etc.), or resolving T-080's `V43` migration collision with `origin/develop` (handled in PR #105).
