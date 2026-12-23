# Tasks

## 1. Shell and workspace context

- [x] 1.1 Write failing Vitest cases for rail and drawer navigation, Escape, focus, deep links, role changes and late responses across workspace switches.
- [x] 1.2 Apply the reviewed shared header, current-section indication and focus behavior in WorkspaceShell and page boundaries. Keep board and account entry intact.

## 2. Settings and audit

- [x] 2.1 Add Vitest coverage for patch omission/null, validation, exact-name owner deletion, admin restrictions, 403 recovery, URL restoration, cutoff, pagination, CSV/JSON and 429/503.
- [x] 2.2 Adapt settings and audit layouts to existing controllers. Verify empty, loading, error, retry and pending states including navigation with unsaved edits.

## 3. Integration and account panels

- [x] 3.1 Test chat CRUD, metadata-only updates, test failures, revoked permissions, GitHub registration and rotation, masking and clearing one-time secrets with synthetic data.
- [x] 3.2 Update webhook and repository panels with existing typed clients. Check duplicate submission and stale completion guards.
- [x] 3.3 Test personal channel saves, digest preview, invalid schedules, conflict reload and throttling. Apply the preferences layout under account.

## 4. Verification

- [x] 4.1 Run local Playwright smoke with OWNER, ADMIN and MEMBER across desktop/mobile, VI/EN and both themes. Include keyboard, axe, board entry, denied direct links, cross-workspace isolation, downloads and redacted evidence. Do not send live webhooks.
- [x] 4.2 Run backend ./gradlew :verifyModuleBoundaries check, frontend npm run lint, npm test and npm run build, and openspec validate t-064-pr-1-workspace-ui --strict.
- [x] 4.3 Review authorization, credential handling and masked errors. Record scoped Registry evidence, run generate.mjs, validate.mjs, test.mjs and check-stale.mjs under docs/product-registry/scripts. Require valid records and passing regressions. Report stale evidence separately.
- [x] 4.4 After authorization open the PR against develop with verification and rollback evidence. Record the PR link. (https://github.com/N-Tien-L/DevFlow/pull/122)
