# Tasks

This is the proposed implementation sequence. The owner approves the artifacts and provider scope before code work starts.

## 1. Task and PR access

- [x] 1.1 Add API, Board decision and PostgreSQL query tests first. Cover unauthenticated and non-member actors, wrong workspace and task, unrelated PR UUID, one valid link, missing links, archived readable tasks, invalid page, quota, and missing or ambiguous decisions. Confirm denied requests cause zero provider calls.
- [x] 1.2 Add the DTOs, read routes and authorization/query logic. Document `task.workspace_check_requested` in the architecture event catalog. Verify the new access tests, correlated ProblemDetail responses and `./gradlew :verifyModuleBoundaries`.

## 2. GitHub provider reads

- [x] 2.1 Add provider fixture and transport tests first. Cover binding mismatch, token scope and expiry, completed/in-progress checks, latest head including a null local SHA, fork behavior, reviewer re-request/dismissal/comments, pagination bounds, intermittent provider errors, timeouts and unsafe or mismatched URLs.
- [x] 2.2 Implement the bound GitHub App adapter and detail mapping. Verify partially available results and all fixtures. Document deployment secret inputs and App permissions, and record a sanitized configured-installation smoke result if available.

## 3. Task modal and cache

- [x] 3.1 Add Vitest coverage first for tab activation, genuine no-PR empty state, reviewer and check rows, link validation, selection/pagination, deduplication, reopen, expiry, realtime invalidation, provider retry and late responses after task or account switches.
- [x] 3.2 Implement the PR tab and session-scoped store, using existing SPA auth, API and ProblemDetail patterns. Verify the focused Vitest tests and validate request counts from observable network traces or test spies.

## 4. Verification and review handoff

- [x] 4.1 Run `./gradlew check` including `:verifyModuleBoundaries` in backend, and `npm run lint`, `npm test` and `npm run build` in frontend. Run `openspec validate t-061-pr-review-ci-checks-panel --strict`. Record commands, exit codes and relevant test evidence.
- [x] 4.2 Exercise the four Trello acceptance criteria through the modal, including an exact Actions job link in a configured GitHub test repo. Capture sanitized evidence or identify the exact unverified behavior and environment blocker.

### Smoke evidence (2026-12-13)

Chromium desktop and mobile (390 × 844) used a temporary PostgreSQL fixture linking a task to private test PR #1. The backend read live GitHub App data. Opening the modal made zero PR requests. Opening the tab made one list and one detail request. Reopening made zero additional requests. An unlinked task made only a list request and displayed the empty state. No console errors occurred.

The mobile panel showed job `verify` as `completed / success` on head `2ee369a2af18`. Clicking the log link requested Actions run `49116905433`, job `151089138964`, matching GitHub. The PR had no reviewers and the panel showed the corresponding empty state. The modal, cache and board GitCI Vitest suites passed 37/37, including simulated approved, changes requested and pending states.

### Live reviewer verification (2026-12-14)

On commit `509a33d`, Chromium opened the task modal against the local backend and the read-only GitHub App installation. The reviewer row matched the same collaborator on private test PR #1 at each step. It showed `Pending` on the initial request, `Changes requested` after the change request, `Pending` again after the author re-requested review, and `Approved` after the reviewer approved. Each check used a fresh browser session.

## Workflow follow-up

- The coordinator captures the reviewed diff against the pinned base, including staged, unstaged and untracked files. A fresh read-only reviewer returns a verdict and severity-ranked findings. The coordinator dispatches accepted fixes to the worker and verifies affected behavior before handoff.
- The next workflow phase opens a PR against `develop`. T-061's workflow exercise ends at the review handoff.
