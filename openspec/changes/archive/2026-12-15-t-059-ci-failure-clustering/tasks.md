# Tasks

## 1. Contracts and data — integration owner

- [x] 1.1 Freeze Recorded, AI input/result and REST DTOs. Add event serialization and scope tests, update the contract catalog and verify module boundaries.
- [x] 1.2 Write migration tests for both PostgreSQL profiles, then add the forward schema, indexes and Compose image. Document capability recovery and confirm extension and embedding column with psql on pgvector.
- [x] 1.3 Add configuration and build dependencies. Verify missing credentials start offline without a provider call and incompatible dimensions fail safely.

## 2. Disjoint backend slices

- [x] 2.1 AI owner tests and implements the bounded embedding adapter in ai-impl. Use a stub to verify sanitized requests, timeout, breaker, invalid responses and model identity.
- [x] 2.2 GitCI owner tests canonicalization on Linux and Windows paths, volatile IDs, redaction and empty traces. Implement versioned hashes and verify restart stability.
- [x] 2.3 GitCI owner adds READY jobs and recovery. Race automatic and manual work, replay a stale token and expire logs. Verify one assignment and unchanged summary delivery.
- [x] 2.4 GitCI owner implements exact scoped cosine and hash fallback. Prove threshold edges, ties, model rotation, missing vector support, deletion, late arrivals, counters and MDC in PostgreSQL tests.
- [x] 2.5 GitCI owner adds endpoints and run identifiers with controller tests for forged scope, quotas, paging, submission replay and safe responses. Document response examples.

## 3. Frontend slice — GitCI UI owner

- [x] 3.1 Test and implement typed clients and the task activity panel. Verify counts, latest time, related runs, hash vs vector, errors, stale requests and pagination in Vitest.
- [x] 3.2 Exercise both modes with synthetic data in desktop and mobile browsers. Document the triage flow and verify no log material appears.

## 4. Integration and independent review

- [x] 4.1 Integration owner reconciles shared files and migration ordering against refreshed origin/develop, updates the event catalog and verifies both features together with the same failed attempt.
- [x] 4.2 Run strict OpenSpec validation, backend Gradle check and :verifyModuleBoundaries, frontend lint, tests and production build. Record command results and correct failures.
- [x] 4.3 Independent reviewers inspect the actual diff, security boundaries and reproducible evidence. Resolve confirmed issues and rerun affected and full gates before preparing a scoped commit and PR draft.

## Workflow follow-up

- With owner authorization, publish the branch and request review against develop. Verify review and merge before archive and checklist reconciliation.
