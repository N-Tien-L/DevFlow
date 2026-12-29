# Tasks

## 1. Label storage and invariants

- [x] 1.1 Write PostgreSQL Testcontainers tests for upgrades with existing rows, case-insensitive board uniqueness, independent boards, same-board assignment, cascade behavior and concurrent cap checks. Verify they fail before the relevant schema or service changes.
- [x] 1.2 Add the next free number migration and Board-owned repositories using `task_tags` and `task_tag_mappings`. Verify upgrade, preflight failures, constraints and JPA validation with Testcontainers.

## 2. API, permissions and published changes

- [x] 2.1 Write H2 API tests for catalog and assignment success, retries, sanitization, missing and foreign IDs, membership failure, read/write quotas and archived boards. Cover additive labels on each task view, no-op/rollback and authorized STOMP delivery.
- [x] 2.2 Implement catalog CRUD and transactional task label changes using the existing Board lock and audit service. Add batched DTO projection and after-commit refresh targets. Verify H2 API scenarios and concurrent Testcontainers cases, including competing assignments and label deletes.
- [x] 2.3 Verify telemetry on validation, rate limit and publish errors using existing Board instrumentation tests and check that labels never appear in logs or event bodies.

## 3. Board controls and filtering

- [x] 3.1 Write Vitest cases for filter combinations, local calendar boundaries, no due date, empty and incomplete results, current board state, stale responses and realtime updates. Cover permission/validation errors and keyboard interaction for label controls.
- [x] 3.2 Implement label chips, catalog management, task assignment and filter controls in the existing Board and task detail flow. Verify the Vitest cases and exercise rename, assignment and delete from two browser sessions.

## 4. Verification

- [x] 4.1 Run `./gradlew check` and `./gradlew :verifyModuleBoundaries` from `backend/`. Run `npm run lint`, `npm test` and `npm run build` from `frontend/`.
- [x] 4.2 Run `openspec validate t-053-board-labels-and-filters` from the repository root.
- [x] 4.3 Open the implementation PR against `develop` and record verification results in the PR template.
