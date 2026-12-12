# Tasks

## 1. Mention contract and Board persistence

- [ ] 1.1 Add H2/API tests first for content-only backward compatibility, at most 10 unique mentions, malformed/overlapping ranges, non-member mentions, and fail-closed membership lookup; verify rejected requests persist no comment or event.
- [ ] 1.2 Add Testcontainers coverage for the Board mention migration, same-module comment FK/cascade, uniqueness, and query indexes; verify it fails before the migration is added.
- [ ] 1.3 Add the request/response mention contract and Board-owned mention persistence using the **next free number**; verify existing content-only comment clients still pass and 1.1–1.2 pass.

## 2. After-commit event and notifications

- [ ] 2.1 Add tests first for `TaskCommentedEvent` payload/excerpt bounds and publish timing; verify a committed comment publishes once and a rollback publishes nothing.
- [ ] 2.2 Add notification tests first for mention and assignee recipient precedence, actor exclusion, membership recheck, event-ID deduplication, and realtime-failure persistence; verify one notification per eligible recipient.
- [ ] 2.3 Add `TaskCommentedEvent` and `EventTypes.TASK_COMMENTED`, publish from Board after commit, and consume in Notification through the existing notification service; verify the event and notification tests pass.

## 3. Mention and notification frontend

- [ ] 3.1 Add Vitest cases first for keyboard-accessible mention selection, range serialization/highlighting, member-search failure, notification click-through, and safe rendering; verify the tests fail before the UI changes.
- [ ] 3.2 Extend comment API types and add the `TaskDetailModal` autocomplete/highlight flow and notification task navigation; verify 3.1 passes and plain comments still render unchanged.

## 4. Verification and PR

- [ ] 4.1 Run `./gradlew check` from `backend/` (including `:verifyModuleBoundaries`); verify all Board, Notification, and app tests pass.
- [ ] 4.2 Run `npm run lint`, `npm test`, and `npm run build` from `frontend/`; verify all three pass.
- [ ] 4.3 Run `openspec validate t-056-comment-notifications-and-mentions`; verify the change validates cleanly.
- [ ] 4.4 Open the reviewed PR against `develop` with the project PR template and verify CI is green.
