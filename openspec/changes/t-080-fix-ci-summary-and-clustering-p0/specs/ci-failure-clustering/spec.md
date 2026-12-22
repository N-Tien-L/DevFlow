# Spec Delta

## ADDED Requirements

### Requirement: Independent embedding configuration and observability
The system SHALL configure CI clustering embeddings independently under `devflow.ai.embedding.*` (`provider`, `base-url`, `api-key`, `model`, `dimensions`, `threshold`, `send-dimensions`, `timeout`) decoupled from `devflow.ai.provider`, join the embeddings endpoint path safely without duplicating `/v1` while enforcing HTTPS/SSRF and bounded-response checks, and register the `ciEmbedding` circuit breaker in the shared `CircuitBreakerRegistry` for Prometheus export.

#### Scenario: Embeddings run while chat uses Gemini or deterministic mode
- **WHEN** `devflow.ai.provider` is `gemini` or `deterministic` and `devflow.ai.embedding.provider` is `openai` or `openai_compatible` with a valid API key and trusted HTTPS endpoint
- **THEN** embedding requests succeed against the configured embedding endpoint without changing the chat provider

#### Scenario: Endpoint URL joining avoids duplicate version segments
- **WHEN** `devflow.ai.embedding.base-url` ends with `/v1` (such as `https://api.openai.com/v1`) or `/v1beta/openai` (such as Gemini's OpenAI-compatible base URL)
- **THEN** requests target `/v1/embeddings` or `/v1beta/openai/embeddings` respectively without producing `/v1/v1/embeddings`

#### Scenario: Untrusted scheme, disabled provider, or missing credentials fail closed
- **WHEN** `devflow.ai.embedding.provider` is `none`, the API key is blank, or the base URL uses disallowed `http://`, userinfo, query, or fragment
- **THEN** the client issues zero outbound HTTP requests and returns `UNAVAILABLE` so clustering falls back to normalized hash matching

#### Scenario: Circuit breaker state is exposed to Prometheus
- **WHEN** an operator scrapes `/actuator/prometheus` on the internal management port
- **THEN** Resilience4j metrics for the `ciEmbedding` circuit breaker instance are exported

### Requirement: Multi-language normalized cluster signature
The system SHALL extract version-2 (`VERSION = 2`) normalized signatures across Java/Spring/JUnit, Python, Node/JS/TS, Go, and Rust without a 12-JDK allow-list, redacting secrets, emails, paths, URLs, timestamps, UUIDs, IPs, hex/hashes, and numbers, filtering boilerplate with an empty-guard, collapsing recursion cycles (1 to 5), selecting up to 10 frames, and falling back to `log <template>`.

#### Scenario: Application stack trace is exported for embedding
- **WHEN** a failure log contains a Java/Spring/JUnit, Python, Node/JS/TS (including anonymous frames), Go, or Rust stack trace with application frames
- **THEN** the extracted signature has `version = 2`, a non-null sanitized `exportSignature` (at most 10 frames from the innermost `Caused by:` block, `<= 1024` chars, accepted by the embedding client up to 15 frames), strips paths/line numbers/UUIDs/timestamps/secrets (including `github_pat_`), filters the 17 boilerplate prefixes (keeping original frames if all would be dropped), collapses repeated frame cycles of length 1 to 5, and includes a sparse normalized error message when 3 or fewer frames remain

#### Scenario: Non-stack-trace failure yields a normalized log template
- **WHEN** a non-blank failure log has no recognized stack-trace frames or exception class (such as a structured service log line)
- **THEN** the system normalizes up to the first 3 non-blank lines into a `log <template>` signature instead of returning null

#### Scenario: Truly blank or un-redacted unusable input returns no signature
- **WHEN** a failure snippet is null, blank, whitespace-only, or reduces to unusable/un-redacted secret-only content (or exceeds embedding input validation bounds)
- **THEN** signature extraction yields no signature, manual cluster submission returns HTTP `409` without creating a generic empty cluster, and the embedding client rejects any invalid payload with `UNAVAILABLE`

### Requirement: Persistent running cluster centroid and HNSW index
The system SHALL persist `member_count`, `centroid`, `centroid_sum`, `centroid_dimensions`, `centroid_model_key`, and `updated_at` on `ci_failure_clusters` using a fixed `vector(1536)` column with L2-normalized right-zero-padding for dimensions `1..1536`, a partial HNSW cosine index, and exact running-mean updates serialized per repository that survive 7-day log purge.

#### Scenario: Cluster centroid survives 7-day log and member embedding purge
- **WHEN** a cluster's member failure logs expire after 7 days and the retention job clears `ci_failures.raw_log_snippet` and `ci_failures.embedding`
- **THEN** the cluster row retains its `centroid`, `centroid_sum`, `centroid_dimensions`, `centroid_model_key`, and `member_count`, and a subsequent comparable failure still matches that cluster via `VECTOR` similarity

#### Scenario: Lower-dimensional embedding matches identically with dimension isolation
- **WHEN** embeddings are configured with `dimensions = 384` (or `64`/`128`/`256`) and L2-normalized then right-zero-padded into `vector(1536)`
- **THEN** cosine similarity matches exact `384`-dimensional cosine similarity, and clusters with a different `centroid_dimensions` or `centroid_model_key` are excluded from vector matching

#### Scenario: Exact running mean updates deterministically with tie-breaking
- **WHEN** a new failure matches two candidate clusters with identical cosine similarity `>= threshold` (default `0.85`)
- **THEN** under the per-repository advisory lock it joins the candidate with the lowest cluster UUID (`id ASC`), increments `member_count`, adds the unit vector `u` to `centroid_sum`, and stores `l2_normalize(centroid_sum + u)` as `centroid`

#### Scenario: Plain PostgreSQL, non-superuser roles, and custom schemas degrade safely
- **WHEN** the schema migration runs on PostgreSQL without `pgvector`, under a `NOSUPERUSER` role without privilege to create `vector`, or inside a custom schema without `public` on `search_path`
- **THEN** the migration completes without error, installs the no-vector consistency constraint when `vector` is unavailable, or qualifies `vector(1536)` and `vector_cosine_ops` with the resolved `pg_type` schema when available, and clustering operates cleanly in hash-only mode when vector storage is absent

## MODIFIED Requirements

### Requirement: Similarity and stable fallback
The system SHALL group comparable sanitized version-2 signatures and normalized frames by cosine similarity against persisted cluster centroids (inclusive `>= threshold`, filtered by repository, `centroid_model_key`, and `centroid_dimensions`, with `id ASC` tie-breaking) when configured, and SHALL use deterministic normalized trace hash matching when embeddings or vector search are unavailable.

#### Scenario: Comparable embeddings
- **WHEN** two failures in one repository meet or exceed the configured threshold (`>= threshold`) using the same embedding model and dimension count
- **THEN** the later match joins the best eligible group (lowest cluster ID on tie) and reports its measured similarity

#### Scenario: Threshold and model isolation
- **WHEN** different normalized traces score strictly below threshold, use incompatible models, or use incompatible dimensions
- **THEN** they do not merge on vector similarity

#### Scenario: Offline or degraded operation
- **WHEN** a key is absent, `devflow.ai.embedding.provider` is `none`, a provider fails, or vector support is unavailable and only paths, timestamps, UUIDs, or line numbers differ
- **THEN** repeated runs resolve to the same group across restarts and hash matches expose no invented cosine score

### Requirement: Safe operations
The system SHALL report committed new groups, fallback outcomes, and `ciEmbedding` circuit breaker state with bounded metrics and correlated diagnostic logs, and SHALL enforce cross-module isolation with zero `impl -> impl` imports (communicating via `AiServiceApi.embed` and typed domain events).

#### Scenario: Provider timeout
- **WHEN** the embedding provider exceeds its configured timeout deadline
- **THEN** the `embedding_timeout` fallback reason is observable in metrics and logs, the circuit breaker records the failure, and neither the request nor response body is exposed
