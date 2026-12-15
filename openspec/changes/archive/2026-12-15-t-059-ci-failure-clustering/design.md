# Design

## Context

CiWorkflowIngestion creates one workflow failure per attempt. CiLogFetchWorker.complete commits READY and the existing detection outbox together. CiFailureEventOutbox expires snippets and AI consumes ci.failure_detected for summaries. Spring embedding auto-configuration is disabled. Most Testcontainers suites use plain PostgreSQL.

## Goals / Non-Goals

Provide repository-scoped triage, safe degradation and replay-safe membership. Preserve summary delivery, webhook latency and log expiry. Exclude cross-repository search, raw log upload, historical bulk processing and automatic remediation.

## Decisions

### Processing and module boundaries

1. In the READY transaction, create an independent GitCI job keyed by failure. After commit publish common CiFailureRecordedEvent implementing DevFlowEvent, EventTypes.CI_FAILURE_RECORDED = `ci.failure_recorded` with UUID eventId, workspaceId, repositoryId, pipelineId (internal attempt), failureId, correlationId and Instant occurredAt. A GitCI listener wakes a bounded executor. A scheduled scan recovers missed wakeups. Never reuse the detected outbox acknowledgement or change its consumers.
2. Claim due jobs in short transactions with SKIP LOCKED, token and lease. Recheck persisted scope and expiry before reading and before writing. Extract from the sanitized excerpt only, retaining no second copy. Persist the versioned hash at READY so a delayed job can still use hash after excerpt expiry. Never delay log cleanup. Existing unassigned expired records without a hash are ineligible. Mark unusable evidence SKIPPED. Job states are PENDING, PROCESSING, ASSIGNED, SKIPPED and FAILED.
3. Parse a bounded exception class/error code and up to five ordered top frame symbols. Strip ANSI, absolute Unix/Windows paths, line/column numbers, timestamps, UUIDs and volatile IDs. Collapse whitespace, preserve symbol case and frame order, version the canonical UTF-8 input and SHA-256 it. Require a meaningful signature or frames. Exclude arbitrary messages, URLs, identifiers resembling secrets and personal data. Fail closed to local matching when safe extraction for export is uncertain.
4. GitCI-impl uses only :ai-api for a read-only computation. Add AiServiceApi.embed(EmbeddingInput) returning EmbeddingResult (status, modelKey, float[] values), implemented by AiService. No AI import of GitCI internals, no database mutation in AI. Explicitly configure a dedicated embedding adapter using the selected provider key and deployment-approved HTTPS endpoint/model, separate from chat. Initial profile OpenAI text-embedding-3-small, 1536 dimensions. Other providers require a compatible configured embedding endpoint and model. No key, deterministic mode, unsupported profile or absent vector support means no remote call. Never silently switch providers.
5. Call outside transactions with bounded concurrency, per-workspace quotas, 2s connect and 5s read timeout, one jittered retry on transient failures and a Resilience4j breaker. Reject wrong size, nonfinite or zero vectors and mismatched model identity. Timeout, quota, malformed result or open breaker selects hash. Expired leases fence stale finalization. Retry infrastructure failures with exponential jitter up to five claims, then mark FAILED and alert.

### Assignment and privacy

Use a short transaction advisory lock namespaced by repository, separate from ingestion locks. Recheck lease, repository binding and existing membership. Prefer a previously mapped identical versioned hash, including across model changes. Otherwise search one deterministic representative per group (earliest surviving compatible embedded member by assignment time then UUID) using exact scoped cosine, 1 minus cosine distance. Choose the highest score at or above configurable 0.85, ties by ascending cluster UUID. Compare only identical provider/model/version/dimension. Exact search avoids filtered approximate-index misses. Bound query time and roll back a failed vector statement before retrying hash assignment in a fresh transaction. Monitor latency before considering HNSW.

Create a group if no eligible match exists. Store VECTOR plus measured score for comparable matches, STACK_HASH plus null for hash matches and SEED plus null for new groups. For identical hashes with comparable vectors, report VECTOR and the measured score when it meets threshold. Otherwise report STACK_HASH and null. Count once per failure and derive latest from pipeline finished time falling back to failure creation. Retain derived hashes and cluster membership with the failure, clear vectors at log expiry, cascade deletions and prune empty groups. No automatic reclustering when keys change.

### REST and UI

- JWT only. Validate UUIDs and ownership through AuthApi membership and repository-to-workspace and failure-to-attempt joins before reading or scheduling. Enforce GitCI read limits and a separate mutation quota per user and workspace. No client-supplied signatures, URLs or vectors.
- POST /api/v1/gitci/failures/cluster accepts {workspaceId,repositoryId,failureId}. Return 202 {failureId,status:PENDING} for queued or active work, 200 {failureId,status:ASSIGNED,clusterId,method,similarity} on replay. Ineligible input returns 409. Never restart exhausted work through repeated submissions.
- GET /api/v1/gitci/failures/clusters?workspaceId=&repositoryId=&page=0&size=20 returns 200 {items,hasNext}. Page 0–10000, size 1–50. Each item has clusterId, safe label (exception class or generic fallback), count, latestAt UTC, latest member method and nullable similarity, plus up to five recent attempts {failureId,runId,runAttempt,occurredAt,method,similarity}. Sort latest descending then id. No raw excerpts or vectors.
- RFC 7807 for malformed input 400, unauthenticated 401, inaccessible or mismatched scope 404, rate limit 429 with Retry-After and unavailable queue 503.
- Add repositoryId and nullable failureId to task CI run items. TaskGitActivitySection opens a repository-labelled panel with pagination, counts, latest time, score or method, related attempts and submission for eligible failures. Handle pending, empty, error and throttled states. Abort stale requests on scope change. No polling loop.

### Observability

Emit devflow.gitci.ci.cluster.created and .fallback counters after commit, bounded reason labels, processing/search timers, queue age, terminal failures and vector capability health. Restore and clear MDC correlationId. Never log inputs, credentials, vectors, SQL payloads or PII.

## Migration Plan

Switch local Compose to pgvector/pgvector:pg17. Verify volume backup and collation compatibility before reuse. Add a new forward Flyway migration at remote maximum plus one. Reconcile with T-062, PR #91 and the CI worker changes in PR #94 before integration.

- GitCI ci_failure_clusters(id UUID PK, repository_id FK repositories cascade, created_at), indexed by repository. Scope workspace via repository. ci_failures gains nullable cluster_id FK, normalized_hash, normalization_version, model_key, match_method, similarity, assigned_at and embedding vector(1536) on capable hosts. Check score range [-1,1], method consistency and hash length. Index hash/version and cluster membership. Enforce repository consistency on writes through the locked attempt join.
- ci_failure_cluster_jobs(failure_id PK FK cascade, event_id unique, correlation_id, status, attempts, next_attempt_at, claim_token, lease_until) with checked states, nonnegative attempts and due/lease indexes.
- Guard CREATE EXTENSION IF NOT EXISTS vector and all vector-only DDL using availability and explicit privilege handling. Plain or restricted PostgreSQL supports hash-only startup with a visible capability warning. Unexpected migration errors fail startup. Require extension and column in local pgvector tests. A later enablement on a migrated plain host needs an explicit forward provisioning step. Roll back by disabling the worker and reverting the application while retaining additive schema and compatible database image.

## Risks / Trade-offs

- Similar framework traces can over-group. Verify threshold, different exception classes and empty traces against fixtures. Hash-only matching cannot infer semantic similarity.
- Exact search costs grow with active groups. Bound duration and measure degradation. Vector expiry intentionally limits the semantic window.
- Keep the shared event catalog, build dependencies, configuration and migration under one integration owner. No dependency on T-062.

## Testing strategy and acceptance

Prove extension and column with psql \dx and \d ci_failures, plus plain PostgreSQL boot. Use synthetic embeddings and a local stub for threshold, model mismatch, privacy and timeout tests. Race automatic/manual claims, crash after READY, retry after expiry, duplicate delivery, deletion and foreign IDs on PostgreSQL. Verify UI count, latest, related attempts, nullable scores and failure states in Vitest and desktop/mobile browsers. No live keys.
