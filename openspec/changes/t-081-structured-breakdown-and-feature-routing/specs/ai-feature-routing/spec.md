# Spec Delta

## Purpose

Allow operators and services to configure per-feature LLM model, temperature, and output-token overrides across all DevFlow AI capabilities while preserving backward-compatible global defaults and existing Prometheus metric tag sets.

## ADDED Requirements

### Requirement: Per-feature model, temperature, and token configuration
`devflow.ai` configuration SHALL support optional per-feature `model` and `temperature` overrides (alongside output-token caps) across every `AiFeature` (`ci_summary`, `qa`, `breakdown`, `chat`, `suggested_fix`, `ai_checklist`, `task_summary`, `board_draft`). Default temperatures in both Java properties and `application.yml` SHALL be `0.0` for `ci_summary`, `0.0` for `qa`, `0.1` for `breakdown`, and unset (`null`) for `suggested_fix`, `ai_checklist`, `task_summary`, and `board_draft`.

#### Scenario: Default temperatures apply without YAML when test config shadows main file
- **WHEN** `AiProperties` is instantiated with no `application.yml` overrides (as in shadowed test configurations)
- **THEN** `ci_summary` resolves `temperature = 0.0`, `qa` resolves `temperature = 0.0`, `breakdown` resolves `temperature = 0.1` (with `repairTemperature = 0.0`), and `suggested_fix`, `ai_checklist`, `task_summary`, `board_draft`, and `chat` resolve `temperature = 0.2`

#### Scenario: Environment variables override feature model, temperature, and max tokens
- **WHEN** `AI_BREAKDOWN_MODEL`, `AI_BREAKDOWN_TEMPERATURE`, `AI_BREAKDOWN_MAX_TOKENS`, `AI_CI_SUMMARY_MODEL`, `AI_CI_SUMMARY_TEMPERATURE`, `AI_CI_SUMMARY_MAX_TOKENS`, `AI_QA_MODEL`, `AI_QA_TEMPERATURE`, `AI_QA_MAX_TOKENS`, or `AI_CHAT_MODEL` are supplied via `application.yml` or `docker-compose.yml`
- **THEN** the matching feature resolves those exact configured values, and unset variables in `docker-compose.yml` fall back to explicit typed defaults rather than empty strings for numeric or boolean properties

#### Scenario: Unset optional feature temperature inherits global chat temperature
- **WHEN** `devflow.ai.chat.temperature` is changed to `0.4` and `devflow.ai.suggested-fix.temperature` is unset
- **THEN** `SUGGESTED_FIX` resolves `temperature = 0.4`, while `CI_SUMMARY` remains `0.0` unless explicitly overridden

#### Scenario: Invalid per-feature temperature or model override fails validation
- **WHEN** configuration sets a per-feature `temperature` outside `0.0..2.0` (or `NaN`/`Infinity`), or a `model` override exceeding `128` characters or containing whitespace or control characters
- **THEN** configuration validation fails at startup rather than dispatching invalid routing parameters to the provider

### Requirement: Backward-compatible fallback and property validation
When a feature's `model` override is unset or blank, resolution SHALL fall back to the active provider's default model (`OPENAI_MODEL` or `GEMINI_MODEL`). When a caller omits `maxTokens`, resolution SHALL keep `devflow.ai.chat.max-tokens`. Configuration binding SHALL reject `temperature` outside `0.0..2.0`, `model` longer than `128` characters, and `model` values containing whitespace or control characters.

#### Scenario: Legacy env configuration without per-feature overrides keeps working
- **WHEN** only `AI_PROVIDER`, `OPENAI_API_KEY`, `OPENAI_MODEL` (or `GEMINI_*`), and `AI_MAX_TOKENS` are configured
- **THEN** every feature uses the active provider's default model and `gateway.complete(..., null)` preserves `devflow.ai.chat.max-tokens`

#### Scenario: Blank programmatic model override falls back to provider default
- **WHEN** a feature's `model` is `null`, `""`, or whitespace-only during resolution
- **THEN** `resolveFeatureOptions` returns the trimmed active provider default model

#### Scenario: Invalid model or temperature fails startup validation
- **WHEN** configuration supplies `temperature = -0.1`, `temperature = 2.5`, a `model` of `129` characters, or a `model` containing a space or newline/control character
- **THEN** Jakarta Bean Validation on `AiProperties` rejects the configuration at startup

#### Scenario: Invalid breakdown repair temperature or backlog cap fails startup validation
- **WHEN** configuration supplies `devflow.ai.breakdown.repair-temperature = 2.1` or `devflow.ai.breakdown.backlog-context-max-tasks = 0` or `51`
- **THEN** Jakarta Bean Validation on `AiProperties` rejects the configuration at startup

### Requirement: Gateway option propagation and model reporting
`AiChatGateway` SHALL propagate resolved `model`, `temperature`, `maxTokens`, and optional `responseFormat` using `OpenAiChatOptions` for `OPENAI`/`GEMINI` and `ChatOptions` otherwise, with caller overrides taking precedence. Logs and `Attempt.model()` fallback SHALL report the resolved model without altering existing `AiMetrics` tag sets.

#### Scenario: OpenAI and Gemini requests carry per-feature model and temperature
- **WHEN** `PROJECT_QA` and `TASK_BREAKDOWN` execute with distinct configured models and temperatures against `OPENAI` or `GEMINI`
- **THEN** each outgoing JSON request body contains that feature's exact `model`, `temperature` (including `0.0`), and `max_tokens`, and a `temperatureOverride` (such as `0.0` on breakdown repair) overrides the feature default for that call only

#### Scenario: Deterministic provider does not receive OpenAiChatOptions
- **WHEN** a call executes against `DETERMINISTIC` or a non-OpenAI/Gemini provider
- **THEN** `AiChatGateway` passes standard `ChatOptions` without `responseFormat` and completes without error

#### Scenario: Provider response omitting model falls back to resolved feature model
- **WHEN** a provider returns a completion with a blank or null `model` field (or fails/rejects output on a feature configured with an override model)
- **THEN** `Attempt.model()` and gateway warning/error logs report the resolved feature model rather than the global provider default model

#### Scenario: Existing Prometheus meter names and tag sets remain unchanged
- **WHEN** LLM requests complete and `/actuator/prometheus` is scraped
- **THEN** `devflow_ai_requests_total`, `devflow_ai_request_latency_seconds`, and `devflow_ai_tokens_total` keep only their existing `{feature, result}` and `{feature, type}` labels without adding a `model` label
