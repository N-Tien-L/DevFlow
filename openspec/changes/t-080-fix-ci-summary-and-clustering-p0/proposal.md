# Proposal

## Why

Two P0 architectural defects currently degrade DevFlow's CI failure intelligence pipeline in production:

1. **CI Failure Summary budget mismatch & missing repair flow:** `devflow.ai.ci-summary.max-log-size-kb` defaults to `32` KB (`32,768` chars, plus trailing truncation markers), while `AiChatGateway` rejects combined system + user prompts above `devflow.ai.chat.max-prompt-chars` (`16,000` chars) with `AI_PROMPT_TOO_LARGE`. Combined with `LogSanitizer`'s naive error truncation, `CiSummaryValidator.countWords` counting the 3 `"- "` bullet markers, missing validator-feedback repair retry, missing empty-log skip, and `FALLBACK_SUMMARY` permanently locking idempotency, real CI logs (`>= 16 KB`) fail into fallback (`47.37%` fallback rate on the `DevFlow-benchmark` quick eval vault).
2. **CI Failure Clustering blocked from vector search:** `CiClusterSignature` rejects export whenever any extracted frame falls outside a 12-frame JDK allow-list (`exportSignature == null`), `CiEmbeddingClient` disables embeddings whenever `AI_PROVIDER != openai` (e.g., `gemini`), uses a hardcoded `v1/embeddings` path join and 5-frame symbol-only validator, keeps its `ciEmbedding` circuit breaker unregistered from `CircuitBreakerRegistry`, and `CiFailureClusterStore` performs unindexed `DISTINCT ON` scans over `ci_failures.embedding` rows that are purged after 7 days.

Benchmark ablations (`N=3`, `seed=42`, `tier=quick`, `DevFlow-benchmark`) show `gladiator_ci_v4` raising CI summary composite score from `39.31 ± 0.14` to `83.07 ± 0.05` (fallback `47.37% -> 0.00%`, `Diag v1.1` `0.2109 -> 0.6481`), and `gladiator_ci_v1` / `gladiator_ci_v8` raising CI clustering composite score from `72.90 ± 0` to `98.01 ± 0` (`v1`) / `97.28 ± 0` (`v8`) (vector coverage `0% -> 100%`, `RR@1` `35.71% -> 100%`, `V-Measure` `93.03% -> 98.83%` `v1` / `98.49%` `v8`).

## Related Ticket & Acceptance Criteria

- **Trello:** [T-080: [P0] Fix CI Summary Log Budget/Reducer & Unlock CI Failure Vector Clustering](https://trello.com/c/ahV3zlIs/120-t-080-p0-fix-ci-summary-and-clustering-p0)

Verbatim acceptance criteria (with English translations):

1. > "Log CI kích thước 16KB–200KB sau khi đi qua LogSanitizer reducer không còn bị AiChatGateway từ chối PROMPT_TOO_LARGE; Fallback Rate trên bộ LogDx-CI / lca-ci-builds-repair giảm rõ rệt."
   - *(CI logs sized 16 KB–200 KB passing through the `LogSanitizer` reducer are no longer rejected by `AiChatGateway` with `PROMPT_TOO_LARGE`; fallback rate on LogDx-CI / lca-ci-builds-repair drops sharply.)*
2. > "CiFailureSummarizerService có repair-retry khi fail validator, đếm từ không tính dấu \"- \", và không khóa vĩnh viễn bản ghi fallback."
   - *(`CiFailureSummarizerService` performs repair-retry on validator failure, word counting excludes `"- "`, and fallback records do not permanently lock idempotency.)*
3. > "CI Failure Clustering chạy được embedding độc lập kể cả khi AI_PROVIDER=gemini; các stack trace ứng dụng (Spring/JUnit/Node/Python) không còn bị export=null rơi về hash-only."
   - *(CI failure clustering runs embeddings independently even when `AI_PROVIDER=gemini`; application stack traces (Spring/JUnit/Node/Python) no longer get `export=null` and drop to hash-only.)*
4. > "Migration mới tạo HNSW index trên pgvector, lưu centroid/medoid bền vững sau 7 ngày purge log, và expose metrics của ciEmbedding CircuitBreaker qua /actuator/prometheus."
   - *(A new migration creates a `pgvector` HNSW index, persists a durable cluster centroid/medoid surviving the 7-day log purge, and exposes `ciEmbedding` CircuitBreaker metrics via `/actuator/prometheus`.)*
5. > "Chạy benchmark Ablation trên TraceSim_EMSE + GPTrace + LogDx-CI chứng minh Δmetric dương (tăng Inverse Purity, V-Measure/F-Measure, và diagnosis_score)."
   - *(Run ablation benchmarks on TraceSim_EMSE + GPTrace + LogDx-CI demonstrating positive metric deltas on Inverse Purity, V-Measure/F-Measure, and `diagnosis_score`. Note: GPTrace is absent from `DevFlow-benchmark` and `text-embedding-3-small` has not been executed; see `design.md` for exact executed datasets and discrepancies.)*

## What Changes

### CI Failure Summary (`ai-impl`, `app`)
- Synchronize log reduction budget dynamically to `maxPromptChars - SYSTEM.length() - framingOverhead - 32`, capped by `min(logBudgetChars, maxLogSizeKb * 1024)` (default `logBudgetChars = 9600`).
- Upgrade `LogSanitizer` with ANSI/timestamp/benign-post-cleanup/dependency-download noise stripping, multi-language error scoring, diversity-aware multi-failure windowing + reserved tail, optional `[VERIFIED LOG SIGNALS]` extraction (default `maxSignalsChars = 960`), and `github_pat_` redaction while keeping all existing secret patterns and strict `<= budgetChars` output enforcement.
- Upgrade `CiSummaryPrompts` to the zero-shot 3-bullet analyst prompt preserving random 24-hex `BEGIN CI LOG <id>` / `END CI LOG <id>` boundaries, keeping `ROLE_LINE` compatibility with `DeterministicCiSummaryResponder`, and adding exact framing length and repair-prompt helpers that shrink only the log inside the delimiters.
- Update `CiSummaryValidator` to exclude `"- "` / `"* "` bullet markers from word counts and reject empty bullet bodies.
- Update `CiFailureSummarizerService` to skip the LLM call on blank/empty logs, perform up to 1 validator-feedback repair retry (`maxOutputAttempts = 2` total calls; no retry on `AI_PROMPT_TOO_LARGE` or provider error), and allow `source = FALLBACK` rows in `ai_ci_summaries` to be retried and upgraded to `LLM` in place while keeping `LLM` rows idempotent and performing all outbound calls outside `@Transactional`.

### CI Failure Clustering (`ai-impl`, `gitci-impl`, `app`)
- Decouple embedding settings into `devflow.ai.embedding.{provider,base-url,api-key,model,dimensions,threshold,send-dimensions,timeout}` (with `EmbeddingProvider { NONE, OPENAI, OPENAI_COMPATIBLE }`), independent of chat `devflow.ai.provider`.
- Update `CiEmbeddingClient` to read `devflow.ai.embedding.*`, support safe embedding URL joining without duplicate `/v1` (preserving `/v1beta/openai/embeddings`, HTTPS/SSRF restrictions, and bounded responses), allow normalized multi-line signatures up to 15 frames and 1024 chars, optionally omit `"dimensions"` when `sendDimensions=false`, support configurable dimensions (`1..1536`), and register `ciEmbedding` in the shared `CircuitBreakerRegistry` for Prometheus export.
- Upgrade `CiClusterSignature` (`VERSION = 2`) to replace the 12-JDK allow-list with secret/PII/path/URL/timestamp/UUID/IP/hex/number redaction, 17-prefix framework boilerplate filtering (with empty-guard), recursion cycle collapse (`k = 1..5`), innermost `Caused by:` selection, up to `MAX_FRAMES = 10` multi-language frames (Java/Spring/JUnit, Python, Node/JS/TS including anonymous frames, Go, Rust), sparse normalized error messages (`<= 3` frames), and non-stack-trace `log <template>` fallback.
- Add an append-only Flyway migration (next free number) adding persistent centroid columns (`member_count`, `centroid`, `centroid_sum`, `centroid_dimensions`, `centroid_model_key`, `updated_at`) to `ci_failure_clusters`, backfilling `member_count`, and creating a partial HNSW cosine index (`WHERE centroid IS NOT NULL`) inside a schema-safe `DO` block that degrades cleanly on plain PostgreSQL, non-superuser roles, and custom schemas.
- Update `CiClusterDatabase`, `CiFailureClusterWorker`, and `CiFailureClusterStore` to validate/pad L2-normalized vectors into `vector(1536)`, search persistent cluster centroids with `centroid_model_key` and `centroid_dimensions` isolation, inclusive `>= threshold` (default `0.85`), and deterministic `c.id ASC` tie-breaking, update `centroid_sum` and `centroid = l2_normalize(centroid_sum + u)` under the per-repository `pg_advisory_xact_lock`, and keep cluster centroids intact when 7-day log expiry purges `ci_failures.embedding`.
- Wire new `AI_CI_LOG_BUDGET_CHARS` and `AI_EMBEDDING_*` environment variables in `application.yml` and `docker-compose.yml`.

## Capabilities

### New Capabilities
- `ci-failure-summary`: Synchronized log budgeting, secret-redacting diversity-aware multi-failure log reduction, bounded 3-bullet zero-shot prompt framing, marker-excluding summary validation, empty-log short-circuiting, single validator-feedback repair retry, and non-locking fallback persistence.

### Modified Capabilities
- `ci-failure-clustering`: Independent embedding provider configuration and `ciEmbedding` circuit breaker observability, multi-language normalized signature extraction (`v2`) replacing the 12-JDK allow-list, and persistent L2-normalized running cluster centroids with a partial `pgvector` HNSW index surviving 7-day log purge.

## Impact

- **Affected modules & ownership (`AGENTS.md` Section 1.1):**
  - `ai-impl` — owned by **Tien Lam** (`@tienlam15`, GitHub `N-Tien-L`); coordinate PR review for all `ai-impl` changes.
  - `gitci-impl` & Docker local (`docker-compose.yml`) — owned by **Xuan Le** (`@xuanle2`, GitHub `lvXuankg`).
  - `app` (append-only Flyway migration, `application.yml`, cross-module/schema tests) — shared bootstrap, coordinated by `@xuanle2` and `@tienlam15`.
- **Unchanged modules/contracts:** `:common`, `:ai-api`, `:gitci-api`, `AiServiceApi.embed`, REST endpoint paths, and existing `DevFlowEvent` records remain backwards-compatible. No new `impl -> impl` dependencies or external libraries are introduced.
- **Database:** One append-only migration (next free number) altering `ci_failure_clusters` (`gitci`-owned). Existing migrations on `origin/develop` are untouched.
- **Out of scope:**
  - Frontend UI changes or new REST endpoints.
  - Re-running LLM benchmarks or modifying `DevFlow-benchmark`.
  - Downloading or adding the GPTrace dataset (not present in `DevFlow-benchmark`).
  - Editing `V38` or any existing Flyway migration on `origin/develop`.
  - Replacing Spring AI's `ChatModel` wiring or enabling `spring.ai.model.embedding` auto-config.
  - Altering `CiLogSanitizer`'s 16 KB `raw_log_snippet` DB column `CHECK` constraint (or `CiFailureLogReadRequestedEvent.MAX_BYTES`).
  - Live `text-embedding-3-small` API benchmarking / threshold recalibration.
