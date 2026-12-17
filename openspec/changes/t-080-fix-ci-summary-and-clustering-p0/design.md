# Design

## Context

See `proposal.md` for motivation and ticket T-080 acceptance criteria.

Current constraints in DevFlow:
- **Modular monolith boundaries:** `:gitci-impl` depends on `:ai-api` (not `:ai-impl`); `:ai-impl` depends on `:gitci-api` (not `:gitci-impl`). Enforced by Gradle `:verifyModuleBoundaries` and `ModuleBoundaryArchitectureTest` (static Java import and `-api` annotation scan).
- **Stored CI logs:** `ci_failures.raw_log_snippet` is capped at `16,384` UTF-8 bytes by an existing `CHECK` constraint and `CiFailureLogReadRequestedEvent.MAX_BYTES = 16_384`. Inline and HTTPS-fetched logs in `CiLogFetcher` can be up to `512 KB`.
- **Chat gateway:** `AiChatGateway.validate` rejects any prompt where `systemPrompt.length() + userPrompt.length() > devflow.ai.chat.max-prompt-chars` (default `16,000`). `completeText` runs the caller's validator outside the Resilience4j `Retry` and `CircuitBreaker`, throwing `AiMalformedOutputException` on blank/invalid output.
- **Test configuration shadowing:** `backend/app/src/test/resources/application.yml` shadows `backend/app/src/main/resources/application.yml` and runs H2 in PostgreSQL mode with Flyway disabled (`AiProperties` Java defaults apply). Over 22 integration tests set `spring.ai.model.embedding=none`. `ConcurrencySettingsTest` asserts 4 mirrored concurrency/actuator keys remain identical between main and test YAML.
- **Schema environments:** Flyway migrations run on `pgvector/pgvector:pg17` (superuser), `pgvector/pgvector:pg17` (`NOSUPERUSER` without extension privilege), `postgres:17-alpine` (no `vector` extension), and custom non-`public` schemas (e.g., `CiSummaryMigrationIntegrationTest` creates `ai_t031_<uuid>`).
- **Clustering persistence:** All clustering DB access uses `JdbcTemplate` + `TransactionTemplate` (`PROPAGATION_REQUIRES_NEW`, timeout 6s; `SET LOCAL lock_timeout = '2s'`, `SET LOCAL statement_timeout = '4s'`); there are no JPA entities for clustering tables.

## Goals / Non-Goals

**Goals:**
- Guarantee reduced CI failure logs always fit within `devflow.ai.chat.max-prompt-chars` while preserving diverse failure signals and secret redaction (`gladiator_ci_v4` architecture).
- Provide exact-error validator-feedback repair retry (1 retry = 2 total attempts), marker-excluding word count, empty-log skip, and retriable in-place `FALLBACK -> LLM` upgrade on `ai_ci_summaries`.
- Decouple CI clustering embeddings from chat provider selection, expose `ciEmbedding` circuit breaker metrics via Prometheus, unlock application stack trace and non-stack-trace signature export (`VERSION = 2`), and store durable L2-normalized running centroids + a partial HNSW index on `ci_failure_clusters` surviving 7-day log expiry.
- Preserve all existing module boundaries, REST contracts, `DevFlowEvent` schemas, and `AiServiceApi.embed` signature.

**Non-Goals:**
- Enabling Spring AI's `EmbeddingModel` auto-configuration (`spring.ai.model.embedding` stays `none`).
- Adding an untyped `vector` column or dynamic runtime `ALTER TABLE` to change `pgvector` dimension.
- Storing unredacted logs, embeddings, or normalized hashes in REST responses or application logs.
- Changing frontend views or re-running offline/online LLM benchmarks.

## Cross-Module Events & Contracts

No new `DevFlowEvent` is introduced and no existing event payload changes. Existing contracts touched by this flow:

| Contract | Producer / Caller | Consumer / Callee | Pattern | Notes |
|---|---|---|---|---|
| `ci.failure_detected` (`CiFailureDetectedEvent`) | `gitci` (`CiFailureEventOutbox`) | `ai` (`AiEventListeners` -> `AiCiExecutor`) | Durable outbox (async) | Unchanged fields (`pipelineId`, `rawLogReference`, `repo`, `commitSha`, `occurredAt`, `eventId`, `repositoryId`, `workspaceId`, `providerRunId`, `runAttempt`). |
| `ci.failure_log_read_requested` (`CiFailureLogReadRequestedEvent`) | `ai` (`CiLogFetcher`) | `gitci` (`CiFailureLogReader`) | Synchronous request/decision (fail-closed) | Unchanged (`MAX_BYTES = 16_384`). |
| `ci.failure_summarized` (`CiFailureSummarizedEvent`) | `ai` (`AiEventListeners`) | `notification` (`NotificationEventListeners`) | Fire-and-forget after summarization | Emitted when `newlyCreated` is true (initial insert or `FALLBACK -> LLM` upgrade). |
| `ci.failure_recorded` (`CiFailureRecordedEvent`) | `gitci` (`CiLogFetchWorker`) | `gitci` (`CiFailureClusterWorker`) | Fire-and-forget after commit | Unchanged; wakes async worker. |
| `AiServiceApi.embed(EmbeddingInput)` | `gitci` (`CiFailureClusterWorker`) | `ai` (`AiService` -> `CiEmbeddingClient`) | Read-only `-api` call (off-transaction) | Unchanged record signatures (`EmbeddingInput(workspaceId, signature)`, `EmbeddingResult(status, modelKey, values)`). |

## Schema Changes & Table Ownership

- **Migration file:** Append-only Flyway migration at the **next free number** (`V<next>__ci_failure_clustering_hnsw_and_centroid.sql` under `backend/app/src/main/resources/db/migration/`). Existing migrations on `origin/develop` are never modified.
- **Table ownership:**
  - `ci_failure_clusters` — owned by **`gitci`** (altered by the new migration).
  - `ci_failures`, `ci_failure_cluster_jobs` — owned by **`gitci`** (read for backfill; DDL unchanged).
  - `ai_ci_summaries` — owned by **`ai`** (DDL unchanged; existing `source IN ('LLM', 'FALLBACK')` `CHECK` constraint already supports `FALLBACK -> LLM` upgrade).

**Changes on `ci_failure_clusters`:**
1. Unconditional relational columns:
   - `member_count INTEGER NOT NULL DEFAULT 0 CHECK (member_count >= 0)`
   - `centroid_dimensions INTEGER CHECK (centroid_dimensions IS NULL OR (centroid_dimensions BETWEEN 1 AND 1536))`
   - `centroid_model_key VARCHAR(255)`
   - `updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP`
2. Backfill `member_count` from existing `ci_failures` rows where `cluster_id = ci_failure_clusters.id`.
3. Custom-schema-safe `DO $migration$` block:
   - Resolves `v_schema` by checking `pg_attribute` on `ci_failures` in `current_schema()` (via `pg_class` + `pg_namespace` where `nspname = current_schema()` and `relname = 'ci_failures'` and `attname = 'embedding'` and `NOT attisdropped`) joined to `pg_type` (`typname = 'vector'`) and its namespace `tn.nspname`.
   - When `v_schema IS NOT NULL` (`pgvector` column exists):
     - Adds `centroid` and `centroid_sum` qualified with `format('%I.vector(1536)', v_schema)` so custom schemas without `public` on `search_path` succeed.
     - Adds `ck_failure_cluster_centroid`:
       - `centroid IS NULL`, `centroid_sum IS NULL`, `centroid_dimensions IS NULL`, and `centroid_model_key IS NULL` must all be `NULL` together or all `NOT NULL` together, and whenever populated `btrim(centroid_model_key) <> ''` and `member_count >= 1`.
     - Creates partial HNSW cosine index:
       `CREATE INDEX idx_failure_clusters_centroid_hnsw ON ci_failure_clusters USING hnsw (centroid <v_schema>.vector_cosine_ops) WHERE centroid IS NOT NULL;`
       (using pgvector defaults `m = 16, ef_construction = 64`).
   - `ELSE` branch (plain PostgreSQL or `NOSUPERUSER` without `vector`):
     - Adds `ck_failure_cluster_centroid_no_vector` enforcing `centroid_dimensions IS NULL AND centroid_model_key IS NULL` so no orphaned centroid metadata can exist without vector columns.

## Decisions

### D1. CI Summary Budget Synchronization & Reducer (`ai-impl`)
- Add `logBudgetChars` (default `9600`), `maxOutputAttempts` (default `2`), and `maxSignalsChars` (default `960`) to `AiProperties.CiSummary` while keeping `maxLogSizeKb` (default `32`) for backwards compatibility.
- Compute effective budget as:
  `framingOverhead = SYSTEM.length() + CiSummaryPrompts.framingLength(pipelineId, repo, commitSha, signalsBlock)` (`framingLength` excludes `SYSTEM`),
  `maxAllowedLog = max(0, maxPromptChars - framingOverhead - 32)`,
  `effectiveBudget = min(min(logBudgetChars, maxLogSizeKb * 1024), maxAllowedLog)`.
- Upgrade `LogSanitizer` with `reduce` (returning `LogSanitizer.ReducedLog(reducedLog, signalsBlock)`, and preserve `sanitize` / `truncateAroundError` semantics for callers, enforcing strict `<= maxChars` without overflowing via trailing `TRUNCATED_MARKER`):
  - Keep all 6 existing secret patterns and configured custom patterns, adding `github_pat_` (and `client_secret` / extended URI schemes) via linear-time private-key (including unclosed `BEGIN` to end-of-string) and `nextAt`-bounded backward URI-credential scanning (selecting the rightmost `@` followed by a valid host within `[i + 1, nextAt)` so passwords containing `@`/`,`/`;`, IPv6 literals, trailing punctuation, and dangling `@` tokens are all handled in strict `O(n)` time), and ensuring full redaction runs on both `[VERIFIED LOG SIGNALS]` and reduced log text (including when raw input `> 120,000` chars).
  - Strip CR overwrites, ANSI escape sequences (raw ESC `\x1b` and printable `^[[`/`^[]` only), leading timestamps, long progress-dot runs, line length `> 520` (head+tail with `...[mid]...`), spam/dependency-download lines, and benign trailing post-cleanup sections matching explicit post-job markers only (`Post Run`, `Post job cleanup`, `Cleaning up orphan processes` — excluding `git config --local`), aborting stripping if any trailing line has `scoreLine >= 65` or matches a post-cleanup error marker.
  - Score lines across Tier 1 (`100`: compiler, lint, Sphinx, multi-language root-cause patterns), Tier 2 (`65`: build failure, `Caused by:`, `##[error]`, compiler notes), and stack frames (`45`: Java, Python, Node/JS/TS including leading-`/`, Go, Rust), zeroing coverage rows and benign noise (`error=nil`, `0 errors`).
  - Extract optional `[VERIFIED LOG SIGNALS]` (failing tests, normalized repo files, failed hooks/tasks, headlines), stripping any embedded `[VERIFIED LOG SIGNALS]` / `[/VERIFIED LOG SIGNALS]` markers and capping at `maxSignalsChars`.
  - Apply diversity-aware windowing (grouped by test/hook/task/file/step-header/position, merging adjacent windows, prioritizing last/first/reverse-middle) plus a reserved tail (`18%` with Tier 1 signals, `32%` without), and strict `<= effectiveBudget` clamping.
- **Alternative considered:** Raising `maxPromptChars` to 36,000. Rejected because it increases token cost/latency for all AI features and still leaves 32 KB–200 KB logs truncated naively without noise removal.

### D2. Prompt Framing, Validator, Repair Retry & Non-Locking Fallback (`ai-impl`)
- Update `CiSummaryPrompts.SYSTEM` to the concise zero-shot 3-bullet analyst prompt, keeping it starting with `ROLE_LINE` (`DeterministicCiSummaryResponder` checks `system.getText().startsWith(CiSummaryPrompts.ROLE_LINE)` — keep `ROLE_LINE` aligned in both). Keep random 24-hex `BEGIN CI LOG <id>` / `END CI LOG <id>` delimiters around the reduced log, and fence `[VERIFIED LOG SIGNALS]` with matching 24-hex `BEGIN CI SIGNALS <id>` / `END CI SIGNALS <id>` and prior rejected assistant replies (sanitized via `LogSanitizer.sanitize`) with `BEGIN PREVIOUS REPLY <id>` / `END PREVIOUS REPLY <id>`, explicitly instructing the model in `SYSTEM` that all three fenced blocks are untrusted data.
- Add a repair-prompt builder that shrinks **only** the reduced log content inside `BEGIN CI LOG <id>` / `END CI LOG <id>` when assembling the repair prompt (fixing the `gladiator_ci_v4` truncation bug where slicing the tail of `base_user` could cut off `END CI LOG <id>`), and when non-empty `previousReply` shrinks to length `0` under overflow sets it to `""` rather than `"(empty response)"`.
- Update `CiSummaryValidator` to reject empty bullet bodies (including bare `"-"` / `"*"` and `"-   "`) and strip leading `"- "` / `"* "` markers in `countWords` before counting whitespace-delimited tokens (default `maxSummaryWords = 100`).
- Update `CiFailureSummarizerService`:
  - Existing row with `source == LLM` -> return cached `(summaryMarkdown, false)` without fetching log or calling model.
  - Existing row with `source == FALLBACK` -> proceed to retry summarization (do not lock permanently).
  - Fetch log; if null/blank/whitespace-only, or if after final budget shrink `effectiveLogBudget <= 0` or both `reducedLog` and `signalsBlock` are blank -> skip model call and record/retain `FALLBACK_SUMMARY` with `source = FALLBACK`.
  - Call `AiChatGateway.completeText` (outside any `@Transactional`) up to `maxOutputAttempts` (`2` total = 1 initial + 1 repair retry). Retry **only** on `AiMalformedOutputException`, passing sanitized prior reply and exact validator error feedback (never retry `AiPromptRejectedException` / `AI_PROMPT_TOO_LARGE` or `AiProviderUnavailableException`).
  - Persist `FALLBACK` on failure or upgrade an existing `FALLBACK` row in place to `LLM` (via `CiSummaryEntity.upgradeToLlm`, overwriting provenance metadata `(workspaceId, providerRunId, runAttempt, repo, commitSha)` while keeping `LLM` rows immutable; using `saveAndFlush` on the insert path to trigger `DataIntegrityViolationException` inside the `try` block, while `upgradeFallback` calls `save` inside the existing `PESSIMISTIC_WRITE` transaction). Keep persisting `FALLBACK` rows so downstream reads and `CiSummaryStoredLogIntegrationTest` (denied/empty log yields 1 row) remain consistent, while allowing retries to replace them and emit `CiFailureSummarizedEvent` when upgraded from `FALLBACK` to `LLM` (and on initial insert).
- **Alternative considered:** Not persisting `FALLBACK` rows at all. Rejected because `CiSummaryStoredLogIntegrationTest` asserts a row is created for a denied/empty detection, `CiSummarySource.FALLBACK` is an existing schema contract, and persisting `FALLBACK` while allowing in-place upgrade to `LLM` preserves observability of failed attempts without locking recovery.

### D3. Independent Embedding Config & `CiEmbeddingClient` (`ai-impl`, `app`)
- Add `AiProperties.Embedding` under `devflow.ai.embedding` with `EmbeddingProvider { NONE, OPENAI, OPENAI_COMPATIBLE }` (default `NONE`), `baseUrl` (`https://api.openai.com`), `apiKey` (`""`), `model` (`text-embedding-3-small`), `dimensions` (`1536`, `1..1536`), `threshold` (`0.85`, `-1.0..1.0`), `sendDimensions` (`true`), `timeout` (`5s`).
- Wire `devflow.gitci.clustering.threshold` to `${CI_CLUSTERING_THRESHOLD:${AI_EMBEDDING_THRESHOLD:0.85}}` in `application.yml` so existing env vars take precedence while sharing a single threshold default when unset.
- Update `CiEmbeddingClient`:
  - Read `properties.getEmbedding()` exclusively — never gate on `properties.getProvider() == OPENAI`.
  - Safe URL join: trim trailing slashes from `baseUrl`; reject dot-segments and encoded traversal/backslash sequences (`..`, `.`, `%2e`, `%2f`, `%5c`, `\`, case-insensitive) in `rawPath` (failing closed with `UNAVAILABLE`); if the path already ends with `/v1`, `/v1beta/openai`, or `/openai`, append `/embeddings` (nothing if already ending with `/embeddings`), otherwise append `/v1/embeddings`. Preserve HTTPS-only check (with `allowLoopbackHttp` restricted to `127.0.0.1` for tests), no userinfo/query/fragment, `Redirect.NEVER`, and `128 KB` bounded response body.
  - Fail closed (zero outbound HTTP requests, returning `UNAVAILABLE`) when `provider == NONE`, `apiKey` is blank, `baseUrl` is blank/untrusted, or `model` is blank (tests use a dummy key such as `"fixture"`).
  - Include `"dimensions": dimensions` in JSON payload only when `sendDimensions == true`. Verify returned vector length matches configured `dimensions` (`1..1536`), all components finite, and non-zero.
  - Allow normalized multi-line signatures up to `1024` chars and up to `15` `at ` frames (matching `error <kind>[: <msg>]`, `at <frame>`, or `log <template>`), rejecting blank/control chars, raw emails, or sensitive token prefixes.
  - Register `ciEmbedding` in `ObjectProvider<CircuitBreakerRegistry>` using the exact `AiChatClientConfig` pattern (`circuitBreakerRegistry.getIfAvailable(CircuitBreakerRegistry::ofDefaults).circuitBreaker("ciEmbedding", config)`) so `/actuator/prometheus` exports `resilience4j_circuitbreaker_*` metrics.
  - Return `modelKey` as `<provider>:<model>:v2:<dimensions>` (or sanitized provider tag matching `CiFailureClusterWorker`'s `MODEL_KEY` regex).

### D4. Multi-Language Signature Normalization `VERSION = 2` (`gitci-impl`)
- Bump `CiClusterSignature.VERSION = 2` and `MAX_FRAMES = 10` (note: old `v1` `normalized_hash` rows remain isolated by `normalization_version` column).
- Replace the 12-JDK `EXPORT_FRAMES` and 30-class `EXPORT_CLASSES` allow-list gate with:
  1. Bound to `CiLogSanitizer.MAX_SNIPPET` (`16_384`), redact secrets (including `github_pat_`, JWT, private keys, auth headers, `nextAt`-bounded backward URI-credential scanning matching `LogSanitizer`, key-value secrets, API keys) and emails, strip ANSI escapes.
  2. Parse exception/error blocks split by `Caused by:`, stripping timestamps/log prefixes, matching exception classes (`Exception|Error|Throwable`) and error codes (`TS`, `CS`, `E`, `ENOENT`, etc.), and parsing frames across Java/Spring/JUnit, Python (`file.py:fn`), Node/JS/TS (including anonymous `at /path:line:col` normalized to basename/anon without line:col), Go (containing `/`), and Rust.
  3. Select innermost non-empty `Caused by:` block; filter the 17 framework boilerplate prefixes (keeping unfiltered frames if all would be dropped); collapse recursion cycles for `k = 1..5`; keep first `10` frames; normalize `$Proxy\d+` -> `$Proxy` and `\$\d+` -> `""`; keep up to `pkg_depth = 3` trailing dot-segments (`pkg.Class.method`, matching `gladiator_ci_v1`).
  4. Normalize text (timestamps -> `<TS>`, UUID -> `<UUID>`, URL -> `<URL>`, IP[:port] -> `<HOST>`, block/task/pid/user IDs -> `<ID>`, `@hex` -> `@<HASH>`, hex with alpha lookahead -> `<HEX>`, Windows & Unix paths -> `<PATH>`, numbers -> `<NUM>`, emails -> `<EMAIL>`, token cycle collapse on log templates).
  5. Include sparse normalized error message (`max 120` chars) only when `formattedFrames.size() <= 3`.
  6. Non-stack-trace fallback: join up to first 3 non-blank lines with `" | "`, normalize (`max 280` chars), emit `log <template>` (sliced to `1024` chars).
  7. Return `null` **only** when the snippet is null/blank/whitespace-only or produces no usable content after redaction/normalization (e.g., strictly redacted secret/noise lines). Never emit unredacted sensitive tokens in `exportSignature` or `safeLabel`.
  8. Hash: `sha256("gci_v2\n" + canonical)`.

### D5. Persistent Centroids, Padding & HNSW Search (`gitci-impl`)
- `CiClusterDatabase.detect()` checks both `ci_failures.embedding` and `ci_failure_clusters.centroid` + `centroid_sum` have type `vector` with `atttypmod = 1536` in the visible extension schema before setting `vector = true` (degrading to hash mode if missing).
- `CiFailureClusterWorker.validatedVector(EmbeddingResult)` accepts finite non-zero vectors of length `1..1536`, L2-normalizes to unit vector `u` over its native dimension `d`, records `dimensions = d`, and right-zero-pads to `1536` for storage in `vector(1536)`. Right-zero-padding preserves exact cosine similarity (`dot` and norms are unchanged) while keeping a single fixed-dimension column required by pgvector HNSW.
- `CiFailureClusterStore`:
  - `assignInTransaction` remains serialized per repository via `pg_advisory_xact_lock(13724376, hashtext(CAST(? AS text)))`.
  - When a `vector` is present, search `ci_failure_clusters c` directly where `c.repository_id = ? AND c.centroid IS NOT NULL AND c.centroid_model_key = ? AND c.centroid_dimensions = ?` (and `AND c.id = ?` when `exact != null` hash match preserves exact-hash precedence, or restrict to `exact` per existing contract), ordering by `c.centroid <=> CAST(? AS vector) ASC, c.id ASC` (with `LIMIT 50` so pgvector can use the HNSW index, then filtering `similarity >= threshold` and picking highest `similarity`, lowest `c.id` on tie).
  - On new cluster creation (`SEED`) with a vector: insert `member_count = 1`, `centroid = u`, `centroid_sum = u`, `centroid_dimensions = d`, `centroid_model_key = modelKey`, `updated_at = clock_timestamp()`.
  - On joining an existing cluster: increment `member_count = member_count + 1`, `updated_at = clock_timestamp()`. If `vector` is present and the cluster either has `centroid IS NULL` (first vectorized member of a hash-seeded cluster) or matches `centroid_model_key` and `centroid_dimensions`, compute `new_sum = centroid_sum + u` and `centroid = l2_normalize(new_sum)` (falling back to keeping existing centroid if `new_sum` is zero-norm) and persist both.
  - `purge()` continues nulling `ci_failures.embedding` and `model_key` after expiry and deleting clusters with zero remaining `ci_failures` rows, while **never** clearing `ci_failure_clusters.centroid` or `centroid_sum` on expiry so centroids survive the 7-day log purge.
- **Alternative considered:** Approximating centroid update as `l2_normalize(centroid_old * member_count + u)` without `centroid_sum`. Rejected because it diverges from the exact spherical mean of unit vectors (`l2_normalize(sum_i u_i)`) evaluated in `DevFlow-benchmark` whenever `||sum_i u_i|| < member_count`.

## Benchmark Evidence, Matryoshka Note & Discrepancies

### Executed Benchmark Summary (`N = 3`, `seed = 42`, `tier = quick`, `DevFlow-benchmark`)

**CI Summary** (`eval = 38`: 29 `lca-ci-builds-repair`, 7 `logdx-ci`, 2 `icpc25-gha`; 21 `<16 KB`, 17 `>=16 KB`; backbone `cx/gpt-6.1-terra`):

| Variant | Dev | Eval | Δv0 | Pass@1 | Fallback | ROUGE-L | BERTScore | Diag v1.1 | G-Eval |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `v0` (baseline, 32 KB) | 40.79±0.05 | 39.31±0.14 | 0.00 | 52.63% | 47.37% | 0.1196 | 0.3954 | 0.2109 | 3.00 |
| `gladiator_ci_v4` (#1, 9.6 K) | 82.55±0.12 | 83.07±0.05 | +43.76 | 100% | 0.00% | 0.5201 | 0.8640 | 0.6481 | 4.52 |

**CI Clustering** (`eval = 60`: 45 `tracesim-netbeans` Java, 15 `loghub-2k` across 16 systems; embedding model `BAAI/bge-small-en-v1.5` 384d):

| Variant (dim, τ, centroid, HNSW) | Dev | Eval | Δv0 | VecCov | RR@1 | V-Meas | F-Meas | B3-F1 | Purity | InvPur |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `v0` (1536, 0.85, F, F, 12-JDK) | 79.32±0 | 72.90±0 | 0.00 | 0% | 35.71% | 93.03% | 77.67% | 82.35% | 100% | 70.00% |
| `gladiator_ci_v1` (#1; 1536, 0.85, F, F) | 98.21±0 | 98.01±0 | +25.11 | 100% | 100% | 98.83% | 96.78% | 97.21% | 98.33% | 96.67% |
| `gladiator_ci_v8` (#2; 384, 0.865, T, T) | 99.35±0 | 97.28±0 | +24.38 | 100% | 100% | 98.49% | 95.67% | 96.35% | 98.33% | 95.00% |

### Matryoshka Representation Learning (MRL) Note
- `BAAI/bge-small-en-v1.5` (384d native BERT encoder) does **not** support Matryoshka (MRL) truncation; truncating it to 64d/256d compresses the hard-negative tail and slightly reduced eval score (`v2=96.54`, `v3=97.15`). `arena-embed` zero-padded 384d to 1536d for `v1` (mathematically identical cosine similarity to 384d).
- Only `text-embedding-3-small` (1536d native) supports true MRL truncation (`64`/`128`/`256`/`1536`).
- **`text-embedding-3-small` has not yet been benchmarked** in `DevFlow-benchmark` (`arena-embed` aliases that model name to `BAAI/bge-small-en-v1.5`). Consequently, `tau = 0.85` / `0.865` were calibrated on `bge-small-en-v1.5`, not `text-embedding-3-small`; `threshold` remains configurable via `CI_CLUSTERING_THRESHOLD` / `AI_EMBEDDING_THRESHOLD`.

### Recorded Benchmark Discrepancies
1. **Repair retry count:** `gladiator_ci_v4` ran `max_repair_attempts = 2` (1 initial + 2 repairs = 3 total LLM calls), whereas T-080 / rollout spec configures `maxOutputAttempts = 2` (1 initial + 1 repair = 2 total calls).
2. **Empty-log skip:** `gladiator_ci_v4` returned `"(empty CI log)"` and still invoked the LLM; DevFlow adds an explicit short-circuit skipping the model call.
3. **Repair truncation bug:** `gladiator_ci_v4` sliced `base_user` from the end, which could truncate `END CI LOG <id>`; DevFlow shrinks only the log inside `BEGIN/END`.
4. **No combined `v1 + v8` run:** `98.01` is `v1` (`centroid=F, hnsw=F, dim=1536, tau=0.85, pkg_depth=3`) and `97.28` is `v8` (`centroid=T, hnsw=T, dim=384, tau=0.865, pkg_depth=2`); a single combined `v1-sig + v8-centroid/HNSW` submission was not separately measured.
5. **Centroid sum storage:** The benchmark evaluator held `cluster_vec_sums` in RAM; DevFlow persists `centroid_sum` in PostgreSQL to survive restarts and 7-day purge with exact spherical mean semantics.
6. **HNSW post-filter variance:** `v3`/`v4` observed `±0.04` eval std across trial orderings because global HNSW (`ef_search = 40`) post-filtered by `run_id` can crowd out neighbors when many groups share one index; DevFlow queries `LIMIT 50` and documents raising `hnsw.ef_search` if repository count grows very large.
7. **Dataset coverage & `GPTrace`:** `GPTrace` is absent from `DevFlow-benchmark` (not downloaded or loaded). Clustering ran on `tracesim-netbeans` (Java slice only; no Eclipse/Gnome/Ubuntu) and `loghub-2k` (subset of `LogHub-2.0`). No per-dataset breakdowns exist on the sealed eval split.
8. **Other minor notes:** `max_frames` is `10` in both `v1` and `v8` (validator accepts up to `15`); `v4` skipped 5/6 regexes on raw logs `> 120,000` chars before full redaction of output; clustering `Cost/1K` in the report is a synthetic word-count estimate, not OpenAI billing.

## Security, Observability, Resilience & Concurrency

- **Security:**
  - *Authn/Authz & IDOR:* No new endpoints or authorization changes; `CiFailureClusterController` retains JWT auth, workspace membership checks, and per-user/per-workspace Bucket4j rate limits. `CiFailureLogReader` provenance checks are unchanged.
  - *Input validation & injection:* `AiProperties` enforces Jakarta Bean Validation bounds (`@Min`, `@Max`, `@DecimalMin`, `@DecimalMax`, `@NotNull`, `@AssertTrue`, `@Valid`). Untrusted signals, CI logs, and sanitized prior rejected replies stay framed between random 24-hex `BEGIN/END` delimiters (`CI SIGNALS`, `CI LOG`, `PREVIOUS REPLY`) on both initial and repair attempts.
  - *Secret & PII redaction:* `LogSanitizer` keeps all 6 secret patterns + custom patterns + `github_pat_` on both signals and reduced output. `CiClusterSignature` redacts secrets and emails before hashing/export. `CiEmbeddingClient` validates sanitized input and rejects raw emails, control chars, or sensitive tokens. `EmbeddingInput.toString()` remains redacted; raw request/response bodies and credentials are never logged.
  - *SSRF:* `CiEmbeddingClient` enforces `https://` (allowing `http://127.0.0.1` only via the test seam `allowLoopbackHttp`), rejects userinfo/query/fragment, disables redirects (`Redirect.NEVER`), and caps response size at `128 KB`.
- **Observability:**
  - Register `ciEmbedding` in the shared `CircuitBreakerRegistry` (`resilience4j_circuitbreaker_*` exported on internal management port `8081` `/actuator/prometheus`).
  - Keep existing `AiMetrics` (`devflow.ai.ci_summary`, `devflow.ai.requests`, `devflow.ai.request.latency`, `devflow.ai.tokens`) and `devflow.gitci.ci.cluster.*` counters/timers/gauge plus `CiClusteringHealthIndicator`.
  - Keep MDC `correlationId` propagation in `AiCiExecutor` and `CiFailureClusterWorker`; log only failure reason codes/exception types (never prompts, logs, or model answers).
- **Resilience:**
  - Explicit connect/read timeouts on both chat (`5s`/`20s`) and embedding (`2s` connect, configurable `timeout` default `5s` total body deadline).
  - Chat repair retry: at most 1 retry (`maxOutputAttempts = 2`) on `AiMalformedOutputException` only; zero retries on `AI_PROMPT_TOO_LARGE` or `AiProviderUnavailableException`. Embedding transport retry stays capped at 1 retry on transient `IOException`/408/429/5xx within per-workspace quota.
  - Graceful degradation: `FALLBACK` summary persisted and upgradeable in place; embedding unavailable/disabled/timeout falls back to `STACK_HASH`; missing `pgvector` or `NOSUPERUSER` role degrades to hash-only clustering.
- **Concurrency:**
  - Zero outbound LLM or embedding calls inside `@Transactional` (matches `backend-dev` rules; `CiFailureClusterWorker` asserts no active transaction).
  - Cluster assignment and centroid updates remain serialized per repository with `pg_advisory_xact_lock(13724376, hashtext(CAST(? AS text)))` and `FOR UPDATE` on `ci_failures`/`ci_failure_cluster_jobs`, under `lock_timeout = 2s` / `statement_timeout = 4s`.
  - No blocking I/O while holding a `synchronized` monitor (avoiding Java 21 virtual-thread carrier pinning). `CiEmbeddingClient.allow` only touches the in-memory `HashMap` inside `synchronized`.

## Risks / Trade-offs

- **Threshold calibration drift on `text-embedding-3-small`** → Keep `threshold` externally configurable (`CI_CLUSTERING_THRESHOLD` / `AI_EMBEDDING_THRESHOLD`, default `0.85`) and document that `0.85` was calibrated on `bge-small-en-v1.5`.
- **Existing `v1` `normalized_hash` rows will not hash-match new `v2` rows** → `normalization_version` separates `v1` and `v2` intentionally so incompatible hashes never collide; old rows age out cleanly.
- **HNSW post-filtering across many repositories in one table** → Use partial index `WHERE centroid IS NOT NULL`, fetch `LIMIT 50` candidates ordered by distance, and monitor recall if total cluster count grows large (can tune `hnsw.ef_search` or add partitioned/filtered strategies later).
- **Existing tests pinned to legacy `v1` / non-centroid / legacy-fallback contracts** → Update `CiClusterSignatureTest`, `CiFailureClusterIntegrationTest`, `CiFailureClusterVectorIntegrationTest`, `CiEmbeddingClientTest`, `CiFailureSummarizerServiceTest`, `LogSanitizerTest`, and `CiSummaryStoredLogIntegrationTest` explicitly in their respective task groups.
- **Embedding `provider` defaults to `NONE`** → Safe rollout (no surprise outbound calls or startup failure on existing deployments); operators opt in via `AI_EMBEDDING_PROVIDER` and `AI_EMBEDDING_API_KEY`.

## Migration Plan

1. Deploy the append-only Flyway migration (next free number) alongside updated backend code. It is additive and non-destructive: `member_count` is backfilled, `centroid`/`centroid_sum` start `NULL` and populate lazily on new vectorized assignments, and plain Postgres / `NOSUPERUSER` environments skip vector DDL cleanly.
2. **Rollback:** Revert backend deployment and set `AI_EMBEDDING_PROVIDER=none` to stop embedding calls. Because the new columns and partial index are nullable/defaulted, the prior backend binary continues reading/writing `ci_failure_clusters` safely without editing or removing the applied Flyway migration.
