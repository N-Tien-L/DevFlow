# Tasks

## 1. Workspace search and PostgreSQL indexes

- [x] 1.1 Write H2 API tests for JWT, membership, malformed requests, pagination, throttling and unavailable membership with the search query mocked where needed. Write Testcontainers cases for migration, case-insensitive literal matching, key ranking, 4-digit keys, cross-workspace isolation, archived exclusions and stable page boundaries.
- [x] 1.2 Confirm T-054 is present, add the next free number migration and implement scoped projections, query budgets and rate limits. Verify H2 and Testcontainers cases, and inspect production-like query plans and extension permissions in staging.

## 2. My Tasks API

- [x] 2.1 Write H2/API tests for multi-workspace authorization, caller-derived assignment, revoked access, filter and sort validation, empty memberships, fail-closed reads and pagination. Write Testcontainers cases for sort order, null dates, UTC range boundaries, archived exclusion and representative query plans.
- [x] 2.2 Implement Board-owned `GET /api/v1/tasks/me` with the Auth public membership read and deterministic Board queries. Verify tests and dependency boundaries. Check both endpoints' telemetry and private responses, including absence of query text from logs and traces.

## 3. Global search and My Tasks UI

- [x] 3.1 Write Vitest cases for keyboard and button activation, focus, debouncing, stale responses, workspace changes, pagination, filtering, unauthorized direct links and recoverable errors.
- [x] 3.2 Implement search in the authenticated shell, the My Tasks route and Board task deep links. Verify Vitest and manually open results from two boards and from an unloaded column page.

## 4. Verification

- [x] 4.1 Run `./gradlew check` and `./gradlew :verifyModuleBoundaries` from `backend/`. Run `npm run lint`, `npm test` and `npm run build` from `frontend/`.
- [x] 4.2 Run `openspec validate t-055-workspace-search-and-my-tasks` from the repository root.
- [x] 4.3 Open the implementation PR against `develop` with test evidence, dependency order and measured search query plans.
