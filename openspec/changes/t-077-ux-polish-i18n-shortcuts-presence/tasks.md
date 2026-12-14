# Tasks

## 1. Schema and GDPR persistence for comment reactions

- [x] 1.1 Write Testcontainers PostgreSQL migration tests verifying `task_comment_reactions` unique `(comment_id, user_id, emoji)` constraint, allowlisted emoji check constraint, cascade delete on comment/task/board removal, and GDPR cleanup in `AccountCleanupProcessor`.
- [x] 1.2 Add the next free number Flyway migration, `TaskCommentReactionEntity`/`Repository` with H2/PostgreSQL parity, and `AccountCleanupProcessor` / `BoardManagementService` updates. Verify Testcontainers migration tests pass.

## 2. Backend comment reactions API and realtime board presence

- [x] 2.1 Write H2 API and STOMP authorization integration tests covering `POST`/`DELETE /tasks/{taskId}/comments/{commentId}/reactions` (add/idempotent/remove, batch enrichment on `GET /comments`, invalid emoji `400`, archived task `409`, foreign comment `404`, rate limit `429`), `GET /boards/{boardId}/presence`, and `/topic/boards/{boardId}/presence` STOMP member authorization, join/leave broadcast, multi-tab deduplication, and outsider rejection (`ACCESS_DENIED`).
- [x] 2.2 Implement `:board-api` DTOs (`CommentReactionEmoji`, `CommentReactionSummary`, `BoardPresenceResponse`), strict Jackson deserializer in `BoardJacksonConfiguration`, `TaskRequestSizeLimitFilter` coverage, `TaskCommentReactionService`/`Controller`, `TaskCommentService` batch enrichment, `BoardPresenceService`/`Controller`, and `BoardStompAuthorizationInterceptor` `/presence` support. Verify backend tests pass.

## 3. Frontend i18n (VI/EN), keyboard shortcuts, presence bar, and reactions UI

- [x] 3.1 Write Vitest tests covering `I18nProvider` (VI/EN switching, `localStorage` persistence, `<html lang>` update, fallback on invalid/blocked storage), `useBoardShortcuts` & `KeyboardShortcutsHelpModal` (shortcuts `n`, `/`, `1`–`4`, `?`, `Escape`, and zero firing inside `input`/`textarea`/`select`/`contenteditable`/open modal), `BoardPresenceBar` (realtime join/leave + connection state + `boardId` switch reset), and `CommentReactionsBar` in `TaskDetailModal` (toggle add/remove + error handling).
- [x] 3.2 Implement `src/i18n/` (`I18nProvider.tsx`, `messages.vi.ts`, `messages.en.ts`), language toggle in `BoardTopBar.tsx`, `useBoardShortcuts.ts` & `KeyboardShortcutsHelpModal.tsx`, `BoardPresenceBar.tsx`, `CommentReactionsBar.tsx`, and wire across `App.tsx`, `BoardPage.tsx`, `TaskDetailModal.tsx`, and `boardApi.ts`. Verify Vitest tests pass.

## 4. Verification

- [ ] 4.1 Run `./gradlew check` (including `:verifyModuleBoundaries` and Testcontainers) from `backend/`.
- [x] 4.2 Run `npm run lint`, `npm test`, and `npm run build` from `frontend/`.
- [x] 4.3 Run `openspec validate t-077-ux-polish-i18n-shortcuts-presence --strict` and verify all tasks are complete.
- [ ] 4.4 Open the implementation PR targeting `develop` with test evidence and link it on Trello T-077.

## Workflow follow-up

- Archive the change with `/openspec-archive-change` after the PR merges into `develop` and move Trello T-077 to `Done`.
