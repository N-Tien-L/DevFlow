# Tasks

## 1. Archive and comment schema

- [ ] 1.1 Write Testcontainers upgrade tests for existing tasks and comments, archive metadata checks, soft actor scrubbing, optimistic versions, archive query index and durable comment audit links.
- [ ] 1.2 Add the next free number migration and entity mapping. Verify schema validation, legacy defaults, account cleanup behavior and persistence constraints with Testcontainers.

## 2. Archive lifecycle and consumers

- [ ] 2.1 Write H2 API tests for archive and restore, pagination, scoped detail, role and membership errors, ETag conflicts, rate limits, retries and active counts. Add Testcontainers tests for competing archive, move, restore, comment and deletion operations and position integrity. Add regressions for Git transitions, deadline scanning, MCP, analytics and deletion paths.
- [ ] 2.2 Implement archive state changes and explicit active and historical queries. Wire Board audit and after-commit STOMP and verify the backend suites, including no side effects on rollback or no-op requests.

## 3. Comment edit and delete

- [ ] 3.1 Write H2 API tests for author edit, author/admin/owner deletion, cross-task IDs, revoked membership/role, sanitized empty text, payload limits, missing/malformed/stale preconditions, edit time and audit/privacy behavior. Add a Testcontainers race between edit and delete.
- [ ] 3.2 Implement scoped versioned edits and deletes, safe ProblemDetail, role checks and after-commit comment invalidation. Verify H2, Testcontainers and failure instrumentation cases.

## 4. Archive drawer and comment controls

- [ ] 4.1 Write Vitest cases for pagination, read-only detail, restore failure, remote archives, comment controls, invalidation, edited markers and stale edit draft recovery.
- [ ] 4.2 Implement the drawer and archive actions, then comment controls and conflict/retry states in the existing task modal. Verify Vitest and two-session synchronization across active cards, archive drawer and comment thread.

## 5. Verification

- [ ] 5.1 Run `./gradlew check` and `./gradlew :verifyModuleBoundaries` from `backend/`. Run `npm run lint`, `npm test` and `npm run build` from `frontend/`.
- [ ] 5.2 Run `openspec validate t-054-card-archive-and-comment-edit-delete` from the repository root.
- [ ] 5.3 Open the implementation PR against `develop` with test results and the archive rollout/rollback notes.
